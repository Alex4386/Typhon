package me.alex4386.typhon.core.physics;

/**
 * Steady flow from the feed (a reservoir, the deep source, a solved feed) to the vent, and what it turns into at the surface. Lumped: one
 * pressure balance over the conduit instead of a profile. Nothing here knows about eruption styles.
 */
public final class Conduit {
    private Conduit() {}

    /** kg of HCl per kg of Cl, and of HF per kg of F (molar masses 36.46 / 35.45 and 20.01 / 19.00). */
    static final double HCL_MOLAR_MASS = 36.46, HF_MOLAR_MASS = 20.006, H2O_MOLAR_MASS = 18.015;
    static final double HCL_PER_CL = HCL_MOLAR_MASS / 35.45, HF_PER_F = HF_MOLAR_MASS / 18.998;
    /**
     * Coarsest Pele's hair (m): the 1–300 µm diameters Duffield, Gibson &amp; Heiken 1977 (read) give. The fluid
     * fragments finer than this are the glass ({@link VentOutput#glassKgPerS}); a fixed cut (flagged).
     */
    public static final double GLASS_MAX_M = 300e-6;
    /**
     * Viscosity (Pa·s) at and above which fluid glass is drawn out as hair, below which its streamers break into
     * tears: 10³ poise (Isard 1971 as Duffield et al. 1977 cite it; <b>verify</b>: Isard, Shimozuru 1994 and Moune
     * et al. 2007 not read). A step at one viscosity (flagged): Kīlauea makes hair and tears together.
     */
    public static final double HAIR_MIN_VISCOSITY_PA_S = 100;

    /**
     * The conduit's flow and what it turns into at the surface, the eruption column included
     * ({@link #column}): {@link #flow}, then the column under the vent's air.
     */
    public static VentOutput solve(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        return column(flow(in, m, overpressurePa, env), env.air(), in.config());
    }

