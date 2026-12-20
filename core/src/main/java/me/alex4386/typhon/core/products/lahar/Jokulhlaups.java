package me.alex4386.typhon.core.products.lahar;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.IceCover;
import me.alex4386.typhon.core.plumbing.SubglacialVault;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.function.Consumer;

/**
 * Where the meltwater of subglacial vaults goes (products plan P26e): it stays in the closed low of Shreve's potential
 * that holds the vent, and floods out when the seal floats ({@link Jokulhlaup}). Also after the eruption has ended: a
 * vault told once ({@link #vault}) is followed until its water is gone.
 *
 * <ul>
 *   <li>The lake's shape: a grid of {@link #GRID} cells of {@link LaharLayer#BLOCKS_PER_CELL} blocks around the vent, each
 *       cell read at its middle column: the floor, and the snow and ice from it down ({@link World#frozen}). Read on the
 *       world's thread in budgeted pieces, the priority-flood on a worker ({@link Solvers}). A cell whose floor is not read
 *       yet is taken as a way out of the grid (flag: no lake is made up where the ground is not known). Read again every
 *       {@link #GEOMETRY_S} while the vault holds water and does not flood (flag), as its cauldron sinks.
 *   <li>Until the shape is known, the vault keeps its water.
 *   <li>Each step: the vault's water is the lake's; what came in since (melt less steam) is its inflow; a flood takes its
 *       discharge out. Where the seal has no snow or ice over it the lake is held by the ground, not by ice: what rises
 *       above its spill level runs over at once.
 *   <li>What leaves goes to the lahars at the margin cell ({@link Jokulhlaup.Basin#margin}) as meltwater
 *       ({@link Lahars.Melt}), in pieces of {@link #CHUNK_S}, handed over every {@link Lahars#SPELL_S} of flood and when it
 *       ends: each hand-over is a lahar of its own (flag).
 * </ul>
 *
 * Not saved: the lakes' shapes are read again and a vault is followed again once its conduit steps (flag: a vault whose
 * eruption ended before the world closed keeps its water). The vault saves the flood's discharge. Used on the world's thread.
 */
public final class Jokulhlaups {
    /** What the floods read of the world. */
    public interface World {
        double clockS();

        /** The floor block of a column; {@link HostWorld#UNKNOWN} where not read yet (it is asked for). */
        int floorY(int x, int z);

        /** The snow and ice from a column's floor down ({@link IceCover#frozen}). */
        int frozen(int x, int z);
    }

    /** Cells a lake's grid has on a side (a work bound, flag): 512 blocks. */
    public static final int GRID = 128;
    /** A lake's shape is read again this often while it holds water and is not flooding (s; flag). */
    public static final double GEOMETRY_S = 3600;
    /** The flood is handed on in pieces this long (s; numerical). */
    public static final double CHUNK_S = 60;

    /** A vault followed: where, its lake once known, and the water on its way to the lahars. */
    static final class Site {
        final int x, z;
        SubglacialVault vault;
        GeoScale scale;
        Jokulhlaup.Basin basin;
        Jokulhlaup.Lake lake;
        int originX, originZ;
        double lastS = Double.NaN, lastWaterKg, geometryS = Double.NaN, toldS;
        final DoubleArrayList from = new DoubleArrayList(), to = new DoubleArrayList(), m3 = new DoubleArrayList();
        int marginX, marginZ;

        Site(int x, int z) {
            this.x = x;
            this.z = z;
        }
    }

    private final Solvers solvers;
    private final World world;
    private Consumer<Lahars.Melt> out = m -> {};
    private Consumer<Flood> events = e -> {};
    private final Long2ObjectLinkedOpenHashMap<Site> sites = new Long2ObjectLinkedOpenHashMap<>();
    /** The site whose shape is being read or computed. */
    private Site asking;

