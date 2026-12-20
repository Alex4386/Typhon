package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;


/**
 * One volcano on a Fabric server: a view of the core's {@link WorldVolcano}, which holds everything
 * that is kept (in the world's {@code typhon} folder, the same files the Paper plugin writes).
 * Only what the core has today exists here: the magma system, its unrest, the output of every vent
 * (the main one, vents a user added and flank vents dikes opened), and the lava (and domes) that
 * output feeds, placed in the world as blocks. The bomb, ash, pyroclastic flow and caldera engines
 * are not rebuilt yet.
 */
public final class FabricVolcano {
    /** The lava field of the main vent; the plugin's main vent uses the same id. Other vents' fields are named after the vent. */
    public static final String VENT = "main";
    /** Most columns a fissure's supply is spread over. */
    private static final int MAX_SOURCES = 8;

    public final WorldVolcano core;
    public final TyphonMod.Dimension in;
    public final String name;
    /** Id of the dimension, e.g. minecraft:overworld. */
    public final String dimension;
    /** The solid floor of the vent when the volcano was created. */
    public final int x, y, z;
    /** The volcano's settings: its pinned geometry, and what it overrides of its world's settings. */
    public final SettingsLayer settings;
    public final EruptionDriver driver;
    public EruptionDriver.Alert alert = EruptionDriver.Alert.DORMANT;
    private final LavaConfig lavaConfig = new LavaConfig();

    /** What one vent did over the last period, and the columns its lava was last let out at. */
    private static final class VentLava {
        VentOutput out = new VentOutput();
        Magma magma;
        boolean erupting;
        long[] columns = new long[0];
    }

    /** Every vent that erupted or still supplies its field, by vent name. */
    private final Map<String, VentLava> vents = new LinkedHashMap<>();

    FabricVolcano(WorldVolcano core, TyphonMod.Dimension in) {
        this.core = core;
        this.in = in;
        this.name = core.name();
        this.dimension = in.id();
        this.x = core.record.ventX;
        this.y = core.record.ventY;
        this.z = core.record.ventZ;
        this.settings = core.settings;
        this.driver = core.driver;
    }

    /** False while the user has paused the magma system. */
    public boolean enabled() {
        return core.record.enabled;
    }

    public void enabled(boolean enabled) {
        core.record.enabled = enabled;
    }

    /** The pinned geometry. Time is not in it: {@code scale.time} is read from {@link #settings} at every step. */
    public GeoScale scale() {
        return core.scale();
    }

    /** The lava of the main vent, molten and frozen, in the lava of its dimension. */
    public LavaField lava() {
        return core.lava(VENT, lavaConfig, x, z);
    }

    /** The lava field of a vent: the main one's is {@link #VENT}, another's is named after it. */
    private LavaField lava(WorldVolcano.Vent vent) {
        return vent.main() ? lava() : core.lava(vent.name(), lavaConfig, vent.x(), vent.z());
    }

    /** Physical seconds one server tick stands for at this volcano now. */
    public double secondsPerTick() {
        return settings.get(Settings.SCALE_TIME);
    }

    /** The conduit of the main vent, or null while none is open. */
    public ConduitState conduit() {
        return core.plumbing.conduit(core.plumbing.mainVent);
    }

    /** Whether any vent of the volcano erupts. */
    public boolean erupting() {
        for (ConduitState c : core.plumbing.conduits()) if (c.system.erupting) return true;
        return false;
    }

    /** The magma that erupts at a vent, or would: that of its conduit, else of the volcano's shallowest body. */
    private Magma magma(String vent) {
        ConduitState c = core.plumbing.conduit(vent);
        Magma m = c != null ? c.magma() : null;
        if (m == null) m = core.plumbing.primaryFeed().magma();
        return m != null ? m : core.plumbing.site().supply;
    }

    /** The magma that erupts at the main vent, or would. */
    public Magma magma() {
        return magma(core.plumbing.mainVent);
    }