    /**
     * The conduit's flow and its products without the column: rates, sizes and speeds are those of
     * {@link #solve}; what goes up the column is in {@link VentOutput#columnKgPerS} and its split into ash
     * and collapse is not made ({@link VentOutput#ashKgPerS} holds all of it). For searches that need
     * only the flow (a pressure for a flux, where the flow stops).
     */
    public static VentOutput flow(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        VentOutput o = new VentOutput();
        ConduitConfig c = in.config();
        double crust = in.crustDensityKgPerM3();
        double g = Magma.GRAVITY, r = in.radiusM(), length = in.lengthM(), area = Math.PI * r * r;
        if (!(r > 0 && length > 0)) return o;
        double waterDepth = Math.max(0, env.waterDepthM());
        double ambient = env.air().pressurePa() + c.waterDensityKgPerM3 * g * waterDepth;
        double chamber = ambient + crust * g * length + overpressurePa;
        double rho = m.density(), rt = Magma.WATER_GAS_CONSTANT * m.temperatureK();
        double eta = m.viscosity(Math.min(m.waterWt(), Magma.waterSolubilityWt(chamber)));
        double light = (1 - c.fragmentationPorosity) * rho;

        // Coherent magma all the way up: chamber overpressure plus buoyancy against wall friction.
        double drive = overpressurePa + (crust - rho) * g * length;
        double speed = speed(c, r, eta, rho, drive / length);
        if (speed <= 0) return o;

        // Gas leaks out of slowly rising magma through its bubble network (Darcy flow under the
        // magma's own weight; first-order loss over the permeable path gives e^(-w/u)).
        double dissolvedAtVent = Math.min(m.waterWt(), Magma.waterSolubilityWt(ambient));
        double darcySpeed = c.permeabilityM2 / c.gasViscosityPaS * rho * g;
        double retainedWt = dissolvedAtVent + (m.waterWt() - dissolvedAtVent) * Math.exp(-darcySpeed / speed);
        double fragmentationPressure = fragmentationPressure(c, retainedWt, rho, rt, ambient, chamber);
        boolean fragmented = fragmentationPressure > ambient;
        double fragmentationDepth = 0;
        if (fragmented) {
            // Above the fragmentation level the gas carries the clasts: light and nearly frictionless.
            fragmentationDepth = Math.min(length - r, (fragmentationPressure - ambient) / (light * g));
            double viscousLength = length - fragmentationDepth;
            drive = overpressurePa + (crust - rho) * g * viscousLength
                    + (crust - light) * g * fragmentationDepth;
            speed = speed(c, r, eta, rho, drive / viscousLength);
            if (speed <= 0) return o;
        }

        double rising = rho * area * speed; // kg/s
        // Bubbles outrun slow, fluid magma and merge into slugs (Stokes rise; coalescence only in fluid
        // melt). The magma they leave is dense and sinks back instead of erupting (conduit convection).
        double bubbleRise = rho * g * c.bubbleDiameterM * c.bubbleDiameterM / (18 * eta);
        double segregated = bubbleRise / (bubbleRise + speed) / (1 + eta / c.coalescenceViscosityPaS);
        double gasFraction = (m.waterWt() - dissolvedAtVent) / 100;
        double slugGas = rising * segregated * gasFraction;
        double burst = Math.min(rising * segregated, slugGas * c.slugEjectaMassRatio);
        double main = rising * (1 - segregated);
        double carriedGas = (retainedWt - dissolvedAtVent) / 100;

        double lava = 0, dome = 0, bombs = 0, fountain = 0, column = 0, pdc = 0, jetSpeed = 0, bombSize = c.fluidClastMedianM, glass = 0;
        o.grainMedianM = c.fluidClastMedianM;
        o.grainSigmaPhi = c.clastSigmaPhi;
        o.exitGasFraction = carriedGas;
        o.exitTemperatureK = m.temperatureK(); // lumped: no cooling by gas expansion in the conduit
        o.fragmentationDepthM = fragmentationDepth;
        if (!fragmented) {
            o.exitViscosityPaS = m.viscosity(dissolvedAtVent);
            o.porosity = porosity(carriedGas, rho, rt, ambient);
            o.residualWaterWt = dissolvedAtVent;
            double domeShare = o.exitViscosityPaS / (o.exitViscosityPaS + c.domeViscosityPaS);
            // shortcut: a dome's collapsing share is taken as its remaining gas porosity relative to
            // the fragmentation porosity; replace with a dome stability model when domes are built in-world.
            double collapsing = porosity(carriedGas, rho, rt, ambient) / c.fragmentationPorosity;
            lava = main * (1 - domeShare);
            dome = main * domeShare * (1 - collapsing);
            pdc = main * domeShare * collapsing;
        } else {
            // the melt quenches into clasts at the fragmentation level with the water it holds there
            o.residualWaterWt = Math.min(retainedWt, Magma.waterSolubilityWt(fragmentationPressure));
            o.porosity = c.fragmentationPorosity;
            double meltViscosity = m.meltViscosity(o.residualWaterWt);
            o.exitViscosityPaS = m.viscosity(o.residualWaterWt);
            double exitSpeed = speed / (1 - c.fragmentationPorosity);
            jetSpeed = Math.sqrt(exitSpeed * exitSpeed + 2 * carriedGas * rt * Math.log(fragmentationPressure / ambient));
            // Papale (1999): melt strained faster than it can relax breaks into ash; fluid melt tears into clots.
            double brittleness = meltViscosity * jetSpeed / r / c.brittleStressPa;
            double brittle = brittleness / (1 + brittleness);
            double median = Math.exp((1 - brittle) * Math.log(c.fluidClastMedianM)
                    + brittle * Math.log(c.ashMedianM / (1 + 20 * carriedGas)));
            // The jet carries clasts whose terminal velocity is below its speed; the rest fall back.
            double carriedSize = Math.min(c.bombSizeM, 3 * c.clastDragCoefficient * (ambient / rt) * jetSpeed * jetSpeed
                    / (4 * c.clastDensityKgPerM3 * g));
            double carried = finerThan(c, carriedSize, median);
            o.grainMedianM = median;
            o.carriedSizeM = carriedSize;
            // Pele's hair and tears: the fluid (not brittle) share of the fragments, of it the clots finer than the coarsest
            // hair, carried up the column with the rest (Duffield et al. 1977). The fluid clots are sized as the fluid
            // population, about their own median with the fragments' sorting: the mixed median above would lend them the
            // brittle ash's fine sizes. Flag: none of the glass is drawn from the fountain's clots in the air above the vent.
            glass = main * (1 - brittle) * finerThan(c, Math.min(GLASS_MAX_M, carriedSize), c.fluidClastMedianM) * (1 - carriedGas);
            // what the jet carries goes up the column; the column decides what of it collapses (Column)
            column = main * carried;
            // the rest falls back as the fountain: all of it goes to the launcher (BombField), which lands each clot
            fountain = main - column;
            bombs = fountain;
            bombSize = Math.max(median, carriedSize);
            // The share landing hot, for naming and forecasts only: clots deeper in the fountain's cloud than its
            // obscuring depth land at magmatic temperature (Wilson & Head 1981); the rest land hot where they have not
            // frozen through in flight, as the launcher has them: by conduction, a clot of d freezes through in d²/16κ
            // (flags: the conduction limit, the launcher's surface loss h left out; every clot flies the jet's 2u/g).
            double flightTime = 2 * jetSpeed / g;
            double frozen = 4 * Math.sqrt(c.thermalDiffusivityM2PerS * flightTime);
            double thrown = 1 - carried;
            double alone = thrown > 1e-12 ? (1 - finerThan(c, Math.max(frozen, carriedSize), median)) / thrown : 0;
            double range = FountainShield.rangeM(jetSpeed);
            double core = FountainShield.coreShare(FountainShield.obscuringDepthM(fountain, in.fissureLengthM(), bombSize,
                    c.clastDensityKgPerM3, range), range, in.fissureLengthM());
            o.fountainHotShare = core + (1 - core) * alone;
            o.fallHotShare = alone;
        }

        double slugPressure = ambient + rho * g * c.slugLengthRadii * r;
        double burstSpeed = Math.sqrt(2 * rt / (1 + c.slugEjectaMassRatio) * Math.log(slugPressure / ambient));
        o.jetSpeedMPerS = jetSpeed;
        o.burstSpeedMPerS = burstSpeed;
        o.bombSpeedMPerS = bombs + burst > 0 ? (bombs * jetSpeed + burst * burstSpeed) / (bombs + burst) : 0;
        o.burstsPerS = slugGas * rt / slugPressure / (area * c.slugLengthRadii * r);
        bombs += burst;

        double erupted = main + burst;
        double columnGas = column > 0 ? main * carriedGas : 0, columnWater = 0, columnMedian = o.grainMedianM;
        double aquifer = Math.max(0, env.aquiferInflowKgPerS());
        if (waterDepth > 0 || aquifer > 0) {
            // Magma–water explosivity peaks at a water/magma ratio near 0.3 (Sheridan & Wohletz 1983)
            // and is suppressed by the water's own pressure with depth. The water is what flows over the
            // vent's rim (weir) plus what the ground lets into the conduit (the aquifer).
            double waterFlux = c.waterDensityKgPerM3 * c.waterAccessCoefficient * 2 * Math.PI * r * waterDepth
                    * Math.sqrt(g * waterDepth) + aquifer;
            double ratio = waterFlux / erupted / c.optimalWaterRatio;
            double wet = ratio * Math.exp(1 - ratio) * Math.exp(-waterDepth / c.waterSuppressionDepthM);
            double dry = 1 - wet;
            lava *= dry;
            dome *= dry;
            bombs *= dry;
            fountain *= dry;
            burst *= dry;
            column *= dry;
            glass *= dry; // water fragments melt brittly: no glass of its own
            columnGas *= dry;
            pdc *= dry;
            // the magma the water fragmented goes up the column with that water and its own gas; the
            // column's heat balance decides whether it rises or collapses (Koyaguchi & Woods 1996)
            // water fragments melt brittly, by thermal shock, into fine ash (Wohletz 1983; flagged: the brittle ash median stands
            // in for it); the column's median is the mass-weighted geometric mean of the two (a lumped mixture)
            double magmatic = column;
            column += erupted * wet;
            columnMedian = Math.exp((magmatic * Math.log(columnMedian) + erupted * wet * Math.log(c.ashMedianM)) / column);
            columnGas += erupted * wet * carriedGas;
            columnWater = waterFlux * wet;
            o.wetKgPerS = erupted * wet;
            o.waterMagmaRatio = waterFlux / erupted;
        }
        o.columnKgPerS = column;
        o.columnGlassKgPerS = glass;
        o.columnGrainMedianM = columnMedian;
        o.columnGasKgPerS = columnGas;
        o.columnWaterKgPerS = columnWater;
        o.columnTemperatureK = m.temperatureK();
        // a magmatic jet leaves at its own speed; a steam-blast mixture at its sound speed √(n R T), choked at the
        // vent (Woods & Bower 1995; flagged: the vent's real geometry is not modelled)
        double mixtureGas = column > 0 ? (columnGas + columnWater) / (column + columnWater) : 0;
        o.columnSpeedMPerS = jetSpeed > 0 ? jetSpeed : Math.sqrt(mixtureGas * Magma.WATER_GAS_CONSTANT * m.temperatureK());

        o.massRateKgPerS = erupted;
        o.lavaKgPerS = lava;
        o.domeKgPerS = dome;
        o.bombKgPerS = bombs;
        o.fountainKgPerS = fountain;
        o.burstKgPerS = burst;
        o.bombDiameterM = bombSize;
        o.bombsPerS = bombs / (c.clastDensityKgPerM3 * Math.PI / 6 * bombSize * bombSize * bombSize);
        o.ashKgPerS = column;
        o.pdcKgPerS = pdc;
        o.domeCollapseKgPerS = pdc;
        o.fountainHeightM = jetSpeed * jetSpeed / (2 * g);
        o.h2oKgPerS = slugGas + main * gasFraction;
        // CO2 is all but insoluble at the vent; sulfur leaves by its gas/melt partition into the gas that left.
        // Flagged: only water drives the conduit dynamics above; the other species ride along.
        double[] gasWt = new double[3];
        m.exsolved(ambient, gasWt);
        o.co2KgPerS = erupted * gasWt[1] / 100;
        double sulfur = erupted * gasWt[2] / 100;
        // above 400 °C the sulfur in the gas is SO2 (the share (T − 100)/300 of the fumarole fit)
        double so2Share = Math.clamp((m.temperatureC() - 100) / 300, 0, 1);
        o.so2KgPerS = sulfur * so2Share * 64.07 / 32.065;
        o.h2sKgPerS = sulfur * (1 - so2Share) * 34.08 / 32.065;
        // Cl and F leave the same way, by their fluid/melt partitions; at magmatic temperature they are HCl and HF
        double[] halogenWt = new double[2];
        m.exsolvedHalogens(ambient, halogenWt);
        o.hclKgPerS = erupted * halogenWt[0] / 100 * HCL_PER_CL;
        o.hfKgPerS = erupted * halogenWt[1] / 100 * HF_PER_F;
        // Their hydrogen comes from the water that left: half a molecule of H2O per HCl or HF. The oxygen of that water
        // stays in the melt, where it oxidises iron (flag), so the gas is lighter than the volatiles by that oxygen alone.
        double hydrogenKmolPerS = o.hclKgPerS / HCL_MOLAR_MASS + o.hfKgPerS / HF_MOLAR_MASS;
        o.h2oKgPerS = Math.max(0, o.h2oKgPerS - hydrogenKmolPerS / 2 * H2O_MOLAR_MASS);
        o.gasKgPerS = o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS + o.hclKgPerS + o.hfKgPerS;
        o.magmaDensityKgPerM3 = rho;
        o.ascentSpeedMPerS = speed;
        o.drivingPressurePa = drive;
        o.drainM3PerS = erupted / rho;
        return o;
    }

