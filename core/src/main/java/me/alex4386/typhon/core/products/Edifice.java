package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.AgedListener;
import me.alex4386.typhon.core.plumbing.AgedProducts;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.products.pdc.Pdc;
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
 * <li>its density currents through the dense-layer phases ({@link Pdc#aged}), over the ground and the deposits before them.
 * </ul>
 *
 * <p>Books: handed = bombs handed + ash handed + lava handed + density currents handed + ash without a column (and collapse
 * with nothing to run it: no weighed column or no density currents in the world); lava handed + clots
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
     * (Huppert 1982, J. Fluid Mech. 121, 43–58, eq. 3.6; silicone oil into air gave 0.69). Lava on flat ground, where
     * the cooling-limited length of {@link Forecast#lavaLengthM} is 0, spreads this far while it erupts. The same value
     * comes out of {@link #FLUX_SHAPE}'s volume integral, (2π ∫ zψ dz)^{−3/8}.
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
    private Pdc pdc;
    private final ArrayDeque<Shield> shields = new ArrayDeque<>();
    /** The last eruption built per volcano: where the clots of its bombs that coalesce go, as its lava. */
    private final java.util.LinkedHashMap<Long, Lava> last = new java.util.LinkedHashMap<>();

    private record Lava(int x, int z, double mpb, double density, double viscosityPaS, double durationS, double sinSlope, double widthM, double silica) {}

    /**
     * Books since this was made (kg): handed over; of that the bombs, ash, lava, density currents (their solids), and ash or collapse with nothing to release it;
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

    /** The dense density currents the records' collapse runs through (P11c); null: none. */
    public void pdc(Pdc pdc) {
        this.pdc = pdc;
    }

    /** Whether a volcano's next eruption may be built: its bombs, ash, density currents and lava of the last one are all handed on. */
    @Override
    public boolean ready(long uid) {
        return (bombs == null || bombs.idle(uid, VENT)) && (tephra == null || tephra.idle(uid, VENT)) && (pdc == null || pdc.idle(uid, VENT))
                && !laying(uid);
    }

    /** Whether a shield of a volcano is still queued or being laid. */
    private boolean laying(long uid) {
        for (Shield s : shields) if (s.uid == uid) return true;
        return false;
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
        Lava lava = new Lava(e.x(), e.z(), scale.metresPerBlock(), density, LavaRheology.viscosityPaS(p.magmaC, e.silicaWt(), e.crystalFraction()), duration,
                world.sinSlope(e.x(), e.z()), 2 * Math.max(p.radiusM, 0.01), e.silicaWt());
        last.put(uid, lava);
        if (e.lavaKg() > 0) {
            lavaKg += e.lavaKg();
            lay(uid, lava, e.lavaKg());
        }
        if (e.pdcKg() > 0) {
            if (p.pdc != null && pdc != null) {
                pdc.aged(uid, VENT, e.x(), e.y(), e.z(), scale, duration, e.pdcKg(), p.pdc);
                pdcKg += e.pdcKg();
            } else {
                noColumnKg += e.pdcKg();
            }
        }
    }

    /** Lays {@code kg} of an eruption's lava as a shield: as far as it runs on the slope, or spreads on flat ground while it erupts. */
    private void lay(long uid, Lava l, double kg) {
        double volume = kg / l.density, flux = volume / l.durationS;
        double length = Forecast.lavaLengthM(flux, l.viscosityPaS, l.density, l.sinSlope, l.widthM);
        double spread = spreadRadiusM(flux, l.viscosityPaS, l.density, l.durationS);
        double radius = Math.max(Math.max(length == length ? length : 0, spread), l.mpb / 2);
        shields.addLast(new Shield(uid, l.x, l.z, l.mpb, radius, kg, volume, l.silica));
    }

    /** Clots that coalesced while a volcano's shield was being laid: laid as one shield once it is done (kg). */
    private final java.util.LinkedHashMap<Long, Double> clotsOwed = new java.util.LinkedHashMap<>();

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
     * The shield's profile at a distance r from the vent (relative thickness): the similarity shape ψ(r/R) of an
     * axisymmetric viscous current fed at a constant flux (Huppert 1982, eq. 2.25 with α = 1, Fig. 4), out to the radius
     * R the lava reached. It is thickest at the vent, where it is fed. Many eruptions of different reach stack into a
     * shield (flag: flows go down the steepest slope, not evenly round the vent).
     */
    static double profile(double r, double radius) {
        return FLUX_SHAPE.psi(r / radius);
    }

    /** Huppert's constant-flux shape, integrated once. */
    static final FluxShape FLUX_SHAPE = new FluxShape(1024);

    /**
     * The similarity shape ψ(z), z = r/R, of an axisymmetric viscous gravity current fed at a constant flux (Huppert
     * 1982, eq. 2.25 with α = 1). Lubrication flow, ∂h/∂t = (g/3ν) r⁻¹ ∂/∂r (r h³ ∂h/∂r), with h steady at a fixed z
     * and R ∝ t^{1/2}, gives (z ψ³ ψ′)′ + ½ z² ψ′ = 0 with ψ(1) = 0. Integrated from the front with no flux there:
     * z ψ³ ψ′ = −½ z² ψ − M, M(z) = ∫_z^1 s ψ ds. The ODE has no closed form; it is solved here in w = ψ⁴, from the
     * front's first term ψ = (3(1 − z)/2)^{1/3} (Huppert's eq. 2.27), inward by RK4 on a grid of z. The factor ½ only
     * scales ψ, and the shield is normalised to its mass. Near the vent, where the lava is fed, ψ⁴ grows as −4M ln z.
     */
    static final class FluxShape {
        private final double[] w;
        /** 2π M(0) = 2π ∫_0^1 z ψ dz: the volume integral that fixes the front's constant, (2π M(0))^{−3/8}. */
        final double volume;
        private final double massNearVent;

        FluxShape(int n) {
            w = new double[n + 1];
            double[] m = new double[n + 1];
            double start = 1e-6, z = 1 - start;
            double wz = Math.pow(1.5 * start, 4.0 / 3), mz = 0.75 * Math.cbrt(1.5) * Math.pow(start, 4.0 / 3);
            for (int i = n - 1; i >= 1; i--) {
                int sub = 16;
                double h = ((double) i / n - z) / sub;
                for (int k = 0; k < sub; k++) {
                    double w1 = dw(z, wz, mz), m1 = dm(z, wz);
                    double w2 = dw(z + h / 2, wz + h / 2 * w1, mz + h / 2 * m1), m2 = dm(z + h / 2, wz + h / 2 * w1);
                    double w3 = dw(z + h / 2, wz + h / 2 * w2, mz + h / 2 * m2), m3 = dm(z + h / 2, wz + h / 2 * w2);
                    double w4 = dw(z + h, wz + h * w3, mz + h * m3), m4 = dm(z + h, wz + h * w3);
                    wz += h / 6 * (w1 + 2 * w2 + 2 * w3 + w4);
                    mz += h / 6 * (m1 + 2 * m2 + 2 * m3 + m4);
                    z += h;
                }
                w[i] = wz;
                m[i] = mz;
            }
            // inside the first grid point the flux term rules: ψ⁴ = w₁ + 4 M₁ ln(z₁/z), and ∫ zψ dz there is a small rest
            massNearVent = m[1];
            double inner = 0, z1 = 1.0 / n;
            for (int k = 0; k < 64; k++) {
                double zk = (k + 0.5) / 64 * z1;
                inner += zk * Math.sqrt(Math.sqrt(w[1] + 4 * m[1] * Math.log(z1 / zk))) * z1 / 64;
            }
            volume = 2 * Math.PI * (m[1] + inner);
        }

        private static double dw(double z, double w, double m) {
            return -2 * (z * Math.sqrt(Math.sqrt(Math.max(w, 0))) + 2 * m / z);
        }

        private static double dm(double z, double w) {
            return -z * Math.sqrt(Math.sqrt(Math.max(w, 0)));
        }

        /** ψ at z = r/R: 0 at and beyond the front; at the vent itself, the value a millionth of R out. */
        double psi(double z) {
            if (!(z < 1)) return 0;
            int n = w.length - 1;
            double x = z * n;
            if (x >= n - 1) {
                // the last cell: the front's first term, joined to the grid's last point
                double edge = Math.sqrt(Math.sqrt(w[n - 1]));
                return edge * Math.cbrt((1 - z) * n);
            }
            if (x >= 1) {
                int i = (int) x;
                double f = x - i;
                return Math.sqrt(Math.sqrt(w[i] + (w[i + 1] - w[i]) * f));
            }
            double zz = Math.max(z, 1e-6), z1 = 1.0 / n;
            return Math.sqrt(Math.sqrt(w[1] + 4 * massNearVent * Math.log(z1 / zz)));
        }
    }

    /** Lava still to be laid on the raster (kg): in shields and clots waiting for their volcano's shield. */
    public double layingKg() {
        double sum = 0;
        for (Shield s : shields) sum += s.kg - s.laidKg;
        for (double kg : clotsOwed.values()) sum += kg;
        return sum;
    }

    /** Shields still being laid, and volcanoes with clots waiting for theirs. */
    public int shields() {
        return shields.size() + clotsOwed.size();
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        // the bombs' clots that coalesced join their eruption's lava
        // (they are added to the volcano's queued shield while it has not begun laying mass, or else wait for it: one shield
        // per volcano at a time, however often clots coalesce)
        if (bombs != null) {
            for (var en : last.entrySet()) {
                long uid = en.getKey();
                double kg = bombs.takeCoalesced(uid, VENT);
                if (kg > 0) {
                    clotsKg += kg;
                    clotsOwed.merge(uid, kg, Double::sum);
                }
                Double owed = clotsOwed.get(uid);
                if (owed == null) continue;
                Shield open = null;
                for (Shield sh : shields) if (sh.uid == uid) open = sh;
                if (open != null && open.pass == 0) {
                    open.add(owed, owed / en.getValue().density);
                    clotsOwed.remove(uid);
                } else if (open == null) {
                    lay(uid, en.getValue(), owed);
                    clotsOwed.remove(uid);
                }
                budget.work(1);
            }
        }
        while (!shields.isEmpty() && !budget.spent()) {
            Shield s = shields.peekFirst();
            if (!s.lay(budget)) break;
            shields.pollFirst();
        }
    }

    /**
     * One eruption's lava, laid on the raster's chunks in two passes within the budget: the sum of the shares, then the
     * mass, each chunk's share worked out again. Nothing is held per chunk: a shield costs the same memory however wide.
     */
    private final class Shield {
        final long uid;
        final int x, z, cx0, cz0, side;
        final double mpb, radius, silica;
        double kg, m3;
        double sum, laidKg, laidM3;
        int cursor, pass, lastIndex;
        /** Narrower than the sub-samples: all of it in the vent's chunk. */
        boolean point;

        Shield(long uid, int x, int z, double mpb, double radius, double kg, double m3, double silica) {
            this.uid = uid;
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
        }

        /** More lava of the same eruption, before any is laid. */
        void add(double moreKg, double moreM3) {
            kg += moreKg;
            m3 += moreM3;
        }

        /** The profile summed over a chunk's sub-samples: its unnormalised share. */
        double share(int i) {
            if (point) return i == (Math.floorDiv(z, 16) - cz0) * side + Math.floorDiv(x, 16) - cx0 ? 1 : 0;
            int cx = cx0 + i % side, cz = cz0 + i / side;
            double share = 0;
            for (int b = 0; b < SUB; b++) {
                for (int a = 0; a < SUB; a++) {
                    double sx = (cx << 4) + (a + 0.5) * 16.0 / SUB, sz = (cz << 4) + (b + 0.5) * 16.0 / SUB;
                    share += profile(Math.hypot(sx - (x + 0.5), sz - (z + 0.5)) * mpb, radius);
                }
            }
            return share;
        }

        /** True when all its lava is on the raster. */
        boolean lay(StepBudget budget) {
            int n = side * side;
            if (pass == 0) {
                while (cursor < n) {
                    if (budget.spent()) return false;
                    int i = cursor++;
                    double share = share(i);
                    if (share != 0) lastIndex = i;
                    sum += share;
                    budget.work(SUB * SUB / 4);
                }
                if (!(sum > 0)) {
                    point = true;
                    sum = 1;
                    lastIndex = (Math.floorDiv(z, 16) - cz0) * side + Math.floorDiv(x, 16) - cx0;
                }
                pass = 1;
                cursor = 0;
            }
            while (cursor < n) {
                if (budget.spent()) return false;
                int i = cursor;
                double w = share(i);
                budget.work(SUB * SUB / 4);
                if (w == 0) {
                    cursor++;
                    continue;
                }
                int cx = cx0 + i % side, cz = cz0 + i / side;
                int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
                if (!ground.ready(tx, tz)) return false; // its region is being read
                double share = w / sum;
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
