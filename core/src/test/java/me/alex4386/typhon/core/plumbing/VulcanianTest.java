package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * Vulcanian explosions from a failed dome plug (products plan P17b), against Voight et al. (1999, read) and Spieler et al.
 * (2004, read): a plug fails at σ_t + ρ_r g h where its friction holds more than its strength, and slides where it holds
 * less; the magma under it breaks up down to where its porosity meets σ_m/Δp; the explosions repeat as the feed refills
 * the conduit, every 3–30 h at Soufrière Hills inputs; launch speeds in the class of the 180 m/s ballistics; mass kept.
 */
class VulcanianTest {
    static final ConduitConfig CONFIG = new ConduitConfig();
    /** Soufrière Hills andesite (Voight et al. 1999 note 12; Barclay et al. 1998 as Diller et al. 2006 use it): 60 wt% SiO2, 860 °C, 45 % crystals. */
    static final Magma ANDESITE = new Magma(60, 860, 4.3, 0.05, 0.05, 0.45);
    /** The conduit: radius 15 m (Voight et al. 1999), 5 km to the chamber, in crust of 2700 kg/m³. */
    static final double RADIUS = 15, LENGTH = 5000, CRUST = 2700;
    static final double AIR_PA = 101_325, AIR_K = 288;

    static double sigma() {
        return RockTable.tensileStrengthPa(MagmaCells.law(ANDESITE.silicaWt()));
    }

    /**
     * A Soufrière Hills plug, built from the record as {@link DomePlugTest#baseline} builds Iverson's: its base 270 m down
     * (Voight et al.: about 270 m below the dome's base), its rock 2300 kg/m³ (a dense dome rock, about 10 % vesicles), the
     * magma under it with the free gas that makes it 20 % porous at the base's pressure (Diller et al. 2006: the explosions
     * broke up magma of more than 20 % porosity under the plug; the least taken). It forms at its static limit at the rock's
     * pressure, as {@link DomePlug#form} makes it.
     */
    static DomePlug soufriere() {
        DomePlug p = new DomePlug();
        double rhoR = 2300, base = 270, melt = ANDESITE.density(), tk = ANDESITE.temperatureK(), porosity = 0.2;
        double pressure = CRUST * Magma.GRAVITY * base + AIR_PA;
        double n = porosity * pressure / (1 - porosity) / (melt * Magma.WATER_GAS_CONSTANT * tk), perKg = n * Magma.WATER_GAS_CONSTANT * tk / pressure;
        p.areaM2 = Math.PI * RADIUS * RADIUS;
        p.rockDensityKgPerM3 = rhoR;
        p.columnDensityKgPerM3 = melt;
        p.magmaDensityKgPerM3 = melt / (1 + melt * perKg);
        p.baseDepthM = base;
        p.lambda = (CRUST / rhoR - 1) / DomePlug.STATIC_FRICTION;
        double gas = melt * perKg / (1 + melt * perKg);
        p.alpha1PerPa = gas / pressure + (1 - gas) * 1e-10;
        p.alpha2PerPa = 1e-10;
        p.shearModulusPa = 1e10;
        p.tensileStrengthPa = sigma();
        p.gasMassFraction = n;
        p.temperatureK = tk;
        p.massKg = rhoR * p.areaM2 * base;
        p.volumeM3 = p.areaM2 * (LENGTH - base);
        p.pressurePa = p.staticLimitPa();
        return p;
    }

    /** Steps a plug in minutes under a flow of {@code q} m³/s until it fails; the time it took (s), or NaN where it did not in {@code most}. */
    static double untilFailed(DomePlug p, double q, double mostS) {
        double t = 0;
        while (!p.failed && t < mostS) {
            p.step(60, q, q);
            t += 60;
        }
        return p.failed ? t : Double.NaN;
    }