    /**
     * Solves the eruption column of an output under the air over its vent ({@link Column}) and splits
     * what went up into ash (the buoyant column) and collapse (pyroclastic density currents). Sets the
     * column's top and neutral heights. Call again after {@link VentOutput#scaleRates}.
     */
    public static VentOutput column(VentOutput o, Column.Air air, ConduitConfig c) {
        // what an earlier split let fall back is taken out again, so that the split can be made again
        fall(o, -o.columnFallKgPerS, c);
        double up = o.columnKgPerS;
        o.column = null;
        o.plumeHeightM = o.neutralHeightM = 0;
        o.pdcKgPerS = o.domeCollapseKgPerS;
        o.ashKgPerS = o.glassKgPerS = o.hairKgPerS = 0;
        if (!(up > Column.MIN_SOURCE_KG_PER_S)) {
            o.pdcKgPerS += Math.max(0, up); // a trace too small to rise: it settles with the flows
            return o;
        }
        double solids = up * (1 - Math.clamp(o.exitGasFraction, 0, 1));
        Column.Result r = Column.solve(new Column.Source(solids, o.columnGasKgPerS, o.columnWaterKgPerS, o.columnSpeedMPerS, o.columnTemperatureK,
                c.clastHeatCapacityJPerKgK, c.clastDensityKgPerM3, c.columnWindEntrainment, o.columnGrainMedianM,
                o.grainSigmaPhi, o.carriedSizeM > 0 ? o.carriedSizeM : Double.POSITIVE_INFINITY, c.clastDragCoefficient), air);
        if (r == null) {
            // nothing drives it up: it slumps from the vent as a density current
            o.pdcKgPerS += up;
            return o;
        }
        o.column = r;
        double falling = solids * r.fallShare();
        fall(o, falling, c);
        o.pdcKgPerS += up * r.collapseShare();
        o.ashKgPerS = Math.max(0, up * (1 - r.collapseShare()) - falling);
        // the glass is among the finest of the column: it goes up in the buoyant share, and the fall-back (the coarsest) takes none
        o.glassKgPerS = Math.min(o.ashSolidsKgPerS(), Math.max(0, o.columnGlassKgPerS) * (1 - r.collapseShare()));
        o.hairKgPerS = o.exitViscosityPaS >= HAIR_MIN_VISCOSITY_PA_S ? o.glassKgPerS : 0;
        o.plumeHeightM = r.topM();
        o.neutralHeightM = r.neutralM();
        return o;
    }

