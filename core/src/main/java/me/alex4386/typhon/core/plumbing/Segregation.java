package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;

/**
 * How a melt makes phases of its own that take metals with them: magnetite, sulfide liquid and a
 * magmatic fluid. Each works on one kg of melt and returns what left it per kg; the caller scales it.
 * Concentrations in {@link Melt} are of the melt, not of the bulk magma.
 *
 * <p>Redox is one budget. The melt's oxidising capacity per 100 g, n(Fe3+) + 8 n(S6+), is kept
 * through every step; the oxygen fugacity is whatever spreads it over iron and sulfur
 * ({@link PhaseModel#ferricRatio}, {@link PhaseModel#sulfateFraction}). So magnetite, which takes
 * Fe3+ two to one, lowers the fO2 of an oxidised melt; sulfate turns to sulfide, and sulfide may
 * saturate: the magnetite crisis of Jenner et al. (2010, J. Petrol. 51:2445) with no rule of its own.
 * Sulfate reduced to sulfide takes its eight electrons from Fe2+, which damps the drop. Left out:
 * the redox change of S leaving as SO2, and of H2 loss.
 */
public final class Segregation {
    private Segregation() {}

    /** A melt's state for the saturation steps. Concentrations of the melt (crystals excluded). */
    public static final class Melt {
        /** SiO2, dissolved H2O, total iron as FeO, MgO, dissolved S (all forms), Cl, F (wt%). */
        public double silicaWt, waterWt, feoWt, mgoWt, sulfurWt, clWt, fWt;
        /** Ni, Cr, Cu (ppm); Au, Pt + Pd (ppb). */
        public double niPpm, crPpm, cuPpm, auPpb, pgePpb;
        public double temperatureC, pressurePa, fo2Dfmq;

        public Melt() {}

        /** The melt of a magma at a pressure: the bulk metals divided by what the suspended crystals hold, the volatiles that are not gas. */
        public static Melt of(Magma m, double pressurePa) {
            Melt t = new Melt();
            double phi = Math.clamp(m.crystalFraction(), 0, 0.99), fm = 1 - phi;
            Magma.Metals x = m.metals();
            double[] gas = new double[3];
            m.exsolved(Math.max(1e5, pressurePa), gas);
            t.silicaWt = m.silicaWt();
            t.waterWt = Math.max(0, m.waterWt() - gas[0]) / fm;
            t.sulfurWt = Math.max(0, m.sulfurWt() - gas[2]) / fm;
            t.clWt = x.clWt() / fm;
            t.fWt = x.fWt() / fm;
            double mgoMelt = Partition.melt(x.mgoWt(), phi, Partition.CUMULATE_MGO);
            t.feoWt = Partition.melt(x.feoWt(), phi, Partition.CUMULATE_FEO);
            t.mgoWt = mgoMelt;
            t.niPpm = Partition.melt(x.niPpm(), phi, Partition.cumulateNiD(m.silicaWt(), mgoMelt));
            t.crPpm = Partition.melt(x.crPpm(), phi, Partition.CUMULATE_CR);
            t.cuPpm = Partition.melt(x.cuPpm(), phi, Partition.CUMULATE_CU);
            t.auPpb = Partition.melt(x.auPpb(), phi, Partition.CUMULATE_AU);
            t.pgePpb = x.pgePpb() / fm;
            t.temperatureC = m.temperatureC();
            t.pressurePa = pressurePa;
            t.fo2Dfmq = x.fo2Dfmq();
            return t;
        }

        /** Fe2+ as FeO (wt%). */
        public double ferrousFeoWt() {
            return feoWt * (1 - ferricShare(fo2Dfmq));
        }

        /** S2− (wt%). */
        public double sulfideSWt() {
            return sulfurWt * (1 - PhaseModel.sulfateFraction(fo2Dfmq));
        }