    @Test
    void aPlugFailsAtItsStrengthOverItsWeight() {
        DomePlug p = soufriere();
        double limit = p.failureLimitPa();
        assertTrue(limit < p.staticLimitPa(), "its friction holds more than its strength: λ μ₀ m g/A > σ_t");
        // formed at its static limit, over its strength: it fails at once, at the pressure it formed at
        double formed = p.pressurePa;
        assertEquals(60, untilFailed(p, 6.5, 3600), "it fails in its first step");
        assertEquals(formed, p.failurePa);
        // Voight et al.: the hybrid swarms' threshold of 3-8 MPa, near the 4 MPa tensile strength of intact andesite
        assertTrue(p.failurePa > 3e6 && p.failurePa < 8e6, "failure at " + p.failurePa);
        assertEquals(0, p.slips, "it never slid");
        // one that starts on its weight alone is pressurised by the inflow until it reaches σ_t + ρ_r g h, and fails there,
        // within a step (the stick's closed form). Nothing accretes on its base here: with all the inflow solidifying onto it
        // (B = Q, P17a's flag) this plug grows faster than the pressure under it rises
        DomePlug rising = soufriere();
        rising.pressurePa = rising.massKg * Magma.GRAVITY / rising.areaM2;
        double t = 0;
        while (!rising.failed && t < 100 * 3600) {
            rising.step(3600, 6.5, 0);
            t += 3600;
        }
        assertTrue(rising.failed && t > 3600, "it took " + t + " s");
        assertEquals(rising.failureLimitPa(), rising.failurePa, 1e-9 * rising.failurePa, "at σ_t + ρ_r g h");
        assertEquals(sigma() + rising.massKg * Magma.GRAVITY / rising.areaM2, rising.failurePa, 1e-9 * rising.failurePa);
        assertEquals(0, rising.slips);
    }

    @Test
    void aPlugThatHoldsLessThanItsStrengthSlides() {
        // Iverson's baseline: λ μ₀ m g/A = 1.2 MPa, under the 4 MPa of intact andesite: it slides in drumbeats and stays
        DomePlug p = DomePlugTest.baseline();
        p.tensileStrengthPa = 4e6;
        assertTrue(p.failureLimitPa() > p.staticLimitPa());
        for (int i = 0; i < 100; i++) p.step(60, DomePlugTest.Q, DomePlugTest.Q);
        assertFalse(p.failed);
        assertTrue(p.slips > 10, "drumbeats: " + p.slips);
    }

    /** The same rule on a plug the conduit forms: a degassed dacite fails at once where it forms over its strength, else slides. */
    @Test
    void aPlugTheConduitFormsFailsOrSlidesByThatRule() {
        Magma dacite = new Magma(64, 870, 1.0, 0.05, 0.05, 0.3);
        VentOutput d = Conduit.solve(new ConduitInput(LENGTH, 8, CRUST, CONFIG), dacite, 5e6, VentEnvironment.DRY);
        double strength = RockTable.tensileStrengthPa(MagmaCells.law(dacite.silicaWt()));
        DomePlug p = DomePlug.form(dacite, d, 8, LENGTH, CRUST, 1e10, 1e-10, strength);
        assertNotNull(p);
        assertEquals(strength, p.tensileStrengthPa);
        boolean over = p.lambda * DomePlug.STATIC_FRICTION * p.massKg * Magma.GRAVITY / p.areaM2 > strength;
        double q = d.massRateKgPerS / p.magmaDensityKgPerM3;
        p.step(600, q, q);
        assertEquals(over, p.failed, "fails where its friction holds more than its strength");
        if (p.failed) assertEquals(p.failureLimitPa(), p.failurePa, 1e-9 * p.failurePa);
    }

