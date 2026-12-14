package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.AgedListener;
import me.alex4386.typhon.core.plumbing.AgedProducts;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.ArrayDeque;

/**
 * The edifice of eruptions that ran inside sprints (products plan P8): Gaia's pre-aged sites, campaigns and
 * {@code through} sprints build their volcano from the eruption record. Each recorded eruption goes through
 * the same kernels as a live one, one at a time per volcano so that none merges with another:
 * <ul>
 * <li>its bombs through the bomb field's patterns ({@link BombField#aged}), not drawn and hitting nothing;
 * <li>its column's ash through the tephra phases ({@link Tephra#aged}), onto the ash raster;
 * <li>its lava as a shield on the ash raster's lava channels ({@link Shield}), booked when its chunks open
 * ({@link AshDeposits}), so unloaded land costs nothing until it loads;
 * <li>its density currents are booked as unbuilt: no PDC model exists yet (P11 builds them from the record).
 * </ul>
 *
 * <p>Books: handed = bombs handed + ash handed + lava handed + density currents unbuilt + ash without a column; lava handed + clots
 * that coalesced = on the raster + in shields still being laid. Bombs whose clots pile up faster than they freeze through
 * coalesce into lava ({@link BombField#takeCoalesced}): they join the lava of their eruption. Used on the world's thread only.
 */
public final class Edifice implements AgedListener, ProductsEngine.Phase {
    /** What the edifice reads of the world. */
    public interface World {
        double clockS();

        /** The air over a vent block now. */
        Column.Air air(int x, int ventY, int z);

        /** Air temperature over a column (°C): what the aged deposits have cooled to. */
        double airC(int x, int z);

        /** Sine of the steepest descent at a column on the ground as the terrain has it; 0 where nothing is known. */
        double sinSlope(int x, int z);
    }

    /** The vent name aged products are thrown from: one per volcano, so that its eruptions go one at a time. */
    public static final String VENT = "aged";
    /**
     * Front of an axisymmetric viscous gravity current fed at a constant flux Q: r = 0.715 (g Q³ / 3ν)^{1/8} t^{1/2}
     * (Huppert 1982, J. Fluid Mech. 121, 43–58; flagged verify: full text not read). Lava on flat ground, where the
     * cooling-limited length of {@link Forecast#lavaLengthM} is 0, spreads this far while it erupts.
     */
    public static final double HUPPERT_FLUX = 0.715;
    /**
     * Sub-samples per chunk side a shield is integrated with (a numerical resolution, flagged): each chunk's share
     * is the profile summed at 4 × 4 points, and the shares are normalised so that the raster holds the lava's mass.
     */
    static final int SUB = 4;

    private final AshGround ground;
    private final BombField bombs;
    private final Tephra tephra;
    private final World world;
    private AshDeposits deposits;
    private final ArrayDeque<Shield> shields = new ArrayDeque<>();
    /** The last eruption built per volcano: where the clots of its bombs that coalesce go, as its lava. */
    private final java.util.LinkedHashMap<Long, Lava> last = new java.util.LinkedHashMap<>();

    private record Lava(int x, int z, double mpb, double density, double viscosityPaS, double durationS, double sinSlope, double widthM, double silica) {}

    /**
     * Books since this was made (kg): handed over; of that the bombs, ash, lava, density currents, and ash with no column to release it;
     * and the clots of the bombs that coalesced into lava (part of the bombs, laid as lava).
     */
    public double handedKg, bombKg, ashKg, lavaKg, pdcKg, noColumnKg, clotsKg;
    /** Lava laid on the raster (kg, and dense m³); eruptions built. */
    public double lavaLaidKg, lavaLaidM3;
    public long built;

    public Edifice(AshGround ground, BombField bombs, Tephra tephra, World world) {
        this.ground = ground;
        this.bombs = bombs;
        this.tephra = tephra;
        this.world = world;
    }

    /** The deposits that book the raster: told which tiles took lava. */
    public void deposits(AshDeposits deposits) {
        this.deposits = deposits;
    }

    @Override
    public boolean ready(long uid) {
        return (bombs == null || bombs.idle(uid, VENT)) && (tephra == null || tephra.idle(uid, VENT));
    }

