package me.alex4386.typhon.core.visual;

import it.unimi.dsi.fastutil.HashCommon;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.geo.Feature;
import me.alex4386.typhon.core.geo.WorldEffect;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.inspect.InspectView;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.Dike;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.plumbing.Sill;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each player of one world is sent over {@link VisualProtocol#CHANNEL}, planned per player from
 * their {@link Viewer} snapshot: only what lies within their view distance plus {@link #MARGIN_BLOCKS},
 * nearest first; data that did not change since it was last queued for them is not queued again
 * (a content hash per key); at most {@code visual.bytesPerTick} a tick each ({@link Viewer#drain}).
 *
 * <ul>
 * <li>Every player whose client said hello gets the volcano states ({@code STATE}, with the lava
 *     cells nearest to them), the stand-ins of {@code palette.cells} near them ({@code PALETTE}, so
 *     the client shows the mod's blocks), the geothermal features and the effects made near them.
 * <li>Players who also subscribed (inspect on) get the subsurface streams: {@code PLUMBING},
 *     {@code MAGMA_CELLS}, {@code HEAT_SLICE} and {@code GAS}. Nobody else pays for them.
 * <li>Vanilla clients get none of this; what they see is the hosts' vanilla rendering and the
 *     inspect view ({@link #fallback}).
 * </ul>
 *
 * {@link #tick} runs under the world lock and touches no player; {@link #drain} runs on a thread that
 * owns the player and hands the bytes and the view to the host.
 */
public final class VisualFeed {
    /** How a host sends to one player; called by {@link #drain} on the player's thread. */
    public interface Out {
        /** One plugin message / payload on {@link VisualProtocol#CHANNEL}. */
        void send(byte[] message);

        /** Shows the inspect view (action bar, boss bar, marker particles) of a player without the mod. */
        void show(InspectView view);

        /** Removes the boss bar: inspect was turned off. */
        void hide();
    }

    /**
     * What a host adds to a vent's state from engines only it has (the Paper plugin's style and
     * crater). Called under the world lock while a state is built.
     */
    public interface Extras {
        void vent(WorldVolcano volcano, WorldVolcano.Vent vent, VentExtras out);
    }

    /** The host's part of a vent: values left as they are mean "the core's". */
    public static final class VentExtras {
        /** Where the state puts the top of the vent (blocks): what the lists are relative to. Set by the core. */
        public double topX, topY, topZ;
        public float craterRadius = Float.NaN;
        /** −1: the core's alert. */
        public int alertLevel = -1;
        /** Null: the core's. */
        public Boolean erupting;
        public EruptionClassifier.Style style;

        void clear() {
            craterRadius = Float.NaN;
            alertLevel = -1;
            erupting = null;
            style = null;
        }
    }

    /** Fallbacks a vanilla client gets in place of a data message, by what they stand in for. */
    public enum Fallback {
        /** Action bar, boss bar and marker particles in place of {@code INSPECT}. */
        INSPECT_VIEW(VisualProtocol.VERSION),
        /** Vanilla particles and sounds of the geothermal effects. The mod does not draw {@code EFFECTS} yet, so everyone gets them. */
        EFFECT_PARTICLES(Integer.MAX_VALUE);

        /** The lowest protocol version whose client draws the data instead. */
        public final int coveredFrom;

        Fallback(int coveredFrom) {
            this.coveredFrom = coveredFrom;
        }
    }

    /** Blocks beyond a player's view distance that are still sent. */
    public static final int MARGIN_BLOCKS = 64;
    /** Ticks between two states of a volcano, two looks at the subsurface streams and two at the features of a player. */
    public static final int STATE_TICKS = 10, SUBSURFACE_TICKS = 20, FEATURE_TICKS = 40;
    /**
     * Ticks between two looks at the stand-ins near a player. Until a new stand-in's section is sent,
     * the client shows the vanilla block: a period of 5 ticks keeps that under a quarter second, about
     * the time a client takes to mesh a changed section anyway (flagged: a feel, not a measurement).
     */
    public static final int PALETTE_TICKS = 5;
    /** A viewer whose snapshot is older than this (ticks) is not planned for: its host stopped reporting it. */
    public static final int STALE_TICKS = 100;
    /** Effects one player is sent per tick at most. */
    public static final int MAX_EFFECTS = 256;

    // priority bands: the inspect display first, then states, effects, features and the subsurface streams
    static final int INSPECT = 0, CELLS = 1, STATE = 2, PALETTE = 3, EFFECTS = 4, FEATURES = 5, PLUMBING = 6, MAGMA = 7, HEAT = 8, GAS = 9;

    private final WorldRuntime runtime;
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private volatile long tickCount;
    private Extras extras;
    private final VentExtras ventExtras = new VentExtras();
    // effects reported since the last tick: kind, x, y, z, intensity
    private int effectCount;
    private int[] effectKind = new int[64], effectX = new int[64], effectY = new int[64], effectZ = new int[64];
    private float[] effectIntensity = new float[64];
    private final double[] temperatures = new double[4096];
    /** Planning cost (ns) over the last {@link #tick}, and bytes queued since the feed was made by message type. */
    public long lastTickNanos;
    public final long[] queuedBytes = new long[VisualProtocol.TYPES + 1];

    public VisualFeed(WorldRuntime runtime) {
        this.runtime = runtime;
    }

    public void extras(Extras extras) {
        this.extras = extras;
    }

    /** The viewer of a player in this world, made on first use. */
    public Viewer viewer(UUID id) {
        return viewers.computeIfAbsent(id, Viewer::new);
    }

    /** The viewer of a player, or null. */
    public Viewer find(UUID id) {
        return viewers.get(id);
    }

    public Collection<Viewer> viewers() {
        return viewers.values();
    }

    /** The player left the world (or the server): nothing more is planned or kept for them here. */
    public void remove(UUID id) {
        Viewer v = viewers.remove(id);
        if (v != null) v.reset();
    }

    /** The host's snapshot of a player is fresh as of this tick: call with {@link Viewer#at}. */
    public void seen(Viewer viewer) {
        viewer.seenTick = tickCount;
    }

    /** Whether a player is shown the vanilla stand-in for something. */
    public static boolean fallback(Viewer viewer, Fallback kind) {
        return viewer == null || viewer.modVersion() < kind.coveredFrom;
    }

    /** An effect was shown in the world (the host drains them from the engines); players with the mod near it are sent it. */
    public void effect(WorldEffect kind, int x, int y, int z, float intensity) {
        if (viewers.isEmpty()) return;
        int i = effectCount;
        if (i == MAX_EFFECTS * 4) return;
        if (i == effectX.length) {
            effectKind = Arrays.copyOf(effectKind, i * 2);
            effectX = Arrays.copyOf(effectX, i * 2);
            effectY = Arrays.copyOf(effectY, i * 2);
            effectZ = Arrays.copyOf(effectZ, i * 2);
            effectIntensity = Arrays.copyOf(effectIntensity, i * 2);
        }
        effectKind[i] = kind.ordinal();
        effectX[i] = x;
        effectY[i] = y;
        effectZ[i] = z;
        effectIntensity[i] = intensity;
        effectCount++;
    }

    // bombs launched since the last tick (products P4): the launch, its air, where it lands
    private final List<BombsState.Launch> bombLaunches = new ArrayList<>();
    private final List<BombsState.Air> bombAirs = new ArrayList<>();
    private final List<Object> bombAirKeys = new ArrayList<>();
    private double[] bombLand = new double[32];
    /** Most bombs one player is sent per tick. */
    public static final int MAX_BOMBS = 1024;

    /** Whether a player with the mod is in this world: only then are bomb launches kept for the feed. */
    public boolean anyMod() {
        for (Viewer v : viewers.values()) if (v.hasMod()) return true;
        return false;
    }

    /**
     * A bomb was launched (the display tier): players with the mod near where it lands are sent its
     * launch record. {@code airKey} names the air table: launches with the same key share it.
     */
    public void bomb(BombsState.Launch launch, Object airKey, java.util.function.Supplier<BombsState.Air> air, double landX, double landZ) {
        if (viewers.isEmpty() || bombLaunches.size() == MAX_BOMBS * 4) return;
        int a = bombAirKeys.indexOf(airKey);
        if (a < 0) {
            if (bombAirs.size() == 255) return;
            a = bombAirs.size();
            bombAirKeys.add(airKey);
            bombAirs.add(air.get());
        }
        int i = bombLaunches.size();
        if (2 * i + 2 > bombLand.length) bombLand = Arrays.copyOf(bombLand, bombLand.length * 2);
        bombLand[2 * i] = landX;
        bombLand[2 * i + 1] = landZ;
        bombLaunches.add(launch.withAir(a));
    }

    private final List<BombsState.Launch> bombList = new ArrayList<>();
    private final List<BombsState.Air> airList = new ArrayList<>();
    private final int[] airMap = new int[255];

    /** This tick's launches whose landing or start is within range of the player, with the air tables they use. */
    private void bombs(Viewer v, double range) {
        bombList.clear();
        airList.clear();
        Arrays.fill(airMap, -1);
        double r2 = range * range;
        for (int i = 0; i < bombLaunches.size() && bombList.size() < MAX_BOMBS; i++) {
            BombsState.Launch l = bombLaunches.get(i);
            double dx = bombLand[2 * i] - v.x(), dz = bombLand[2 * i + 1] - v.z();
            double sx = l.x() + 0.5 - v.x(), sz = l.z() + 0.5 - v.z();
            if (dx * dx + dz * dz > r2 && sx * sx + sz * sz > r2) continue;
            int a = airMap[l.air()];
            if (a < 0) {
                a = airMap[l.air()] = airList.size();
                airList.add(bombAirs.get(l.air()));
            }
            bombList.add(a == l.air() ? l : l.withAir(a));
        }
        if (bombList.isEmpty()) return;
        // a new key each tick: launches are events, none replaces another; they go with the effects
        queue(v, EFFECTS, runtime.tickCount(), 0, new BombsState(airList, bombList));
    }

    /** Hands what may go this tick to the host. On a thread that owns the player; call once a tick. */
    public void drain(UUID id, Out out) {
        Viewer v = viewers.get(id);
        if (v != null) v.drain(out, (int) runtime.settings.get(Settings.VISUAL_BYTES_PER_TICK));
    }

    /** Queues the inspect display of a player with the mod: it goes before anything else. */
    public void inspect(Viewer v, VisualMessage message) {
        queue(v, message instanceof InspectCells ? CELLS : INSPECT, 0, 0, message);
    }

    /** Sets the inspect view a player without the mod is shown, or none (null: the boss bar goes). */
    public void show(Viewer v, InspectView view) {
        v.view(view);
    }

    /** Whether a player is sent the subsurface streams. */
    public void subscribe(Viewer v, boolean on) {
        v.subscribed = on;
    }

    /** Queues an encoded message for a player. */
    void queue(Viewer v, int band, long id, int distance, VisualMessage message) {
        byte[] bytes = VisualProtocol.encode(message);
        queuedBytes[bytes[0] & 0xff] += bytes.length;
        v.queue(key(bytes[0] & 0xff, id), band * 100_000 + Math.clamp(distance, 0, 99_999), bytes);
    }

    /** Queues a message unless the player was sent the same content under the key already. */
    private void queueChanged(Viewer v, int band, long id, int distance, VisualMessage message) {
        byte[] bytes = VisualProtocol.encode(message);
        queueChanged(v, band, key(bytes[0] & 0xff, id), distance, bytes, Arrays.hashCode(bytes));
    }

    private void queueChanged(Viewer v, int band, long key, int distance, byte[] bytes, int hash) {
        if (v.sent.containsKey(key) && v.sent.get(key) == hash) return;
        v.sent.put(key, hash);
        queuedBytes[bytes[0] & 0xff] += bytes.length;
        v.queue(key, band * 100_000 + Math.clamp(distance, 0, 99_999), bytes);
    }

    /** An encoded message of the subsurface streams, shared by every player who is planned for within one period. */
    private static final class Built {
        long tick, used;
        byte[] bytes;
        int hash;
    }

    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Built> built = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    /** Messages of the subsurface streams built since the feed was made (each shared by every player of its period). */
    public long builds;

    /**
     * Queues a message of the subsurface streams for a player unless they have it: built at most once
     * per {@link #SUBSURFACE_TICKS} for all players together.
     */
    private void queueBuilt(Viewer v, int band, int type, long id, int distance, java.util.function.Supplier<VisualMessage> make) {
        long key = key(type, id);
        Built b = built.get(key);
        if (b == null) built.put(key, b = new Built());
        if (b.bytes == null || tickCount - b.tick >= SUBSURFACE_TICKS) {
            b.bytes = VisualProtocol.encode(make.get());
            b.hash = Arrays.hashCode(b.bytes);
            b.tick = tickCount;
            builds++;
        }
        queueChanged(v, band, key, distance, b.bytes, b.hash);
    }

    static long key(int type, long id) {
        return (long) type << 56 | HashCommon.mix(id) & 0x00FF_FFFF_FFFF_FFFFL;
    }

    /** Plans what each player is sent. Under the world lock; touches no player. */
    public void tick(long tick) {
        tickCount = tick;
        long start = System.nanoTime();
        try {
            for (Viewer v : viewers.values()) {
                if (v.resync) {
                    v.resync = false;
                    v.sent.clear();
                }
                if (!v.hasMod() || tick - v.seenTick > STALE_TICKS) continue;
                // spread the players over the periods
                int phase = (int) (tick + (v.id.hashCode() & 0x7fff));
                double range = v.viewBlocks() + MARGIN_BLOCKS;
                if (phase % STATE_TICKS == 0) states(v, range);
                if (phase % STATE_TICKS == 0) pdc(v, range);
                if (phase % PALETTE_TICKS == 0) palette(v, range);
                if (effectCount > 0) effects(v, range);
                if (!bombLaunches.isEmpty()) bombs(v, range);
                if (phase % FEATURE_TICKS == 0) features(v, range);
                if (v.subscribed && phase % SUBSURFACE_TICKS == 0) subsurface(v, range);
            }
            if (tick % (10L * SUBSURFACE_TICKS) == 0) {
                built.values().removeIf(b -> tick - b.tick > 10L * SUBSURFACE_TICKS);
                paletteBuilt.values().removeIf(b -> tick - b.used > 10L * SUBSURFACE_TICKS);
            }
        } finally {
            effectCount = 0;
            bombLaunches.clear();
            bombAirs.clear();
            bombAirKeys.clear();
            lastTickNanos = System.nanoTime() - start;
        }
    }

    // ---- what every player with the mod gets ----

    /** A vent's column as the wire carries it: blocks from the vent's top, the umbrella as old as its feeding. */
    static VentVisual.Plume plume(VentOutput out, ConduitState c, Plumbing plumbing, GeoScale scale) {
        return plume(out.column, out.ashKgPerS, out.columnGasKgPerS + out.columnSteamKgPerS, out.columnWaterKgPerS, c.umbrellaAgeS, plumbing.conduitConfig().umbrellaShape,
                scale.horizontalMetresPerBlock());
    }

    /**
     * A solved column as the wire carries it: blocks from its source, the umbrella {@code umbrellaAgeS} old with spreading
     * shape λ; the gas and the external water it carries (kg/s) give its steam share.
     */
    public static VentVisual.Plume plume(me.alex4386.typhon.core.physics.Column.Result col, double ashKgPerS, double gasKgPerS, double waterKgPerS,
            double umbrellaAgeS, double lambda, double metresPerBlock) {
        float[] line = col.centreline();
        List<VentVisual.PlumePoint> points = new ArrayList<>(line.length / 4);
        for (int i = 0; i < line.length; i += 4) {
            points.add(new VentVisual.PlumePoint((float) (line[i] / metresPerBlock), (float) (line[i + 2] / metresPerBlock),
                    (float) (line[i + 1] / metresPerBlock), (float) (line[i + 3] / metresPerBlock), (float) col.ashKgPerM3(i / 4, ashKgPerS)));
        }
        double gas = gasKgPerS + waterKgPerS;
        return new VentVisual.Plume((float) (col.topM() / metresPerBlock), (float) (col.neutralM() / metresPerBlock),
                (float) (col.sourceRadiusM() / metresPerBlock), (float) ashKgPerS, (float) col.collapseShare(),
                (float) (col.sourceTemperatureK() - 273.15), (float) (col.umbrellaRadiusM(umbrellaAgeS, lambda) / metresPerBlock),
                (float) (col.umbrellaThicknessM() / metresPerBlock), (float) (col.windXMPerS() / metresPerBlock),
                (float) (col.windZMPerS() / metresPerBlock), (float) (gas > 0 ? waterKgPerS / gas : 0),
                (float) col.extinctionM2PerKg(), (float) metresPerBlock, points);
    }

    /**
     * The density currents being drawn near a player (products P13d), with the states: sent when they changed, and again
     * unchanged every {@link #PDC_REFRESH_TICKS}, before the mod drops one it has not had for {@link #STALE_TICKS}; once
     * nothing is drawn near them, one empty message clears what they had.
     */
    private void pdc(Viewer v, double range) {
        me.alex4386.typhon.core.products.pdc.PdcDisplay display = runtime.pdcDisplay;
        PdcState state = display == null ? null : display.state(v.x(), v.z(), range, runtime.clockS());
        long key = key(VisualProtocol.PDC, 0);
        if (state == null) {
            if (!v.sent.containsKey(key)) return;
            state = new PdcState(me.alex4386.typhon.core.products.pdc.DenseLayer.BLOCKS_PER_CELL, List.of(), List.of());
            byte[] bytes = VisualProtocol.encode(state);
            v.sent.remove(key);
            queuedBytes[VisualProtocol.PDC] += bytes.length;
            v.queue(key, STATE * 100_000, bytes);
            v.pdcSentTick = Long.MIN_VALUE;
            return;
        }
        // an unchanged state is sent again before the mod takes it for stale (it carries no time of its own)
        if (v.pdcSentTick != Long.MIN_VALUE && tickCount - v.pdcSentTick >= PDC_REFRESH_TICKS) v.sent.remove(key);
        int before = v.sent.containsKey(key) ? v.sent.get(key) : 0;
        boolean had = v.sent.containsKey(key);
        queueChanged(v, STATE, 0, 0, state);
        if (!had || v.sent.get(key) != before) v.pdcSentTick = tickCount;
    }

    /** Ticks after which an unchanged density-current state is sent again: half the mod's {@link #STALE_TICKS}. */
    public static final int PDC_REFRESH_TICKS = STALE_TICKS / 2;

    private void states(Viewer v, double range) {
        for (WorldVolcano volcano : runtime.volcanoes()) {
            double d = Math.hypot(volcano.record.ventX - v.x(), volcano.record.ventZ - v.z());
            if (d > range) continue;
            queue(v, STATE, volcano.uid(), (int) d, state(volcano, v.x(), v.z(), runtime.tickCount()));
        }
    }

    /**
     * The state of a volcano as a client draws it: every vent with what its conduit erupts, the
     * volcano's unrest and the lava cells nearest to (focusX, focusZ), plus what the host's engines add.
     */
    public VolcanoVisual state(WorldVolcano volcano, double focusX, double focusZ, long tick) {
        Plumbing plumbing = volcano.plumbing;
        GeoScale scale = volcano.scale();
        Unrest unrest = plumbing.unrest();
        int alert = Math.clamp(plumbing.alert().ordinal(), 0, 3);
        List<VentVisual> vents = new ArrayList<>();
        for (WorldVolcano.Vent vent : volcano.vents()) {
            ConduitState c = plumbing.conduit(vent.name());
            boolean erupting = c != null && c.system.erupting;
            VentOutput out = c == null ? null : c.lastOutput;
            Magma magma = c == null || c.magma() == null ? plumbing.site().supply : c.magma();
            float radius = (float) scale.metresToBlocks(c == null ? Plumbing.USER_CONDUIT_RADIUS_M : c.radiusM);
            float temperature = (float) magma.temperatureC();
            VentVisual.Plume plume = erupting && out.column != null ? plume(out, c, plumbing, scale) : null;
            VentVisual.Fountain fountain = erupting && out.fountainHeightM > 0 ? new VentVisual.Fountain(
                    (float) scale.metresToBlocks(out.fountainHeightM), (float) out.fountainKgPerS, temperature, curtain(c, vent, scale)) : null;
            EruptionClassifier.Style style = erupting ? c.system.classifier.style() : null;
            int floor = volcano.ventFloor(vent);
            VentExtras extra = ventExtras;
            extra.clear();
            extra.topX = vent.x() + 0.5;
            extra.topY = floor + 1;
            extra.topZ = vent.z() + 0.5;
            if (extras != null) extras.vent(volcano, vent, extra);
            if (extra.erupting != null) erupting = extra.erupting;
            if (extra.style != null) style = extra.style;
            if (!erupting) style = null;
            LavaField lava = volcano.lava(vent.main() ? "main" : vent.name());
            List<VentVisual.LavaCell> cells = lava == null ? List.of()
                    : lava.visual(new BlockPos(vent.x(), floor + 1, vent.z()), focusX, focusZ, VisualProtocol.MAX_LAVA_CELLS);
            vents.add(new VentVisual(vent.name(), vent.x() + 0.5, floor + 1, vent.z() + 0.5,
                    Float.isNaN(extra.craterRadius) ? radius : extra.craterRadius, erupting, style,
                    new VentVisual.UnrestVisual(extra.alertLevel >= 0 ? extra.alertLevel : alert, (float) unrest.quakesPerDay(),
                            (float) unrest.upliftM(), (float) unrest.gasFluxKgPerS()),
                    plume, fountain, cells));
        }
        return new VolcanoVisual(volcano.name(), tick, vents);
    }

    /**
     * A fissure's curtain of fire (P10d): each segment that carries flow, from the vent's top centre, with
     * its share, half its length and the strike. None for a pipe. At most 255, the wire's count.
     */
    static List<VentVisual.CurtainSegment> curtain(ConduitState c, WorldVolcano.Vent vent, GeoScale scale) {
        List<me.alex4386.typhon.core.plumbing.Segment> segments = c.segments();
        if (segments.isEmpty()) return List.of();
        List<VentVisual.CurtainSegment> out = new ArrayList<>(Math.min(255, segments.size()));
        for (me.alex4386.typhon.core.plumbing.Segment s : segments) {
            double share = c.share(s);
            if (!(share > 0) || out.size() == 255) continue;
            out.add(new VentVisual.CurtainSegment((float) (s.x - (vent.x() + 0.5)), (float) (s.z - (vent.z() + 0.5)), (float) share,
                    (float) scale.metresToBlocks(s.lengthM / 2), (float) c.strikeRad));
        }
        return out;
    }

    /** The client message of a section of {@code palette.cells}, built once per change of the section ({@code tick} holds its stamp). */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Built> paletteBuilt = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /**
     * The stand-ins of the sections near a player: each section whose content differs from what they
     * were last sent. A section with no entries is sent only to a player who was sent entries there
     * (to clear them). The client keeps what it got until it leaves the world, so a section is not
     * sent again when the player comes back to it unchanged.
     */
    private void palette(Viewer v, double range) {
        double r2 = range * range;
        runtime.cells.sectionsNear(v.x(), v.z(), range, (sectionKey, stamp) -> {
            double d2 = sectionDistance2(sectionKey, v);
            if (d2 > r2) return;
            long key = key(VisualProtocol.PALETTE, sectionKey);
            Built b = paletteBuilt.get(key);
            if (b == null) paletteBuilt.put(key, b = new Built());
            if (b.bytes == null || b.tick != stamp) {
                PaletteSection section = runtime.cells.clientSection(sectionKey);
                b.bytes = VisualProtocol.encode(section);
                b.hash = section.entries().isEmpty() ? 0 : Arrays.hashCode(b.bytes) | 1; // 0 is "none"
                b.tick = stamp;
                builds++;
            }
            b.used = tickCount;
            if (b.hash == 0 && !v.sent.containsKey(key)) return; // nothing there, nothing to clear
            queueChanged(v, PALETTE, key, (int) Math.sqrt(d2), b.bytes, b.hash);
        });
    }

    private final List<EffectsState.Effect> effectList = new ArrayList<>();

    private void effects(Viewer v, double range) {
        effectList.clear();
        double r2 = range * range;
        for (int i = 0; i < effectCount && effectList.size() < MAX_EFFECTS; i++) {
            double dx = effectX[i] - v.x(), dz = effectZ[i] - v.z();
            if (dx * dx + dz * dz <= r2) effectList.add(new EffectsState.Effect(effectKind[i], effectX[i], effectY[i], effectZ[i], effectIntensity[i]));
        }
        if (effectList.isEmpty()) return;
        // a new key each tick: effects are events, each tick's are sent, none replaces another
        queue(v, EFFECTS, runtime.tickCount(), 0, new EffectsState(effectList));
    }

    private final List<FeaturesState.Feature> featureList = new ArrayList<>();

    private void features(Viewer v, double range) {
        featureList.clear();
        double r2 = range * range;
        // only the regions near the player; a feature's anchor lies within its region's neighbours
        runtime.geo.near(v.x(), v.z(), range + 16, f -> {
            if (f.kind() == me.alex4386.typhon.core.geo.FeatureKind.NONE || featureList.size() == 0xFFFF) return;
            int x = f.anchored() ? f.anchorX() : f.x(), z = f.anchored() ? f.anchorZ() : f.z();
            double dx = x - v.x(), dz = z - v.z();
            if (dx * dx + dz * dz > r2) return;
            int stage = f.kind().pool() ? f.waterBlocks() : f.spikeSegments();
            featureList.add(new FeaturesState.Feature(f.kind().ordinal(), stage, x, f.anchored() ? f.anchorY() : runtime.surfaceY(x, z), z));
        });
        // unchanged content is told by the list itself, before anything is encoded
        long key = key(VisualProtocol.FEATURES, 0);
        int hash = featureList.hashCode();
        if (v.sent.containsKey(key) && v.sent.get(key) == hash) return;
        byte[] bytes = VisualProtocol.encode(new FeaturesState(List.copyOf(featureList)));
        queueChanged(v, FEATURES, key, 0, bytes, hash);
    }

    // ---- the subsurface streams, for subscribed players ----

    private void subsurface(Viewer v, double range) {
        double r2 = range * range;
        for (WorldVolcano volcano : runtime.volcanoes()) {
            double d = Math.hypot(volcano.record.ventX - v.x(), volcano.record.ventZ - v.z());
            if (d <= range) queueBuilt(v, PLUMBING, VisualProtocol.PLUMBING, volcano.uid(), (int) d, () -> plumbing(volcano));
        }
        // only the sections of the regions near the player
        runtime.plumbing.cells.sectionsNear(v.x(), v.z(), range, sec -> {
            double d2 = sectionDistance2(sec.key, v);
            if (d2 <= r2) queueBuilt(v, MAGMA, VisualProtocol.MAGMA_CELLS, sec.key, (int) Math.sqrt(d2), () -> magma(sec));
        });
        runtime.heat.sectionsNear(v.x(), v.z(), range, sec -> {
            double d2 = sectionDistance2(sec.key, v);
            if (d2 <= r2) queueBuilt(v, HEAT, VisualProtocol.HEAT_SLICE, sec.key, (int) Math.sqrt(d2), () -> heat(sec));
        });
        runtime.gas.layers((key, shift, x0, z0, w, h) -> {
            int px = Keys.regionX(key) << Keys.REGION_SHIFT, pz = Keys.regionZ(key) << Keys.REGION_SHIFT;
            double cx = Math.clamp(v.x(), px + (x0 << shift), px + ((x0 + w) << shift)), cz = Math.clamp(v.z(), pz + (z0 << shift), pz + ((z0 + h) << shift));
            double dx = cx - v.x(), dz = cz - v.z(), d2 = dx * dx + dz * dz;
            if (d2 <= r2) queueBuilt(v, GAS, VisualProtocol.GAS, key, (int) Math.sqrt(d2), () -> gas(key, shift, x0, z0, w, h));
        });
    }

    /** Horizontal distance² from a player to the nearest point of a section's column (blocks²). */
    private static double sectionDistance2(long key, Viewer v) {
        int x0 = Keys.sectionX(key) << 4, z0 = Keys.sectionZ(key) << 4;
        double dx = Math.clamp(v.x(), x0, x0 + 16) - v.x(), dz = Math.clamp(v.z(), z0, z0 + 16) - v.z();
        return dx * dx + dz * dz;
    }

    /** The plumbing of a volcano as the wire carries it. */
    public PlumbingState plumbing(WorldVolcano volcano) {
        Plumbing p = volcano.plumbing;
        GeoScale scale = volcano.scale();
        List<PlumbingState.Reservoir> reservoirs = new ArrayList<>();
        for (Reservoir r : p.reservoirs()) {
            double half = scale.metresToBlocks(r.breadthM) / 2, pressure = Math.max(1e5, r.lithostaticPa + r.overpressurePa());
            Magma m = r.magma;
            double gas = m.gasVolumePerKg(pressure) * m.density();
            reservoirs.add(new PlumbingState.Reservoir(r.id, (int) Math.floor(r.centreX - half), (int) Math.floor(scale.yAtElevation(r.bottomM)),
                    (int) Math.floor(r.centreZ - half), (int) Math.ceil(r.centreX + half), (int) Math.ceil(scale.yAtElevation(r.topM)),
                    (int) Math.ceil(r.centreZ + half), (float) r.centreX, (float) scale.yAtElevation(r.centreM), (float) r.centreZ,
                    (float) r.volumeM3, (float) r.overpressurePa(), (float) r.ruptureLimitPa(), (float) m.temperatureC(), (float) m.silicaWt(),
                    (float) m.crystalFraction(), (float) (gas / (1 + gas))));
            if (reservoirs.size() == 0xFFFF) break;
        }
        List<PlumbingState.Dike> dikes = new ArrayList<>();
        for (Dike d : p.dikes()) {
            int bx = (int) Math.floor(d.baseX), by = (int) Math.floor(scale.yAtElevation(d.baseM)), bz = (int) Math.floor(d.baseZ);
            short[] points = {clampShort(Math.floor(d.tipX) - bx), clampShort(Math.floor(scale.yAtElevation(d.tipM)) - by),
                    clampShort(Math.floor(d.tipZ) - bz)};
            dikes.add(new PlumbingState.Dike(d.id, d.state.ordinal(), bx, by, bz, points, (float) d.openingM, (float) d.breadthM));
            if (dikes.size() == 0xFFFF) break;
        }
        List<PlumbingState.Sill> sills = new ArrayList<>();
        for (Sill s : p.sills()) {
            sills.add(new PlumbingState.Sill((float) s.x, (float) scale.yAtElevation(s.elevationM), (float) s.z, (float) s.radiusM, (float) s.thicknessM()));
            if (sills.size() == 0xFFFF) break;
        }
        List<PlumbingState.Conduit> conduits = new ArrayList<>();
        for (ConduitState c : p.conduits()) conduits.add(new PlumbingState.Conduit(c.vent, (float) c.lengthM, (float) c.radiusM, (float) c.openness()));
        return new PlumbingState(volcano.uid(), volcano.name(), p.mode().ordinal(), (float) p.supplyRateM3PerS(), reservoirs, dikes, sills, conduits);
    }

    private static short clampShort(double v) {
        return (short) Math.clamp((long) v, Short.MIN_VALUE, Short.MAX_VALUE);
    }

    /** The magma of a section as the wire carries it. */
    public MagmaCellsState magma(MagmaCells.Section sec) {
        CellGrid grid = sec.domain.grid;
        int n = grid.cellsPerSection();
        byte[] m = new byte[n], crystals = new byte[n], silica = new byte[n];
        int x0 = Keys.sectionX(sec.key) << 4, y0 = Keys.sectionY(sec.key) << 4, z0 = Keys.sectionZ(sec.key) << 4;
        for (int i = 0; i < n; i++) {
            if (!(sec.m[i] > 0)) continue;
            m[i] = (byte) VisualProtocol.fractionByte(sec.m[i]);
            silica[i] = (byte) VisualProtocol.silicaByte(sec.silica[i]);
            int ly = i / grid.layer, rest = i % grid.layer;
            crystals[i] = (byte) VisualProtocol.fractionByte(runtime.plumbing.cells.crystalFraction(x0 + ((rest % grid.side) << grid.shift), y0 + ly,
                    z0 + ((rest / grid.side) << grid.shift)));
        }
        return new MagmaCellsState(sec.key, grid.shift, m, crystals, silica);
    }

    /** The temperatures and states of a heat section as the wire carries them. */
    public HeatSlice heat(HeatSection sec) {
        CellGrid grid = sec.domain.grid;
        int n = grid.cellsPerSection();
        runtime.heat.temperatures(sec, temperatures);
        byte[] materials = runtime.heat.materials(sec);
        MagmaCells.Section magma = runtime.plumbing.cells.section(sec.key);
        byte[] t = new byte[n], state = new byte[n];
        for (int i = 0; i < n; i++) {
            t[i] = (byte) VisualProtocol.temperatureByte(temperatures[i]);
            int kind = materials[i];
            if (kind == BlockKind.AIR.ordinal() || kind == BlockKind.WATER.ordinal()) {
                state[i] = HeatSlice.VOID;
            } else if (magma != null && magma.m[i] >= MagmaCells.MAJORITY) {
                state[i] = (byte) ((magma.flags[i] & MagmaCells.MOLTEN) != 0 ? HeatSlice.MELT : HeatSlice.MUSH);
            } else {
                state[i] = HeatSlice.ROCK;
            }
        }
        return new HeatSlice(sec.key, grid.shift, t, state);
    }

    /** The gas at the ground of a rectangle of a patch as the wire carries it. */
    public GasState gas(long key, int shift, int x0, int z0, int w, int h) {
        int n = w * h, px = Keys.regionX(key) << Keys.REGION_SHIFT, pz = Keys.regionZ(key) << Keys.REGION_SHIFT;
        byte[] co2 = new byte[n], so2 = new byte[n], h2s = new byte[n], steam = new byte[n];
        int half = (1 << shift) >> 1;
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int x = px + ((x0 + i) << shift) + half, z = pz + ((z0 + j) << shift) + half, c = j * w + i;
                int y = runtime.surfaceY(x, z) + 1;
                co2[c] = (byte) VisualProtocol.ppmByte(runtime.fields.ppm(me.alex4386.typhon.core.gas.GasSpecies.CO2, x, y, z));
                so2[c] = (byte) VisualProtocol.ppmByte(runtime.fields.ppm(me.alex4386.typhon.core.gas.GasSpecies.SO2, x, y, z));
                h2s[c] = (byte) VisualProtocol.ppmByte(runtime.fields.ppm(me.alex4386.typhon.core.gas.GasSpecies.H2S, x, y, z));
                steam[c] = (byte) VisualProtocol.fluxByte(runtime.fields.steamFluxKgPerM2S(x, z));
            }
        }
        return new GasState(key, shift, x0, z0, w, h, co2, so2, h2s, steam);
    }
}
