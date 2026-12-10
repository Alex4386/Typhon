package me.alex4386.plugin.typhon.physics;

import java.util.random.RandomGenerator;

/**
 * One volcano's magma chamber and conduit, stepped on the physical clock. Recharge pressurises the
 * chamber; the wall fails at its strength and a conduit opens; the eruption drains the pressure
 * and ends when the flow becomes too slow to keep the conduit molten. Between eruptions the magma
 * cools, crystallises and evolves.
 */
public final class MagmaSystem {
    /** One step's results. */
    public record Step(VentOutput vent, Unrest unrest, boolean started, boolean ended) {}

    public final MagmaSystemConfig config;
    private final RandomGenerator random;

    /** The eruptible magma in the chamber. */
    public Magma magma;
    /** Chamber pressure above lithostatic (Pa). */
    public double overpressurePa;
    /** Strength of the wall in the current cycle (Pa). */
    public double wallStrengthPa;
    /** True while magma flows through an open conduit. */
    public boolean erupting;
    /** Physical time since the current (or last) eruption started (s). */
    public double eruptionElapsedS;
    /** Estimates the style of the current (or last) eruption from what it did. */
    public final EruptionClassifier classifier = new EruptionClassifier();

    /** @param random only draws the wall strength of each cycle; seed it for reproducible runs */
    public MagmaSystem(MagmaSystemConfig config, RandomGenerator random) {
        this.config = config;
        this.random = random;
        Magma s = config.supply;
        this.magma = new Magma(s.silicaWt(), s.temperatureC(), s.waterWt(), config.equilibriumCrystals(s));
        this.wallStrengthPa = drawWallStrength();
    }

    private double drawWallStrength() {
        if (config.wallStrengthVariation <= 0) return config.wallStrengthPa;
        return config.wallStrengthPa * Math.max(0.1, 1 + config.wallStrengthVariation * random.nextGaussian());
    }

    /**
     * Numerical tolerance, not physics: the largest change of the driving pressure (as a share of
     * it) or of the chamber pressure (as a share of the wall strength) before the conduit and the
     * chamber are solved again. Keeps the result independent of the step size.
     */
    static final double MAX_CHANGE_PER_SUBSTEP = 0.01;

    /**
     * Advances the system by {@code dtS} physical seconds. A step of any length gives the same
     * history: an eruption may start, end, or do both inside one step.
     */
    public Step step(double dtS, VentEnvironment env) {
        MagmaSystemConfig c = config;
        double lithostatic = c.atmosphericPressurePa + c.crustDensityKgPerM3 * Magma.GRAVITY * c.chamberDepthM;
        double passiveGas = evolve(dtS, lithostatic + overpressurePa);

        boolean started = false, ended = false;
        VentOutput vent = new VentOutput();
        for (double left = dtS, dt; left > 0; left -= dt) {
            // Exsolved gas makes the chamber far more compressible than melt and rock alone.
            double chamberPressure = lithostatic + overpressurePa;
            double exsolved = Math.max(0, magma.waterWt() - Magma.waterSolubilityWt(chamberPressure)) / 100;
            double gasVolume = Conduit.porosity(exsolved, magma.density(),
                    Magma.WATER_GAS_CONSTANT * magma.temperatureK(), chamberPressure);
            double capacity = (c.compressibilityPerPa + gasVolume / chamberPressure) * c.chamberVolumeM3; // m³/Pa

            VentOutput now = erupting || overpressurePa >= wallStrengthPa
                    ? Conduit.solve(c, magma, overpressurePa, env) : null;
            if (now == null || now.drainM3PerS <= 0 || now.ascentSpeedMPerS < c.freezingSpeedMPerS()) {
                if (erupting) {
                    erupting = false;
                    ended = true;
                    wallStrengthPa = drawWallStrength(); // the wall heals to a new strength
                }
                double rise = c.supplyRateM3PerS / capacity; // Pa/s
                dt = left;
                if (now == null && rise > 0) {
                    double toFailure = (wallStrengthPa - overpressurePa) / rise;
                    dt = Math.min(left, Math.min(toFailure, MAX_CHANGE_PER_SUBSTEP * wallStrengthPa / rise));
                    overpressurePa = dt == toFailure ? wallStrengthPa : overpressurePa + rise * dt;
                } else {
                    // A wall that fails without magma able to reach the surface bleeds the excess into dikes that freeze.
                    overpressurePa = Math.min(overpressurePa + rise * dt, Math.max(overpressurePa, wallStrengthPa));
                }
                continue;
            }

            if (!erupting) {
                erupting = started = true;
                eruptionElapsedS = 0;
                classifier.reset();
            }
            // Exact relaxation of the driving pressure towards the balance with supply (stable for any dt),
            // cut where the pressure has changed enough for the conduit to flow differently.
            double conductance = now.drainM3PerS / now.drivingPressurePa;
            double balance = c.supplyRateM3PerS / conductance, relaxationS = capacity / conductance;
            double gap = Math.abs(now.drivingPressurePa - balance);
            double allowed = MAX_CHANGE_PER_SUBSTEP * now.drivingPressurePa;
            dt = gap > allowed ? Math.min(left, -relaxationS * Math.log(1 - allowed / gap)) : left;
            double change = (now.drivingPressurePa - balance) * Math.expm1(-dt / relaxationS);
            double erupted = c.supplyRateM3PerS * dt - capacity * change;
            overpressurePa += change;
            now.scaleRates(erupted / (now.drainM3PerS * dt));
            eruptionElapsedS += dt;
            classifier.observe(now, dt);
            vent.add(now, dt / dtS);
        }

        // Voight (1988): the quake rate grows as 1/(distance to failure).
        double stress = Math.clamp(overpressurePa / wallStrengthPa, 0, 0.99);
        double quakes = c.backgroundQuakesPerDay / (1 - stress);
        double tremor = c.seismicEfficiency * vent.drainM3PerS * vent.drivingPressurePa;
        double uplift = (1 - c.poissonRatio) * overpressurePa * 3 * c.chamberVolumeM3
                / (4 * Math.PI * c.shearModulusPa * c.chamberDepthM * c.chamberDepthM);
        Unrest unrest = new Unrest(quakes, tremor, uplift, passiveGas + vent.gasKgPerS);
        return new Step(vent, unrest, started, ended);
    }