        /** S the melt holds at sulfide saturation, all forms (wt%): SCSS / (1 − S6+/ΣS) (Jugo 2009). */
        public double saturationSWt() {
            return scss(fo2Dfmq) / Math.max(1e-12, 1 - PhaseModel.sulfateFraction(fo2Dfmq));
        }

        double scss(double dfmq) {
            return PhaseModel.scssWt(temperatureC, pressurePa, silicaWt, feoWt * (1 - ferricShare(dfmq)), mgoWt, waterWt);
        }

        /** FeO · Fe2O3 (wt% each), against {@link PhaseModel#magnetiteProduct}. */
        public double magnetiteProduct() {
            return product(feoWt, fo2Dfmq);
        }
    }

    static double ferricShare(double dfmq) {
        double r = PhaseModel.ferricRatio(dfmq);
        return r / (1 + r);
    }

    private static double product(double feoTotalWt, double dfmq) {
        double ff = ferricShare(dfmq), nFe = feoTotalWt / Partition.FEO;
        return nFe * (1 - ff) * Partition.FEO * nFe * ff / 2 * Partition.FE2O3;
    }

    /** Oxidising capacity per 100 g of melt (mol of electrons below the most reduced state): n(Fe3+) + 8 n(S6+). */
    static double capacity(double nFe, double nS, double dfmq) {
        return nFe * ferricShare(dfmq) + 8 * nS * PhaseModel.sulfateFraction(dfmq);
    }

