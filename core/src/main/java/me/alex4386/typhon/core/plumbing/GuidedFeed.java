package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * The feed of a guided eruption where no reservoir is connected to the vent: an elastic body the
 * style solver sized, so that the conduit physics gives the requested style and ends the eruption
 * itself after about the requested time. It is a boundary condition a user imposed, not a body of
 * the world: it has no cells, and what it erupts is created and booked as {@code heldIn}.
 *
 * <p>Its pressure falls as it erupts, dP/dt = (q − Q(P)) / C, until the conduit can no longer stay
 * open. A recharge {@code q} at the eruption rate holds it in a steady state (an indefinite target).
 * With a plug on its conduit ({@link ConduitState#guidedPlugPa}) it repeats: after an eruption ends
 * the recharge brings it back to the plug's strength, and it erupts again.
 */
public final class GuidedFeed implements MagmaFeed {
    public Magma magma;
    public double overpressurePa;
    /** V β of the imposed body (m³/Pa): what the solver sized for the duration. */
    public double capacityM3PerPa;
    /** Held recharge (m³/s): 0, the eruption rate for a steady state, or what brings a repeating feed back. */
    public double rechargeM3PerS;
    public double radiusM, lengthM, crustDensityKgPerM3;
    /**
     * The conduit radius the capacity was last sized at (m): the conduit narrows or widens by its wall
     * heat, and the plan follows it. 0: not known (read back): taken as the radius on the next step.
     * Not saved.
     */
    double plannedRadiusM;
    /** A plan in work for the radius {@link #replanRadiusM}, or null. Not saved. */
    Decline.Build replan;
    double replanRadiusM;
    /** The capacity for what is left of the target, searched on a finished plan within the budget, or null. Not saved. */
    Decline.CapacitySearch resize;
    public boolean open = true;
    /** The style asked for; the classifier's answer is shown beside it. */
    public EruptionClassifier.Style requested;
    /** Whether the solver runs again when the vent's surroundings change the observed style. */
    public boolean keepStyle = true;
    private final MagmaBudget budget;

    public GuidedFeed(Magma magma, MagmaBudget budget) {
        this.magma = magma;
        this.budget = budget;
    }

    /** Between eruptions the held recharge fills the body elastically (nothing is booked until it erupts). */
    void recharge(double dtS) {
        if (rechargeM3PerS > 0 && capacityM3PerPa > 0 && dtS > 0) overpressurePa += rechargeM3PerS * dtS / capacityM3PerPa;
    }

    @Override
    public Magma magma() {
        return magma;
    }

    @Override
    public double overpressurePa() {
        return overpressurePa;
    }

    @Override
    public void overpressurePa(double pa) {
        overpressurePa = pa;
    }

    @Override
    public double capacityM3PerPa() {
        return capacityM3PerPa;
    }

    @Override
    public double inflowM3PerS() {
        return rechargeM3PerS;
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
        return open;
    }

    /** What erupts was imposed: it enters the books as held and leaves them as erupted. */
    @Override
    public void withdraw(double m3, VentOutput out) {
        if (budget == null) return;
        budget.add(MagmaBudget.HELD_IN, m3, magma);
        budget.add(MagmaBudget.ERUPTED, m3, magma);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.add("magma", Plumbing.magma(magma));
        o.addProperty("overpressurePa", overpressurePa);
        o.addProperty("capacityM3PerPa", capacityM3PerPa);
        o.addProperty("rechargeM3PerS", rechargeM3PerS);
        o.addProperty("requested", requested == null ? "" : requested.name());
        o.addProperty("keepStyle", keepStyle);
        return o;
    }

    static GuidedFeed fromJson(JsonObject o, MagmaBudget budget) throws IOException {
        Json.keys(o, "guided feed", "magma", "overpressurePa", "capacityM3PerPa", "rechargeM3PerS", "requested", "keepStyle");
        GuidedFeed f = new GuidedFeed(Plumbing.magma(Json.object(o, "magma")), budget);
        f.overpressurePa = Json.number(o, "overpressurePa");
        f.capacityM3PerPa = Json.number(o, "capacityM3PerPa");
        f.rechargeM3PerS = Json.number(o, "rechargeM3PerS");
        String requested = Json.string(o, "requested");
        try {
            f.requested = requested.isEmpty() ? null : EruptionClassifier.Style.valueOf(requested);
        } catch (IllegalArgumentException x) {
            throw new IOException("a style this version does not know: " + requested);
        }
        f.keepStyle = Json.bool(o, "keepStyle");
        return f;
    }
}
