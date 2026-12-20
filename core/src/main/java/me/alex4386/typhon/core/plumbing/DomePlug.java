package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A plug of degassed, crystal-jammed magma in the top of a pipe conduit (products plan P17a), moved by the magma
 * under it as Iverson (2008, USGS PP 1750 ch. 21) models the Mount St Helens spine of 2004–5 (his SPASM model).
 *
 * <p>The plug forms while the magma still flows (Voight et al. 1999): where the melt that leaves the vent
 * unfragmented has lost so much water that its crystals reach {@link Magma#MAX_PACKING}, it jams. Its base is
 * where the rising melt reaches that water content ({@link #form}).
 *
 * <p>Three equations move it (Iverson eqs. 14–16), with the plug's top at the vent:
 * <ul>
 * <li>m du/dt = pA − mg − F(u) − ρB u: the magma's pressure p on the base of area A against the weight and the
 * friction F on the walls; what accretes at the base joins at rest;</li>
 * <li>V (α₁ + α₂) dp/dt = Q − RB − Au: the magma under the plug is compressed by the inflow Q and relieved as the
 * plug rises and the base solidifies at B, with R = 1 − ρ/ρ_r;</li>
 * <li>dV/dt = α₁/(α₁ + α₂) (Au + RB − Q) + Q − B, and dm/dt = ρB − ρ_r A u: the base grows the plug, and the
 * rock that rises past the vent leaves it for the dome over it, which is the lava field's.</li>
 * </ul>
 * Friction is rate weakening (eq. 12): F = sgn(u) λ μ₀ m g [1 + c sinh⁻¹(|u|/u_ref)], and at u = 0 it holds anything
 * up to λ μ₀ m g either way. That jump turns the growing oscillations into stick-slip cycles: the plug sticks while
 * the inflow raises p to the static limit p₀ = (mg + λ μ₀ m g)/A (eq. 19), slips a few millimetres, and sticks again.
 * Each stick after a slip drops the shear force on the margin at once: a drumbeat quake.
 *
 * <p>The gas under it can break it instead (products plan P17b): where the pressure reaches its rock's tensile strength
 * over its weight, σ_t + ρ_r g h, before the static limit, it fails ({@link #failed}) and is thrown out as a
 * {@link Vulcanian} explosion. That is a plug whose friction holds more than its strength, λ μ₀ m g/A &gt; σ_t: a light,
 * tall plug of weak rock explodes, a dense one slides.
 *
 * <p>A stick is taken in closed form (eqs. 51–54, with the plug's growth over it), a slip by fourth-order
 * Runge–Kutta at a fixed share of the natural time scale t₀ = √(m (α₁ + α₂) V)/A (eq. 25). Once two cycles in a step
 * repeat, the rest of the step is taken as whole cycles of the last one: the limit cycle is an attractor, so a vent
 * costs a few cycles per step at any time scale.
 *
 * <p>Pure state; nothing random. The plumbing makes it ({@link #form}), feeds it each step ({@link #step}) and tells
 * its quakes ({@link #takeQuakes}).
 */
public final class DomePlug {
    /**
     * Static friction coefficient μ₀ of the plug's gouge: Iverson Table 4, 0.4–0.5 from the ring-shear tests of Moore et
     * al. (2008); his baseline 0.5. Flagged (thresholds table).
     */
    public static final double STATIC_FRICTION = 0.5;
    /**
     * Rate dependence c of the friction (eq. 12; Table 4 −0.01..0.01): Iverson's baseline −1.71e-4, which with u_ref gives
     * his damping index D = −2 at Mount St Helens, the case whose drumbeats match the record. Flagged.
     */
    public static final double RATE_DEPENDENCE = -1.71e-4;
    /** Reference speed u_ref of the friction (m/s; Table 4 7e-8..7e-5): Iverson's baseline 0.1 Q/A of Mount St Helens. Flagged. */
    public static final double REFERENCE_SPEED_M_PER_S = 6.667e-6;
    /**
     * Numerical, not physics: slip steps per natural time scale t₀. Iverson stepped 1e-4..1e-2 s at t₀ ≈ 1.6 s; 200 a t₀
     * keeps the period, slip and drop of his baseline within a part in a thousand of finer steps.
     */
    static final int SLIP_STEPS_PER_T0 = 200;
    /** Numerical, not physics: bisections of a slip's end (u = 0) within its last step, and of a stick's end. */
    static final int BISECTIONS = 60;
    /** Numerical, not physics: two cycles in a row whose period and slip agree to this share are the limit cycle. */
    static final double CYCLE_TOLERANCE = 1e-6;
    /**
     * Numerical, not physics: the cycles stepped in one step before the last is taken as the limit cycle whether or not
     * the two last agree (the plug's mass drifting with an unbalanced accretion keeps them apart by a little).
     */
    static final int MAX_STEPPED_CYCLES = 32;
    /** Numerical, not physics: the largest share the plug's mass or the conduit's volume may change by in one batch of cycles. */
    static final double MAX_BATCH_CHANGE = 1e-3;
    /**
     * Numerical, not physics: a slip whose speed stays within this share of the steady speed (Q − RB)/A over a whole t₀
     * is steady sliding (Iverson eq. 20, a plug whose friction damps the cycles), taken in closed form for the rest of
     * the step.
     */
    static final double STEADY_TOLERANCE = 1e-4;
    /** Numerical, not physics: the share by which forces computed two ways may differ at the static limit by rounding. */
    static final double LIMIT_ROUNDING = 1e-12;

    // what the plug is, set when it forms
    /** Area of the plug's base A, the pipe's cross-section (m²). */
    public double areaM2;
    /** Bulk density of the plug's rock ρ_r (kg/m³). */
    public double rockDensityKgPerM3;
    /** Bulk density of the magma under it ρ, with its bubbles at the base's pressure (kg/m³). */
    public double magmaDensityKgPerM3;
    /** Density of the magma column from the conduit's inlet to the plug (kg/m³), bubble-free, for {@link #inletOverpressurePa}. */
    public double columnDensityKgPerM3;
    /** Depth of the plug's base below the vent when it formed (m). */
    public double baseDepthM;
    /** λ: the normal force on the margin over the plug's weight (eq. 12), from the static balance when it formed. */
    public double lambda;
    /** Compressibility of the magma α₁ and compliance of the conduit α₂ (1/Pa; eqs. 7, 9). */
    public double alpha1PerPa, alpha2PerPa;
    /** Shear modulus of the wall rock (Pa), for the quakes' moment. */
    public double shearModulusPa;
    /**
     * Tensile strength σ_t of the plug's rock (Pa; products plan P17b): the gas under the plug breaks it once it passes
     * σ_t + ρ_r g h ({@link #failureLimitPa}). Infinite for a plug that only slides (Iverson's, in tests).
     */
    public double tensileStrengthPa = Double.POSITIVE_INFINITY;
    /** Free gas the magma under the plug holds (kg per kg of melt), and its temperature (K): what an explosion lets out. */
    public double gasMassFraction, temperatureK;

    // the state
    /** Plug mass m (kg), speed u (m/s, up), pressure p of the magma at its base (Pa) and the conduit volume V under it (m³). */
    public double massKg, speedMPerS, pressurePa, volumeM3;
    /** How far the plug has risen since it formed (m), and where the slip under way (or the last) started. */
    public double displacementM, slipFromM;

    // what feeds it, set each step
    /** Inflow Q and basal solidification B (m³/s of magma at {@link #magmaDensityKgPerM3}). */
    double inflowM3PerS, accretionM3PerS;
    /**
     * The weight of the lava standing over the vent on the plug's top (Pa; products plan P17c), set by the plumbing each
     * step: the plug lifts it to move, and it confines the plug against the gas. A dome that collapses unloads it, which
     * lowers both the static limit and the failure limit: the collapse-then-explosion of Soufrière Hills 1997 (Voight et
     * al. 1999; Voight &amp; Elsworth 2000).
     */
    public double loadPa;

    // books
    /** Slips since it formed, magma mass that came in, rock mass that rose past the vent (kg). */
    public long slips;
    public double inflowKg, extrudedKg;
    /** The last slip's force drop (N) and slip (m), and the slips not yet told as quakes. */
    public double lastDropN, lastSlipM;
    /**
     * The largest acceleration of the plug in its last slip (m/s²; products plan P17c): what the slip shakes the dome over it
     * with at the plug's margin.
     */
    public double lastPeakAccelMPerS2;
    /** The largest acceleration of the slip under way (m/s²); saved, since a step can end within a slip. */
    private double peakAccel;
    long quakesOwed;
    /**
     * Whether the plug has failed (products plan P17b): the pressure under it reached {@link #failureLimitPa} before its
     * static limit. It moves no more; the plumbing throws it out as a Vulcanian explosion ({@link Vulcanian}).
     */
    public boolean failed;
    /** The pressure under the plug when it failed (Pa, over the air's). */
    public double failurePa;

    /** c and u_ref of the friction: the constants, open to tests (Iverson's free period is for c = 0). Not saved. */
    double rateDependence = RATE_DEPENDENCE, referenceSpeedMPerS = REFERENCE_SPEED_M_PER_S;

    /** Whether repeating cycles are taken whole ({@link #step}); off only to check that against stepping them. */
    boolean batching = true;

    /** The pressure at which a stuck plug moves: the static limit p₀ = m g (1 + λ μ₀)/A (Pa; eq. 19). */
    public double staticLimitPa() {
        return massKg * Magma.GRAVITY * (1 + lambda * STATIC_FRICTION) / areaM2 + loadPa;
    }

    /** Height of the plug (m): its mass over ρ_r A. */
    public double heightM() {
        return massKg / (rockDensityKgPerM3 * areaM2);
    }

    /**
     * The pressure under the plug that breaks it (Pa; products plan P17b): its tensile strength over its weight, σ_t + ρ_r g h
     * (Voight et al. 1999: the threshold of 3–8 MPa near the 4 MPa tensile strength of intact Soufrière Hills andesite).
     * Below the static limit {@link #staticLimitPa} it fails before it slides: a plug whose friction holds more than its
     * rock's strength, λ μ₀ m g / A &gt; σ_t, explodes; one that holds less slides as Iverson's does.
     */
    public double failureLimitPa() {
        return tensileStrengthPa + massKg * Magma.GRAVITY / areaM2 + loadPa;
    }

    /**
     * The overpressure at the conduit's inlet (above the rock's weight there) that holds the magma under the plug at
     * its static limit (Pa): p₀ + ρ g (L − d) − ρ_c g L, with the column bubble-free (flag).
     */
    public double inletOverpressurePa(double conduitLengthM, double crustDensityKgPerM3) {
        double below = Math.max(0, conduitLengthM - baseDepthM);
        return staticLimitPa() + columnDensityKgPerM3 * Magma.GRAVITY * below - crustDensityKgPerM3 * Magma.GRAVITY * conduitLengthM;
    }

    /** Natural time scale t₀ = √(m (α₁ + α₂) V)/A (s; eq. 25): the free period is 2π t₀. */
    public double naturalTimeS() {
        return Math.sqrt(massKg * (alpha1PerPa + alpha2PerPa) * volumeM3) / areaM2;
    }

    /** Area of the plug's margin in the conduit (m²): the perimeter of a circle of area A over the plug's height. */
    double marginAreaM2() {
        double height = massKg / (rockDensityKgPerM3 * areaM2);
        return 2 * Math.sqrt(Math.PI * areaM2) * height;
    }

    /**
     * Seismic moment of the last slip (N m): M₀ = G A_margin s, the definition, for the plug's whole margin slipping
     * by s as the rigid plug does. An upper bound: the drumbeats of Mount St Helens were Md ≤ 2, and less than a
     * thousandth of the friction's work radiated (Iverson). Flagged.
     */
    public double lastMomentNm() {
        return shearModulusPa * marginAreaM2() * lastSlipM;
    }

    /**
     * Crystal fraction of a melt degassed to {@code waterWt} (wt%): its phenocrysts, or the crystals that melt holds in
     * equilibrium at its temperature with that water ({@link PhaseModel#meltFraction}), whichever is more. Degassing
     * raises the liquidus, and microlites grow (Voight et al. 1999). Equilibrium is the slow-ascent limit (flag).
     */
    public static double degassedCrystals(Magma m, double waterWt) {
        return Math.max(Math.clamp(m.crystalFraction(), 0, 1), 1 - PhaseModel.meltFraction(m.temperatureC(), m.silicaWt(), waterWt));
    }

    /** Whether a melt degassed to {@code waterWt} jams: its crystals reach {@link Magma#MAX_PACKING}. */
    public static boolean jams(Magma m, double waterWt) {
        return degassedCrystals(m, waterWt) >= Magma.MAX_PACKING;
    }

    /**
     * The pressure at which the rising melt has degassed to where it jams (Pa): it holds what {@link Magma#waterSolubilityWt}
     * lets it there (equilibrium degassing, flag). The magma's own saturation pressure where it jams with all its water;
     * 0 where it never jams.
     */
    public static double jamPressurePa(Magma m) {
        double water = Math.max(0, m.waterWt());
        if (jams(m, water)) return Magma.waterSaturationPa(water);
        if (!jams(m, 0)) return 0;
        double lo = 0, hi = water; // jams at lo, not at hi
        for (int i = 0; i < BISECTIONS; i++) {
            double mid = 0.5 * (lo + hi);
            if (jams(m, mid)) lo = mid;
            else hi = mid;
        }
        return Magma.waterSaturationPa(lo);
    }

    /**
     * The plug a pipe conduit's flow forms, or null where it forms none: where the magma left the vent unfragmented
     * and so degassed that it jams ({@link #jams} at {@link VentOutput#residualWaterWt}).
     * <ul>
     * <li>Its base is at the depth of the rock's weight at {@link #jamPressurePa}: the conduit's magma is near the
     * rock's pressure (Iverson), flag. No plug where that is at or below the conduit's inlet.</li>
     * <li>Its rock is the magma less the vesicles the lava leaves with ({@link VentOutput#porosity}); its mass ρ_r A d.</li>
     * <li>λ from the static balance at the rock's pressure, λ = (1/μ₀)(p A/(m g) − 1) = (ρ_c/ρ_r − 1)/μ₀ (Iverson after
     * eq. 12), 0 where the rock is as dense as the crust.</li>
     * <li>The magma under it holds the free gas the flow kept to the vent ({@link VentOutput#exitGasFraction}), as steam at
     * the base's pressure. α₁ is φ/p of that gas (isothermal) and the melt's own compressibility for the rest; α₂ = 1/G,
     * the compliance of a cylindrical hole in plane strain.</li>
     * </ul>
     * It starts at rest at its static limit.
     */
    public static DomePlug form(Magma m, VentOutput out, double radiusM, double conduitLengthM, double crustDensityKgPerM3,
                                double shearModulusPa, double meltCompressibilityPerPa) {
        return form(m, out, radiusM, conduitLengthM, crustDensityKgPerM3, shearModulusPa, meltCompressibilityPerPa, Double.POSITIVE_INFINITY);
    }

    /**
     * {@link #form} with the tensile strength of its rock (Pa; products plan P17b): the gas under it breaks it at
     * {@link #failureLimitPa}. A plug that forms at its static limit above that fails at once.
     */
    public static DomePlug form(Magma m, VentOutput out, double radiusM, double conduitLengthM, double crustDensityKgPerM3,
                                double shearModulusPa, double meltCompressibilityPerPa, double tensileStrengthPa) {
        if (m == null || out == null || !(out.massRateKgPerS > 0) || out.fragmentationDepthM > 0) return null;
        if (!jams(m, out.residualWaterWt)) return null;
        double jam = jamPressurePa(m);
        double depth = jam / (crustDensityKgPerM3 * Magma.GRAVITY);
        if (!(jam > 0) || !(depth < conduitLengthM) || !(radiusM > 0)) return null;
        DomePlug p = new DomePlug();
        p.areaM2 = Math.PI * radiusM * radiusM;
        p.rockDensityKgPerM3 = m.density() * (1 - Math.clamp(out.porosity, 0, 0.9));
        // the gas the flow kept (its Darcy and slug losses taken), as steam at the base's pressure
        double melt = m.density(), perKg = Math.max(0, out.exitGasFraction) * Magma.WATER_GAS_CONSTANT * m.temperatureK() / jam;
        p.magmaDensityKgPerM3 = melt / (1 + melt * perKg);
        p.columnDensityKgPerM3 = melt;
        p.baseDepthM = depth;
        p.lambda = Math.max(0, (crustDensityKgPerM3 / p.rockDensityKgPerM3 - 1) / STATIC_FRICTION);
        double gas = melt * perKg / (1 + melt * perKg);
        p.alpha1PerPa = gas / jam + (1 - gas) * meltCompressibilityPerPa;
        p.alpha2PerPa = 1 / shearModulusPa;
        p.shearModulusPa = shearModulusPa;
        p.tensileStrengthPa = tensileStrengthPa > 0 ? tensileStrengthPa : Double.POSITIVE_INFINITY;
        p.gasMassFraction = Math.max(0, out.exitGasFraction);
        p.temperatureK = m.temperatureK();
        p.massKg = p.rockDensityKgPerM3 * p.areaM2 * depth;
        p.volumeM3 = p.areaM2 * (conduitLengthM - depth);
        p.pressurePa = p.staticLimitPa();
        return p;
    }

    /**
     * Advances the plug {@code dtS} seconds under an inflow of {@code inflowM3PerS} (m³/s of magma at its base's density)
     * of which {@code accretionM3PerS} solidifies onto its base. Slips are booked and owed as quakes.
     */
    public void step(double dtS, double inflowM3PerS, double accretionM3PerS) {
        inflowM3PerS = Math.max(0, inflowM3PerS);
        accretionM3PerS = Math.max(0, accretionM3PerS);
        this.inflowM3PerS = inflowM3PerS;
        this.accretionM3PerS = accretionM3PerS;
        inflowKg += magmaDensityKgPerM3 * inflowM3PerS * Math.max(0, dtS);
        double left = dtS;
        // the cycle marks: the state at the last two slip starts within this step
        boolean marked = false, hasDelta = false;
        double mt = 0, mp = 0, mv = 0, mm = 0, mx = 0, dt = 0, dp = 0, dv = 0, dm = 0, dx = 0;
        int cycles = 0;
        while (left > 0 && !failed) {
            if (speedMPerS == 0) {
                double t = stickUntilSlip(left);
                left -= t;
                if (left <= 0 || failed) break;
                // a slip starts: a cycle mark
                double now = dtS - left;
                if (marked) {
                    double ct = now - mt, cp = pressurePa - mp, cv = volumeM3 - mv, cm = massKg - mm, cx = displacementM - mx;
                    cycles++;
                    boolean repeats = hasDelta && Math.abs(ct - dt) <= CYCLE_TOLERANCE * ct && Math.abs(cx - dx) <= CYCLE_TOLERANCE * Math.abs(cx);
                    dt = ct;
                    dp = cp;
                    dv = cv;
                    dm = cm;
                    dx = cx;
                    hasDelta = true;
                    if (batching && (repeats || cycles >= MAX_STEPPED_CYCLES) && ct > 0) {
                        long n = (long) Math.floor(left / ct);
                        if (dm != 0) n = Math.min(n, (long) Math.floor(MAX_BATCH_CHANGE * massKg / Math.abs(dm)));
                        if (dv != 0) n = Math.min(n, (long) Math.floor(MAX_BATCH_CHANGE * volumeM3 / Math.abs(dv)));
                        // a growing plug whose friction comes to hold more than its strength fails at the next stick: the
                        // batch stops short of that mass, and the cycles past it are stepped
                        double failing = Double.isFinite(tensileStrengthPa) ? tensileStrengthPa * areaM2 / (lambda * STATIC_FRICTION * Magma.GRAVITY) : 0;
                        if (dm > 0 && failing > 0) n = Math.min(n, (long) Math.floor((failing - massKg) / dm) - 1);
                        if (n > 0) {
                            pressurePa += n * dp;
                            volumeM3 += n * dv;
                            massKg += n * dm;
                            displacementM += n * dx;
                            extrudedKg += n * rockDensityKgPerM3 * areaM2 * dx;
                            slips += n;
                            quakesOwed += n;
                            left -= n * ct;
                            now = dtS - left;
                            hasDelta = false; // the next batch is checked on fresh cycles
                            cycles = 0;
                            if (left <= 0) break;
                        }
                    }
                }
                marked = true;
                mt = now;
                mp = pressurePa;
                mv = volumeM3;
                mm = massKg;
                mx = displacementM;
            }
            left -= slip(left);
        }
    }

    /**
     * A stick in closed form (Iverson eqs. 51–53, with the plug's growth ρB t over it): u = 0, V = Vᵢ + W t,
     * p = pᵢ + k/W ln(1 + W t/Vᵢ), k = (Q − RB)/(α₁ + α₂). It ends where p A reaches g m(t) (1 + λ μ₀), the first
     * time within {@code left}; a slip then starts (u stays 0 until the next sub-step moves it). Where p reaches
     * {@link #failureLimitPa} first (or as soon), the plug fails there instead (products plan P17b) and the rest of
     * {@code left} is taken: it moves no more.
     *
     * @return the time taken (s): {@code left} where it sticks throughout or fails
     */
    double stickUntilSlip(double left) {
        double r = 1 - magmaDensityKgPerM3 / rockDensityKgPerM3, q = inflowM3PerS, b = accretionM3PerS, a = alpha1PerPa + alpha2PerPa;
        double w = alpha1PerPa / a * (r * b - q) + q - b, k = (q - r * b) / a, grow = magmaDensityKgPerM3 * b;
        double p0 = pressurePa, v0 = volumeM3, m0 = massKg, limit = Magma.GRAVITY * (1 + lambda * STATIC_FRICTION) / areaM2;
        double tHit = firstReach(left, p0, v0, m0, w, k, grow, limit, loadPa);
        double tFail = Double.isFinite(tensileStrengthPa) ? firstReach(left, p0, v0, m0, w, k, grow, Magma.GRAVITY / areaM2, tensileStrengthPa + loadPa)
                : Double.POSITIVE_INFINITY;
        if (tFail <= tHit && tFail <= left) {
            advanceStick(tFail, w, k, grow);
            failed = true;
            failurePa = pressurePa;
            return left;
        }
        if (!(tHit <= left)) {
            advanceStick(left, w, k, grow);
            return left;
        }
        advanceStick(tHit, w, k, grow);
        // nudge: from rest, the net force has to be above the static limit for the slip to move it
        double limitNow = limit * massKg + loadPa;
        if (pressurePa < limitNow) pressurePa = limitNow;
        return tHit;
    }

    /**
     * The first time within {@code left} at which a stick's pressure reaches {@code offset + perKg m(t)}, or +∞ where it does
     * not. The excess f(t) is concave where W &gt; 0 (its top where dp/dt = perKg ρB), else convex or linear, so its most
     * within {@code left} is at that top or at the end; the crossing before it is found by bisection.
     */
    private double firstReach(double left, double p0, double v0, double m0, double w, double k, double grow, double perKg, double offset) {
        if (stickExcess(0, p0, v0, m0, w, k, grow, perKg, offset) >= 0) return 0;
        double top = left;
        if (w > 0 && grow > 0) top = Math.clamp((k / (perKg * grow) - v0) / w, 0, left);
        if (!(stickExcess(top, p0, v0, m0, w, k, grow, perKg, offset) >= 0)) return Double.POSITIVE_INFINITY;
        double lo = 0, hi = top;
        for (int i = 0; i < BISECTIONS; i++) {
            double mid = 0.5 * (lo + hi);
            if (stickExcess(mid, p0, v0, m0, w, k, grow, perKg, offset) >= 0) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    private double stickExcess(double t, double p0, double v0, double m0, double w, double k, double grow, double perKg, double offset) {
        return stickPressure(t, p0, v0, w, k) - offset - perKg * (m0 + grow * t);
    }

    /** p(t) of a stick (eq. 52); its limit k t/Vᵢ where W t/Vᵢ is small. */
    private static double stickPressure(double t, double p0, double v0, double w, double k) {
        double z = w * t / v0;
        double factor = Math.abs(z) < 1e-12 ? 1 - z / 2 : Math.log1p(z) / z;
        return p0 + k * t / v0 * factor;
    }

    /** A stick of {@code t} seconds in closed form, whatever the forces: for a plug held within its static limit. */
    private void stick(double t) {
        double r = 1 - magmaDensityKgPerM3 / rockDensityKgPerM3, q = inflowM3PerS, b = accretionM3PerS, a = alpha1PerPa + alpha2PerPa;
        advanceStick(t, alpha1PerPa / a * (r * b - q) + q - b, (q - r * b) / a, magmaDensityKgPerM3 * b);
    }

    private void advanceStick(double t, double w, double k, double grow) {
        if (!(t > 0)) return;
        pressurePa = stickPressure(t, pressurePa, volumeM3, w, k);
        volumeM3 += w * t;
        massKg += grow * t;
    }

    // the slip's integration, in fields so that a slip allocates nothing
    private final double[] y = new double[5], k1 = new double[5], k2 = new double[5], k3 = new double[5], k4 = new double[5],
            tmp = new double[5], out = new double[5];
    private static final int U = 0, P = 1, V = 2, M = 3, X = 4;
    /** The way the slip under way goes: +1 up, −1 down. */
    private double direction = 1;

    /**
     * A slip by fourth-order Runge–Kutta from the state now, until the plug sticks again (u returns to 0 and the forces
     * are within the static limit) or {@code left} is spent. A steady slide (u held at (Q − RB)/A for a t₀) is taken in
     * closed form. At the stick the shear force drops from λ μ₀ m g to pA − mg: one quake owed.
     *
     * @return the time taken (s)
     */
    private double slip(double left) {
        double net = (pressurePa - loadPa) * areaM2 - massKg * Magma.GRAVITY, hold = lambda * STATIC_FRICTION * massKg * Magma.GRAVITY;
        boolean fromRest = speedMPerS == 0;
        double t0 = naturalTimeS();
        double h = t0 / SLIP_STEPS_PER_T0;
        // the stick's end puts the forces at the limit to its rounding: only a plug clearly within it stays
        if (fromRest && Math.abs(net) < hold * (1 - LIMIT_ROUNDING) || !(h > 0) || !Double.isFinite(h)) {
            stick(left); // within its static limit: it sticks
            return left;
        }
        if (fromRest) {
            slipFromM = displacementM;
            peakAccel = 0;
        }
        double taken = 0, steadyFor = 0;
        double r = 1 - magmaDensityKgPerM3 / rockDensityKgPerM3, steady = (inflowM3PerS - r * accretionM3PerS) / areaM2;
        direction = speedMPerS != 0 ? Math.signum(speedMPerS) : Math.signum(net);
        load();
        while (taken < left) {
            double step = Math.min(h, left - taken);
            rk4(y, step, out);
            peakAccel = Math.max(peakAccel, Math.abs(k1[U]));
            if (out[U] * direction <= 0) {
                // the speed returns to 0 within the step: its end, by bisection of the step
                double lo = 0, hi = step;
                for (int i = 0; i < BISECTIONS; i++) {
                    double mid = 0.5 * (lo + hi);
                    rk4(y, mid, out);
                    if (out[U] * direction <= 0) hi = mid;
                    else lo = mid;
                }
                if (fromRest && taken == 0 && hi <= 1e-9 * step) {
                    // the forces stand exactly at the limit and nothing raises them: it does not move
                    stick(left);
                    return left;
                }
                rk4(y, hi, out);
                out[U] = 0;
                System.arraycopy(out, 0, y, 0, 5);
                taken += hi;
                store();
                double after = (pressurePa - loadPa) * areaM2 - massKg * Magma.GRAVITY, holdNow = lambda * STATIC_FRICTION * massKg * Magma.GRAVITY;
                if (Math.abs(after) <= holdNow) {
                    // it sticks: the margin's force drops from the friction it slid against to what the static balance asks
                    lastDropN = holdNow - after * direction;
                    lastSlipM = Math.abs(displacementM - slipFromM);
                    lastPeakAccelMPerS2 = peakAccel;
                    slips++;
                    quakesOwed++;
                    return taken;
                }
                direction = Math.signum(after);
                slipFromM = displacementM;
                continue;
            }
            System.arraycopy(out, 0, y, 0, 5);
            taken += step;
            if (steady > 0 && Math.abs(y[U] - steady) <= STEADY_TOLERANCE * steady) {
                steadyFor += step;
                if (steadyFor >= t0) {
                    // steady sliding (Iverson eq. 20): u, p held; V and m move by their rates at u
                    double rest = left - taken;
                    store();
                    speedMPerS = steady;
                    volumeM3 += (inflowM3PerS - accretionM3PerS) * rest;
                    massKg += (magmaDensityKgPerM3 * accretionM3PerS - rockDensityKgPerM3 * areaM2 * steady) * rest;
                    displacementM += steady * rest;
                    extrudedKg += rockDensityKgPerM3 * areaM2 * steady * rest;
                    return left;
                }
            } else {
                steadyFor = 0;
            }
        }
        store();
        return left;
    }

    private void load() {
        y[U] = speedMPerS;
        y[P] = pressurePa;
        y[V] = volumeM3;
        y[M] = massKg;
        y[X] = displacementM;
    }

    private void store() {
        extrudedKg += rockDensityKgPerM3 * areaM2 * (y[X] - displacementM);
        speedMPerS = y[U];
        pressurePa = y[P];
        volumeM3 = y[V];
        massKg = y[M];
        displacementM = y[X];
    }

    private void rk4(double[] from, double h, double[] to) {
        derivative(from, k1);
        for (int i = 0; i < 5; i++) tmp[i] = from[i] + 0.5 * h * k1[i];
        derivative(tmp, k2);
        for (int i = 0; i < 5; i++) tmp[i] = from[i] + 0.5 * h * k2[i];
        derivative(tmp, k3);
        for (int i = 0; i < 5; i++) tmp[i] = from[i] + h * k3[i];
        derivative(tmp, k4);
        for (int i = 0; i < 5; i++) to[i] = from[i] + h / 6 * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]);
    }

    /** Iverson eqs. 14–16 with the plug's top at the vent, and the rise x. */
    private void derivative(double[] s, double[] d) {
        double u = s[U], p = s[P], v = s[V], m = s[M];
        double a = alpha1PerPa + alpha2PerPa, r = 1 - magmaDensityKgPerM3 / rockDensityKgPerM3, q = inflowM3PerS, b = accretionM3PerS;
        // the slip's own branch of eq. 12, its sign held: smooth through u = 0, so a stage that overshoots the stop does not
        // flip the friction, and the stop is found where u crosses 0
        double friction = direction * lambda * STATIC_FRICTION * m * Magma.GRAVITY * (1 + rateDependence * asinh(direction * u / referenceSpeedMPerS));
        d[U] = ((p - loadPa) * areaM2 - m * Magma.GRAVITY - friction - magmaDensityKgPerM3 * b * u) / m;
        d[P] = (q - r * b - areaM2 * u) / (v * a);
        d[V] = alpha1PerPa / a * (areaM2 * u + r * b - q) + q - b;
        d[M] = magmaDensityKgPerM3 * b - rockDensityKgPerM3 * areaM2 * u;
        d[X] = u;
    }

    private static double asinh(double x) {
        return Math.log(x + Math.sqrt(x * x + 1));
    }

    /** The slips owed as quakes since the last call, and clears them. */
    public long takeQuakes() {
        long n = quakesOwed;
        quakesOwed = 0;
        return n;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("areaM2", areaM2);
        o.addProperty("rockDensity", rockDensityKgPerM3);
        o.addProperty("magmaDensity", magmaDensityKgPerM3);
        o.addProperty("columnDensity", columnDensityKgPerM3);
        o.addProperty("baseDepthM", baseDepthM);
        o.addProperty("lambda", lambda);
        o.addProperty("alpha1", alpha1PerPa);
        o.addProperty("alpha2", alpha2PerPa);
        o.addProperty("shearModulusPa", shearModulusPa);
        o.addProperty("massKg", massKg);
        o.addProperty("speed", speedMPerS);
        o.addProperty("pressurePa", pressurePa);
        o.addProperty("volumeM3", volumeM3);
        o.addProperty("displacementM", displacementM);
        o.addProperty("slipFromM", slipFromM);
        o.addProperty("slips", slips);
        o.addProperty("inflowKg", inflowKg);
        o.addProperty("extrudedKg", extrudedKg);
        o.addProperty("lastDropN", lastDropN);
        o.addProperty("lastSlipM", lastSlipM);
        o.addProperty("loadPa", loadPa);
        o.addProperty("peakAccel", lastPeakAccelMPerS2);
        o.addProperty("slipPeakAccel", peakAccel);
        o.addProperty("quakesOwed", quakesOwed);
        o.addProperty("tensilePa", Double.isFinite(tensileStrengthPa) ? tensileStrengthPa : -1); // -1: it only slides
        o.addProperty("gasFraction", gasMassFraction);
        o.addProperty("temperatureK", temperatureK);
        o.addProperty("failed", failed);
        o.addProperty("failurePa", failurePa);
        return o;
    }

    static final String[] KEYS = {"areaM2", "rockDensity", "magmaDensity", "columnDensity", "baseDepthM", "lambda", "alpha1", "alpha2",
            "shearModulusPa", "massKg", "speed", "pressurePa", "volumeM3", "displacementM", "slipFromM", "slips", "inflowKg", "extrudedKg", "lastDropN",
            "lastSlipM", "loadPa", "peakAccel", "slipPeakAccel", "quakesOwed", "tensilePa", "gasFraction", "temperatureK", "failed", "failurePa"};

    static DomePlug fromJson(JsonObject o) throws IOException {
        Json.keys(o, "dome plug", KEYS);
        DomePlug p = new DomePlug();
        p.areaM2 = Json.number(o, "areaM2");
        p.rockDensityKgPerM3 = Json.number(o, "rockDensity");
        p.magmaDensityKgPerM3 = Json.number(o, "magmaDensity");
        p.columnDensityKgPerM3 = Json.number(o, "columnDensity");
        p.baseDepthM = Json.number(o, "baseDepthM");
        p.lambda = Json.number(o, "lambda");
        p.alpha1PerPa = Json.number(o, "alpha1");
        p.alpha2PerPa = Json.number(o, "alpha2");
        p.shearModulusPa = Json.number(o, "shearModulusPa");
        p.massKg = Json.number(o, "massKg");
        p.speedMPerS = Json.number(o, "speed");
        p.pressurePa = Json.number(o, "pressurePa");
        p.volumeM3 = Json.number(o, "volumeM3");
        p.displacementM = Json.number(o, "displacementM");
        p.slipFromM = Json.number(o, "slipFromM");
        p.slips = Json.integer(o, "slips");
        p.inflowKg = Json.number(o, "inflowKg");
        p.extrudedKg = Json.number(o, "extrudedKg");
        p.lastDropN = Json.number(o, "lastDropN");
        p.lastSlipM = Json.number(o, "lastSlipM");
        p.loadPa = Json.number(o, "loadPa");
        p.lastPeakAccelMPerS2 = Json.number(o, "peakAccel");
        p.peakAccel = Json.number(o, "slipPeakAccel");
        p.quakesOwed = Json.integer(o, "quakesOwed");
        double tensile = Json.number(o, "tensilePa");
        p.tensileStrengthPa = tensile < 0 ? Double.POSITIVE_INFINITY : tensile;
        p.gasMassFraction = Json.number(o, "gasFraction");
        p.temperatureK = Json.number(o, "temperatureK");
        p.failed = Json.bool(o, "failed");
        p.failurePa = Json.number(o, "failurePa");
        if (!(p.areaM2 > 0 && p.massKg > 0 && p.volumeM3 > 0 && p.rockDensityKgPerM3 > 0 && p.magmaDensityKgPerM3 > 0 && p.lambda >= 0
                && p.alpha1PerPa + p.alpha2PerPa > 0 && p.shearModulusPa > 0 && p.slips >= 0 && p.quakesOwed >= 0)) {
            throw new IOException("a dome plug out of range");
        }
        return p;
    }
}
