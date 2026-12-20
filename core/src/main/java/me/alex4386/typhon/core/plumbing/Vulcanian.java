package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.products.Launcher;

/**
 * A Vulcanian explosion (products plan P17b): a dome plug that failed ({@link DomePlug#failed}) is thrown out with the
 * gas-charged magma under it, and the conduit is empty down to where that magma stopped breaking up.
 *
 * <p>What breaks up. The failure takes the plug's load off the column under it at once: every level of the column sees
 * the pressure under the plug drop away, Δp = p_fail (a quasi-static unload of a stiff column, flag). Spieler et al. (2004,
 * eq. 4, read) find magma of porosity φ breaks up under a sudden decompression of at least σ_m/φ, σ_m ≈ 1 MPa (their
 * Table 2: 0.995 MPa). Down the column the gas the flow kept (n kg per kg of melt, ideal and isothermal, flag: the water
 * still dissolved is not let out) fills φ = c/(P + c), c = ρ n R T, which falls as the pressure P grows. The front stops
 * where φ = σ_m/Δp, at P* = c (Δp/σ_m − 1), or at the conduit's inlet. Down to there dP/dz = ρ (1 − φ) g, so the depth is
 * z = [(P − P_b) + c ln(P/P_b)]/(ρ g) and the melt thrown out A (P − P_b)/g. Diller et al. (2006, read) read the Soufrière
 * Hills explosions the same way: the plug and the &gt; 20 % porous magma under it, Spieler's 5–7 MPa.
 *
 * <p>The plug itself breaks up where its own vesicles pass the same test, else it leaves as dense blocks (Diller et al.:
 * the dense ballistic blocks of the 1997 explosions).
 *
 * <p>How fast. What is thrown out bursts into the air as in a shock tube ({@link Launcher#shockTubeSpeed}), its driver
 * the dusty gas of the gas and all the solids: gas constant n_mix R and heat-capacity ratio
 * (n c_p + (1 − n) c_s)/(n c_v + (1 − n) c_s), n_mix its gas share by mass (the pseudo-gas of Woods 1995, as the shock tube
 * frame of Alatorre-Ibargüengoitia et al. 2011; flag: the solids keep pace with the gas). The gas is the column's and what
 * the plug's vesicles hold at the pressure under it. The blocks are dragged from rest over the plug's height by the
 * mixture at that speed ({@link Launcher#gasDragLaunch}); the broken-up magma leaves at it. The explosion lasts as long as
 * the vent takes to pass its mass at the choked flux of the dusty gas, G* = P_b e^(−1/2)/√(n_mix R T) (the γ → 1 limit of
 * choked flow, flag: one rate, no decay; the record's minutes of high intensity then tens of minutes of decay are not
 * modelled). Its mass rate is what comes out, not chosen.
 *
 * <p>Its energy, for the crater: the work the pressure does lifting the plug out, Δp A h, and the gas's isothermal
 * expansion to the air, m_g R T ln(P_b/P_air) (an upper bound, flag).
 *
 * <p>Its air blast (products plan P17d): the work its gas does expanding from P_b to the air as the dusty gas the launch
 * takes, adiabatic with the mixture's heat-capacity ratio ({@link me.alex4386.typhon.core.products.BlastWave#expansionJ}):
 * the solids' heat keeps the gas warm, so it lies between the steam's adiabatic work and the isothermal bound. The plug's
 * lift is not in it (it goes into the blocks).
 *
 * @param pressurePa the pressure under the plug when it failed (Pa, over the air's)
 * @param baseDepthM the plug's base below the vent (m)
 * @param fragmentationDepthM how deep the conduit is emptied (m below the vent): the plug's base where nothing under it breaks up
 * @param plugKg the plug's rock
 * @param columnKg the melt (with its crystals) broken up under the plug
 * @param gasKg the gas let out with it
 * @param plugFragments whether the plug breaks up too, rather than leaving as blocks
 * @param gasSpeedMPerS the mixture's speed behind the shock (m/s)
 * @param blockSpeedMPerS the plug's blocks' launch speed (m/s)
 * @param columnSpeedMPerS the broken-up mixture's exit speed (m/s)
 * @param durationS how long the explosion lasts (s)
 * @param energyJ its energy, for the crater
 * @param blastJ the energy of its air blast
 */
