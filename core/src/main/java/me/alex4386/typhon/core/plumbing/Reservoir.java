package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A magma reservoir: not a placed object but a connected set of cells whose magma is below lock-up,
 * found by labelling ({@link ReservoirFinder}). It belongs to the world; whoever's dikes put the
 * magma there. Its convecting interior is one pool: one composition, one volatile budget, one
 * temperature (the cells are mixed to the mean each time the heat field has stepped them), and one
 * pressure, which is that of the volume stored elastically beyond what the cells hold.
 */
public final class Reservoir implements MagmaFeed, Body {
    public final int id;
    /** uid of the volcano whose site is nearest, which keeps its state in its file; 0 if the world has none. */
    public long ownerUid;

    // ---- derived by the labelling and the refresh ----
    int cellCount;
    MagmaCells.Section[] sections = new MagmaCells.Section[0];
    int[] cells = new int[0];
    /** Volume of magma in the member cells (m³). */
    public double volumeM3;
    /** Centre (blocks; elevation in m), top and bottom elevation, and the block of the highest cell. */
    public double centreX, centreZ, centreM, topM, bottomM;
    public int roofX, roofY, roofZ;
    public double breadthM;
    /** Mean density of the crust above it, and lithostatic pressure at its centre (Pa). */
    public double crustDensityKgPerM3 = 2700, lithostaticPa;
    /** Overpressure at which its wall ruptures: twice the tensile strength of the rock at its roof. */
    public double ruptureLimitPa = 3e7;
    public boolean convecting;

    // ---- pool state ----
    /** The pool's composition; temperature and crystals as of the last refresh. */
    public Magma magma = new Magma(50, 1100, 0, 0);
    /** Whether {@link #magma} was made from its cells once: until then what the cells do not keep comes from the site's supply. */
    boolean composed;
    /** Magma stored elastically (m³): what entered beyond the room in the cells. Negative while an eruption has drawn the body down. */
    public double excessM3;
    /** Crystals that settled out of the pool and are not yet in floor cells (m³). */
    double settledM3;
    /** Volume erupted since the body was last at rest (m³): what a foundering roof falls into. */
    double withdrawnM3;
    /** NaN, or the overpressure a user holds the reservoir at (Pa). */
    public double holdPressurePa = Double.NaN;
    /** A recharge a guided eruption's duration target holds (m³/s of the pool's magma), booked as held; 0: none. */
    public double heldSupplyM3PerS;
    /** Whether a user holds temperature, crystals and composition as they are. */
    public boolean holdState;
    double heldC = Double.NaN;
    /**
     * Heat that recharge brought above what the same volume holds at the pool's temperature (J), not
     * yet in the cells: the next refresh spreads it over them ({@link ReservoirFinder#recharge}).
     */
    double pendingJ;

    // ---- metals that left the pool (palette note, steps 10 and 11) ----
    /** Sulfide liquid and magnetite that separated from the pool and still float in it. */
    public final MetalPhase sulfideSuspended = new MetalPhase(), oxideSuspended = new MetalPhase();
    /** The segregated floor masses: what settled of them. Kept out of the pool's mixing. */
    public final MetalPhase sulfide = new MetalPhase(), oxide = new MetalPhase();
    /** What left with the fluid at the roof, and what erupted (bulk and the share of the suspended phases). */
    public final MetalPhase fluid = new MetalPhase(), erupted = new MetalPhase();
    /** The floor cell, where the floor masses lie: the lowest cell of the body, nearest its centre. */
    public int floorX, floorY = Integer.MIN_VALUE, floorZ;

    double compressibilityPerPa = 3.5e-10;
    private double cachedPa = Double.NaN;
    MagmaBudget budget;
    boolean stale = true, collapsed;

    Reservoir(int id) {
        this.id = id;
    }

    public int cells() {
        return cellCount;
    }

    void changed() {
        cachedPa = Double.NaN;
    }

    /** Gas volume fraction of the pool at an absolute pressure. */
    double gasFraction(double pressurePa) {
        double v = magma.density() * magma.gasVolumePerKg(Math.max(1e5, pressurePa));
        return v / (1 + v);
    }

    /**
     * The pressure at which the cavity holds what is in it: V β P = excess + V φ_gas(P_lith + P).
     * Exsolving gas therefore raises it (second boiling) and outgassing lowers it.
     */
    @Override
    public double overpressurePa() {
        if (holdPressurePa == holdPressurePa) return holdPressurePa;
        if (cachedPa == cachedPa) return cachedPa;
        if (!(volumeM3 > 0)) return cachedPa = 0;
        double lo = -lithostaticPa * 0.99, hi = 1e9;
        for (int i = 0; i < 50; i++) {
            double mid = 0.5 * (lo + hi);
            double f = volumeM3 * compressibilityPerPa * mid - excessM3 - volumeM3 * gasFraction(lithostaticPa + mid);
            if (f < 0) lo = mid;
            else hi = mid;
        }
        return cachedPa = 0.5 * (lo + hi);
    }