    /** The fO2 (relative to FMQ) that spreads a capacity over the iron and sulfur of a melt. */
    static double solveDfmq(double nFe, double nS, double capacity) {
        double lo = -10, hi = 10;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi), wasLo = lo, wasHi = hi;
            if (capacity(nFe, nS, mid) < capacity) lo = mid;
            else hi = mid;
            if (lo == wasLo && hi == wasHi) break; // at the resolution of a double: every further halving is this one
        }
        return 0.5 * (lo + hi);
    }

    /**
     * Ulvöspinel (Fe2TiO4) mole fraction of the Ti-magnetite a melt crystallises. The oxide's
     * Fe3+/Fe2+ is {@link Partition#SPINEL_FERRIC} times the melt's; charge balance puts Ti, with two
     * Fe2+, where Fe3+ is missing: Fe3+/Fe2+ of (1 − u) Fe3O4 + u Fe2TiO4 is 2 (1 − u) / (1 + u).
     * So an oxidised melt grows near-pure magnetite and a reduced one Ti-rich oxide that takes Fe2+,
     * the trend of Buddington &amp; Lindsley (1964).
     */
    static double ulvospinel(double dfmq) {
        double kr = Partition.SPINEL_FERRIC * PhaseModel.ferricRatio(dfmq);
        return Math.clamp((2 - kr) / (2 + kr), 0, 1);
    }

    /**
     * Ti-magnetite crystallises until FeO · Fe2O3 is at {@link PhaseModel#magnetiteProduct}, or
     * dissolves, no more than {@code leastMol} (mol per 100 g, ≤ 0), until it is. The product is
     * calibrated on melts that saturate in natural Ti-magnetite, so the ulvöspinel the oxide holds is
     * in it already: it is not diluted by (1 − u) again. A mole of oxide takes 2 (1 − u) Fe3+ and
     * 1 + u Fe2+. Updates the melt's FeO and fO2; Cr goes into it with {@link Partition#MAGNETITE_CR},
     * and only when it grows. Ti is not tracked (flagged).
     *
     * @param buffered whether the fO2 is held (an open system) rather than set by the melt's redox budget
     * @return what left per kg of melt (negative where oxide dissolved; its Cr is then the caller's)
     */
    public static MetalPhase magnetite(Melt m, double leastMol, boolean buffered) {
        return magnetite(m, leastMol, Double.NaN, buffered);
    }

    /**
     * {@link #magnetite(Melt, double, boolean)}, where the oxide that may dissolve has the ulvöspinel
     * fraction {@code leastU} (the u it grew with; NaN: the u the melt would grow now).
     */
    public static MetalPhase magnetite(Melt m, double leastMol, double leastU, boolean buffered) {
        MetalPhase out = new MetalPhase();
        double k = PhaseModel.magnetiteProduct(m.temperatureC);
        double nFe = m.feoWt / Partition.FEO, nS = m.sulfurWt / Partition.S;
        double cap = capacity(nFe, nS, m.fo2Dfmq);
        double now = m.magnetiteProduct();
        if (now <= k && !(leastMol < 0)) return out;
        double u = now <= k && leastU == leastU ? Math.clamp(leastU, 0, 1) : ulvospinel(m.fo2Dfmq);
        double lo, hi;
        if (now > k) {
            lo = 0;
            hi = Math.min(nFe / (3 - u), u < 1 ? cap / (2 * (1 - u)) : Double.MAX_VALUE);
        } else {
            lo = leastMol;
            hi = 0;
            // everything that may dissolve still leaves the melt under its product: it all dissolves
            if (productAfter(nFe, nS, cap, lo, u, buffered ? m.fo2Dfmq : Double.NaN) <= k) hi = lo;
        }
        for (int i = 0; i < 80 && hi > lo; i++) {
            double mid = 0.5 * (lo + hi), wasLo = lo, wasHi = hi;
            if (productAfter(nFe, nS, cap, mid, u, buffered ? m.fo2Dfmq : Double.NaN) > k) lo = mid;
            else hi = mid;
            if (lo == wasLo && hi == wasHi) break; // at the resolution of a double: every further halving is this one
        }
        double n = hi;
        if (n == 0) return out;
        double nFeAfter = nFe - (3 - u) * n;
        if (!buffered) m.fo2Dfmq = solveDfmq(nFeAfter, nS, cap - 2 * (1 - u) * n);
        m.feoWt = nFeAfter * Partition.FEO;
        out.massKg = n * ((1 - u) * Partition.MAGNETITE + u * Partition.ULVOSPINEL) / 100;
        out.feKg = (3 - u) * n * Partition.FE / 100;
        if (n > 0) {
            double cr = m.crPpm / (1 + Partition.MAGNETITE_CR * out.massKg);
            out.crKg = (m.crPpm - cr) * 1e-6;
            m.crPpm = cr;
        }
        out.silicateKg = 1;
        out.formedCKg = out.massKg * m.temperatureC;
        return out;
    }

    /** FeO · Fe2O3 after {@code n} mol of oxide left; at the fO2 the budget gives, or at {@code heldDfmq} where that is a number. */
    private static double productAfter(double nFe, double nS, double capacity, double n, double u, double heldDfmq) {
        double nFeAfter = nFe - (3 - u) * n;
        if (!(nFeAfter > 0)) return 0;
        return product(nFeAfter * Partition.FEO, heldDfmq == heldDfmq ? heldDfmq : solveDfmq(nFeAfter, nS, capacity - 2 * (1 - u) * n));
    }

    /**
     * Sulfide liquid separates while the melt's S2− is above the SCSS. It takes Ni, Cu, Au and Pt + Pd
     * by their D at the R factor of this batch, C_sul = D C₀ R / (R + D) with R = 1 / x (the mass
     * form of Campbell &amp; Naldrett 1979), and Fe as FeS. Updates the melt, fO2 included.
     *
     * @param buffered whether the fO2 is held (an open system) rather than set by the melt's redox budget
     * @return what left per kg of melt; empty where the melt is not saturated
     */
    public static MetalPhase sulfide(Melt m, boolean buffered) {
        MetalPhase out = new MetalPhase();
        if (!(m.sulfurWt > m.saturationSWt())) return out;
        double nFe = m.feoWt / Partition.FEO, nS = m.sulfurWt / Partition.S, cap = capacity(nFe, nS, m.fo2Dfmq);
        // sulfate reduced to sulfide oxidises iron: the fO2 rises from where it was until the budget closes
        double lo = m.fo2Dfmq, hi = buffered ? m.fo2Dfmq : 10;
        double[] r = new double[6];
        for (int i = 0; i < 80 && hi > lo; i++) {
            double mid = 0.5 * (lo + hi), wasLo = lo, wasHi = hi;
            separate(m, mid, r);
            if (capacity(nFe - r[1], r[0] / Partition.S, mid) < cap) lo = mid;
            else hi = mid;
            if (lo == wasLo && hi == wasHi) break; // at the resolution of a double: every further halving is this one
        }
        double dfmq = 0.5 * (lo + hi);
        separate(m, dfmq, r);
        double left = r[0], x = (m.sulfurWt - left) / 100 / Partition.SULFIDE_S;
        if (!(x > 0)) return out;
        double rf = 1 / x;
        out.massKg = x;
        out.sKg = (m.sulfurWt - left) / 100;
        out.niKg = m.niPpm * 1e-6 * take(Partition.SULFIDE_NI, rf);
        out.cuKg = m.cuPpm * 1e-6 * take(Partition.SULFIDE_CU, rf);
        out.auKg = m.auPpb * 1e-9 * take(Partition.SULFIDE_AU, rf);
        out.pgeKg = m.pgePpb * 1e-9 * take(Partition.SULFIDE_PGE, rf);
        out.feKg = Math.max(0, x - out.sKg - out.niKg - out.cuKg - out.auKg - out.pgeKg);
        out.silicateKg = 1;
        out.formedCKg = x * m.temperatureC;
        m.sulfurWt = left;
        m.niPpm -= out.niKg * 1e6;
        m.cuPpm -= out.cuKg * 1e6;
        m.auPpb -= out.auKg * 1e9;
        m.pgePpb -= out.pgeKg * 1e9;
        m.feoWt = Math.max(0, m.feoWt - Partition.feoOfFe(out.feKg) * 100);
        m.fo2Dfmq = dfmq;
        return out;
    }

    /** Share of a melt's metal one kg of melt gives to the sulfide of a batch with R factor {@code rf}: D / (R + D) of it. */
    private static double take(double d, double rf) {
        return d / (rf + d);
    }

    /** The S a melt keeps at sulfide saturation at {@code dfmq} (r[0], wt%) and the moles of Fe per 100 g its sulfide takes (r[1]). */
    private static void separate(Melt m, double dfmq, double[] r) {
        double keep = Math.min(m.sulfurWt, m.scss(dfmq) / Math.max(1e-12, 1 - PhaseModel.sulfateFraction(dfmq)));
        double x = (m.sulfurWt - keep) / 100 / Partition.SULFIDE_S;
        double fe = 0;
        if (x > 0) {
            double rf = 1 / x;
            double metals = m.niPpm * 1e-6 * take(Partition.SULFIDE_NI, rf) + m.cuPpm * 1e-6 * take(Partition.SULFIDE_CU, rf);
            fe = Math.max(0, x - (m.sulfurWt - keep) / 100 - metals);
        }
        r[0] = keep;
        r[1] = fe * 100 / Partition.FE;
    }

    /**
     * A magmatic fluid of {@code fluidKg} per kg of melt leaves: Cl by {@link Partition#FLUID_CL} and F by
     * {@link Partition#FLUID_F}, then
     * Cu and Au by the D that the fluid's Cl gives ({@link Partition#fluidCuD}). Each as one batch,
     * C_fluid = D C₀ R / (R + D), R = 1 / fluid. Updates the melt.
     *
     * @return what left per kg of melt: the fluid's mass, Cl, F, Cu and Au
     */
    public static MetalPhase fluid(Melt m, double fluidKg) {
        MetalPhase out = new MetalPhase();
        if (!(fluidKg > 0)) return out;
        double rf = 1 / fluidKg;
        out.massKg = fluidKg;
        out.clKg = m.clWt / 100 * take(Partition.FLUID_CL, rf);
        out.fKg = m.fWt / 100 * take(Partition.FLUID_F, rf);
        double fluidCl = out.clKg / fluidKg, d = Partition.fluidCuD(fluidCl);
        out.cuKg = m.cuPpm * 1e-6 * take(d, rf);
        out.auKg = m.auPpb * 1e-9 * take(d, rf);
        m.clWt -= out.clKg * 100;
        m.fWt -= out.fKg * 100;
        m.cuPpm -= out.cuKg * 1e6;
        m.auPpb -= out.auKg * 1e9;
        return out;
    }

    /**
     * One step of a convecting pool: the fluid that left at the roof takes its metals, magnetite and
     * sulfide saturate (or what floats of them dissolves again), and what floats settles to the floor
     * at its Stokes speed.
     *
     * @param pressurePa absolute pressure of the pool
     * @param fluidKg water that left the pool as fluid in this step (kg)
     * @param sizeM size of the grains and droplets ({@code plumbing.crystalSize}; flagged for droplets)
     */
    static void step(Reservoir r, double pressurePa, double dtS, double fluidKg, double sizeM) {
        Magma m = r.magma;
        double poolKg = r.volumeM3 * m.density(), meltKg = poolKg * (1 - Math.clamp(m.crystalFraction(), 0, 0.99));
        if (!(meltKg > 0)) return;
        Melt melt = Melt.of(m, pressurePa);
        MetalPhase lost = new MetalPhase();
        // the fluid
        MetalPhase fl = fluid(melt, fluidKg / meltKg);
        fl = scaled(fl, meltKg);
        r.fluid.add(fl);
        lost.add(fl);
        // magnetite grows, or what floats of it dissolves
        // what floats dissolves as the oxide it grew as: its moles and its ulvöspinel
        double[] susp = oxideFormula(r.oxideSuspended);
        MetalPhase ox = magnetite(melt, -susp[0] * 100 / meltKg, susp[1], false);
        if (ox.massKg > 0) {
            ox = scaled(ox, meltKg);
            r.oxideSuspended.add(ox);
            lost.add(ox);
        } else if (ox.massKg < 0 && r.oxideSuspended.massKg > 0) {
            lost.add(r.oxideSuspended.take(-ox.massKg * meltKg / r.oxideSuspended.massKg), -1);
        }
        // sulfide separates, or what floats of it dissolves
        MetalPhase su = sulfide(melt, false);
        if (su.massKg > 0) {
            su = scaled(su, meltKg);
            r.sulfideSuspended.add(su);
            lost.add(su);
        } else if (r.sulfideSuspended.sKg > 0) {
            double room = (melt.saturationSWt() - melt.sulfurWt) / 100 * meltKg;
            if (room > 0) {
                double nFe = melt.feoWt / Partition.FEO, nS = melt.sulfurWt / Partition.S, cap = capacity(nFe, nS, melt.fo2Dfmq);
                MetalPhase back = r.sulfideSuspended.take(room / r.sulfideSuspended.sKg);
                lost.add(back, -1);
                // sulfide S and Fe2+ come back without changing the oxidising capacity
                melt.fo2Dfmq = solveDfmq(nFe + back.feKg / meltKg * 100 / Partition.FE, nS + back.sKg / meltKg * 100 / Partition.S, cap);
            }
        }
        Magma after = without(m, poolKg, lost, 1);
        r.magma = after.withMetals(after.metals().withFo2(melt.fo2Dfmq));
        // what floats settles to the floor
        double h = r.heightM();
        if (dtS > 0) {
            r.sulfide.add(r.sulfideSuspended.take(-Math.expm1(-dtS * settlingMPerS(Partition.SULFIDE_DENSITY, r.magma, sizeM) / h)));
            r.oxide.add(r.oxideSuspended.take(-Math.expm1(-dtS * settlingMPerS(Partition.MAGNETITE_DENSITY, r.magma, sizeM) / h)));
        }
        r.changed();
    }

    /**
     * Sulfide and magnetite that a pool melts again (a frozen floor in its cells) go back into its melt:
     * sulfide S and Fe2+ leave the oxidising capacity as it is; the oxide brings back the Fe3+ it took,
     * 2 (1 − u) per formula, at the u it grew with ({@link #oxideFormula}).
     */
    static void redissolve(Reservoir r, double pressurePa, MetalPhase sulfide, MetalPhase oxide) {
        Magma m = r.magma;
        double poolKg = r.volumeM3 * m.density(), meltKg = poolKg * (1 - Math.clamp(m.crystalFraction(), 0, 0.99));
        if (!(meltKg > 0)) return;
        Melt melt = Melt.of(m, pressurePa);
        double nFe = melt.feoWt / Partition.FEO, nS = melt.sulfurWt / Partition.S, cap = capacity(nFe, nS, melt.fo2Dfmq);
        double per = 100 / meltKg;
        double[] ox = oxideFormula(oxide);
        double dfmq = solveDfmq(nFe + (sulfide.feKg + oxide.feKg) * per / Partition.FE, nS + sulfide.sKg * per / Partition.S,
                cap + 2 * (1 - ox[1]) * ox[0] * per);
        MetalPhase back = new MetalPhase();
        back.add(sulfide);
        back.add(oxide);
        Magma after = without(m, poolKg, back, -1);
        r.magma = after.withMetals(after.metals().withFo2(dfmq));
        r.changed();
    }

    /**
     * The formula units and the ulvöspinel fraction of a Ti-magnetite phase, from its mass and its Fe:
     * a formula of (1 − u) Fe3O4 + u Fe2TiO4 weighs M_mt − u (M_mt − M_usp) and holds 3 − u Fe, both
     * linear in u, so a mix of oxides grown at different u closes too. Answers {formula units
     * (kg / (g/mol), as {@code massKg / M}), u}; {0, 0} for none.
     */
    static double[] oxideFormula(MetalPhase oxide) {
        if (!(oxide.massKg > 0)) return new double[] {0, 0};
        double fe = oxide.feKg / Partition.FE;
        double units = (oxide.massKg - (Partition.MAGNETITE - Partition.ULVOSPINEL) * fe)
                / (3 * Partition.ULVOSPINEL - 2 * Partition.MAGNETITE);
        if (!(units > 0)) return new double[] {oxide.massKg / Partition.MAGNETITE, 0};
        return new double[] {units, Math.clamp(3 - fe / units, 0, 1)};
    }

    private static MetalPhase scaled(MetalPhase perKg, double kg) {
        MetalPhase p = new MetalPhase();
        p.add(perKg, kg);
        return p;
    }

    // ---- the crust a body melts ----

    /** SiO2 of the lower and the upper continental crust (wt%; Rudnick &amp; Gao 2003, Treatise on Geochemistry 3.01; verify). */
    static final double LOWER_CRUST_SILICA = 53.4, UPPER_CRUST_SILICA = 66.6;
    /**
     * The metals of the lower and upper crust (Rudnick &amp; Gao 2003; verify): FeOt 8.57 and 5.04,
     * MgO 7.24 and 2.48 wt%; Ni 88 and 47, Cr 215 and 92, Cu 26 and 28 ppm; Au 1.6 and 1.5,
     * Pt + Pd 5.5 and 1.0 ppb; Cl 250 and 370 ppm; F 570 and 557 ppm. fO2 is not a property of rock
     * here: the melt's is kept.
     */
    private static final Magma.Metals LOWER_CRUST = new Magma.Metals(8.57, 7.24, 88, 215, 26, 1.6, 5.5, 0.025, 0.057, 0),
            UPPER_CRUST = new Magma.Metals(5.04, 2.48, 47, 92, 28, 1.5, 1.0, 0.037, 0.0557, 0);
    /** S of the lower and upper crust (wt%): 345 and 621 ppm (Rudnick &amp; Gao 2003; verify). */
    private static final double LOWER_CRUST_S = 0.0345, UPPER_CRUST_S = 0.0621;

    /**
     * What melted wall rock brings: the crust's metals by the rock's silica, linear between the lower
     * and the upper crust and held at the ends (flagged: rock of basalt's silica gets the lower crust's,
     * sandstone the upper crust's). Ore of the world melts the same way: there is no ledger of vanilla ore.
     */
    public static Magma.Metals crust(double silicaWt, double fo2Dfmq) {
        double u = crustShare(silicaWt);
        return Magma.Metals.mix(LOWER_CRUST, 1 - u, UPPER_CRUST, u).withFo2(fo2Dfmq);
    }

    /** S of melted wall rock (wt%), by its silica as {@link #crust}. */
    public static double crustSulfurWt(double silicaWt) {
        double u = crustShare(silicaWt);
        return LOWER_CRUST_S * (1 - u) + UPPER_CRUST_S * u;
    }

    private static double crustShare(double silicaWt) {
        return Double.isFinite(silicaWt) ? Math.clamp((silicaWt - LOWER_CRUST_SILICA) / (UPPER_CRUST_SILICA - LOWER_CRUST_SILICA), 0, 1) : 0.5;
    }

    /** The metals, S, Cl and F of {@code kg} of a magma, in kg (bulk: melt and crystals). */
    public static MetalPhase contents(Magma m, double kg) {
        MetalPhase p = new MetalPhase();
        if (!(kg > 0)) return p;
        Magma.Metals x = m.metals();
        p.massKg = kg;
        p.sKg = kg * m.sulfurWt() / 100;
        p.feKg = kg * x.feoWt() / 100 * Partition.FE / Partition.FEO;
        p.niKg = kg * x.niPpm() * 1e-6;
        p.crKg = kg * x.crPpm() * 1e-6;
        p.cuKg = kg * x.cuPpm() * 1e-6;
        p.auKg = kg * x.auPpb() * 1e-9;
        p.pgeKg = kg * x.pgePpb() * 1e-9;
        p.clKg = kg * x.clWt() / 100;
        p.fKg = kg * x.fWt() / 100;
        return p;
    }

    /**
     * A magma of {@code kg} with what {@code p} holds taken out of it (put in, for a negative {@code scale}).
     * The mass of the magma is kept: the phases are a small share of it (flagged; magnetite may be a few per cent).
     */
    public static Magma without(Magma m, double kg, MetalPhase p, double scale) {
        if (!(kg > 0)) return m;
        Magma.Metals x = m.metals();
        double k = scale / kg;
        Magma.Metals y = new Magma.Metals(Math.max(0, x.feoWt() - Partition.feoOfFe(p.feKg) * k * 100), x.mgoWt(),
                Math.max(0, x.niPpm() - p.niKg * k * 1e6), Math.max(0, x.crPpm() - p.crKg * k * 1e6),
                Math.max(0, x.cuPpm() - p.cuKg * k * 1e6), Math.max(0, x.auPpb() - p.auKg * k * 1e9),
                Math.max(0, x.pgePpb() - p.pgeKg * k * 1e9), Math.max(0, x.clWt() - p.clKg * k * 100),
                Math.max(0, x.fWt() - p.fKg * k * 100), x.fo2Dfmq());
        return new Magma(m.silicaWt(), m.temperatureC(), m.waterWt(), m.co2Wt(), Math.max(0, m.sulfurWt() - p.sKg * k * 100),
                m.crystalFraction(), y);
    }

    /**
     * Settling speed of a dense phase through a melt (m/s): hindered Stokes, Δρ g d² / (18 η) (1 − φ)^n,
     * with the crystal size and hindrance exponent the silicate crystals settle with.
     */
    static double settlingMPerS(double densityKgPerM3, Magma m, double sizeM) {
        double melt = m.meltViscosity(m.waterWt()), phi = Math.clamp(m.crystalFraction(), 0, 0.99);
        return Math.max(0, densityKgPerM3 - m.density()) * Magma.GRAVITY * sizeM * sizeM / (18 * melt)
                * Math.pow(1 - phi, Plumbing.HINDERED_EXPONENT);
    }
}