public record Vulcanian(double pressurePa, double baseDepthM, double fragmentationDepthM, double plugKg, double columnKg, double gasKg,
                        boolean plugFragments, double gasSpeedMPerS, double blockSpeedMPerS, double columnSpeedMPerS, double durationS,
                        double energyJ, double blastJ) {
    /**
     * σ_m of Spieler et al. (2004) eq. 4, ΔP_fr = σ_m/φ: the effective tensile strength of the bubbly matrix their 32 rock
     * samples fit best, 0.995 MPa (Table 2; ± about 0.25 MPa with open or total porosity). Not the rock's tensile strength.
     */
    public static final double FRAGMENTATION_STRENGTH_PA = 0.995e6;
    /** Magmatic steam: heat-capacity ratio (ideal, dry; as the steam blasts' in BombField, flag) and gas constant. */
    static final double STEAM_GAMMA = 1.33, AIR_GAMMA = 1.4, AIR_R = 287.05;
    /** Numerical, not physics: bisections of the front's pressure where the conduit's inlet stops it. */
    private static final int BISECTIONS = 100;

    /** The solids thrown out: the plug and the broken-up melt (kg). */
    public double solidsKg() {
        return plugKg + columnKg;
    }

    /** All it throws out (kg): the solids and the gas. */
    public double massKg() {
        return plugKg + columnKg + gasKg;
    }

    /** Its mean mass rate over its duration (kg/s). */
    public double massRateKgPerS() {
        return durationS > 0 ? massKg() / durationS : 0;
    }

    /**
     * The explosion of a failed plug.
     *
     * @param conduitLengthM the conduit's length below the vent (m): the front stops at its inlet
     * @param airPa,airK the air over the vent
     * @param config the clasts' size ({@link ConduitConfig#bombSizeM}), drag and heat capacity
     */
    public static Vulcanian of(DomePlug p, double conduitLengthM, double airPa, double airK, ConduitConfig config) {
        double dp = Math.max(0, p.failurePa), base = airPa + dp, rt = Magma.WATER_GAS_CONSTANT * p.temperatureK;
        double rho = p.columnDensityKgPerM3, n = Math.max(0, p.gasMassFraction), c = rho * n * rt, g = Magma.GRAVITY;
        double end = base;
        if (dp > FRAGMENTATION_STRENGTH_PA && c > 0) {
            double star = c * (dp / FRAGMENTATION_STRENGTH_PA - 1);
            if (star > base) {
                double most = Math.max(0, conduitLengthM - p.baseDepthM);
                if (depthBelow(star, base, c, rho) <= most) {
                    end = star;
                } else {
                    double lo = base, hi = star;
                    for (int i = 0; i < BISECTIONS; i++) {
                        double mid = 0.5 * (lo + hi);
                        if (depthBelow(mid, base, c, rho) <= most) lo = mid;
                        else hi = mid;
                    }
                    end = lo;
                }
            }
        }
        double columnKg = p.areaM2 * (end - base) / g;
        double fragmentation = p.baseDepthM + depthBelow(end, base, c, rho);
        double plugPorosity = Math.clamp(1 - p.rockDensityKgPerM3 / rho, 0, 1), h = p.heightM();
        boolean plugFragments = dp > 0 && plugPorosity * dp >= FRAGMENTATION_STRENGTH_PA;
        // the gas: the column's, and the plug's vesicles' at the pressure under it (flag: connected to the magma's)
        double gasKg = n * columnKg + plugPorosity * (p.massKg / p.rockDensityKgPerM3) * base / rt;
        double total = p.massKg + columnKg + gasKg, mix = total > 0 ? gasKg / total : 0;
        double speed = 0, blocks = 0, duration = 1, blast = 0;
        if (mix > 0) {
            double cs = config.clastHeatCapacityJPerKgK, cp = STEAM_GAMMA / (STEAM_GAMMA - 1) * Magma.WATER_GAS_CONSTANT;
            double gamma = (mix * cp + (1 - mix) * cs) / (mix * (cp - Magma.WATER_GAS_CONSTANT) + (1 - mix) * cs);
            speed = Launcher.shockTubeSpeed(base, gamma, Math.sqrt(gamma * mix * rt), airPa, AIR_GAMMA, Math.sqrt(AIR_GAMMA * AIR_R * airK));
            if (!plugFragments) blocks = Launcher.gasDragLaunch(config.bombSizeM, p.rockDensityKgPerM3, config.clastDragCoefficient, h, speed, speed,
                    base, airPa, rt, 0);
            double flux = base * Math.exp(-0.5) / Math.sqrt(mix * rt) * p.areaM2; // kg/s, choked
            duration = total / flux;
            blast = me.alex4386.typhon.core.products.BlastWave.expansionJ(gasKg, Magma.WATER_GAS_CONSTANT, p.temperatureK, gamma, base, airPa);
        }
        double energy = dp * p.areaM2 * h + (gasKg > 0 && base > airPa ? gasKg * rt * Math.log(base / airPa) : 0);
        return new Vulcanian(dp, p.baseDepthM, fragmentation, p.massKg, columnKg, gasKg, plugFragments, speed, blocks, speed, duration, energy, blast);
    }

    /** Depth below the plug's base at which the column's pressure is P (m): [(P − P_b) + c ln(P/P_b)]/(ρ g). */
    static double depthBelow(double pressurePa, double basePa, double c, double rho) {
        if (!(pressurePa > basePa)) return 0;
        return (pressurePa - basePa + c * Math.log(pressurePa / basePa)) / (rho * Magma.GRAVITY);
    }

    /**
     * What the vent puts out over the explosion, as rates over its {@link #durationS} (kg/s), its column solved
     * ({@link Conduit#column}): the blocks as ballistic clasts at their launch speed, the broken-up magma and its gas up the
     * column, which decides what of it rises as ash, falls back as bombs, or collapses into density currents. The
     * fragments' sizes are the conduit's ash median and sorting (flag: no grain size of decompression fragmentation read);
     * the jet carries those its speed lifts.
     *
     * @param m the magma (its viscosity degassed, its density, its gas)
     */
    public VentOutput output(Magma m, ConduitConfig config, Column.Air air) {
        VentOutput o = new VentOutput();
        if (!(durationS > 0)) return o;
        double t = durationS, rt = Magma.WATER_GAS_CONSTANT * m.temperatureK();
        double broken = columnKg + (plugFragments ? plugKg : 0), blocks = plugFragments ? 0 : plugKg;
        o.massRateKgPerS = massKg() / t;
        o.magmaDensityKgPerM3 = m.density();
        o.drainM3PerS = solidsKg() / m.density() / t;
        o.exitViscosityPaS = m.viscosity(0);
        o.exitTemperatureK = m.temperatureK();
        o.fragmentationDepthM = Math.max(fragmentationDepthM, Double.MIN_VALUE);
        o.porosity = config.fragmentationPorosity;
        o.residualWaterWt = 0;
        o.ascentSpeedMPerS = columnSpeedMPerS;
        o.grainMedianM = config.ashMedianM;
        o.grainSigmaPhi = config.clastSigmaPhi;
        double gasDensity = air.pressurePa() / rt;
        o.carriedSizeM = Math.min(config.bombSizeM, 3 * config.clastDragCoefficient * gasDensity * columnSpeedMPerS * columnSpeedMPerS
                / (4 * config.clastDensityKgPerM3 * Magma.GRAVITY));
        o.columnGrainMedianM = config.ashMedianM;
        o.bombDiameterM = config.bombSizeM;
        if (blocks > 0) {
            o.bombKgPerS = blocks / t;
            o.bombsPerS = o.bombKgPerS / (config.clastDensityKgPerM3 * Math.PI / 6 * Math.pow(config.bombSizeM, 3));
            o.jetSpeedMPerS = o.bombSpeedMPerS = blockSpeedMPerS;
        } else {
            o.jetSpeedMPerS = columnSpeedMPerS;
        }
        double up = broken + gasKg;
        o.exitGasFraction = up > 0 ? gasKg / up : 0;
        o.columnKgPerS = up / t;
        o.columnGasKgPerS = gasKg / t;
        o.columnSpeedMPerS = columnSpeedMPerS;
        o.columnTemperatureK = m.temperatureK();
        o.gasKgPerS = o.h2oKgPerS = gasKg / t;
        return Conduit.column(o, air, config);
    }
}