    /**
     * One step along the capacity, so that what the conduit integrator books as erupted
     * (capacity × change) is exactly what the cavity lost. The pressure it lands on is off from
     * {@code pa} only to second order in the change.
     */
    @Override
    public void overpressurePa(double pa) {
        if (holdPressurePa == holdPressurePa) return;
        excessM3 += capacityM3PerPa() * (pa - overpressurePa());
        changed();
    }

    /**
     * Sets the pressure exactly (Newton steps on the state equation), for callers that book the
     * volume this moves themselves: a hold let go, a guided start.
     */
    void settleAt(double pa) {
        if (holdPressurePa == holdPressurePa) return;
        for (int i = 0; i < 30; i++) {
            double now = overpressurePa();
            if (Math.abs(pa - now) <= 1e-9 * Math.max(1e5, Math.abs(pa))) break;
            excessM3 += capacityM3PerPa() * (pa - now);
            changed();
        }
    }

    /** d(excess)/dP of V β P = excess + V φ_gas(P_lith + P): β, and the gas that compresses and dissolves. */
    @Override
    public double capacityM3PerPa() {
        double pressure = lithostaticPa + overpressurePa(), h = Math.max(1e3, 1e-4 * Math.abs(pressure));
        double dGas = (gasFraction(pressure + h) - gasFraction(pressure - h)) / (2 * h);
        return Math.max(1e-6, volumeM3 * (compressibilityPerPa - dGas));
    }

    @Override
    public Magma magma() {
        return magma;
    }

    @Override
    public double inflowM3PerS() {
        return 0; // connections refill it in their own step
    }

    @Override
    public double conduitLengthM() {
        return 0;
    }

    @Override
    public double conduitRadiusM() {
        return 0;
    }

    @Override
    public double meanCrustDensityKgPerM3() {
        return crustDensityKgPerM3;
    }

    @Override
    public boolean open() {
        return false;
    }

    @Override
    public void withdraw(double m3, VentOutput out) {
        withdrawnM3 += m3;
        if (m3 > 0 && volumeM3 > 0) {
            // the metals leave with the lava: the bulk, and the share of what floats in the pool
            erupted.add(Segregation.contents(magma, m3 * magma.density()));
            double share = Math.min(1, m3 / volumeM3);
            erupted.add(sulfideSuspended.take(share));
            erupted.add(oxideSuspended.take(share));
        }
        if (holdPressurePa == holdPressurePa) {
            // an imposed pressure: what erupts is replaced at the boundary (the pressure, and so what the
            // cavity stores, does not fall), and booked as held
            if (budget != null) budget.add(MagmaBudget.HELD_IN, m3, magma);
        }
        if (budget != null) budget.add(MagmaBudget.ERUPTED, m3, magma);
    }

    @Override
    public double ruptureLimitPa() {
        return ruptureLimitPa;
    }

    @Override
    public int bodyId() {
        return id;
    }

    @Override
    public void take(double m3) {
        excessM3 -= m3;
        if (holdPressurePa == holdPressurePa) {
            excessM3 += m3;
            if (budget != null) budget.add(MagmaBudget.HELD_IN, m3, magma);
        }
        changed();
    }

    @Override
    public void give(double m3, Magma in) {
        if (!(m3 > 0)) return;
        if (holdPressurePa == holdPressurePa) {
            if (budget != null) budget.add(MagmaBudget.HELD_OUT, m3, in);
            return;
        }
        if (!holdState && volumeM3 > 0) magma = blend(magma, volumeM3 + Math.max(0, excessM3), in, m3);
        excessM3 += m3;
        changed();
    }

    /**
     * Two magmas mixed by volume (their densities are close) at the temperature of the first: the
     * heat the second brings is not mixed here but put into the cells by enthalpy ({@link #pendingJ}).
     */
    static Magma blend(Magma a, double va, Magma b, double vb) {
        double t = va + vb;
        if (!(t > 0)) return a;
        double fa = va / t, fb = vb / t;
        double silica = a.silicaWt() * fa + b.silicaWt() * fb, water = a.waterWt() * fa + b.waterWt() * fb;
        double temperature = a.temperatureC();
        return new Magma(silica, temperature, water, a.co2Wt() * fa + b.co2Wt() * fb, a.sulfurWt() * fa + b.sulfurWt() * fb,
                1 - PhaseModel.meltFraction(temperature, silica, water), Magma.Metals.mix(a.metals(), fa, b.metals(), fb));
    }