    /** Floods started and ended (sealed again, lake emptied), water drained (m³), handed to the lahars (m³), run over a rock seal (m³). */
    public long floods, sealed, emptied, shapes;
    public double drainedM3, handedM3, spilledM3;

    public Jokulhlaups(Solvers solvers, World world) {
        this.solvers = solvers;
        this.world = world;
    }

    /**
     * A flood began under the ice (products event, P26f): the seal of the vault at the vent (x, z) floated at
     * {@code startS} with {@code lakeM3} of water in its lake; the water comes out at the margin cell's corner.
     */
    public record Flood(int x, int z, double startS, double lakeM3, int marginX, int marginZ) {}

    /** Where a flood's start is told. */
    public void events(Consumer<Flood> events) {
        this.events = events == null ? e -> {} : events;
    }

    /** Where the water that drained goes: the lahars' meltwater. */
    public void lahars(Consumer<Lahars.Melt> out) {
        this.out = out == null ? m -> {} : out;
    }

    /** A vent's vault, told at each step of its conduit. */
    public void vault(int ventX, int ventZ, SubglacialVault vault, GeoScale scale) {
        if (vault == null || scale == null) return;
        long key = Keys.column(ventX, ventZ);
        Site s = sites.get(key);
        if (s == null) sites.put(key, s = new Site(ventX, ventZ));
        if (s.vault != vault) {
            s.vault = vault;
            s.lastS = Double.NaN;
        }
        s.scale = scale;
        s.toldS = world.clockS();
    }

    /** Vaults followed. */
    public int sites() {
        return sites.size();
    }

    /** The lake of the vault at a vent, once its shape is known (tests and inspect). */
    public Jokulhlaup.Lake lake(int ventX, int ventZ) {
        Site s = sites.get(Keys.column(ventX, ventZ));
        return s == null ? null : s.lake;
    }

    /** The shape of the lake at a vent, once known (tests and inspect). */
    public Jokulhlaup.Basin basin(int ventX, int ventZ) {
        Site s = sites.get(Keys.column(ventX, ventZ));
        return s == null ? null : s.basin;
    }

    /**
     * What the inspect tool shows of the vault nearest a column within its lake's grid (products P26f): the vent, the water
     * in the vault (m³), the effective pressure at the seal (Pa; NaN until the lake's shape is known, or where the ground
     * holds it), and the flood's discharge (m³/s).
     */
    public record Seen(int ventX, int ventZ, double waterM3, double sealPa, double floodM3PerS) {}

    /** The vault nearest a column within half a lake's grid of it, or null. */
    public Seen near(int x, int z) {
        Site best = null;
        long bestD = Long.MAX_VALUE, reach = (long) GRID * LaharLayer.BLOCKS_PER_CELL / 2;
        for (Site s : sites.values()) {
            long dx = s.x - x, dz = s.z - z, d = dx * dx + dz * dz;
            if (d <= reach * reach && d < bestD) {
                bestD = d;
                best = s;
            }
        }
        if (best == null || best.vault == null) return null;
        Jokulhlaup.Lake lake = best.lake;
        double n = lake != null && best.basin != null && best.basin.sealIceKgPerM2() > 0 ? lake.effectivePa() : Double.NaN;
        return new Seen(best.x, best.z, best.vault.waterKg / Jokulhlaup.WATER, n, best.vault.floodM3PerS);
    }