    /**
     * Whether the chamber can push magma up an edifice this high above the vent's base: what drives
     * the conduit (overpressure plus buoyancy, as in {@link Conduit}) against the weight of a
     * bubble-free magma column in the cone; the chamber is assumed too deep to feel the cone's
     * weight. If not, the dike breaks out on the flank instead (Pinel & Jaupart 2004).
     */
    public boolean reachesSummit(double edificeHeightM) {
        double g = Magma.GRAVITY, rho = magma.density();
        return overpressurePa + (config.crustDensityKgPerM3 - rho) * g * config.chamberDepthM >= rho * g * edificeHeightM;
    }

    /** Whether the chamber is drained so far that its roof founders (caldera collapse). */
    public boolean roofFails() {
        return overpressurePa <= -config.roofStrengthPa;
    }

    /**
     * Recharge mixing, cooling, crystallisation and crystal settling, gas loss. Returns the gas
     * leaking from the chamber to the surface (kg/s).
     */
    private double evolve(double dtS, double chamberPressure) {
        MagmaSystemConfig c = config;
        Magma s = c.supply;
        double fresh = 1 - Math.exp(-c.supplyRateM3PerS * dtS / c.chamberVolumeM3);
        double silica = magma.silicaWt() + (s.silicaWt() - magma.silicaWt()) * fresh;
        double water = magma.waterWt() + (s.waterWt() - magma.waterWt()) * fresh;
        double temperature = magma.temperatureC() + (s.temperatureC() - magma.temperatureC()) * fresh;
        temperature = c.hostTemperatureC + (temperature - c.hostTemperatureC) * Math.exp(-dtS / c.coolingTimeS);

        // Crystals settle out; the melt regrows them to equilibrium. They take less SiO2 and no
        // water, so the remaining melt becomes more silicic and wetter (fractional crystallisation).
        double crystals = magma.crystalFraction() * Math.exp(-dtS / c.crystalSettlingTimeS);
        double target = c.equilibriumCrystals(new Magma(silica, temperature, water, 0));
        double grown = (target - crystals) / (1 - target); // per mass of remaining melt
        silica = Math.clamp(silica + c.crystalSilicaDeficitWt * grown, 40, 78);
        water *= 1 + grown;

        double excess = Math.max(0, water - Magma.waterSolubilityWt(chamberPressure));
        double lost = excess * (1 - Math.exp(-dtS / c.degassingTimeS));
        water -= lost;
        magma = new Magma(silica, temperature, water, target);
        return lost / 100 * magma.density() * c.chamberVolumeM3 / dtS;
    }
}