    /**
     * What every vent did since the last call: the plumbing engine stepped them, this reads the
     * result. Each vent's tick goes to {@code each} (its starts and ends); the main vent's is returned.
     */
    public EruptionDriver.Tick step(long ticks, BiConsumer<String, EruptionDriver.Tick> each) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        names.add(core.plumbing.mainVent);
        for (ConduitState c : core.plumbing.conduits()) names.add(c.vent);
        names.addAll(vents.keySet());
        EruptionDriver.Tick main = null;
        for (String vent : names) {
            EruptionDriver.Tick tick = core.plumbing.poll(vent).tick();
            ConduitState c = core.plumbing.conduit(vent);
            boolean erupting = c != null && c.system.erupting;
            if (erupting || vents.containsKey(vent)) {
                VentLava v = vents.computeIfAbsent(vent, k -> new VentLava());
                v.out = tick.vent();
                v.magma = magma(vent);
                v.erupting = erupting;
            }
            if (vent.equals(core.plumbing.mainVent)) main = tick;
            each.accept(vent, tick);
        }
        alert = main.alert();
        return main;
    }

    /** {@link #step(long, BiConsumer)}, for the main vent's tick only. */
    public EruptionDriver.Tick step(long ticks) {
        return step(ticks, (vent, tick) -> {});
    }

    /**
     * Feeds each vent's lava field what the vent erupts (lava and dome alike, at the magma's
     * temperature, with its crystals and the vent's vesicles): a fissure a dike opened at each segment's columns by its share of the flow, a
     * vent a user drew along its line. The fields themselves are stepped by the lava engine of
     * the dimension's runtime, on the world's clock: lava already out goes on flowing and cooling
     * while the magma system is paused, and a vent column that is not loaded keeps what erupts at it
     * until it is.
     */
    public void stepLava(long ticks) {
        for (Iterator<Map.Entry<String, VentLava>> it = vents.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, VentLava> e = it.next();
            VentLava v = e.getValue();
            WorldVolcano.Vent vent = core.vent(e.getKey());
            if (vent == null) {
                // removed by a user with its lava field, or retired: a retired vent's field stays, and erupts no more
                LavaField left = core.lava(e.getKey());
                if (left != null && v.magma != null) for (long c : v.columns) left.source((int) (c >> 32), (int) c, 0, v.magma, v.out.porosity);
                it.remove();
                continue;
            }
            LavaField lava = lava(vent);
            if (!lava.scale.equals(scale())) continue; // re-scaled: the old field only writes the rock it still owes closed columns
            double supply = enabled() && v.erupting ? v.out.lavaM3PerS() + v.out.domeM3PerS() : 0;
            ConduitState conduit = core.plumbing.conduit(vent.name());
            List<ConduitState.Source> segments = conduit == null ? List.of() : conduit.sources(scale().horizontalMetresPerBlock());
            long[] columns;
            double[] shares;
            if (supply <= 0) {
                columns = new long[0];
                shares = new double[0];
            } else if (!segments.isEmpty()) {
                // a fissure: each segment feeds its own columns with its share of the flow
                columns = new long[segments.size()];
                shares = new double[segments.size()];
                for (int i = 0; i < columns.length; i++) {
                    columns[i] = pack(segments.get(i).x(), segments.get(i).z());
                    shares[i] = segments.get(i).share();
                }
            } else {
                columns = columns(vent);
                shares = new double[columns.length];
                java.util.Arrays.fill(shares, 1.0 / columns.length);
            }
            Magma magma = v.magma != null ? v.magma : magma(vent.name());
            // the columns it no longer erupts at stop first; this is also the one call that ends a supply
            for (long c : v.columns) if (!contains(columns, c)) lava.source((int) (c >> 32), (int) c, 0, magma, v.out.porosity);
            for (int i = 0; i < columns.length; i++) lava.source((int) (columns[i] >> 32), (int) columns[i], supply * shares[i], magma, v.out.porosity);
            v.columns = columns;
            if (supply <= 0 && !v.erupting) it.remove();
        }
    }

    /** The columns a vent erupts at: its own, or up to {@link #MAX_SOURCES} along a fissure (direction (sin a, cos a)). */
    private static long[] columns(WorldVolcano.Vent vent) {
        if (!vent.shape().equals("fissure") || vent.length() <= 1) return new long[] {pack(vent.x(), vent.z())};
        int n = Math.min(MAX_SOURCES, vent.length());
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        for (int i = 0; i < n; i++) {
            double along = (n == 1 ? 0 : (double) i / (n - 1) - 0.5) * vent.length();
            set.add(pack(vent.x() + (int) Math.round(Math.sin(vent.angleRad()) * along), vent.z() + (int) Math.round(Math.cos(vent.angleRad()) * along)));
        }
        long[] out = new long[set.size()];
        int i = 0;
        for (long c : set) out[i++] = c;
        return out;
    }

    private static long pack(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static boolean contains(long[] list, long value) {
        for (long v : list) if (v == value) return true;
        return false;
    }
}