    @Override
    public void build(long uid, AgedProducts p, GeoScale scale, SettingsLayer settings) {
        Plumbing.AgedEruption e = p.eruption;
        double duration = e.durationS() > 0 ? e.durationS() : 1;
        Column.Air air = world.air(e.x(), e.y(), e.z());
        handedKg += e.massKg();
        built++;
        if (e.bombKg() > 0) {
            if (bombs != null) {
                bombs.aged(uid, VENT, e.x(), e.y() + 1, e.z(), e.silicaWt(), world.airC(e.x(), e.z()), p.launch, p.radiusM, p.sourceRadiusM,
                        p.fallShare, air, duration, scale, settings);
            }
            bombKg += e.bombKg();
        }
        if (e.ashKg() > 0) {
            if (p.tephra != null && tephra != null) {
                tephra.aged(uid, VENT, e.x(), e.z(), scale.metresPerBlock(), duration, e.ashKg(), p.tephra, air);
                ashKg += e.ashKg();
            } else {
                noColumnKg += e.ashKg();
            }
        }
        double density = p.magmaDensityKgPerM3 > 0 ? p.magmaDensityKgPerM3 : p.launch.magmaDensityKgPerM3;
        Lava lava = new Lava(e.x(), e.z(), scale.metresPerBlock(), density, LavaRheology.viscosityPaS(p.magmaC, e.silicaWt()), duration,
                world.sinSlope(e.x(), e.z()), 2 * Math.max(p.radiusM, 0.01), e.silicaWt());
        last.put(uid, lava);
        if (e.lavaKg() > 0) {
            lavaKg += e.lavaKg();
            lay(lava, e.lavaKg());
        }
        pdcKg += e.pdcKg();
    }

    /** Lays {@code kg} of an eruption's lava as a shield: as far as it runs on the slope, or spreads on flat ground while it erupts. */
    private void lay(Lava l, double kg) {
        double volume = kg / l.density, flux = volume / l.durationS;
        double length = Forecast.lavaLengthM(flux, l.viscosityPaS, l.density, l.sinSlope, l.widthM);
        double spread = spreadRadiusM(flux, l.viscosityPaS, l.density, l.durationS);
        double radius = Math.max(Math.max(length == length ? length : 0, spread), l.mpb / 2);
        shields.addLast(new Shield(l.x, l.z, l.mpb, radius, kg, volume, l.silica));
    }

    /**
     * How far lava erupted at {@code fluxM3PerS} for {@code durationS} spreads on flat ground (m): the front of an
     * axisymmetric viscous gravity current at constant flux ({@link #HUPPERT_FLUX}), ν = η / ρ.
     */
    public static double spreadRadiusM(double fluxM3PerS, double viscosityPaS, double densityKgPerM3, double durationS) {
        if (!(fluxM3PerS > 0) || !(viscosityPaS > 0) || !(durationS > 0)) return 0;
        double nu = viscosityPaS / densityKgPerM3;
        return HUPPERT_FLUX * Math.pow(Magma.GRAVITY * fluxM3PerS * fluxM3PerS * fluxM3PerS / (3 * nu), 0.125) * Math.sqrt(durationS);
    }

    /**
     * The shield's profile at a distance r from the vent (relative thickness): the similarity shape of an axisymmetric
     * viscous current, (1 − r²/R²)^{1/3} (Huppert 1982, flagged verify), out to the radius R the lava reached. Many
     * eruptions of different reach stack into a shield (flag: flows go down the steepest slope, not evenly round the vent).
     */
    static double profile(double r, double radius) {
        double u = r / radius;
        return u >= 1 ? 0 : Math.cbrt(1 - u * u);
    }

    /** Lava still to be laid on the raster (kg). */
    public double layingKg() {
        double sum = 0;
        for (Shield s : shields) sum += s.kg - s.laidKg;
        return sum;
    }

