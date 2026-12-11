package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.CylinderConduction;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A conduit from a feed to a vent: its real length, its radius, how long it has been quiet. It is
 * the {@link MagmaFeed} the conduit integrator sees: the body it draws on, with the conduit's own
 * geometry and openness. The radius starts from the dike that opened it and follows the wall heat
 * balance; a quiet conduit freezes shut from its walls.
 */
public final class ConduitState implements MagmaFeed {
    /** Feed ids: a sheet a user intruded (no body), a guided eruption's solved feed, the deep source; a positive id is a reservoir. */
    public static final int MANUAL = -1, GUIDED = -2, SOURCE = 0;
    /** The style follows what the eruption did over this much physical time, so it names the current phase (s). */
    public static final double STYLE_WINDOW_S = 6 * 3600;
    /** Thermal diffusivity of the wall rock (m²/s) and its conductivity (W/m/K) for the conduit's own heat balance. */
    static final double KAPPA = 1e-6, CONDUCTIVITY = 2.5;

    public final String vent;
    public final int ventX, ventY, ventZ;
    public int feedId;
    /** The dike that opened it, or 0 (a user did). */
    public int dikeId;
    public double lengthM, radiusM, quietS;
    public double crustDensityKgPerM3;
    /** Wall-rock temperature along the conduit when it opened (°C). */
    public double wallC;
    /** A user plugged it: it stays in the list until its feed forgets it, and carries nothing. */
    public boolean closed;
    /** A user holds it open: its radius does not shrink and it does not freeze shut. */
    public boolean held;
    /** A manual eruption's steady state on the body it draws on, or null. */
    public ManualHold manual;
    /** The integrator: whether it erupts, for how long, and what style that is. */
    public final MagmaSystem system;
    MagmaFeed feed;
    /** Volume erupted through it since it opened (m³), and the gas it let out not yet given to the gas field (kg per species). */
    public double eruptedM3;
    /** What it erupted since a host last asked ({@link Plumbing#poll}): the output summed over {@link #pollS} seconds, and whether an eruption began or ended. */
    final VentOutput pollOut = new VentOutput();
    double pollS;
    boolean pollStarted, pollEnded;
    /** The last step's output, for dumps. */
    public VentOutput lastOutput = new VentOutput();
    /**
     * A guided eruption's targets: the style asked for (null: none), the mass rate asked for (NaN: the
     * solver's choice), and the duration it is sized for, counted like {@code system.eruptionElapsedS}
     * (NaN: no target; infinite: until stopped).
     */
    public EruptionClassifier.Style guidedStyle;
    public double guidedIntensityKgPerS = Double.NaN, guidedTargetS = Double.NaN;
    /**
     * A repeating guided eruption: the overpressure the plug that forms in the quiet conduit breaks at
     * (Pa), and the held recharge brings the feed back to it. NaN: no plug, a single eruption.
     */
    public double guidedPlugPa = Double.NaN;
    /** The surroundings a requested style was last solved for. */
    VentEnvironment solvedFor;
    /** Whether it is drawn into the cells of its column, and with what share of a cell. Not saved. */
    boolean marked;
    double markedFraction;

    ConduitState(String vent, int ventX, int ventY, int ventZ, int feedId, MagmaFeed feed, ConduitConfig config) {
        this.vent = vent;
        this.ventX = ventX;
        this.ventY = ventY;
        this.ventZ = ventZ;
        this.feedId = feedId;
        this.feed = feed;
        this.system = new MagmaSystem(config);
        this.system.classifier.windowS = STYLE_WINDOW_S;
    }

    /** Time a quiet conduit takes to freeze through (s): (r² / κ)(1 + L / (c ΔT)). */
    public double freezeS() {
        Magma m = feed == null ? null : feed.magma();
        double undercooling = m == null ? 500 : Math.max(50, m.temperatureC() - wallC);
        return radiusM * radiusM / KAPPA * (1 + PhaseModel.LATENT_HEAT_J_PER_KG / (MagmaBudget.MAGMA_SPECIFIC_HEAT * undercooling));
    }

    /** 1 while magma flows, falling to 0 as the quiet conduit freezes: 1 − √(quiet / freeze). */
    public double openness() {
        if (closed || !(radiusM > 0)) return 0;
        if (held || manual != null) return 1;
        return Math.max(0, 1 - Math.sqrt(quietS / freezeS()));
    }