    /** Books clasts falling back from the column (kg/s; negative takes them out) as bombs: the launcher lands them all. */
    private static void fall(VentOutput o, double kgPerS, ConduitConfig c) {
        if (kgPerS == 0) return;
        double d = o.bombDiameterM;
        o.bombKgPerS += kgPerS;
        if (d > 0) o.bombsPerS += kgPerS / (c.clastDensityKgPerM3 * Math.PI / 6 * d * d * d);
        o.columnFallKgPerS += kgPerS;
        // they leave with the jet: the bombs' launch speed is the jet's and the bursts' by mass, as before
        double jet = o.bombKgPerS - o.burstKgPerS;
        o.bombSpeedMPerS = o.bombKgPerS > 0 ? (jet * o.jetSpeedMPerS + o.burstKgPerS * o.burstSpeedMPerS) / o.bombKgPerS : 0;
    }

    /** Mean speed (m/s) under a pressure gradient (Pa/m): laminar (Poiseuille) plus turbulent wall friction. */
    private static double speed(ConduitConfig c, double radius, double viscosity, double density, double gradient) {
        if (gradient <= 0) return 0;
        double laminar = 8 * viscosity / (radius * radius);
        double turbulent = c.frictionFactor * density / (4 * radius);
        return 2 * gradient / (laminar + Math.sqrt(laminar * laminar + 4 * turbulent * gradient));
    }