    /** Drains the lakes over the time since the last step, asks for their shapes, hands the floods on. */
    public void step(double clockS, StepBudget budget) {
        var it = sites.values().iterator();
        while (it.hasNext()) {
            Site s = it.next();
            SubglacialVault v = s.vault;
            budget.work(1);
            if (!(s.lastS == s.lastS)) {
                s.lastS = clockS;
                s.lastWaterKg = v.waterKg;
                if (v.floodM3PerS > 0 && s.lake != null) {
                    s.lake.flooding = true;
                    s.lake.qM3PerS = v.floodM3PerS;
                }
                continue;
            }
            double dt = clockS - s.lastS;
            boolean flooding = s.lake != null && s.lake.flooding;
            // a vault whose water is gone and whose conduit no longer tells of it is let go
            if (!(v.waterKg > 0) && !flooding && s.from.isEmpty() && asking != s && clockS - s.toldS > GEOMETRY_S) {
                it.remove();
                continue;
            }
            if (asking == null && !flooding && v.waterKg > 0 && !(clockS - s.geometryS < GEOMETRY_S)) ask(s, clockS);
            if (s.lake == null || !(dt > 0)) {
                s.lastS = clockS;
                s.lastWaterKg = v.waterKg;
                continue;
            }
            double inflow = (v.waterKg - s.lastWaterKg) / Jokulhlaup.WATER / dt;
            Jokulhlaup.Lake lake = s.lake;
            lake.volumeM3 = s.lastWaterKg / Jokulhlaup.WATER;
            double drained;
            if (s.basin.sealIceKgPerM2() > 0) {
                long f = lake.floods, se = lake.sealed, em = lake.emptied;
                double before = lake.volumeM3;
                drained = lake.step(dt, inflow);
                floods += lake.floods - f;
                if (lake.floods > f) events.accept(new Flood(s.x, s.z, clockS, before, s.marginX, s.marginZ));
                sealed += lake.sealed - se;
                emptied += lake.emptied - em;
            } else {
                // held by the ground: what rises above the spill level runs over
                lake.volumeM3 = Math.max(0, lake.volumeM3 + inflow * dt);
                drained = Math.max(0, lake.volumeM3 - lake.capacityM3());
                lake.volumeM3 -= drained;
                spilledM3 += drained;
            }
            v.waterKg = lake.volumeM3 * Jokulhlaup.WATER;
            v.drainedKg += drained * Jokulhlaup.WATER;
            v.floodM3PerS = lake.qM3PerS;
            drainedM3 += drained;
            if (drained > 0) record(s, s.lastS, clockS, drained);
            s.lastS = clockS;
            s.lastWaterKg = v.waterKg;
            if (!s.from.isEmpty() && (!lake.flooding || clockS - s.from.getDouble(0) >= Lahars.SPELL_S)) hand(s);
        }
    }

    /** Adds what drained over a span to the site's pieces. */
    private static void record(Site s, double fromS, double toS, double m3) {
        int last = s.from.size() - 1;
        if (last >= 0 && s.to.getDouble(last) >= fromS && toS - s.from.getDouble(last) <= CHUNK_S) {
            s.to.set(last, toS);
            s.m3.set(last, s.m3.getDouble(last) + m3);
            return;
        }
        s.from.add(fromS);
        s.to.add(toS);
        s.m3.add(m3);
    }

    /** Hands the pieces on to the lahars at the margin. */
    private void hand(Site s) {
        int n = s.from.size();
        int[] xs = new int[n], zs = new int[n];
        double[] w = s.m3.toDoubleArray(), f = s.from.toDoubleArray(), t = s.to.toDoubleArray();
        java.util.Arrays.fill(xs, s.marginX);
        java.util.Arrays.fill(zs, s.marginZ);
        for (double m : w) handedM3 += m;
        out.accept(new Lahars.Melt(s.scale, xs, zs, w, f, t));
        s.from.clear();
        s.to.clear();
        s.m3.clear();
    }

    // ---- the lake's shape ----

    /** What the priority-flood needs: the grid's corner, bed heights and snow and ice, cells not known, the vent's cell. */
    record Snapshot(Site site, int originX, int originZ, double cellM, double[] bedM, double[] iceKgPerM2, boolean[] unknown, int vent) {}