    @Test
    void theMagmaUnderItBreaksUpDownToWhereItsPorosityMeetsSpielersThreshold() {
        DomePlug p = soufriere();
        untilFailed(p, 6.5, 3600);
        Vulcanian v = Vulcanian.of(p, LENGTH, AIR_PA, AIR_K, CONFIG);
        double dp = p.failurePa, base = AIR_PA + dp, c = p.columnDensityKgPerM3 * p.gasMassFraction * Magma.WATER_GAS_CONSTANT * p.temperatureK;
        double end = c * (dp / Vulcanian.FRAGMENTATION_STRENGTH_PA - 1);
        // at the front the porosity c/(P + c) is σ_m/Δp
        assertEquals(Vulcanian.FRAGMENTATION_STRENGTH_PA / dp, c / (end + c), 1e-12);
        assertEquals(p.areaM2 * (end - base) / Magma.GRAVITY, v.columnKg(), 1e-9 * v.columnKg(), "the column's melt is its pressure's rise over g");
        assertEquals(p.baseDepthM + Vulcanian.depthBelow(end, base, c, p.columnDensityKgPerM3), v.fragmentationDepthM(), 1e-9);
        assertTrue(v.fragmentationDepthM() > p.baseDepthM && v.fragmentationDepthM() < LENGTH);
        // the 1997 explosions threw out about 3e5 m³ of dense rock each (Druitt et al. 2002 as Diller et al. 2006 give it)
        double dre = v.solidsKg() / ANDESITE.density();
        assertTrue(dre > 1e5 && dre < 1e6, "dense rock thrown out " + dre);
        // a decompression of no more than σ_m breaks nothing up
        DomePlug weak = soufriere();
        weak.failed = true;
        weak.failurePa = 0.9 * Vulcanian.FRAGMENTATION_STRENGTH_PA;
        Vulcanian none = Vulcanian.of(weak, LENGTH, AIR_PA, AIR_K, CONFIG);
        assertEquals(0, none.columnKg());
        assertFalse(none.plugFragments());
        assertEquals(weak.baseDepthM, none.fragmentationDepthM());
    }

    /**
     * Its air blast (products plan P17d): the gas's expansion work as the dusty gas, between the steam's own adiabatic work
     * and the isothermal bound, and less than the crater's energy (which adds the plug's lift).
     */
    @Test
    void itsAirBlastIsItsGasExpandingAsTheDustyGas() {
        DomePlug p = soufriere();
        untilFailed(p, 6.5, 3600);
        Vulcanian v = Vulcanian.of(p, LENGTH, AIR_PA, AIR_K, CONFIG);
        double base = AIR_PA + p.failurePa, rt = Magma.WATER_GAS_CONSTANT * p.temperatureK;
        double steam = me.alex4386.typhon.core.products.BlastWave.expansionJ(v.gasKg(), Magma.WATER_GAS_CONSTANT, p.temperatureK, Vulcanian.STEAM_GAMMA,
                base, AIR_PA);
        double iso = v.gasKg() * rt * Math.log(base / AIR_PA);
        assertTrue(v.blastJ() > steam && v.blastJ() < iso, steam + " < " + v.blastJ() + " < " + iso);
        assertTrue(v.blastJ() < v.energyJ());
    }

    /**
     * The cycle the plumbing runs: the plug fails, the explosion empties the conduit, the feed's flow refills it before
     * anything reaches the vent, a plug forms again. At Soufrière Hills inputs (radius 15 m, 5–8 m³/s) the explosions repeat
     * within Voight et al.'s 3–30 h band of cycles.
     */
    @Test
    void explosionsRepeatWithinVoightsBand() {
        for (double q : new double[] {5, 8}) {
            double last = Double.NaN, t = 0;
            for (int k = 0; k < 4; k++) {
                DomePlug p = soufriere();
                t += untilFailed(p, q, 30 * 3600);
                if (last == last) {
                    double period = t - last;
                    System.out.printf("Q %.0f m3/s: explosion %d after %.1f h%n", q, k, period / 3600);
                    assertTrue(period > 3 * 3600 && period < 30 * 3600, "every " + period / 3600 + " h");
                }
                last = t;
                Vulcanian v = Vulcanian.of(p, LENGTH, AIR_PA, AIR_K, CONFIG);
                t += v.solidsKg() / (q * ANDESITE.density()); // the refill
            }
        }
    }