    /** Gas volume fraction of magma carrying {@code gasFraction} (mass) of free gas at a pressure. */
    public static double porosity(double gasFraction, double density, double rt, double pressure) {
        double gas = gasFraction * rt / pressure, melt = (1 - gasFraction) / density;
        return gas / (gas + melt);
    }

    /** Pressure at which the rising foam reaches the fragmentation porosity; {@code ambient} if it never does. */
    private static double fragmentationPressure(
            ConduitConfig c, double waterWt, double density, double rt, double ambient, double chamber) {
        double lo = ambient, hi = chamber;
        if (foam(c, waterWt, density, rt, lo) <= 0) return ambient;
        if (foam(c, waterWt, density, rt, hi) >= 0) return chamber;
        for (int i = 0; i < 40; i++) {
            double mid = 0.5 * (lo + hi);
            if (foam(c, waterWt, density, rt, mid) > 0) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    private static double foam(ConduitConfig c, double waterWt, double density, double rt, double pressure) {
        double gas = Math.max(0, waterWt - Magma.waterSolubilityWt(pressure)) / 100;
        return porosity(gas, density, rt, pressure) - c.fragmentationPorosity;
    }

    /** Mass share of log-normal clasts (median {@code median}) finer than {@code size}. */
    private static double finerThan(ConduitConfig c, double size, double median) {
        double z = Math.log(size / median) / Math.log(2) / c.clastSigmaPhi;
        return 0.5 * (1 + erf(z / Math.sqrt(2)));
    }

    /** Abramowitz & Stegun 7.1.26, |error| < 1.5e-7. */
    private static double erf(double x) {
        double t = 1 / (1 + 0.3275911 * Math.abs(x));
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592)
                * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }
}