    /** Takes over the phases of a body that merged into this one: its floor masses lie on this one's floor now. */
    void inherit(Reservoir old) {
        sulfideSuspended.add(old.sulfideSuspended);
        oxideSuspended.add(old.oxideSuspended);
        sulfide.add(old.sulfide);
        oxide.add(old.oxide);
        fluid.add(old.fluid);
        erupted.add(old.erupted);
        old.sulfideSuspended.clear();
        old.oxideSuspended.clear();
        old.sulfide.clear();
        old.oxide.clear();
        old.fluid.clear();
        old.erupted.clear();
    }

    @Override
    public double topM() {
        return topM;
    }

    @Override
    public double breadthM() {
        return breadthM;
    }

    @Override
    public double centreX() {
        return centreX;
    }

    @Override
    public double centreZ() {
        return centreZ;
    }

    public double heightM() {
        return Math.max(1, topM - bottomM);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.add("magma", Plumbing.magma(magma));
        o.addProperty("excessM3", excessM3);
        o.addProperty("settledM3", settledM3);
        o.addProperty("withdrawnM3", withdrawnM3);
        o.addProperty("pressureHeld", holdPressurePa == holdPressurePa);
        o.addProperty("holdPressurePa", holdPressurePa == holdPressurePa ? holdPressurePa : 0);
        o.addProperty("holdState", holdState);
        o.addProperty("heldC", heldC == heldC ? heldC : -1e9);
        o.addProperty("heldSupplyM3PerS", heldSupplyM3PerS);
        o.addProperty("pendingJ", pendingJ);
        JsonObject metals = new JsonObject();
        metals.add("sulfideSuspended", sulfideSuspended.toJson());
        metals.add("oxideSuspended", oxideSuspended.toJson());
        metals.add("sulfide", sulfide.toJson());
        metals.add("oxide", oxide.toJson());
        metals.add("fluid", fluid.toJson());
        metals.add("erupted", erupted.toJson());
        metals.addProperty("floorX", floorX);
        metals.addProperty("floorY", floorY);
        metals.addProperty("floorZ", floorZ);
        o.add("phases", metals);
        return o;
    }

    static Reservoir fromJson(JsonObject o) throws IOException {
        Json.keys(o, "reservoir", "id", "magma", "excessM3", "settledM3", "withdrawnM3", "pressureHeld", "holdPressurePa", "holdState", "heldC", "heldSupplyM3PerS", "pendingJ", "phases");
        Reservoir r = new Reservoir(Json.int32(o, "id"));
        r.magma = Plumbing.magma(Json.object(o, "magma"));
        r.composed = true;
        r.excessM3 = Json.number(o, "excessM3");
        r.settledM3 = Json.number(o, "settledM3");
        r.withdrawnM3 = Json.number(o, "withdrawnM3");
        r.holdPressurePa = Json.bool(o, "pressureHeld") ? Json.number(o, "holdPressurePa") : Double.NaN;
        r.holdState = Json.bool(o, "holdState");
        double held = Json.number(o, "heldC");
        r.heldC = held <= -1e9 ? Double.NaN : held;
        r.heldSupplyM3PerS = Json.number(o, "heldSupplyM3PerS");
        r.pendingJ = Json.number(o, "pendingJ");
        JsonObject metals = Json.object(o, "phases");
        Json.keys(metals, "phases", "sulfideSuspended", "oxideSuspended", "sulfide", "oxide", "fluid", "erupted", "floorX", "floorY", "floorZ");
        r.sulfideSuspended.add(MetalPhase.fromJson(Json.object(metals, "sulfideSuspended")));
        r.oxideSuspended.add(MetalPhase.fromJson(Json.object(metals, "oxideSuspended")));
        r.sulfide.add(MetalPhase.fromJson(Json.object(metals, "sulfide")));
        r.oxide.add(MetalPhase.fromJson(Json.object(metals, "oxide")));
        r.fluid.add(MetalPhase.fromJson(Json.object(metals, "fluid")));
        r.erupted.add(MetalPhase.fromJson(Json.object(metals, "erupted")));
        r.floorX = Json.int32(metals, "floorX");
        r.floorY = Json.int32(metals, "floorY");
        r.floorZ = Json.int32(metals, "floorZ");
        return r;
    }
}
