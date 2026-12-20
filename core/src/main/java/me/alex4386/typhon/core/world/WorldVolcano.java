package me.alex4386.typhon.core.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.store.VolcanoRecord;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * One volcano of a world while the world is loaded: its {@code volcano.json} ({@link #record}) and
 * the live objects that file describes. Made by {@link WorldRuntime#create} or read by
 * {@link WorldRuntime#open}; used from the runtime's thread.
 */
public final class WorldVolcano implements me.alex4386.typhon.core.plumbing.Campaign.Host {
    public final WorldRuntime world;
    /** uid, name, vent and {@code enabled}; the other sections are written from the live objects at each save. */
    public final VolcanoRecord record;
    /** The volcano layer: its pinned geometry and what it overrides of its world's settings. */
    public final SettingsLayer settings;
    /** The conduit coefficients and the books of what the host still has to place. */
    public final EruptionDriver driver;
    /** The magma: site, source, dikes, sills, conduits. */
    public final Plumbing plumbing;
    private GeoScale scale;
    /** The geometry field sections around this volcano are allocated in. */
    private ScaleDomain domain;
    /** volcano.json as last handed to the store, to write it only when it changed: a tree, so its text is made on the store's writer only. */
    private JsonObject saved;
    boolean deleted;

    /** A new volcano: pins what its world says now. */
    WorldVolcano(WorldRuntime world, VolcanoRecord record) {
        this.world = world;
        this.record = record;
        this.driver = new EruptionDriver();
        this.settings = new SettingsLayer(SettingsLayer.Level.VOLCANO, record.name, world.settings, null);
        try {
            settings.pinAll();
            scale = GeoScale.resolve(settings);
        } catch (RuntimeException e) {
            settings.detach();
            throw e;
        }
        domain = world.domains.create(record.uid, scale);
        domain.follow(settings);
        plumbing = plumbing();
        // the tectonic setting the terrain says the site is in: world generation, read once
        plumbing.site().inferred = me.alex4386.typhon.core.plumbing.TectonicClassifier.infer(world.world, record.ventX, record.ventZ);
        applyNodes();
    }

    private Plumbing plumbing() {
        Plumbing p = new Plumbing(world.plumbing, record.uid, settings, () -> domain, driver.config, record.ventX, record.ventY, record.ventZ,
                Plumbing.defaultSupply());
        p.enabled = record.enabled;
        p.mainVent = record.ventName;
        p.onFlank = this::flank;
        p.onFocused = this::focused;
        p.onDead = this::dead;
        p.ventLine = name -> {
            Vent v = vent(name);
            return v == null ? null : Plumbing.Line.of(v.shape(), v.length(), v.angleRad());
        };
        p.campaignHost = this;
        // where heated pore water's pressure moved, the flank search reads the ground again (products P22d)
        p.onThermalChanged((x0, z0, x1, z1) -> {
            if (world.products.flank() != null) world.products.flank().waterChanged(x0, z0, x1, z1);
        });
        return p;
    }

    /** A fissure froze down to one segment: a flank fissure's record becomes a crater at that segment. */
    private void focused(PlumbingEvent.FissureFocused e) {
        for (int i = 0; i < record.vents.size(); i++) {
            VolcanoRecord.Vent v = record.vents.get(i);
            if (!v.name().equals(e.vent()) || !v.origin().equals(VolcanoRecord.Vent.FLANK)) continue;
            record.vents.set(i, new VolcanoRecord.Vent(v.name(), e.x(), e.y(), e.z(), VolcanoRecord.Vent.CRATER, 0, 0, v.origin()));
        }
    }

    /**
     * The conduit of a vent is gone. A flank vent a dike opened retires when no reservoir lies under
     * it (the test of its derived genesis): nothing can open it again. Its lava field stays, and is
     * forgotten once its lava has set ({@link #sync}).
     */
    private void dead(String name) {
        Vent v = vent(name);
        if (v == null || v.main() || !v.origin().equals(VolcanoRecord.Vent.FLANK) || reservoirUnder(v) != null) return;
        record.vents.removeIf(r -> r.name().equals(name));
        ventNodes().remove(name);
        plumbing.retired(name);
    }

    /**
     * The reservoir under a vent, or null: one whose middle is within its breadth (at least 500 m) of
     * the vent. A vent with one is polygenetic; its conduit can open again.
     */
    public me.alex4386.typhon.core.plumbing.Reservoir reservoirUnder(Vent vent) {
        for (me.alex4386.typhon.core.plumbing.Reservoir r : plumbing.reservoirs()) {
            if (Math.hypot(r.centreX - vent.x(), r.centreZ - vent.z()) * scale.horizontalMetresPerBlock() <= Math.max(r.breadthM, 500)) return r;
        }
        return null;
    }

    /** A dike broke out on the flank: the volcano has a vent there from now on. */
    private void flank(PlumbingEvent.FlankBreakout e) {
        if (vent(e.ventName()) != null) return;
        // the dike's strike is atan2(dz, dx); a vent's angle is the plugins' (and a command's): direction (sin a, cos a)
        record.vents.add(new VolcanoRecord.Vent(e.ventName(), e.x(), e.y(), e.z(), e.lengthBlocks() > 1 ? VolcanoRecord.Vent.FISSURE : VolcanoRecord.Vent.CRATER,
                Math.PI / 2 - e.strikeRad(), e.lengthBlocks(), VolcanoRecord.Vent.FLANK));
    }

    public ControlMode mode() {
        return plumbing.mode();
    }

    // ---- vents ----

    /**
     * A vent of the volcano.
     *
     * @param angleRad direction of a fissure (radians): along (sin a, cos a) in (x, z), as {@code -yaw}; the main vent is a crater
     * @param origin main, user (added by a command) or flank (opened by a dike)
     */
    public record Vent(String name, int x, int y, int z, String shape, double angleRad, int length, String origin, boolean main) {}

    /** Every vent, the main one first. */
    public List<Vent> vents() {
        List<Vent> list = new ArrayList<>();
        list.add(new Vent(record.ventName, record.ventX, record.ventY, record.ventZ, VolcanoRecord.Vent.CRATER, 0, 0, VolcanoRecord.Vent.MAIN, true));
        for (VolcanoRecord.Vent v : record.vents) list.add(new Vent(v.name(), v.x(), v.y(), v.z(), v.shape(), v.angle(), v.length(), v.origin(), false));
        return list;
    }

    /** The vent of that name, or null. */
    public Vent vent(String name) {
        for (Vent v : vents()) if (v.name().equals(name)) return v;
        return null;
    }

    public Vent mainVent() {
        return vents().get(0);
    }

    /**
     * Adds a vent a user asked for.
     *
     * @throws IllegalArgumentException if the name is taken or cannot be a vent's
     */
    public Vent addVent(String name, int x, int y, int z, String shape, double angleRad, int length) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,32}")) throw new IllegalArgumentException("a vent name is 1 to 32 letters, digits, - or _");
        if (vent(name) != null) throw new IllegalArgumentException("vent \"" + name + "\" exists already");
        record.vents.add(new VolcanoRecord.Vent(name, x, y, z, shape, angleRad, length, VolcanoRecord.Vent.USER));
        return vent(name);
    }

    /**
     * Changes the shape of a vent that is not the main one (the main vent is a crater): a conduit a user
     * or guided mode opens there next is laid out along it. One that is open keeps its own.
     *
     * @throws IllegalArgumentException for the main vent or an unknown name
     */
    public void reshapeVent(String name, String shape, double angleRad, int length) {
        if (name.equals(record.ventName)) throw new IllegalArgumentException("the main vent is a crater");
        for (int i = 0; i < record.vents.size(); i++) {
            VolcanoRecord.Vent v = record.vents.get(i);
            if (!v.name().equals(name)) continue;
            record.vents.set(i, new VolcanoRecord.Vent(name, v.x(), v.y(), v.z(), shape, angleRad, length, v.origin()));
            return;
        }
        throw new IllegalArgumentException("there is no vent \"" + name + "\"");
    }

    /**
     * Removes a vent that is not the main one; its conduit is closed and its nodes are forgotten.
     *
     * @throws IllegalArgumentException for the main vent or an unknown name
     */
    public void removeVent(String name) {
        if (name.equals(record.ventName)) throw new IllegalArgumentException("the main vent goes only with the volcano");
        if (!record.vents.removeIf(v -> v.name().equals(name))) throw new IllegalArgumentException("there is no vent \"" + name + "\"");
        plumbing.close(name);
        ventNodes().remove(name);
    }

    /** Makes a vent the main one: the old main vent becomes an ordinary vent under its name. */
    public void makeMain(String name) {
        Vent now = vent(name);
        if (now == null) throw new IllegalArgumentException("there is no vent \"" + name + "\"");
        if (now.main()) return;
        record.vents.removeIf(v -> v.name().equals(name));
        record.vents.add(0, new VolcanoRecord.Vent(record.ventName, record.ventX, record.ventY, record.ventZ, VolcanoRecord.Vent.CRATER, 0, 0,
                VolcanoRecord.Vent.USER));
        record.ventName = name;
        record.ventX = now.x();
        record.ventY = now.y();
        record.ventZ = now.z();
        plumbing.mainVent = name;
        plumbing.ventX = now.x();
        plumbing.ventY = now.y();
        plumbing.ventZ = now.z();
    }

    /**
     * The ground's deformation moved a block column: the blocks from {@code fromY} up by {@code dy}. A
     * vent standing on it moves with its ground, in the record and in the plumbing (a caldera floor
     * takes its vents down, products P21.3).
     */
    public void columnMoved(int x, int z, int fromY, int dy) {
        if (dy == 0) return;
        if (record.ventX == x && record.ventZ == z && record.ventY >= fromY) record.ventY += dy;
        for (int i = 0; i < record.vents.size(); i++) {
            VolcanoRecord.Vent v = record.vents.get(i);
            if (v.x() != x || v.z() != z || v.y() < fromY) continue;
            record.vents.set(i, new VolcanoRecord.Vent(v.name(), v.x(), v.y() + dy, v.z(), v.shape(), v.angle(), v.length(), v.origin()));
        }
        plumbing.columnMoved(x, z, fromY, dy);
    }

    /**
     * The floor at a vent's column: what the world reads say, else the vent's own height. A column
     * that is not open (lava stands on the vent) has no floor in the reads: the vent's own height then
     * too, never {@link me.alex4386.typhon.core.platform.HostWorld#UNKNOWN}.
     */
    public int ventFloor(Vent vent) {
        if (!world.reads.cached(vent.x(), vent.z())) return vent.y();
        int floor = world.reads.floorY(vent.x(), vent.z(), vent.y());
        return floor == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN ? vent.y() : floor;
    }

    // ---- config nodes kept by the core ----

    private JsonObject ventNodes() {
        return record.nodes.getAsJsonObject("vents");
    }

    private JsonObject nodesOf(String vent, boolean make) {
        JsonObject all = ventNodes();
        JsonObject o = all.getAsJsonObject(vent);
        if (o == null && make) all.add(vent, o = new JsonObject());
        return o;
    }

    /** Whether a vent node is set on the vent itself (not inherited). Volcano nodes are always set. */
    public boolean nodeSet(String vent, me.alex4386.typhon.core.command.ConfigNode node) {
        if (node.kind() == me.alex4386.typhon.core.command.ConfigNode.Kind.VOLCANO) return true;
        JsonObject o = nodesOf(vent, false);
        return o != null && o.has(node.key());
    }

    /** The value in effect of a node the core keeps, as text. */
    public String node(String vent, me.alex4386.typhon.core.command.ConfigNode node) {
        Magma site = plumbing.site().supply;
        switch (node.key()) {
            case "source.silica": return fmt(site.silicaWt());
            case "source.temperature": return fmt(site.temperatureC());
            case "source.water": return fmt(site.waterWt());
            case "source.co2": return fmt(site.co2Wt());
            case "source.sulfur": return fmt(site.sulfurWt());
            case "source.chlorine": return fmt(site.metals().clWt());
            case "source.fluorine": return fmt(site.metals().fWt());
            default: break;
        }
        JsonObject o = vent == null ? null : nodesOf(vent, false);
        if (o != null && o.has(node.key())) return o.get(node.key()).getAsString();
        if (node.inherits() != null) {
            var parent = me.alex4386.typhon.core.command.ConfigNodes.get(me.alex4386.typhon.core.command.ConfigNode.Kind.VOLCANO, node.inherits());
            if (parent != null && parent.owner() == me.alex4386.typhon.core.command.ConfigNode.Owner.CORE) return node(null, parent);
        }
        return node.defaultText();
    }

    /**
     * Sets a node the core keeps; null makes a vent node follow what it inherits again. Volcano nodes
     * ({@code source.*}) change what the deep source is supplied with from now on; null gives
     * {@code source.chlorine} and {@code source.fluorine} back to the mantle melt.
     */
    public void node(String vent, me.alex4386.typhon.core.command.ConfigNode node, String value) {
        if (node.key().equals("source.chlorine") || node.key().equals("source.fluorine")) {
            var site = plumbing.site();
            double d = value == null ? Double.NaN : Double.parseDouble(value);
            if (node.key().equals("source.chlorine")) plumbing.sourceHalogens(d, site.fluorineWt);
            else plumbing.sourceHalogens(site.chlorineWt, d);
        } else if (node.kind() == me.alex4386.typhon.core.command.ConfigNode.Kind.VOLCANO) {
            if (value == null) return;
            Magma m = plumbing.site().supply;
            double d = Double.parseDouble(value);
            plumbing.site().supply = switch (node.key()) {
                case "source.silica" -> new Magma(d, m.temperatureC(), m.waterWt(), m.co2Wt(), m.sulfurWt(), 0, m.metals());
                case "source.temperature" -> new Magma(m.silicaWt(), d, m.waterWt(), m.co2Wt(), m.sulfurWt(), 0, m.metals());
                case "source.water" -> new Magma(m.silicaWt(), m.temperatureC(), d, m.co2Wt(), m.sulfurWt(), 0, m.metals());
                case "source.co2" -> new Magma(m.silicaWt(), m.temperatureC(), m.waterWt(), d, m.sulfurWt(), 0, m.metals());
                case "source.sulfur" -> new Magma(m.silicaWt(), m.temperatureC(), m.waterWt(), m.co2Wt(), d, 0, m.metals());
                default -> throw new IllegalArgumentException("not a node of the core: " + node.key());
            };
        } else if (value == null) {
            JsonObject o = nodesOf(vent, false);
            if (o != null) {
                o.remove(node.key());
                if (o.size() == 0) ventNodes().remove(vent);
            }
        } else {
            nodesOf(vent, true).addProperty(node.key(), value);
        }
        applyNodes();
    }

    /** A vent's own magma: its {@code magma.*} nodes, each following {@code source.*} unless set. Intrusions and a guided start without a reservoir use it. */
    public Magma ventMagma(String vent) {
        return new Magma(num(vent, "magma.silica"), num(vent, "magma.temperature"), num(vent, "magma.water"), num(vent, "magma.co2"),
                num(vent, "magma.sulfur"), 0, ventMetals(vent));
    }

    /** The supply's metals with the Cl and F a vent sets of its own (unset, the supply's exactly, not as printed). */
    private Magma.Metals ventMetals(String vent) {
        Magma.Metals m = plumbing.site().supply.metals();
        boolean cl = vent != null && nodeSet(vent, me.alex4386.typhon.core.command.ConfigNodes.MAGMA_CHLORINE);
        boolean f = vent != null && nodeSet(vent, me.alex4386.typhon.core.command.ConfigNodes.MAGMA_FLUORINE);
        if (!cl && !f) return m;
        return m.withHalogens(cl ? num(vent, "magma.chlorine") : m.clWt(), f ? num(vent, "magma.fluorine") : m.fWt());
    }

    /** The flux a manual start at a vent holds (m³/s); 0 = what its conduit carries at a typical overpressure. */
    public double ventFlux(String vent) {
        return num(vent, "lava.supply");
    }

    /** The style a guided start at a vent asks for when none is given, or null. */
    public me.alex4386.typhon.core.physics.EruptionClassifier.Style ventStyle(String vent) {
        String s = node(vent, me.alex4386.typhon.core.command.ConfigNodes.ERUPTION_STYLE);
        return s.equals("none") ? null : me.alex4386.typhon.core.physics.EruptionClassifier.Style.valueOf(s.toUpperCase(java.util.Locale.ROOT));
    }

    public boolean ventKeepStyle(String vent) {
        return node(vent, me.alex4386.typhon.core.command.ConfigNodes.ERUPTION_KEEP_STYLE).equals("on");
    }

    private double num(String vent, String key) {
        return Double.parseDouble(node(vent, me.alex4386.typhon.core.command.ConfigNodes.get(me.alex4386.typhon.core.command.ConfigNode.Kind.VENT, key)));
    }

    private static String fmt(double d) {
        return me.alex4386.typhon.core.command.ConfigNode.fmt(Math.round(d * 1e6) / 1e6);
    }

    /** What the nodes say, given to the plumbing: the main vent's magma for intrusions, and running manual and guided eruptions. */
    void applyNodes() {
        plumbing.sourceMetals();
        plumbing.manualMagma = ventMagma(record.ventName);
        plumbing.manualFluxM3PerS = ventFlux(record.ventName);
        for (ConduitState c : plumbing.conduits()) {
            if (c.manual != null) {
                double flux = ventFlux(c.vent);
                c.manual.keepStyle = ventKeepStyle(c.vent);
                if (flux != c.manual.fluxM3PerS && c.manual.requested == null) {
                    c.manual.fluxM3PerS = flux;
                    plumbing.resolveManual(c);
                }
            } else if (c.feed() instanceof me.alex4386.typhon.core.plumbing.GuidedFeed guided) {
                guided.keepStyle = ventKeepStyle(c.vent);
            }
        }
    }

    // ---- starting and stopping ----

    /**
     * Starts a manual eruption at a vent: the body under it is held at the overpressure that gives
     * the vent's {@code lava.supply}, as much comes in from below as erupts, until {@code stop}.
     */
    public ConduitState openManual(String vent) {
        return openManual(vent, Double.NaN);
    }

    /** Why {@link #openManual} or {@link #openReservoir} would open nothing at a vent, or null. */
    public String whyNotOpen(String vent, Plumbing.FeedChoice choice) {
        Vent v = vent(vent);
        return v == null ? "there is no vent " + vent : plumbing.whyNotOpen(vent, v.x(), ventFloor(v), v.z(), choice);
    }

    /** Opens a conduit at a vent on the shallowest reservoir under it; null where there is none. */
    public ConduitState openReservoir(String vent) {
        Vent v = vent(vent);
        return v == null ? null : plumbing.open(vent, v.x(), ventFloor(v), v.z(), Plumbing.FeedChoice.RESERVOIR);
    }

    /** What a guided start at a vent solves for (see {@link Plumbing#planGuided}); the solve may then run on a worker. */
    @Override
    public Plumbing.GuidedPlan planGuided(String vent, me.alex4386.typhon.core.physics.EruptionClassifier.Style style, double intensityKgPerS,
                                          double durationS) {
        Vent v = vent(vent);
        return plumbing.planGuided(vent, v.x(), ventFloor(v), v.z(), style, null, intensityKgPerS, durationS, ventMagma(vent));
    }

    /** Applies a solved guided start (see {@link Plumbing#applyGuided}); null when the volcano changed under the plan. */
    @Override
    public Plumbing.GuidedStart applyGuided(String vent, Plumbing.GuidedPlan plan, Plumbing.GuidedSolve solved) {
        Plumbing.GuidedStart start = plumbing.applyGuided(plan, solved);
        if (start != null && start.conduit() != null && start.conduit().feed() instanceof me.alex4386.typhon.core.plumbing.GuidedFeed guided)
            guided.keepStyle = ventKeepStyle(vent);
        return start;
    }

    /** A guided start at a vent (see {@link Plumbing#startGuided}). */
    public Plumbing.GuidedStart startGuided(String vent, me.alex4386.typhon.core.physics.EruptionClassifier.Style style, double intensityKgPerS,
                                            double durationS) {
        Vent v = vent(vent);
        Plumbing.GuidedStart start = plumbing.startGuided(vent, v.x(), ventFloor(v), v.z(), style, null, intensityKgPerS, durationS, ventMagma(vent));
        if (start.conduit() != null && start.conduit().feed() instanceof me.alex4386.typhon.core.plumbing.GuidedFeed guided)
            guided.keepStyle = ventKeepStyle(vent);
        return start;
    }

    // ---- what a campaign reads and opens through ----

    @Override
    public ConduitState openManual(String vent, double fluxM3PerS) {
        Vent v = vent(vent);
        if (v == null) return null;
        double flux = plumbing.manualFluxM3PerS;
        plumbing.manualFluxM3PerS = fluxM3PerS == fluxM3PerS ? fluxM3PerS : ventFlux(vent);
        ConduitState c = plumbing.open(vent, v.x(), ventFloor(v), v.z(), Plumbing.FeedChoice.MANUAL);
        plumbing.manualFluxM3PerS = flux;
        if (c != null && c.manual != null) c.manual.keepStyle = ventKeepStyle(vent);
        return c;
    }

    @Override
    public String whyNotOpen(String vent) {
        return whyNotOpen(vent, Plumbing.FeedChoice.MANUAL);
    }

    @Override
    public int[] ventXZ(String vent) {
        Vent v = vent(vent);
        return v == null ? null : new int[] {v.x(), v.z()};
    }

    /** The surface model's tops over the disc: a map lookup each, read once when a campaign starts; deposits keep it after that. */
    @Override
    public double summitY(String vent, int radius) {
        Vent v = vent(vent);
        if (v == null) return Double.NaN;
        int best = Integer.MIN_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                best = Math.max(best, world.surface.topY(v.x() + dx, v.z() + dz, Integer.MIN_VALUE));
            }
        }
        return best == Integer.MIN_VALUE ? Double.NaN : best;
    }

    @Override
    public double lavaLengthM(String vent) {
        LavaField field = lava(vent);
        return field == null ? 0 : field.stats().lengthM();
    }

    @Override
    public boolean lavaAt(String vent, int x, int z) {
        LavaField field = lava(vent);
        if (field != null && field.thicknessM(x, z) > 0) return true;
        return world.lava.lavaRock(x, z, new int[2]) == 1;
    }

    @Override
    public int seaLevel() {
        return world.world.seaLevel();
    }

    /**
     * Sets who supplies magma and opens conduits. Nothing of the fields is reset.
     *
     * @return the vents whose conduit closed (going to dynamics closes manual eruptions and solved feeds)
     */
    public List<String> mode(ControlMode mode) {
        return plumbing.mode(mode);
    }

    /** Pauses or resumes the volcano: while it is not enabled its plumbing is not stepped (the heat in the ground keeps relaxing). */
    public void enabled(boolean enabled) {
        record.enabled = enabled;
        plumbing.enabled = enabled;
    }

    /** A volcano read from its file. Strict: anything this version does not know fails the load. */
    WorldVolcano(WorldRuntime world, VolcanoRecord record, boolean read) throws IOException {
        this.world = world;
        this.record = record;
        this.driver = new EruptionDriver();
        this.settings = new SettingsLayer(SettingsLayer.Level.VOLCANO, record.name, world.settings, null);
        ArrayList<LavaField> made = new ArrayList<>();
        try {
            settings.load(record.settings);
            settings.loadPins(record.pins);
            scale = GeoScale.resolve(settings);
            for (JsonElement e : record.lava) {
                if (!e.isJsonObject()) throw new IOException("a lava field is not an object");
                JsonObject o = e.getAsJsonObject();
                String id = LavaField.savedId(o);
                JsonObject origin = Json.object(o, "origin");
                if (world.lava.find(record.uid, id) != null) throw new IOException("two lava fields named \"" + id + "\"");
                LavaField field = world.lava.field(record.uid, id, new LavaConfig(), scale, settings,
                        Json.int32(origin, "x"), Json.int32(origin, "z"));
                made.add(field);
                field.restore(o);
                // No host knows a restored field's sources (this one may never have run the volcano, or
                // not from these columns): they end here, and the host sets what erupts now. What was
                // waiting at a vent still comes out.
                field.endSupply();
            }
        } catch (IOException | RuntimeException e) {
            settings.detach();
            for (LavaField field : made) world.lava.remove(field);
            throw e instanceof IOException io ? io : new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        domain = world.domains.of(record.uid);
        if (domain == null || !domain.scale.equals(scale)) domain = world.domains.create(record.uid, scale);
        domain.follow(settings);
        Plumbing p = plumbing();
        try {
            p.load(record.plumbing);
            p.mode = ControlMode.of(record.mode);
        } catch (IOException | RuntimeException e) {
            world.plumbing.remove(p);
            settings.detach();
            for (LavaField field : made) world.lava.remove(field);
            throw e instanceof IOException io ? io : new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        plumbing = p;
        applyNodes();
        saved = toJson();
    }

    public long uid() {
        return record.uid;
    }

    public String name() {
        return record.name;
    }

    /** The pinned geometry. Time is not in it: {@code scale.time} is read from {@link #settings} at every step. */
    public GeoScale scale() {
        return scale;
    }

    /**
     * The geometry field sections around this volcano are allocated in. A re-scale gives the volcano a
     * new one; sections claimed before keep the old, and their heat.
     */
    public ScaleDomain domain() {
        return domain;
    }

    /** The lava field of that id (a vent's name), or null if the volcano has none yet. */
    public LavaField lava(String id) {
        return world.lava.find(record.uid, id);
    }

    /**
     * The lava field of that id, made on first use. After a re-scale ({@link #set} of a pinned
     * setting) a field that still holds rock for closed columns keeps the geometry it was made in:
     * the caller compares {@code field.scale} with {@link #scale()}, feeds it nothing and steps it
     * until it is empty, when this method replaces it.
     */
    public LavaField lava(String id, LavaConfig config, int originX, int originZ) {
        LavaField field = world.lava.find(record.uid, id);
        if (field != null && !field.scale.equals(scale)) {
            LavaField.Stats stats = field.stats();
            if (stats.cells() > 0 || stats.waitingCells() > 0) return field;
            world.lava.remove(field);
            field = null;
        }
        return field != null ? field : world.lava.field(record.uid, id, config, scale, settings, originX, originZ);
    }

    /** Every lava field of this volcano. */
    public List<LavaField> lavaFields() {
        List<LavaField> fields = new ArrayList<>();
        for (LavaField field : world.lava.fields()) if (field.volcano == record.uid) fields.add(field);
        return fields;
    }

    /**
     * Forgets a field that holds nothing any more (a deleted vent).
     *
     * @return false, and nothing happens, while it still holds lava or rock to write, or volume still waits
     *     at a vent (its column not read yet, or closed)
     */
    public boolean dropLava(String id) {
        LavaField field = world.lava.find(record.uid, id);
        if (field == null) return true;
        LavaField.Stats stats = field.stats();
        if (stats.cells() > 0 || stats.waitingCells() > 0 || stats.pendingM3() > 0) return false;
        world.lava.remove(field);
        return true;
    }

    /**
     * Forgets a field whatever it holds (its vent is deleted). Freeze it first: lava it still holds
     * is let go as it stands, and is vanilla lava from then on.
     */
    public void removeLava(String id) {
        LavaField field = world.lava.find(record.uid, id);
        if (field != null) world.lava.remove(field);
    }

    /**
     * Sets one of this volcano's settings ({@link Settings#INHERIT} follows the world again). A
     * pinned setting is a re-scale: every lava field of the volcano is frozen first, as the stored
     * state is read in the new geometry from then on.
     */
    public SetResult set(Setting setting, double value) {
        boolean rescale = setting.apply == Setting.Apply.PINNED && setting.scope == Setting.Scope.VOLCANO;
        if (rescales(setting, value)) {
            for (LavaField field : lavaFields()) field.freezeAll(world.world);
            plumbing.freeze(); // its sheets and bodies were laid out in the old geometry
        }
        SetResult result = settings.set(setting, value);
        if (rescale && result.applied()) {
            GeoScale now = GeoScale.resolve(settings);
            if (!now.equals(scale)) {
                scale = now;
                domain = world.domains.create(record.uid, scale);
                domain.follow(settings);
            }
        }
        return result;
    }

    /**
     * Whether {@link #set} with these arguments would change the volcano's geometry, and so freeze
     * its lava: a pinned setting, a value that is accepted, and one that differs from the value in
     * effect. {@link Settings#INHERIT} counts as what the world says now, so it re-scales only where
     * the pin is not that already. A host that has to do something of its own before a re-scale asks this first.
     */
    public boolean rescales(Setting setting, double value) {
        if (setting.apply != Setting.Apply.PINNED || setting.scope != Setting.Scope.VOLCANO) return false;
        if (value != Settings.INHERIT && setting.check(value) != null) return false; // refused: nothing happens
        double before = settings.getOrNaN(setting);
        double after = value == Settings.INHERIT ? settings.parent().getOrNaN(setting) : value;
        return after == after && after != before;
    }

    /** The section a host or later engine keeps in {@code engines}, or null. */
    public JsonObject engine(String id) {
        JsonElement e = record.engines.get(id);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    public void engine(String id, JsonObject state) {
        if (state == null) record.engines.remove(id);
        else record.engines.add(id, state);
    }

    private JsonObject toJson() {
        record.settings = settings.overrides();
        record.pins = settings.pins();
        record.mode = plumbing.mode().id();
        record.plumbing = plumbing.toJson();
        JsonArray lava = new JsonArray();
        for (LavaField field : lavaFields()) lava.add(field.save());
        record.lava = lava;
        return record.toJson();
    }

    /** The file is not what was last handed to the store (its write failed): the next {@link #sync} says so. */
    void unsaved() {
        saved = null;
    }

    /** Brings the record up to date; true if the file has to be written. */
    boolean sync() {
        // the field of a retired vent goes once nothing of it is left to flow or to write
        for (LavaField field : lavaFields()) if (!field.id.equals("main") && vent(field.id) == null) dropLava(field.id);
        JsonObject now = toJson();
        if (now.equals(saved)) return false;
        saved = now;
        return true;
    }

    @Override
    public String toString() {
        return "volcano \"" + record.name + "\"";
    }
}