    private void ask(Site s, double clockS) {
        int b = LaharLayer.BLOCKS_PER_CELL, half = GRID / 2;
        int ox = Math.floorDiv(s.x, b) * b - half * b, oz = Math.floorDiv(s.z, b) * b - half * b;
        GeoScale scale = s.scale;
        double mpb = scale.metresPerBlock();
        int n = GRID * GRID;
        double[] bed = new double[n], ice = new double[n];
        boolean[] unknown = new boolean[n];
        ResumableJob<Snapshot> job = new ResumableJob<>() {
            int next;

            @Override
            public boolean step(StepBudget budget) {
                while (next < n) {
                    if (budget.spent()) return false;
                    int x = ox + (next % GRID) * b + b / 2, z = oz + (next / GRID) * b + b / 2;
                    int floor = world.floorY(x, z);
                    if (floor == HostWorld.UNKNOWN) {
                        unknown[next] = true;
                        budget.work(1);
                    } else {
                        int frozen = world.frozen(x, z);
                        int blocks = IceCover.blocks(frozen);
                        bed[next] = scale.elevationM(floor + 1 - blocks);
                        ice[next] = IceCover.kgPerM2(frozen, mpb);
                        budget.work(1 + blocks);
                    }
                    next++;
                }
                return true;
            }

            @Override
            public Snapshot result() {
                return new Snapshot(s, ox, oz, LaharLayer.cellM(scale), bed, ice, unknown, half + half * GRID);
            }
        };
        if (!solvers.submit(this, job, snap -> new Shape(snap, basin(snap)))) return;
        asking = s;
        s.geometryS = clockS;
        shapes++;
    }

    /** The shape's result: taken up in the apply share. */
    final class Shape implements ApplyQueue.Result {
        final Snapshot snapshot;
        final Jokulhlaup.Basin basin;

        Shape(Snapshot snapshot, Jokulhlaup.Basin basin) {
            this.snapshot = snapshot;
            this.basin = basin;
        }

        @Override
        public Object source() {
            return Jokulhlaups.this;
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            throw new IllegalStateException("one shape at a time");
        }

        @Override
        public boolean apply(StepBudget budget) {
            budget.work(1);
            take(snapshot, basin);
            return true;
        }
    }

    /** The priority-flood, pure (on a worker): cells not known are ways out at the lowest bed known (flag). */
    static Jokulhlaup.Basin basin(Snapshot s) {
        double low = Double.POSITIVE_INFINITY;
        for (int c = 0; c < s.bedM.length; c++) if (!s.unknown[c]) low = Math.min(low, s.bedM[c]);
        double[] bed = s.bedM.clone();
        for (int c = 0; c < bed.length; c++) if (s.unknown[c]) bed[c] = low < Double.POSITIVE_INFINITY ? low : 0;
        return Jokulhlaup.basin(GRID, GRID, s.cellM, bed, s.iceKgPerM2, s.unknown, s.vent);
    }

    /** A lake's shape come back: a new lake over it, keeping the vault's water and flood. */
    void take(Snapshot s, Jokulhlaup.Basin basin) {
        if (asking == s.site) asking = null;
        Site site = s.site;
        if (sites.get(Keys.column(site.x, site.z)) != site) return;
        site.basin = basin;
        site.originX = s.originX;
        site.originZ = s.originZ;
        int b = LaharLayer.BLOCKS_PER_CELL;
        site.marginX = s.originX + (basin.margin() % GRID) * b;
        site.marginZ = s.originZ + (basin.margin() / GRID) * b;
        Jokulhlaup.Lake lake = new Jokulhlaup.Lake(basin.hypsometry(), basin.sealHeadM(),
                Jokulhlaup.Channel.of(basin.psiPaPerM(), IceCover.ICE), site.vault.waterKg / Jokulhlaup.WATER);
        if (site.vault.floodM3PerS > 0) {
            lake.flooding = true;
            lake.qM3PerS = site.vault.floodM3PerS;
        }
        site.lake = lake;
        site.lastWaterKg = site.vault.waterKg;
    }
}