    @Test
    void launchSpeedsAreInTheClassOfVoightsBallistics() {
        // Voight et al.: 180 m/s ballistics of 17 September 1996 bound the pressure at 27 MPa; 10-27 MPa for the explosions
        for (double pa : new double[] {10e6, 27e6}) {
            DomePlug p = soufriere();
            p.failed = true;
            p.failurePa = pa;
            Vulcanian v = Vulcanian.of(p, LENGTH, AIR_PA, AIR_K, CONFIG);
            double fastest = Math.max(v.blockSpeedMPerS(), v.columnSpeedMPerS());
            System.out.printf("%.0f MPa: blocks %.0f m/s, mixture %.0f m/s%n", pa / 1e6, v.blockSpeedMPerS(), v.columnSpeedMPerS());
            assertTrue(fastest > 60 && fastest < 200, "launched at " + fastest);
        }
    }

    @Test
    void massIsKept() {
        DomePlug p = soufriere();
        untilFailed(p, 6.5, 3600);
        Vulcanian v = Vulcanian.of(p, LENGTH, AIR_PA, AIR_K, CONFIG);
        assertEquals(p.massKg, v.plugKg());
        assertEquals(v.plugKg() + v.columnKg() + v.gasKg(), v.massKg(), 1e-9 * v.massKg());
        VentOutput o = v.output(ANDESITE, CONFIG, Column.Air.STANDARD);
        double thrown = (o.bombKgPerS + o.ashKgPerS + o.pdcKgPerS) * v.durationS();
        assertEquals(v.massKg(), thrown, 1e-9 * v.massKg(), "erupted = bombs + ash + density currents");
        assertEquals(v.massKg(), o.massRateKgPerS * v.durationS(), 1e-9 * v.massKg());
        assertTrue(o.fragmentationDepthM > 0, "it fragments: a flow that fragments clears the plug");
        // the lava of the step it leads keeps its own mass; the explosion's shape leads
        VentOutput lava = Conduit.solve(new ConduitInput(LENGTH, 8, CRUST, CONFIG), new Magma(64, 870, 1.0, 0.05, 0.05, 0.3), 5e6, VentEnvironment.DRY);
        double before = lava.massRateKgPerS;
        lava.lead(o, 0.5);
        assertEquals(before + 0.5 * o.massRateKgPerS, lava.massRateKgPerS, 1e-9 * lava.massRateKgPerS);
        assertEquals(o.plumeHeightM, lava.plumeHeightM);
    }

    @Test
    void deterministicAndSaved() throws IOException {
        DomePlug a = soufriere(), b = soufriere();
        untilFailed(a, 6.5, 3600);
        untilFailed(b, 6.5, 3600);
        assertEquals(a.toJson().toString(), b.toJson().toString());
        assertEquals(Vulcanian.of(a, LENGTH, AIR_PA, AIR_K, CONFIG), Vulcanian.of(b, LENGTH, AIR_PA, AIR_K, CONFIG));
        DomePlug back = DomePlug.fromJson(JsonParser.parseString(a.toJson().toString()).getAsJsonObject());
        assertEquals(a.toJson().toString(), back.toJson().toString());
        assertTrue(back.failed);
        // a plug that only slides keeps an infinite strength through a save
        DomePlug slides = DomePlugTest.baseline();
        assertEquals(Double.POSITIVE_INFINITY, DomePlug.fromJson(JsonParser.parseString(slides.toJson().toString()).getAsJsonObject()).tensileStrengthPa);
        ConduitState c = new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, CONFIG);
        c.refillKg = 1.5e9;
        JsonObject saved = c.toJson();
        ConduitState read = new ConduitState("main", 1, 2, 3, ConduitState.SOURCE, null, CONFIG);
        read.read(JsonParser.parseString(saved.toString()).getAsJsonObject());
        assertEquals(1.5e9, read.refillKg);
    }
}
