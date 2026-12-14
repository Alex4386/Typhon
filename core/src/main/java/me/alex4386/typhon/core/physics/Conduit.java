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

    public static VentOutput solve(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        VentOutput o = new VentOutput();
        ConduitConfig c = in.config();
        double crust = in.crustDensityKgPerM3();
        double g = Magma.GRAVITY, r = in.radiusM(), length = in.lengthM(), area = Math.PI * r * r;
        if (!(r > 0 && length > 0)) return o;
        double waterDepth = Math.max(0, env.waterDepthM());
        double ambient = c.atmosphericPressurePa + c.waterDensityKgPerM3 * g * waterDepth;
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

        double lava = 0, dome = 0, bombs = 0, ash = 0, pdc = 0, jetSpeed = 0, bombSize = c.fluidClastMedianM;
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
            double jetDensity = 1 / (carriedGas * rt / ambient + (1 - carriedGas) / rho);
            double richardson = g * r * Math.max(0, jetDensity - c.airDensityKgPerM3)
                    / (c.airDensityKgPerM3 * jetSpeed * jetSpeed);
            double collapse = richardson * richardson
                    / (richardson * richardson + c.collapseRichardson * c.collapseRichardson);
            // A collapsing column sorts itself: fines run out as pyroclastic flows, the rest falls back.
            pdc = main * collapse * Math.min(carried, finerThan(c, c.pdcFinesSizeM, median));
            ash = main * (1 - collapse) * carried;
            double fallback = main - pdc - ash;
            bombSize = Math.max(median, carriedSize);
            // Clasts landing still molten weld into lava; a dense fountain shields its interior from cooling.
            double flightTime = 2 * jetSpeed / g * Math.exp(-main / c.fountainOpacityRateKgPerS);
            double coolingTime = c.clastDensityKgPerM3 * c.clastHeatCapacityJPerKgK * bombSize
                    / (6 * c.clastHeatTransferWPerM2K);
            double molten = Math.exp(-flightTime / coolingTime);
            lava = fallback * molten;
            bombs = fallback * (1 - molten);
        }

        double slugPressure = ambient + rho * g * c.slugLengthRadii * r;
        double burstSpeed = Math.sqrt(2 * rt / (1 + c.slugEjectaMassRatio) * Math.log(slugPressure / ambient));
        o.jetSpeedMPerS = jetSpeed;
        o.burstSpeedMPerS = burstSpeed;
        o.bombSpeedMPerS = bombs + burst > 0 ? (bombs * jetSpeed + burst * burstSpeed) / (bombs + burst) : 0;
        o.burstsPerS = slugGas * rt / slugPressure / (area * c.slugLengthRadii * r);
        bombs += burst;

        double erupted = main + burst;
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
            burst *= dry;
            ash *= dry;
            pdc *= dry;
            double surge = erupted * wet * ratio / (ratio + 1); // wet fallout and base surges
            pdc += surge;
            ash += erupted * wet - surge;
            o.wetKgPerS = erupted * wet;
            o.waterMagmaRatio = waterFlux / erupted;
        }

        o.massRateKgPerS = erupted;
        o.lavaKgPerS = lava;
        o.domeKgPerS = dome;
        o.bombKgPerS = bombs;
        o.burstKgPerS = burst;
        o.bombDiameterM = bombSize;
        o.bombsPerS = bombs / (c.clastDensityKgPerM3 * Math.PI / 6 * bombSize * bombSize * bombSize);
        o.ashKgPerS = ash;
        o.pdcKgPerS = pdc;
        // Plume height from the dense-rock volume rate: H = 2.00 V^0.241 km (Mastin et al. 2009).
        o.plumeHeightM = ash > 0 ? 2000 * Math.pow(ash / rho, 0.241) : 0;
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