    /** Shields still being laid. */
    public int shields() {
        return shields.size();
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        // the bombs' clots that coalesced join their eruption's lava
        if (bombs != null) {
            for (var en : last.entrySet()) {
                double kg = bombs.takeCoalesced(en.getKey(), VENT);
                if (!(kg > 0)) continue;
                clotsKg += kg;
                lay(en.getValue(), kg);
                budget.work(1);
            }
        }
        while (!shields.isEmpty() && !budget.spent()) {
            Shield s = shields.peekFirst();
            if (!s.lay(budget)) break;
            shields.pollFirst();
        }
    }

    /** One eruption's lava, laid on the raster's chunks in two passes within the budget: the shares, then the mass. */
    private final class Shield {
        final int x, z, cx0, cz0, side;
        final double mpb, radius, kg, m3, silica;
        final double[] w;
        double sum, laidKg, laidM3;
        int cursor, pass, lastIndex;

        Shield(int x, int z, double mpb, double radius, double kg, double m3, double silica) {
            this.x = x;
            this.z = z;
            this.mpb = mpb;
            this.radius = radius;
            this.kg = kg;
            this.m3 = m3;
            this.silica = silica;
            double blocks = radius / mpb;
            cx0 = Math.floorDiv((int) Math.floor(x + 0.5 - blocks), 16);
            cz0 = Math.floorDiv((int) Math.floor(z + 0.5 - blocks), 16);
            int cx1 = Math.floorDiv((int) Math.ceil(x + 0.5 + blocks), 16), cz1 = Math.floorDiv((int) Math.ceil(z + 0.5 + blocks), 16);
            side = Math.max(cx1 - cx0, cz1 - cz0) + 1;
            w = new double[side * side];
        }

        /** True when all its lava is on the raster. */
        boolean lay(StepBudget budget) {
            int n = side * side;
            if (pass == 0) {
                while (cursor < n) {
                    if (budget.spent()) return false;
                    int i = cursor++;
                    int cx = cx0 + i % side, cz = cz0 + i / side;
                    double share = 0;
                    for (int b = 0; b < SUB; b++) {
                        for (int a = 0; a < SUB; a++) {
                            double sx = (cx << 4) + (a + 0.5) * 16.0 / SUB, sz = (cz << 4) + (b + 0.5) * 16.0 / SUB;
                            share += profile(Math.hypot(sx - (x + 0.5), sz - (z + 0.5)) * mpb, radius);
                        }
                    }
                    w[i] = share;
                    sum += share;
                    budget.work(SUB * SUB / 4);
                }
                if (!(sum > 0)) {
                    // narrower than the sub-samples: all of it in the vent's chunk
                    java.util.Arrays.fill(w, 0);
                    w[(Math.floorDiv(z, 16) - cz0) * side + Math.floorDiv(x, 16) - cx0] = sum = 1;
                }
                for (int k = 0; k < n; k++) if (w[k] != 0) lastIndex = k;
                pass = 1;
                cursor = 0;
            }
            while (cursor < n) {
                if (budget.spent()) return false;
                int i = cursor;
                if (w[i] == 0) {
                    cursor++;
                    continue;
                }
                int cx = cx0 + i % side, cz = cz0 + i / side;
                int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
                if (!ground.ready(tx, tz)) return false; // its region is being read
                double share = w[i] / sum;
                // the last share takes what rounding left, so the raster holds exactly the lava's mass
                boolean last = i == lastIndex;
                double mk = last ? kg - laidKg : kg * share, mv = last ? m3 - laidM3 : m3 * share;
                double[] cells = ground.tileForWrite(tx, tz).cells(AshGround.CHANNELS);
                int c = AshGround.cellOfChunk(cx, cz);
                cells[AshGround.BOOK_LAVA_MASS * AshRaster.CELLS + c] += mk;
                cells[AshGround.BOOK_LAVA_VOLUME * AshRaster.CELLS + c] += mv;
                cells[AshGround.BOOK_LAVA_SILICA * AshRaster.CELLS + c] += mk * silica;
                laidKg += mk;
                laidM3 += mv;
                lavaLaidKg += mk;
                lavaLaidM3 += mv;
                cursor++;
                if (deposits != null) deposits.landed(tx, tz);
                budget.work(4);
            }
            return true;
        }
    }
}