    /** The flux a conduit of this radius needs to stay open against its wall loss (m³/s): where the wall balance below is zero. */
    public double sustainingFluxM3PerS() {
        Magma m = feed == null ? null : feed.magma();
        if (m == null || !(radiusM > 0)) return 0;
        double conducted = wallLossWPerM2(Math.max(1, system.eruptionElapsedS));
        double superheat = Math.max(1, m.temperatureC() - PhaseModel.solidusC(m.silicaWt(), m.waterWt()));
        // q_adv = Nu k ΔT / 2r with Nu = 1.615 Gz^(1/3), Gz = u (2r)² / (κ L): solved for u
        double nusselt = conducted * 2 * radiusM / (CONDUCTIVITY * superheat);
        double graetz = Math.pow(Math.max(3.66, nusselt) / 1.615, 3);
        return graetz * KAPPA * lengthM / (4 * radiusM * radiusM) * Math.PI * radiusM * radiusM;
    }

    /** Heat conducted into the wall per area (W/m²) a time after flow began: (k ΔT / r) f(κ t / r²) (Carslaw & Jaeger). */
    double wallLossWPerM2(double sinceS) {
        Magma m = feed == null ? null : feed.magma();
        double hot = m == null ? 1000 : m.temperatureC();
        return CONDUCTIVITY * Math.max(0, hot - wallC) / radiusM * CylinderConduction.flux(Math.max(1e-6, KAPPA * sinceS / (radiusM * radiusM)));
    }

    /**
     * The wall heat balance over {@code dtS} of flow at a mean speed (Bruce & Huppert 1989):
     * dr/dt = (q_adv − q_cond) / (ρ (L + c ΔT)). Advection by the thermal-entry solution,
     * Nu = max(3.66, 1.615 Gz^(1/3)). Flow that out-supplies the wall loss melts the wall back;
     * weaker flow lets the conduit narrow.
     */
    void balance(double dtS, double speedMPerS) {
        Magma m = feed.magma();
        if (m == null || !(radiusM > 0) || !(dtS > 0)) return;
        double superheat = Math.max(0, m.temperatureC() - PhaseModel.solidusC(m.silicaWt(), m.waterWt()));
        double graetz = speedMPerS * 4 * radiusM * radiusM / (KAPPA * Math.max(1, lengthM));
        double nusselt = speedMPerS > 0 ? Math.max(3.66, 1.615 * Math.cbrt(graetz)) : 0;
        double advected = nusselt * CONDUCTIVITY * superheat / (2 * radiusM);
        double conducted = wallLossWPerM2(Math.max(1, system.eruptionElapsedS));
        double rate = (advected - conducted) / (m.density() * (PhaseModel.LATENT_HEAT_J_PER_KG + MagmaBudget.MAGMA_SPECIFIC_HEAT * Math.max(1, m.temperatureC() - wallC)));
        if (held && rate < 0) return;
        radiusM = Math.max(0, radiusM + rate * dtS);
    }

    @Override
    public Magma magma() {
        return feed == null ? null : feed.magma();
    }

    @Override
    public double overpressurePa() {
        return manual != null ? manual.pressurePa : feed.overpressurePa();
    }

    @Override
    public void overpressurePa(double pa) {
        if (manual == null) feed.overpressurePa(pa); // a manual eruption holds the pressure
    }

    @Override
    public double capacityM3PerPa() {
        return feed.capacityM3PerPa();
    }

    @Override
    public double inflowM3PerS() {
        return feed.inflowM3PerS();
    }

    @Override
    public double conduitLengthM() {
        return lengthM;
    }

    @Override
    public double conduitRadiusM() {
        return radiusM;
    }

    @Override
    public double meanCrustDensityKgPerM3() {
        return crustDensityKgPerM3;
    }

    @Override
    public boolean open() {
        return feed != null && openness() > 0;
    }

    @Override
    public void withdraw(double m3, VentOutput out) {
        eruptedM3 += m3;
        if (manual != null) manual.pendingM3 += m3; // replaced from below and booked by the plumbing
        else feed.withdraw(m3, out);
    }

    @Override
    public double ruptureLimitPa() {
        return feed.ruptureLimitPa();
    }

    /** What the conduit draws on: a reservoir, the deep source, or a guided eruption's solved feed. */
    public MagmaFeed feed() {
        return feed;
    }

    @Override
    public boolean heldOpen() {
        return held || manual != null;
    }

    @Override
    public double plugPa() {
        return guidedPlugPa == guidedPlugPa ? guidedPlugPa : feed.plugPa();
    }

    /** Whether it is a repeating guided conduit: it stays when quiet and opens again when its feed breaks the plug. */
    public boolean repeats() {
        return guidedPlugPa == guidedPlugPa;
    }

