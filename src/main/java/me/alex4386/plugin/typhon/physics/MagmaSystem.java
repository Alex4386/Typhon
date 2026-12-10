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

    /** Advances the system by {@code dtS} physical seconds. */
    public Step step(double dtS, VentEnvironment env) {
        MagmaSystemConfig c = config;
        double lithostatic = c.atmosphericPressurePa + c.crustDensityKgPerM3 * Magma.GRAVITY * c.chamberDepthM;
        double passiveGas = evolve(dtS, lithostatic + overpressurePa);

        // Exsolved gas makes the chamber far more compressible than melt and rock alone.
        double chamberPressure = lithostatic + overpressurePa;
        double exsolved = Math.max(0, magma.waterWt() - Magma.waterSolubilityWt(chamberPressure)) / 100;
        double gasVolume = Conduit.porosity(exsolved, magma.density(),
                Magma.WATER_GAS_CONSTANT * magma.temperatureK(), chamberPressure);
        double capacity = (c.compressibilityPerPa + gasVolume / chamberPressure) * c.chamberVolumeM3; // m³/Pa

        boolean was = erupting;
        boolean open = erupting || overpressurePa >= wallStrengthPa;
        VentOutput vent = new VentOutput();
        if (open) {
            VentOutput now = Conduit.solve(c, magma, overpressurePa, env);
            open = now.ascentSpeedMPerS >= c.freezingSpeedMPerS();
            if (open) {
                // Exact relaxation of the driving pressure towards the balance with supply (stable for any dt).
                double conductance = now.drainM3PerS / now.drivingPressurePa;
                double balance = c.supplyRateM3PerS / conductance;
                double driveAfter = balance
                        + (now.drivingPressurePa - balance) * Math.exp(-conductance * dtS / capacity);
                double change = driveAfter - now.drivingPressurePa;
                double erupted = c.supplyRateM3PerS * dtS - capacity * change;
                overpressurePa += change;
                vent = now.scaleRates(erupted / (now.drainM3PerS * dtS));
            }
        }
        // A wall that fails without magma able to reach the surface bleeds the excess into dikes that freeze.
        if (!open) overpressurePa = Math.min(overpressurePa + c.supplyRateM3PerS * dtS / capacity,
                Math.max(overpressurePa, wallStrengthPa));

        erupting = open;
        if (erupting && !was) {
            eruptionElapsedS = 0;
            classifier.reset();
        }
        if (erupting) {
            eruptionElapsedS += dtS;
            classifier.observe(vent, dtS);
        }
        if (was && !erupting) wallStrengthPa = drawWallStrength(); // the wall heals to a new strength

        // Voight (1988): the quake rate grows as 1/(distance to failure).
        double stress = Math.clamp(overpressurePa / wallStrengthPa, 0, 0.99);
        double quakes = c.backgroundQuakesPerDay / (1 - stress);
        double tremor = c.seismicEfficiency * vent.drainM3PerS * vent.drivingPressurePa;
        double uplift = (1 - c.poissonRatio) * overpressurePa * 3 * c.chamberVolumeM3
                / (4 * Math.PI * c.shearModulusPa * c.chamberDepthM * c.chamberDepthM);
        Unrest unrest = new Unrest(quakes, tremor, uplift, passiveGas + vent.gasKgPerS);
        return new Step(vent, unrest, erupting && !was, was && !erupting);
    }

    /**
     * Whether the chamber can push magma up an edifice this high above the vent's base (bubble-free
     * magma column; the chamber is assumed too deep to feel the cone's weight). If not, the dike
     * breaks out on the flank instead (Pinel & Jaupart 2004).
     */
    public boolean reachesSummit(double edificeHeightM) {
        return overpressurePa >= magma.density() * Magma.GRAVITY * edificeHeightM;
    }

    /** Whether the eruption has drained the chamber so far that its roof founders (caldera collapse). */
    public boolean roofFails() {
        return erupting && overpressurePa <= -config.roofStrengthPa;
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
