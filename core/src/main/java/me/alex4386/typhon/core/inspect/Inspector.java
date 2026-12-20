package me.alex4386.typhon.core.inspect;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Fields;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.MagmaFeed;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.stress.Seismicity;
import me.alex4386.typhon.core.visual.InspectCells;
import me.alex4386.typhon.core.visual.InspectControl;
import me.alex4386.typhon.core.visual.InspectState;
import me.alex4386.typhon.core.visual.Viewer;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.succession.SuccessionWorld;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The inspect tool of one world, computed here so that every host shows the same. A player turns it
 * on ({@code /typhon inspect}); every {@code inspect.updateTicks} the block they look at (from their
 * {@link Viewer} snapshot, moved down by their probe depth) is sampled, and they are shown the layer
 * they chose: a client with the mod as an {@code INSPECT} message for its HUD panel, a vanilla client
 * as an {@link InspectView} (action bar, boss bar, marker dust). Pins are sampled every
 * {@link #PIN_TICKS} ticks into rings of {@link Pin#HISTORY} values.
 *
 * <p>Everything here runs under the world lock: commands, controls from a client and {@link #tick}.
 * Nothing touches a player: the host's snapshot comes in through the viewer, the result goes out through it.
 */
public final class Inspector {
    /** How far a look reaches (blocks); hosts trace the ray this far, fluids included. */
    public static final int REACH = 100;
    /** Ticks between two samples of the pins: one a second. */
    public static final int PIN_TICKS = 20;
    /** Samples of each pin a client with the mod is sent for its sparkline. */
    public static final int WIRE_HISTORY = 16;
    /** Side of the overlay square (blocks), and every how many updates it is sent. */
    public static final int OVERLAY_SIDE = 33, OVERLAY_UPDATES = 2;
    /** Deepest probe (blocks). */
    public static final int MAX_DEPTH = 4096;

    private final WorldRuntime runtime;
    private final Fields fields;
    private final VisualFeed feed;
    private final Map<UUID, InspectSession> sessions = new ConcurrentHashMap<>();
    private final InspectSample pinSample = new InspectSample();
    private final me.alex4386.typhon.core.atmos.Atmosphere.Sample air = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();
    private long tick, updates;
    /** Views and messages built since the inspector was made, and the cost of the last update (ns). */
    public long views, messages, lastUpdateNanos;

    public Inspector(WorldRuntime runtime, Fields fields, VisualFeed feed) {
        this.runtime = runtime;
        this.fields = fields;
        this.feed = feed;
    }

    /** Ticks between two updates. */
    public int updateTicks() {
        return Math.max(1, (int) runtime.settings.get(Settings.INSPECT_UPDATE_TICKS));
    }

    // ---- sessions ----

    /** The session of a player, made (off) on first use. */
    public InspectSession session(UUID player) {
        return sessions.computeIfAbsent(player, id -> new InspectSession());
    }

    /** The session of a player, or null. */
    public InspectSession find(UUID player) {
        return sessions.get(player);
    }

    /** Players with inspect on. */
    public int sessions() {
        int n = 0;
        for (InspectSession s : sessions.values()) if (s.on) n++;
        return n;
    }

    /** The player left: their session and pins are gone. */
    public void quit(UUID player) {
        InspectSession s = sessions.remove(player);
        Viewer v = feed.find(player);
        if (s != null && v != null) {
            feed.show(v, null);
            feed.subscribe(v, false);
        }
    }

    /** Takes a player's session out of this world (they moved to another), to {@link #adopt} it there. */
    public InspectSession take(UUID player) {
        InspectSession s = sessions.get(player);
        quit(player);
        return s;
    }

    /** A session a player brings from another world. Pins stay: they are positions, in whatever world the player is. */
    public void adopt(UUID player, InspectSession s) {
        if (s != null) sessions.put(player, s);
    }

    /** Turns inspect on or off; returns whether it is on. */
    public boolean toggle(UUID player, boolean on) {
        InspectSession s = session(player);
        s.on = on;
        Viewer v = feed.find(player);
        if (v != null) {
            feed.subscribe(v, on);
            if (!on) feed.show(v, null);
        }
        return on;
    }

    public void layer(UUID player, InspectLayer layer) {
        session(player).layer = layer;
    }

    /** Moves the layer {@code step} places on and returns it. */
    public InspectLayer cycle(UUID player, int step) {
        InspectSession s = session(player);
        return s.layer = s.layer.cycle(step);
    }

    /** Sets the probe depth (blocks below the looked-at block) and returns it. */
    public int depth(UUID player, int blocks) {
        return session(player).probeDepth = Math.clamp(blocks, 0, MAX_DEPTH);
    }

    public void overlay(UUID player, boolean on) {
        session(player).overlay = on;
    }

    /**
     * Pins a block.
     *
     * @return the pin's number (1 to {@link InspectSession#MAX_PINS}), or 0 if every pin is taken
     */
    public int pin(UUID player, int x, int y, int z, String label) {
        InspectSession s = session(player);
        for (int i = 0; i < s.pins.length; i++) {
            if (s.pins[i] != null) continue;
            Pin pin = new Pin(x, y, z, label == null || label.isBlank() ? "#" + (i + 1) : label);
            fields.sample(x, y, z, pinSample.f);
            stress(x, y, z, pinSample);
            pin.record(pinSample, tick, runtime.clockS());
            s.pins[i] = pin;
            return i + 1;
        }
        return 0;
    }

    /** Removes pin {@code n} (1-based); false if there is none. */
    public boolean unpin(UUID player, int n) {
        InspectSession s = sessions.get(player);
        if (s == null || n < 1 || n > s.pins.length || s.pins[n - 1] == null) return false;
        s.pins[n - 1] = null;
        return true;
    }

    /** Removes every pin; returns how many there were. */
    public int unpinAll(UUID player) {
        InspectSession s = sessions.get(player);
        if (s == null) return 0;
        int n = s.pinCount();
        java.util.Arrays.fill(s.pins, null);
        return n;
    }

    /**
     * Pins the block, or unpins it if it is pinned: the click of the tool.
     *
     * @return the pin's number if it was pinned, minus it if it was unpinned, 0 if every pin is taken
     */
    public int togglePin(UUID player, int x, int y, int z) {
        InspectSession s = session(player);
        for (int i = 0; i < s.pins.length; i++) {
            Pin p = s.pins[i];
            if (p != null && p.x == x && p.y == y && p.z == z) {
                s.pins[i] = null;
                return -(i + 1);
            }
        }
        return pin(player, x, y, z, null);
    }

    /** The block a player's look plus probe depth samples now, as {x, y, z}; null without a target. */
    public int[] target(UUID player) {
        Viewer v = feed.find(player);
        if (v == null || !v.hasTarget()) return null;
        InspectSession s = sessions.get(player);
        return new int[] {v.targetX(), v.targetY() - (s == null ? 0 : s.probeDepth), v.targetZ()};
    }

    /**
     * A control from a client with the mod. Refused without the permission, past
     * {@link InspectControl#PER_SECOND} a second, and for an op the session cannot take.
     *
     * @param nowMillis any monotonic clock in milliseconds, for the rate limit
     * @return whether it was taken
     */
    public boolean control(UUID player, InspectControl c, boolean permitted, long nowMillis) {
        if (!permitted) return false;
        InspectSession s = session(player);
        long second = Math.floorDiv(nowMillis, 1000);
        if (second != s.controlSecond) {
            s.controlSecond = second;
            s.controlsInSecond = 0;
        }
        if (++s.controlsInSecond > InspectControl.PER_SECOND) return false;
        switch (c.op()) {
            case InspectControl.ON -> toggle(player, true);
            case InspectControl.OFF -> toggle(player, false);
            case InspectControl.LAYER_NEXT -> cycle(player, 1);
            case InspectControl.LAYER_PREV -> cycle(player, -1);
            case InspectControl.LAYER_SET -> {
                InspectLayer layer = InspectLayer.of(c.arg());
                if (layer == null) return false;
                s.layer = layer;
            }
            case InspectControl.PIN -> {
                int[] at = target(player);
                if (at == null) return false;
                togglePin(player, at[0], at[1], at[2]);
            }
            case InspectControl.UNPIN -> {
                return unpin(player, c.arg());
            }
            case InspectControl.CLEAR -> unpinAll(player);
            case InspectControl.OVERLAY_ON -> s.overlay = true;
            case InspectControl.OVERLAY_OFF -> s.overlay = false;
            case InspectControl.SUBSCRIBE -> s.subscribed = c.arg() != 0;
            case InspectControl.DEPTH -> depth(player, c.arg());
            default -> {
                return false;
            }
        }
        return true;
    }

    // ---- sampling ----

    /** Everything the tool shows of one block; a new sample. */
    public InspectSample sample(int x, int y, int z) {
        return sample(x, y, z, new InspectSample());
    }

    /** Everything the tool shows of one block, into {@code out}. Reads nothing from the world. */
    public InspectSample sample(int x, int y, int z, InspectSample out) {
        fields.sample(x, y, z, out.f);
        Plumbing p = runtime.plumbing.volcanoAt(x, z);
        WorldVolcano v = p == null ? null : runtime.volcano(p.uid);
        out.volcanoUid = v == null ? 0 : v.uid();
        out.volcano = v == null ? "" : v.name();
        Reservoir r = out.f.bodyId != 0 ? runtime.plumbing.reservoir(out.f.bodyId) : null;
        if (r == null && p != null) {
            MagmaFeed primary = p.primaryFeed();
            if (primary instanceof Reservoir pr) r = pr;
        }
        out.reservoirId = r == null ? 0 : r.id;
        out.chamberOverpressurePa = r == null ? Double.NaN : r.overpressurePa();
        out.chamberFailurePa = r == null ? Double.NaN : r.ruptureLimitPa();
        out.chamberC = r == null ? Double.NaN : r.magma.temperatureC();
        out.chamberCrystals = r == null ? Double.NaN : r.magma.crystalFraction();
        out.lockUp = p == null ? Double.NaN : p.lockUp();
        out.alert = p == null ? -1 : p.alert().ordinal();
        stress(x, y, z, out);
        air(x, y, z, out);
        ash(x, z, out);
        plants(x, z, out);
        lahar(x, z, out);
        ice(x, z, out);
        flank(x, z, out);
        forecast(p, out);
        punishing(v, out);
        pile(v, x, z, out);
        tube(x, z, out);
        caldera(p, x, z, out);
        out.probeDepth = 0;
        out.probeM = 0;
        return out;
    }

    /** The molten pile over the vent whose lava stands at (x, z): the observed dome (products P16e); NaN where none does. */
    private static void pile(WorldVolcano v, int x, int z, InspectSample out) {
        out.pileHeightM = out.pileRadiusM = out.pileVolumeM3 = Double.NaN;
        if (v == null || !(out.f.lavaThicknessM > 0)) return;
        for (WorldVolcano.Vent vent : v.vents()) {
            me.alex4386.typhon.core.lava.LavaField field = v.lava(vent.name());
            if (field == null || !(field.standingM(x, z) > 0)) continue;
            me.alex4386.typhon.core.lava.LavaField.Pile pile = field.pile(vent.x(), vent.z());
            out.pileHeightM = pile.heightM();
            out.pileRadiusM = pile.radiusM();
            out.pileVolumeM3 = pile.volumeM3();
            return;
        }
    }

    /** The lava tube at (x, z), molten or drained (products P18c): its void and roof; NaN where there is none. */
    private void tube(int x, int z, InspectSample out) {
        out.tubeVoidM = out.tubeRoofM = Double.NaN;
        if (runtime.lava == null || !runtime.lava.tube(x, z, tube)) return;
        out.tubeVoidM = tube[0];
        out.tubeRoofM = tube[1];
    }

    private final double[] tube = new double[2];

    /** The caldera floor the column is on (products P21.3): its block's drop, the drop booked here, its ring; NaN and 0 where none. */
    private void caldera(Plumbing p, int x, int z, InspectSample out) {
        out.calderaDropM = out.calderaFloorM = Double.NaN;
        out.calderaLinked = out.calderaSectors = 0;
        me.alex4386.typhon.core.plumbing.Caldera c = p == null ? null : p.calderaAt(x, z, floor);
        if (c == null) return;
        out.calderaDropM = c.dropM();
        out.calderaFloorM = floor[0];
        out.calderaLinked = c.linkedSectors();
        out.calderaSectors = c.sectors();
    }

    private final double[] floor = new double[1];

    /** The stress layer of a sample: the rock of the stress field of the volcano whose ground it is. */
    private void stress(int x, int y, int z, InspectSample out) {
        Plumbing p = runtime.plumbing.volcanoAt(x, z);
        Seismicity.Load load = p == null ? null : p.stressAt(x, y, z);
        out.stressRatio = load == null ? Double.NaN : load.ratio();
        out.stressStrikeRad = load == null ? Double.NaN : load.strikeRad();
        out.stressDipRad = load == null ? Double.NaN : load.dipRad();
        out.stressSlipM = load == null ? Double.NaN : load.shearSlipM();
        out.stressOpeningM = load == null ? Double.NaN : load.openingM();
        out.stressDamage = load == null ? 0 : load.damage();
    }

    /** The wind layer of a sample: the air at the block's height, and the wind at the tropopause above it. */
    private void air(int x, int y, int z, InspectSample out) {
        double height = heightM(x, y, z);
        out.heightM = height;
        if (!(height == height)) {
            out.windMPerS = out.windFromRad = out.jetMPerS = out.tropopauseM = out.airC = out.airPa = out.humidity = out.rainMPerS = out.thunder = Double.NaN;
            return;
        }
        var atmosphere = runtime.atmosphere;
        var column = atmosphere.column(x, z);
        var input = atmosphere.input();
        me.alex4386.typhon.core.atmos.Atmosphere.sample(column, input, x, z, height, runtime.clockS(), air);
        out.windMPerS = air.windSpeed();
        out.windFromRad = air.windFromRad();
        out.airC = air.temperatureK - me.alex4386.typhon.core.atmos.Atmosphere.KELVIN;
        out.airPa = air.pressurePa;
        out.humidity = air.humidity;
        out.rainMPerS = air.rainMPerS;
        out.thunder = air.thundering ? 1 : 0;
        out.tropopauseM = air.tropopauseM;
        me.alex4386.typhon.core.atmos.Atmosphere.sample(column, input, x, z, out.tropopauseM, runtime.clockS(), air);
        out.jetMPerS = air.windSpeed();
    }

    /**
     * The ash layers of a sample (products P7): the raster's cell at the column (its region only where it is in
     * memory: a read is started otherwise), the followed roof there, and the airborne ash.
     */
    private void ash(int x, int z, InspectSample out) {
        out.ashM = out.ashLoadPa = out.ashWetShare = out.ashFluorideKgPerM2 = out.roofLoadPa = out.airborneAshKgPerM3 = Double.NaN;
        var products = runtime.products;
        var tephra = products.tephra();
        if (tephra == null) return;
        out.airborneAshKgPerM3 = tephra.airborneKgPerM3(x, z);
        if (products.deposits() != null) out.roofLoadPa = products.deposits().roofLoadPa(x, z);
        double thickness = ashM(x, z);
        if (!(thickness == thickness)) return;
        var ground = tephra.ground();
        double area = cellArea(x, z), mass = ground.massKg(x, z);
        out.ashM = thickness;
        out.ashLoadPa = mass / area * me.alex4386.typhon.core.physics.TephraFall.G;
        out.ashWetShare = mass > 0 ? ground.cell(me.alex4386.typhon.core.products.AshGround.WET, x, z) / mass : 0;
        out.ashFluorideKgPerM2 = ground.cell(me.alex4386.typhon.core.products.AshGround.FLUORIDE, x, z) / area;
    }

    /** The plants layer of a sample (products P25): what the succession engine would compute for the column now. */
    private void plants(int x, int z, InspectSample out) {
        SuccessionWorld.Report r = runtime.succession.inspect(x, z, runtime.clockS(), plantReport);
        out.plantHold = r.hold.ordinal();
        if (!r.known) {
            out.plantShown = out.plantComputed = out.plantCryptogam = out.plantHerb = out.plantShrub = out.plantTree = out.plantAgeYears = out.plantSourceM =
                    out.plantTreelineK = Double.NaN;
            return;
        }
        out.plantShown = r.shown;
        out.plantComputed = r.computed;
        out.plantCryptogam = r.cover[0];
        out.plantHerb = r.cover[1];
        out.plantShrub = r.cover[2];
        out.plantTree = r.cover[3];
        out.plantAgeYears = r.ageYears;
        out.plantSourceM = r.sourceM;
        out.plantTreelineK = r.treelineK;
    }

    private final SuccessionWorld.Report plantReport = new SuccessionWorld.Report();

    /** The lahar layer of a sample (products P26f): the last lahar published over the column. */
    private void lahar(int x, int z, InspectSample out) {
        me.alex4386.typhon.core.field.FieldView.Mudflow m = runtime.view().mudflow(x, z);
        if (m == null) {
            out.laharDepthM = out.laharSpeed = out.laharCv = out.laharFlowing = Double.NaN;
            return;
        }
        out.laharDepthM = m.depthM();
        out.laharSpeed = m.speed();
        out.laharCv = m.cv();
        out.laharFlowing = m.passing(runtime.clockS()) ? 1 : 0;
    }

    /** The ice layer of a sample (products P26f): the snow and ice from the column's floor down, and the vault nearest it. */
    private void ice(int x, int z, InspectSample out) {
        out.iceM = out.iceHeadM = out.vaultWaterM3 = out.sealPa = out.floodM3PerS = Double.NaN;
        var glacier = runtime.products.glacier();
        var domain = runtime.domainAt(x, z);
        if (glacier != null && domain != null) {
            int frozen = glacier.frozen(x, z), blocks = me.alex4386.typhon.core.plumbing.IceCover.blocks(frozen);
            double mpb = domain.scale.metresPerBlock();
            out.iceM = blocks * mpb;
            int floor = glacier.floorY(x, z);
            if (floor != me.alex4386.typhon.core.platform.HostWorld.UNKNOWN)
                out.iceHeadM = domain.scale.elevationM(floor + 1 - blocks)
                        + me.alex4386.typhon.core.plumbing.IceCover.kgPerM2(frozen, mpb) / me.alex4386.typhon.core.products.lahar.Jokulhlaup.WATER;
            else out.iceM = Double.NaN;
        }
        var floods = runtime.products.jokulhlaups();
        var seen = floods == null ? null : floods.near(x, z);
        if (seen != null) {
            out.vaultWaterM3 = seen.waterM3();
            out.sealPa = seen.sealPa();
            out.floodM3PerS = seen.floodM3PerS();
        }
    }

    /** The flank layer of a sample (products P22e): the lowest F through the column of the search covering it. */
    private void flank(int x, int z, InspectSample out) {
        var flank = runtime.products.flank();
        var m = flank == null ? null : flank.lowestAt(x, z);
        out.flankF = m == null ? Double.NaN : m.minF(x, z);
        out.flankVolumeM3 = m == null ? Double.NaN : m.volumeM3(x, z);
    }

    /**
     * The punishing layer's disclosure (products P27b): where {@code punishing.enabled} and {@code punishing.disclose} are on at the
     * volcano, its bomb odds and how far the bombs its vents throw now land ({@code BombField.reachM}). NaN otherwise.
     */
    private void punishing(WorldVolcano v, InspectSample out) {
        out.punishingOdds = out.bombReachM = Double.NaN;
        if (v == null || !v.settings.enabled(Settings.PUNISHING_ENABLED) || !v.settings.enabled(Settings.PUNISHING_DISCLOSE)) return;
        out.punishingOdds = v.settings.get(Settings.PUNISHING_BOMBS_PLAYER_ODDS);
        var bombs = runtime.products.bombs();
        double reach = 0;
        if (bombs != null) for (var vent : v.vents()) reach = Math.max(reach, bombs.reachM(v.uid(), vent.name()));
        out.bombReachM = reach;
    }

    /** Thickness of the fallen tephra at a column (m): the raster cell's clast volume over the packing and the cell's area; NaN if not known now. */
    private double ashM(int x, int z) {
        var tephra = runtime.products.tephra();
        if (tephra == null) return Double.NaN;
        var ground = tephra.ground();
        int tx = x >> me.alex4386.typhon.core.products.AshRaster.TILE_SHIFT, tz = z >> me.alex4386.typhon.core.products.AshRaster.TILE_SHIFT;
        double area = cellArea(x, z);
        if (!(area > 0) || !ground.ready(tx, tz)) return Double.NaN;
        return ground.cell(me.alex4386.typhon.core.products.AshGround.VOLUME, x, z) / me.alex4386.typhon.core.products.AshDeposits.PACKING / area;
    }

    /** Area of a raster cell at a column (m²); NaN where the world has no scale. */
    private double cellArea(int x, int z) {
        var domain = runtime.domainAt(x, z);
        if (domain == null) return Double.NaN;
        double side = me.alex4386.typhon.core.products.AshRaster.CELL * domain.scale.metresPerBlock();
        return side * side;
    }

    /** Height of a block above the datum (m) by the scale of its place; NaN where the world has none. */
    private double heightM(int x, int y, int z) {
        var domain = runtime.domainAt(x, z);
        return domain == null ? Double.NaN : domain.scale.elevationM(y);
    }

    /** The one-line forecast of the volcano, as a state and a window from now ({@link Plumbing#forecast} keeps it until its inputs change). */
    private static void forecast(Plumbing p, InspectSample out) {
        out.forecast = InspectSample.FORECAST_NONE;
        out.forecastLowS = out.forecastHighS = out.forecastPdcLowM = out.forecastPdcHighM = Double.NaN;
        if (p == null) return;
        Forecast fc = p.forecast();
        double since = p.ageS - fc.madeAtS();
        if (!fc.erupting().isEmpty()) {
            Forecast.Range r = fc.erupting().getFirst().remainingS();
            out.forecast = InspectSample.FORECAST_ERUPTING;
            out.forecastLowS = Math.max(0, r.low() - since);
            out.forecastHighS = Math.max(0, r.high() - since);
            out.forecastPdcLowM = fc.erupting().getFirst().pdcReachM().low();
            out.forecastPdcHighM = fc.erupting().getFirst().pdcReachM().high();
        } else if (fc.next() != null) {
            out.forecast = InspectSample.FORECAST_NEXT;
            out.forecastLowS = Math.max(0, fc.next().inS().low() - since);
            out.forecastHighS = Math.max(0, fc.next().inS().high() - since);
            out.forecastPdcLowM = fc.next().pdcReachM().low();
            out.forecastPdcHighM = fc.next().pdcReachM().high();
        } else {
            out.forecast = switch (fc.why()) {
                case NO_SUPPLY -> InspectSample.FORECAST_NO_SUPPLY;
                case PRESSURE_FALLING -> InspectSample.FORECAST_FALLING;
                case LOCKED_UP -> InspectSample.FORECAST_LOCKED;
                case HELD -> InspectSample.FORECAST_HELD;
                case BEYOND_HORIZON -> InspectSample.FORECAST_BEYOND;
                case SPRINTING -> InspectSample.FORECAST_SPRINTING;
                case COMPUTING -> InspectSample.FORECAST_COMPUTING;
            };
        }
    }

    // ---- the update ----

    /** Call once per server tick, under the world lock: {@link #tick(long, StepBudget)} with no limit (tests). */
    public void tick(long tickCount) {
        tick(tickCount, StepBudget.unlimited());
    }

    /**
     * Call once per server tick, under the world lock, with the inspect share of the world's slice.
     * Samples of players whose update is due are made while the budget lasts; the rest are made in the
     * next tick. An overlay square is filled a cell at a time within the budget over the ticks that
     * follow its update, and sent when it is complete; until then the client keeps the last one.
     */
    public void tick(long tickCount, StepBudget budget) {
        tick = tickCount;
        if (sessions.isEmpty()) return;
        long start = System.nanoTime();
        boolean update = tickCount % updateTicks() == 0, pins = tickCount % PIN_TICKS == 0;
        if (update) updates++;
        for (Map.Entry<UUID, InspectSession> e : sessions.entrySet()) {
            InspectSession s = e.getValue();
            Viewer v = feed.find(e.getKey());
            if (v != null) feed.subscribe(v, s.on || s.subscribed);
            if (!s.on) {
                s.overlayJob = null;
                s.updateDue = false;
                continue;
            }
            if (pins) {
                for (Pin pin : s.pins) {
                    if (pin == null) continue;
                    fields.sample(pin.x, pin.y, pin.z, pinSample.f);
                    stress(pin.x, pin.y, pin.z, pinSample);
                    pin.record(pinSample, tickCount, runtime.clockS());
                }
            }
            if (update) s.updateDue = true;
            if (v == null) {
                s.overlayJob = null;
                continue;
            }
            if (s.updateDue && !budget.spent()) {
                s.updateDue = false;
                boolean has = v.hasTarget();
                if (has) {
                    int x = v.targetX(), top = v.targetY(), z = v.targetZ(), y = top - s.probeDepth;
                    sample(x, y, z, s.last);
                    s.last.probeDepth = s.probeDepth;
                    s.last.probeM = s.probeDepth == 0 ? 0 : fields.elevationM(x, top, z) - fields.elevationM(x, y, z);
                }
                budget.work(StepBudget.SAMPLE);
                s.hadTarget = has;
                if (v.hasMod()) {
                    feed.show(v, null);
                    feed.inspect(v, state(s, has));
                    messages++;
                    if (s.overlay && has && updates % OVERLAY_UPDATES == 0 && s.overlayJob == null) {
                        s.overlayJob = new Overlay(s.layer, s.last.f.x, s.last.f.y, s.last.f.z);
                    }
                } else {
                    feed.show(v, view(s, has));
                    views++;
                }
            }
            Overlay job = s.overlayJob;
            if (job != null) {
                if (!s.overlay || !v.hasMod() || job.layer != s.layer) s.overlayJob = null;
                else if (fill(job, budget)) {
                    s.overlayJob = null;
                    feed.inspect(v, job.message());
                }
            }
        }
        lastUpdateNanos = System.nanoTime() - start;
    }

    /** The message a client with the mod gets. */
    public InspectState state(InspectSession s, boolean has) {
        List<InspectState.Pin> pins = new ArrayList<>();
        for (Pin pin : s.pins) {
            if (pin == null) continue;
            pins.add(new InspectState.Pin(pin.x, pin.y, pin.z, pin.label, (float) pin.value(s.layer, 0), pin.history(s.layer, WIRE_HISTORY)));
        }
        InspectSample x = s.last;
        return new InspectState(s.layer.ordinal(), has, s.overlay, x.f.x, x.f.y, x.f.z, has && x.f.material != null ? x.f.material.ordinal() : -1,
                s.probeDepth, has ? x.slots() : new float[0], x.volcano, x.reservoirId, pins);
    }

    /** The overlay square of a layer around a block, at once. */
    public InspectCells cells(InspectLayer layer, int cx, int y, int cz) {
        Overlay job = new Overlay(layer, cx, y, cz);
        fill(job, StepBudget.unlimited());
        return job.message();
    }

    /** An overlay square being filled: its layer and centre, the cells so far and the next one. */
    public static final class Overlay {
        final InspectLayer layer;
        final int cx, y, cz;
        final byte[] cells = new byte[OVERLAY_SIDE * OVERLAY_SIDE];
        int next;
        /** The stress field's cells are several blocks wide: each is worked out once. */
        final java.util.HashMap<Long, Double> stressed;

        Overlay(InspectLayer layer, int cx, int y, int cz) {
            this.layer = layer;
            this.cx = cx;
            this.y = y;
            this.cz = cz;
            stressed = layer == InspectLayer.STRESS ? new java.util.HashMap<>() : null;
        }

        InspectCells message() {
            int half = OVERLAY_SIDE / 2;
            return new InspectCells(cx - half, cz - half, y, layer.ordinal(), OVERLAY_SIDE, cells);
        }
    }

    /** Fills an overlay a cell at a time while the budget lasts; true when it is complete. */
    private boolean fill(Overlay o, StepBudget budget) {
        int side = OVERLAY_SIDE, half = side / 2;
        while (o.next < o.cells.length) {
            if (budget.spent()) return false;
            int i = o.next % side, j = o.next / side;
            int x = o.cx - half + i, z = o.cz - half + j, y = o.y;
            double value = switch (o.layer) {
                case OVERVIEW, HEAT -> fields.cellC(x, y, z);
                case WATER -> fields.waterTableDepthM(x, z);
                case GAS -> InspectLayer.worstGas(fields.ppm(GasSpecies.CO2, x, y, z), fields.ppm(GasSpecies.SO2, x, y, z),
                        fields.ppm(GasSpecies.H2S, x, y, z));
                case LAVA -> fields.lavaThicknessM(x, z);
                case MAGMA -> fields.magmaFraction(x, y, z);
                case GROUND -> fields.groundUpM(x, z);
                case PLANTS -> runtime.succession.shownValue(x, z);
                case LAHAR -> {
                    me.alex4386.typhon.core.field.FieldView.Mudflow m = runtime.view().mudflow(x, z);
                    yield m == null ? Double.NaN : m.depthM();
                }
                case ICE -> {
                    var glacier = runtime.products.glacier();
                    var domain = runtime.domainAt(x, z);
                    if (glacier == null || domain == null) yield Double.NaN;
                    int blocks = me.alex4386.typhon.core.plumbing.IceCover.blocks(glacier.frozen(x, z));
                    budget.work(blocks);
                    yield blocks * domain.scale.metresPerBlock();
                }
                case FLANK -> {
                    var flank = runtime.products.flank();
                    var m = flank == null ? null : flank.lowestAt(x, z);
                    yield m == null ? Double.NaN : m.minF(x, z);
                }
                case WIND -> {
                    double height = heightM(x, y, z);
                    if (!(height == height)) yield Double.NaN;
                    me.alex4386.typhon.core.atmos.Atmosphere.sample(runtime.atmosphere.column(x, z), runtime.atmosphere.input(), x, z, height,
                            runtime.clockS(), air);
                    yield air.windSpeed();
                }
                case ASH -> ashM(x, z);
                case AIRBORNE_ASH -> {
                    var tephra = runtime.products.tephra();
                    yield tephra == null ? Double.NaN : tephra.airborneKgPerM3(x, z) * 1e9;
                }
                case STRESS -> {
                    long key = stressKey(x, y, z);
                    Double known = o.stressed.get(key);
                    if (known != null) yield known;
                    Plumbing p = runtime.plumbing.volcanoAt(x, z);
                    Seismicity.Load load = p == null ? null : p.stressAt(x, y, z);
                    double ratio = load == null ? Double.NaN : load.ratio();
                    o.stressed.put(key, ratio);
                    budget.work(StepBudget.SAMPLE); // a stress load: tens of microseconds
                    yield ratio;
                }
            };
            o.cells[o.next++] = (byte) o.layer.quantise(value);
            budget.work(1);
        }
        return true;
    }

    /** The stress cell holding a block: the heat grid's cell of its volcano's domain. */
    private long stressKey(int x, int y, int z) {
        Plumbing p = runtime.plumbing.volcanoAt(x, z);
        int shift = p == null || p.domain() == null ? 0 : p.domain().grid.shift;
        return me.alex4386.typhon.core.platform.Keys.section(x >> shift, y, z >> shift) * 31 + (p == null ? 0 : p.uid);
    }

    /** The view a vanilla client gets. */
    public InspectView view(InspectSession s, boolean has) {
        InspectSample x = s.last;
        List<String> panel = new ArrayList<>();
        int[] markers = new int[4 * (1 + s.pinCount())];
        int m = 0;
        String actionBar;
        String barTitle;
        float barFraction;
        int barColour;
        if (has) {
            String prefix = s.probeDepth > 0 ? f("-%.0f m ", x.probeM) : "";
            actionBar = prefix + line(s.layer, x);
            Bar bar = bar(s.layer, x);
            barTitle = bar.title;
            barFraction = (float) bar.fraction;
            barColour = bar.colour;
            for (InspectLayer layer : InspectLayer.values()) panel.add(prefix + line(layer, x));
            markers[m++] = x.f.x;
            markers[m++] = x.f.y;
            markers[m++] = x.f.z;
            markers[m++] = ramp(s.layer.fraction(s.layer.value(x)));
        } else {
            actionBar = title(s.layer) + ": look at a block";
            barTitle = title(s.layer);
            barFraction = 0;
            barColour = InspectView.WHITE;
        }
        for (int i = 0; i < s.pins.length; i++) {
            Pin pin = s.pins[i];
            if (pin == null) continue;
            double value = pin.value(s.layer, 0);
            panel.add(f("pin %d %s (%d %d %d): %s", i + 1, pin.label, pin.x, pin.y, pin.z, value(s.layer, value)));
            markers[m++] = pin.x;
            markers[m++] = pin.y;
            markers[m++] = pin.z;
            markers[m++] = ramp(s.layer.fraction(value));
        }
        return new InspectView(actionBar, barTitle, barFraction, barColour, java.util.Arrays.copyOf(markers, m), panel);
    }

    private record Bar(String title, double fraction, int colour) {}

    private static Bar bar(InspectLayer layer, InspectSample s) {
        return switch (layer) {
            case OVERVIEW -> {
                if (s.volcano.isEmpty()) yield new Bar("No volcano here", 0, InspectView.WHITE);
                if (!(s.chamberFailurePa > 0)) yield new Bar(s.volcano + ": no chamber yet", 0, alertColour(s.alert));
                yield new Bar(f("%s chamber #%d: %.1f / %.1f MPa", s.volcano, s.reservoirId, s.chamberOverpressurePa / 1e6, s.chamberFailurePa / 1e6),
                        Math.clamp(s.chamberOverpressurePa / s.chamberFailurePa, 0, 1), alertColour(s.alert));
            }
            case HEAT -> new Bar(f("Heat %.0f C", s.f.temperatureC), layer.fraction(s.f.temperatureC), InspectView.RED);
            case WATER -> new Bar(f("Saturation %.2f", s.f.saturation), Math.clamp(s.f.saturation == s.f.saturation ? s.f.saturation : 0, 0, 1),
                    InspectView.BLUE);
            case GAS -> {
                double worst = InspectLayer.worstGas(s.f.co2Ppm, s.f.so2Ppm, s.f.h2sPpm);
                yield new Bar(f("Gas: %s at %.0f %% of its damage limit", worstSpecies(s), worst * 100), Math.clamp(worst, 0, 1), InspectView.YELLOW);
            }
            case LAVA -> s.f.lavaThicknessM > 0
                    ? new Bar(f("Lava %.0f C", s.f.lavaTemperatureC), layer.fraction(s.f.lavaTemperatureC), InspectView.RED)
                    : new Bar("No lava here", 0, InspectView.RED);
            case MAGMA -> s.f.crystalFraction == s.f.crystalFraction && s.lockUp > 0
                    ? new Bar(f("Crystals %.0f %% of %.0f %% lock-up", s.f.crystalFraction * 100, s.lockUp * 100),
                            Math.clamp(s.f.crystalFraction / s.lockUp, 0, 1), InspectView.PURPLE)
                    : new Bar("No magma here", 0, InspectView.PURPLE);
            case STRESS -> s.stressRatio == s.stressRatio
                    ? new Bar(f("Stress %.0f %% of strength", Math.min(s.stressRatio, 9.99) * 100), Math.clamp(s.stressRatio, 0, 1), InspectView.YELLOW)
                    : new Bar("No stress field here", 0, InspectView.YELLOW);
            case WIND -> s.windMPerS == s.windMPerS
                    ? new Bar(f("Wind %.1f m/s%s", s.windMPerS, from(s)), layer.fraction(s.windMPerS), InspectView.WHITE)
                    : new Bar("Wind: no scale is set in this world", 0, InspectView.WHITE);
            case ASH -> s.roofLoadPa == s.roofLoadPa
                    ? new Bar(f("Roof load %.2f kPa", s.roofLoadPa / 1000), Math.clamp(s.roofLoadPa / 7000, 0, 1), InspectView.PINK)
                    : s.ashM > 0 ? new Bar(f("Ash %s", length(s.ashM)), layer.fraction(s.ashM), InspectView.WHITE)
                    : new Bar("No ash here", 0, InspectView.WHITE);
            case AIRBORNE_ASH -> s.airborneAshKgPerM3 > 0
                    ? new Bar(f("Airborne ash %.3g ug/m3", s.airborneAshKgPerM3 * 1e9), layer.fraction(s.airborneAshKgPerM3 * 1e9), InspectView.WHITE)
                    : new Bar("No ash in the air", 0, InspectView.WHITE);
            case PLANTS -> s.plantShown == s.plantShown
                    ? new Bar("Plants: " + SuccessionWorld.stageName((int) s.plantShown), layer.fraction(s.plantShown + 1), InspectView.GREEN)
                    : new Bar("No plants killed here", 0, InspectView.GREEN);
            case LAHAR -> s.laharDepthM == s.laharDepthM
                    ? new Bar(f("Lahar %.2f m deep at %.1f m/s%s", s.laharDepthM, s.laharSpeed, s.laharFlowing == 1 ? ", flowing" : ", passed"),
                            layer.fraction(s.laharDepthM), InspectView.PINK)
                    : new Bar("No lahar here", 0, InspectView.PINK);
            case ICE -> s.sealPa == s.sealPa
                    ? new Bar(f("Seal %.2f MPa over flotation", s.sealPa / 1e6), Math.clamp(1 - s.sealPa / 2e6, 0, 1), InspectView.WHITE)
                    : s.iceM > 0 ? new Bar("Ice " + length(s.iceM), layer.fraction(s.iceM), InspectView.WHITE)
                    : new Bar("No ice here", 0, InspectView.WHITE);
            case FLANK -> s.flankF == s.flankF
                    ? new Bar(f("Flank F %.2f%s", s.flankF, s.flankF < 1 ? ", failing" : ""), layer.fraction(s.flankF),
                            s.flankF < 1 ? InspectView.RED : InspectView.YELLOW)
                    : new Bar("No flank search here", 0, InspectView.YELLOW);
            case GROUND -> new Bar(s.f.writtenUp != 0 || s.f.owedUp != 0
                    ? f("Ground %+.2f m up: %+d blocks written, %+d owed", s.f.upM, s.f.writtenUp, s.f.owedUp)
                    : f("Ground %+.2f m up", s.f.upM), layer.fraction(s.f.upM), InspectView.GREEN);
        };
    }

    private static int alertColour(int alert) {
        return switch (alert) {
            case 0 -> InspectView.GREEN;
            case 1 -> InspectView.YELLOW;
            case 2 -> InspectView.PINK;
            case 3 -> InspectView.RED;
            default -> InspectView.WHITE;
        };
    }

    /** A colour from blue (0) through green and yellow to red (1), as 0xRRGGBB. */
    public static int ramp(double f) {
        f = Math.clamp(f == f ? f : 0, 0, 1);
        double r, g, b;
        if (f < 1 / 3.0) {
            double t = f * 3;
            r = 0;
            g = t;
            b = 1 - t;
        } else if (f < 2 / 3.0) {
            double t = f * 3 - 1;
            r = t;
            g = 1;
            b = 0;
        } else {
            double t = f * 3 - 2;
            r = 1;
            g = 1 - t;
            b = 0;
        }
        return (int) Math.round(r * 255) << 16 | (int) Math.round(g * 255) << 8 | (int) Math.round(b * 255);
    }

    // ---- text ----

    public static String title(InspectLayer layer) {
        return switch (layer) {
            case OVERVIEW -> "Overview";
            case HEAT -> "Heat";
            case WATER -> "Water";
            case GAS -> "Gas";
            case LAVA -> "Lava";
            case MAGMA -> "Magma";
            case STRESS -> "Stress";
            case WIND -> "Wind";
            case ASH -> "Ash";
            case AIRBORNE_ASH -> "Airborne ash";
            case GROUND -> "Ground";
            case PLANTS -> "Plants";
            case LAHAR -> "Lahar";
            case ICE -> "Ice";
            case FLANK -> "Flank";
        };
    }

    /** The line of a layer for one block. */
    public String line(InspectLayer layer, int x, int y, int z) {
        return line(layer, sample(x, y, z));
    }

    /** The line of a layer for a sample. */
    public static String line(InspectLayer layer, InspectSample s) {
        return switch (layer) {
            case OVERVIEW -> f("%s | %.0f C | %s | %s", s.volcano.isEmpty() ? "No volcano" : s.volcano, s.f.temperatureC,
                    s.f.tableDepthM == s.f.tableDepthM ? f("table %.0f m", s.f.tableDepthM) : "no water table",
                    f("%s %.3g ppm", worstSpecies(s), worstPpm(s))) + punishingText(s);
            case HEAT -> f("Heat %.0f C (peak %.0f C, background %.0f C) | steam %.3g g/s/m2", s.f.temperatureC, s.f.peakC, s.f.backgroundC,
                    s.f.steamFluxKgPerM2S * 1000);
            case WATER -> s.f.tableDepthM == s.f.tableDepthM
                    ? f("Water table %.1f m below | saturation %.2f | boiling at %.0f C here", s.f.tableDepthM, s.f.saturation, s.f.boilingC)
                    : "Water: no scale is set in this world";
            case GAS -> f("CO2 %.0f ppm | SO2 %.1f ppm | H2S %.1f ppm | sulfur %.2f kg/m2", s.f.co2Ppm, s.f.so2Ppm, s.f.h2sPpm, s.f.sulfurKgPerM2);
            case LAVA -> s.f.lavaThicknessM > 0
                    ? f("Lava %.1f m thick, %.0f C, crust %.2f m", s.f.lavaThicknessM, s.f.lavaTemperatureC, s.f.lavaCrustM)
                    + (s.pileHeightM > 0 ? f(" | over its vent %.1f m, %.0f m3 reaching %.0f m out", s.pileHeightM, s.pileVolumeM3, s.pileRadiusM) : "")
                    + tubeText(s)
                    : f("No lava here (ground %.0f C)", s.f.temperatureC) + tubeText(s);
            case MAGMA -> (s.f.magmaFraction > 0
                    ? f("Magma %.1f wt%% SiO2, %.0f C, %.0f %% crystals (%s)", s.f.silicaWt, s.f.temperatureC, s.f.crystalFraction * 100, drawn(s))
                    : f("No magma here (rock %.0f C)", s.f.temperatureC))
                    + (s.reservoirId > 0 ? " | reservoir #" + s.reservoirId : "")
                    + forecastText(s);
            case STRESS -> s.stressRatio == s.stressRatio
                    ? f("Stress %.2f of strength | plane strike %.0f, dip %.0f deg%s", s.stressRatio, Math.toDegrees(s.stressStrikeRad),
                    Math.toDegrees(s.stressDipRad), s.stressDamage > 0
                            ? f(" | failed %d times, slip %.3g m, opening %.3g m", s.stressDamage, s.stressSlipM, s.stressOpeningM) : " | intact")
                    : "Stress: no rock of a volcano's stress field here";
            case WIND -> s.windMPerS == s.windMPerS
                    ? f("Wind %.1f m/s%s at %.0f m | jet %.0f m/s at %.1f km | air %.0f C, %.0f hPa, humidity %.0f %% | %s",
                    s.windMPerS, from(s), s.heightM, s.jetMPerS, s.tropopauseM / 1000, s.airC, s.airPa / 100, s.humidity * 100,
                    s.rainMPerS > 0 ? f("rain %.2f mm/h%s", s.rainMPerS * 3.6e6, s.thunder > 0 ? ", thunder" : "") : s.thunder > 0 ? "thunder" : "no rain")
                    : "Wind: no scale is set in this world";
            case ASH -> s.ashM > 0
                    ? f("Ash %s | %.2f kPa dry | %.0f %% fell wet | fluoride %.3g mg/m2%s", length(s.ashM), s.ashLoadPa / 1000, s.ashWetShare * 100,
                    s.ashFluorideKgPerM2 * 1e6, s.roofLoadPa == s.roofLoadPa ? f(" | roof %.2f kPa", s.roofLoadPa / 1000) : "")
                    : s.roofLoadPa == s.roofLoadPa ? f("No fresh ash | roof %.2f kPa", s.roofLoadPa / 1000) : "No ash here";
            case AIRBORNE_ASH -> s.airborneAshKgPerM3 > 0 ? f("Airborne ash %.3g ug/m3 near the ground", s.airborneAshKgPerM3 * 1e9) : "No ash in the air";
            case GROUND -> ground(s);
            case PLANTS -> plants(s);
            case LAHAR -> lahar(s);
            case ICE -> ice(s);
            case FLANK -> flank(s);
        };
    }

    /**
     * The punishing layer's disclosure on the overview line, "" where it is off or not disclosed: its odds, the most it multiplies
     * a player's hits by ((1 + k) / (1 + k·P_S) ≤ 1 + k), and how far the bombs land now.
     */
    static String punishingText(InspectSample s) {
        if (!(s.punishingOdds == s.punishingOdds)) return "";
        String reach = s.bombReachM > 0 ? f(", bombs land up to %.0f m from a vent", s.bombReachM) : ", no bombs now";
        return f(" | punishing layer on: bombs lean toward players in the open, odds %.2f (at most %.2fx hits)%s", s.punishingOdds,
                1 + s.punishingOdds, reach);
    }

    /** A thickness as mm, cm or m. */
    private static String length(double m) {
        return m < 0.01 ? f("%.2f mm", m * 1000) : m < 1 ? f("%.1f cm", m * 100) : f("%.2f m", m);
    }

    /** Where a sample's wind comes from, as " from 270 deg", or "" in calm air. */
    private static String from(InspectSample s) {
        return s.windFromRad == s.windFromRad && s.windMPerS > 0 ? f(" from %.0f deg", Math.toDegrees(s.windFromRad)) : "";
    }

    /** The one-line forecast of a sample's volcano, from its state and window (an estimate of the reduced model). */
    static String forecastText(InspectSample s) {
        String window = me.alex4386.typhon.core.settings.Durations.text(s.forecastLowS) + " to "
                + me.alex4386.typhon.core.settings.Durations.text(s.forecastHighS);
        String currents = s.forecastPdcHighM == s.forecastPdcHighM
                ? ", density currents reach " + Forecast.distance(s.forecastPdcLowM) + " to " + Forecast.distance(s.forecastPdcHighM) : "";
        return switch (s.forecast) {
            case InspectSample.FORECAST_NEXT -> " | forecast: eruption in " + window + currents;
            case InspectSample.FORECAST_ERUPTING -> (Double.isInfinite(s.forecastHighS) ? " | forecast: no end in sight" : " | forecast: ends in " + window)
                    + currents;
            case InspectSample.FORECAST_NO_SUPPLY -> " | forecast: no eruption, no supply";
            case InspectSample.FORECAST_FALLING -> " | forecast: no eruption, pressure falling";
            case InspectSample.FORECAST_LOCKED -> " | forecast: no eruption, magma locked up";
            case InspectSample.FORECAST_HELD -> " | forecast: no eruption, dikes held";
            case InspectSample.FORECAST_BEYOND -> f(" | forecast: no eruption within %.0f years", Forecast.HORIZON_YEARS);
            case InspectSample.FORECAST_SPRINTING -> " | forecast: after the sprint";
            case InspectSample.FORECAST_COMPUTING -> " | forecast: being made";
            default -> "";
        };
    }

    /** The lava tube of a sample, as the lava line ends: its void and roof; nothing where there is none. */
    private static String tubeText(InspectSample s) {
        return s.tubeVoidM > 0 ? f(" | tube: %.1f m void under a %.2f m roof", s.tubeVoidM, s.tubeRoofM) : "";
    }

    /** What expression draws at a magma cell: lava, a mush of magma blocks, or the pluton it froze to. */
    private static String drawn(InspectSample s) {
        if ((s.f.magmaFlags & MagmaCells.FROZEN) != 0) return "pluton";
        if (s.f.magmaFraction < MagmaCells.MAJORITY) return "partly molten";
        return s.lockUp > 0 && s.f.crystalFraction >= s.lockUp ? "magma block" : "lava";
    }

    private static String worstSpecies(InspectSample s) {
        double co2 = s.f.co2Ppm / me.alex4386.typhon.core.gas.GasHazard.CO2_DAMAGE_PPM, so2 = s.f.so2Ppm / me.alex4386.typhon.core.gas.GasHazard.SO2_DAMAGE_PPM,
                h2s = s.f.h2sPpm / me.alex4386.typhon.core.gas.GasHazard.H2S_DAMAGE_PPM;
        return so2 >= co2 && so2 >= h2s ? "SO2" : h2s >= co2 ? "H2S" : "CO2";
    }

    /** The ground layer's line: the field, the blocks written and owed, and a trace step, crack or ridge at the column. */
    private static String ground(InspectSample s) {
        StringBuilder b = new StringBuilder(Math.abs(s.f.upM) + Math.abs(s.f.eastM) + Math.abs(s.f.northM) >= 0.005
                ? f("Ground moved %+.2f m up, %+.2f m east, %+.2f m north", s.f.upM, s.f.eastM, s.f.northM) : "Ground has not moved here");
        if (s.f.writtenUp != 0 || s.f.writtenEast != 0 || s.f.writtenNorth != 0)
            b.append(f(" | written %+d up, %+d east, %+d north blocks", s.f.writtenUp, s.f.writtenEast, s.f.writtenNorth));
        if (s.f.owedUp != 0) b.append(f(" | %+d blocks up owed", s.f.owedUp));
        if (Math.abs(s.f.stepUpM) >= 0.005 || s.f.stepSideM >= 0.005)
            b.append(f(" | trace step %+.2f m up, %.2f m sideways", s.f.stepUpM, s.f.stepSideM));
        if (s.f.crackDepth > 0) b.append(f(" | crack %d blocks deep", s.f.crackDepth));
        if (s.f.ridge != 0) b.append(f(" | ridge %+d blocks", s.f.ridge));
        if (s.calderaSectors > 0)
            b.append(f(" | caldera floor: %.2f m of the block's %.2f m drop, ring %d of %d sectors linked", s.calderaFloorM, s.calderaDropM,
                    s.calderaLinked, s.calderaSectors));
        return b.toString();
    }

    /** The lahar layer's line: the last lahar's thickness, speed, concentration and class, and whether it still flows. */
    private static String lahar(InspectSample s) {
        if (!(s.laharDepthM == s.laharDepthM)) return "No lahar has passed here";
        return f("Lahar %s: %.2f m deep at %.1f m/s, %.0f %% sediment, %s", s.laharFlowing == 1 ? "flowing" : "passed", s.laharDepthM, s.laharSpeed,
                s.laharCv * 100, me.alex4386.typhon.core.products.lahar.LaharLayer.FlowClass.label(
                        me.alex4386.typhon.core.products.lahar.LaharLayer.FlowClass.of(s.laharCv)));
    }

    /** The flank layer's line: the lowest F of the surfaces through the column, and the volume of that mass. */
    private static String flank(InspectSample s) {
        if (!(s.flankF == s.flankF)) return "Flank: no stability search covers this column";
        return f("Flank F %.2f on the least stable surface through here%s | %.3g m3 above it", s.flankF, s.flankF < 1 ? " (failing)" : "",
                s.flankVolumeM3);
    }

    /** The ice layer's line: thickness, Shreve's head at the bed, and the nearest vault's water, seal and flood. */
    private static String ice(InspectSample s) {
        StringBuilder b = new StringBuilder(s.iceM > 0 ? "Ice " + length(s.iceM) + f(" | head at the bed %.0f m", s.iceHeadM)
                : s.iceM == s.iceM ? "No snow or ice here" : "Ice: the column is not read yet");
        if (s.vaultWaterM3 == s.vaultWaterM3) {
            b.append(f(" | vault %.3g m3 of water", s.vaultWaterM3));
            if (s.sealPa == s.sealPa) b.append(f(", seal %.2f MPa over flotation", s.sealPa / 1e6));
            if (s.floodM3PerS > 0) b.append(f(", flooding %.3g m3/s", s.floodM3PerS));
        }
        return b.toString();
    }

    /** The plants layer's line: the stage shown and the model's, cover by life form, age, survivors, tree line and what holds it. */
    private static String plants(InspectSample s) {
        SuccessionWorld.Hold[] holds = SuccessionWorld.Hold.values();
        SuccessionWorld.Hold hold = s.plantHold >= 0 && s.plantHold < holds.length ? holds[s.plantHold] : SuccessionWorld.Hold.NONE;
        if (!(s.plantShown == s.plantShown))
            return hold == SuccessionWorld.Hold.READING ? "Plants: the ledger is being read" : "No plants killed here: what grows is the world's own";
        StringBuilder b = new StringBuilder(f("Plants: %s shown, %s now | moss %.0f %%, herbs %.0f %%, shrubs %.0f %%, trees %.0f %%",
                SuccessionWorld.stageName((int) s.plantShown), SuccessionWorld.stageName((int) s.plantComputed), s.plantCryptogam * 100,
                s.plantHerb * 100, s.plantShrub * 100, s.plantTree * 100));
        if (s.plantAgeYears == s.plantAgeYears)
            b.append(Double.isInfinite(s.plantAgeYears) ? " | no clock" : f(" | %.0f years effective", s.plantAgeYears));
        if (s.plantSourceM == s.plantSourceM)
            b.append(Double.isInfinite(s.plantSourceM) ? " | no survivors near" : f(" | survivors %.0f m away", s.plantSourceM));
        if (s.plantTreelineK == s.plantTreelineK)
            b.append(Double.isInfinite(s.plantTreelineK) ? " | season too short for trees" : f(" | tree line %+.1f K", s.plantTreelineK));
        String why = switch (hold) {
            case UNDER_WATER -> "under water";
            case OWED -> "its blocks are still to be written";
            case NOT_LOADED -> "its chunk is not loaded";
            case READING -> "the ledger is being read";
            case WRITING -> "a write is on its way";
            case WARM_DEPOSIT -> "the deposit is still too warm";
            case SEEDLING_LAG -> "no seedlings yet";
            case HOT_OR_SOUR -> "hot ground or acid gas";
            case CLIMATE -> "the season is too short or too cold";
            case NONE, NOTHING_KILLED -> null;
        };
        if (why != null) b.append(" | held: ").append(why);
        return b.toString();
    }

    private static double worstPpm(InspectSample s) {
        return switch (worstSpecies(s)) {
            case "SO2" -> s.f.so2Ppm;
            case "H2S" -> s.f.h2sPpm;
            default -> s.f.co2Ppm;
        };
    }

    /** A layer's primary value with its unit. */
    public static String value(InspectLayer layer, double v) {
        if (!(v == v)) return "-";
        return switch (layer) {
            case OVERVIEW, HEAT -> f("%.1f C", v);
            case WATER -> f("table %.1f m", v);
            case GAS -> f("%.3g of the damage limit", v);
            case LAVA -> f("lava %.2f m", v);
            case MAGMA -> f("magma %.2f", v);
            case STRESS -> f("%.2f of strength", v);
            case WIND -> f("wind %.1f m/s", v);
            case ASH -> "ash " + length(v);
            case AIRBORNE_ASH -> f("airborne ash %.3g ug/m3", v);
            case GROUND -> f("ground %+.2f m up", v);
            case PLANTS -> "plants " + SuccessionWorld.stageName((int) Math.round(v) - 1);
            case LAHAR -> f("lahar %.2f m", v);
            case ICE -> "ice " + length(v);
            case FLANK -> f("flank F %.2f", v);
        };
    }

    /** {@code /typhon inspect pins}: every pin's current value of every layer. */
    public List<String> pinsTable(UUID player) {
        InspectSession s = sessions.get(player);
        List<String> lines = new ArrayList<>();
        if (s == null || s.pinCount() == 0) {
            lines.add("No pins. Pin the block you look at with \"/typhon inspect pin [label]\" or a left click with the tool.");
            return lines;
        }
        lines.add(f("%d pin(s), sampled every second; %s is the layer shown:", s.pinCount(), s.layer.lower()));
        for (int i = 0; i < s.pins.length; i++) {
            Pin pin = s.pins[i];
            if (pin == null) continue;
            StringBuilder b = new StringBuilder(f("%d %s (%d %d %d):", i + 1, pin.label, pin.x, pin.y, pin.z));
            for (InspectLayer layer : InspectLayer.values()) {
                if (layer == InspectLayer.OVERVIEW) continue;
                b.append(' ').append(value(layer, pin.value(layer, 0))).append(';');
            }
            b.setLength(b.length() - 1);
            lines.add(b.toString());
        }
        return lines;
    }

    /** {@code /typhon inspect watch}: how each pin's value of the shown layer changed over the last {@code seconds}. */
    public List<String> watch(UUID player, int seconds) {
        InspectSession s = sessions.get(player);
        List<String> lines = new ArrayList<>();
        if (s == null || s.pinCount() == 0) {
            lines.add("No pins to watch.");
            return lines;
        }
        lines.add(f("Change of %s per minute over the last %d s (at most %d s are kept):", s.layer.lower(), seconds, Pin.HISTORY * PIN_TICKS / 20));
        for (int i = 0; i < s.pins.length; i++) {
            Pin pin = s.pins[i];
            if (pin == null) continue;
            int back = Math.min(pin.held() - 1, Math.max(1, seconds * 20 / PIN_TICKS));
            if (back < 1) {
                lines.add(f("%d %s: one sample so far", i + 1, pin.label));
                continue;
            }
            double now = pin.value(s.layer, 0), then = pin.value(s.layer, back);
            double minutes = (pin.tick(0) - pin.tick(back)) / 1200.0, worldS = pin.clockS(0) - pin.clockS(back);
            lines.add(f("%d %s: %s -> %s, %+.3g a minute (%s of world time)", i + 1, pin.label, value(s.layer, then), value(s.layer, now),
                    (now - then) / minutes, me.alex4386.typhon.core.settings.Durations.text(worldS)));
        }
        return lines;
    }

    private static String f(String format, Object... values) {
        return String.format(Locale.ROOT, format, values);
    }
}