    @Override
    public double imposedFluxM3PerS() {
        return manual != null ? manual.effectiveFluxM3PerS : Double.NaN;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("vent", vent);
        o.addProperty("x", ventX);
        o.addProperty("y", ventY);
        o.addProperty("z", ventZ);
        o.addProperty("feed", feedId);
        o.addProperty("dike", dikeId);
        o.addProperty("lengthM", lengthM);
        o.addProperty("radiusM", radiusM);
        o.addProperty("quietS", quietS);
        o.addProperty("crustDensityKgPerM3", crustDensityKgPerM3);
        o.addProperty("wallC", wallC);
        o.addProperty("closed", closed);
        o.addProperty("held", held);
        o.addProperty("erupting", system.erupting);
        o.addProperty("eruptionElapsedS", system.eruptionElapsedS);
        o.addProperty("eruptionM3", system.eruptedM3);
        o.addProperty("eruptedM3", eruptedM3);
        JsonObject f = new JsonObject();
        if (manual != null) {
            f.addProperty("fluxM3PerS", manual.fluxM3PerS);
            f.addProperty("overpressurePa", manual.pressurePa);
            f.addProperty("requested", manual.requested == null ? "" : manual.requested.name());
            f.addProperty("keepStyle", manual.keepStyle);
        }
        o.add("manual", f); // empty unless a manual eruption holds it
        JsonObject g = new JsonObject();
        if (guidedStyle != null) {
            g.addProperty("style", guidedStyle.name());
            g.addProperty("intensityKgPerS", guidedIntensityKgPerS == guidedIntensityKgPerS ? guidedIntensityKgPerS : -1);
            g.addProperty("targetS", guidedTargetS == guidedTargetS ? (Double.isInfinite(guidedTargetS) ? -2 : guidedTargetS) : -1);
            g.addProperty("plugPa", repeats() ? guidedPlugPa : -1);
            g.add("feed", feed instanceof GuidedFeed solved ? solved.toJson() : new JsonObject()); // empty on a reservoir
        }
        o.add("guided", g); // empty unless a guided start set it
        return o;
    }

    static final String[] KEYS = {"vent", "x", "y", "z", "feed", "dike", "lengthM", "radiusM", "quietS", "crustDensityKgPerM3", "wallC", "closed",
            "held", "erupting", "eruptionElapsedS", "eruptionM3", "eruptedM3", "manual", "guided"};

    void read(JsonObject o) throws IOException {
        dikeId = Json.int32(o, "dike");
        lengthM = Json.number(o, "lengthM");
        radiusM = Json.number(o, "radiusM");
        quietS = Json.number(o, "quietS");
        crustDensityKgPerM3 = Json.number(o, "crustDensityKgPerM3");
        wallC = Json.number(o, "wallC");
        closed = Json.bool(o, "closed");
        held = Json.bool(o, "held");
        system.erupting = Json.bool(o, "erupting");
        system.eruptionElapsedS = Json.number(o, "eruptionElapsedS");
        system.eruptedM3 = Json.number(o, "eruptionM3");
        eruptedM3 = Json.number(o, "eruptedM3");
        JsonObject m = Json.object(o, "manual");
        if (m.size() > 0) {
            Json.keys(m, "manual", "fluxM3PerS", "overpressurePa", "requested", "keepStyle");
            manual = new ManualHold();
            manual.fluxM3PerS = Json.number(m, "fluxM3PerS");
            manual.pressurePa = Json.number(m, "overpressurePa");
            String requested = Json.string(m, "requested");
            try {
                manual.requested = requested.isEmpty() ? null : EruptionClassifier.Style.valueOf(requested);
            } catch (IllegalArgumentException x) {
                throw new IOException("a style this version does not know: " + requested);
            }
            manual.keepStyle = Json.bool(m, "keepStyle");
        }
        JsonObject g = Json.object(o, "guided");
        if (g.size() == 0) return;
        Json.keys(g, "guided", "style", "intensityKgPerS", "targetS", "plugPa", "feed");
        try {
            guidedStyle = EruptionClassifier.Style.valueOf(Json.string(g, "style"));
        } catch (IllegalArgumentException x) {
            throw new IOException("a style this version does not know: " + Json.string(g, "style"));
        }
        double intensity = Json.number(g, "intensityKgPerS"), target = Json.number(g, "targetS");
        guidedIntensityKgPerS = intensity < 0 ? Double.NaN : intensity;
        guidedTargetS = target == -2 ? Double.POSITIVE_INFINITY : target < 0 ? Double.NaN : target;
        double plug = Json.number(g, "plugPa");
        guidedPlugPa = plug < 0 ? Double.NaN : plug;
    }
}
