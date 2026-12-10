package me.alex4386.typhon.core.heat;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * Where the heat field's energy came from and went, in joules, kept in double. The field itself
 * stores enthalpy as float: what every write of a cell lost or gained by rounding is counted in
 * {@link #roundedJ}, so {@link #expectedJ} against {@code HeatField.energyJ} closes to the precision
 * of double, and the rounding itself can be seen to be small (below 1e-5 of what flowed).
 *
 * <p>Energy is counted as the departure from the background geotherm: a cell at its background
 * holds none.
 */
public final class HeatBudget {
    /** Delivered by {@link HeatSource}s and {@code addJ}. */
    public double sourceJ;
    /** Delivered to the surface ({@code addSurfaceHeat}). */
    public double surfaceJ;
    /** Conducted in through the bottom boundary inside a melt-source footprint. */
    public double sourceConductedJ;
    /** Conducted out through the bottom boundary elsewhere. */
    public double deepJ;
    /** Lost through the surface to air or water, and held by cells that an observation showed to be air. */
    public double lostToAirJ;
    /** Latent heat of the steam that boiling groundwater carried out through the surface. */
    public double steamJ;
    /** Left in sections that were freed as relaxed. */
    public double relaxedJ;
    /** Removed by the closed-form decay of sections that were caught up instead of stepped. */
    public double catchUpJ;
    /** Change of stored energy where an observation replaced the assumed rock by another at the same temperature. */
    public double materialJ;
    /**
     * What rounding the state to float took (positive) or gave: a change far smaller than what a cell
     * holds does not register in it at all, always in the same direction near a steady state, so this
     * is counted and not left to average out.
     */
    public double roundedJ;
    /** Carried out of the ground by magma that left its cells (erupted, bucketed by a player). */
    public double takenJ;
    /** What the field held at the last save (J): not a flow. A reopened world counts it as held until its sections are read. */
    public double storedJ;
    /** Heat a source offered where the field has no geometry (no volcano and no resolvable world scale). Not in the field. */
    public double rejectedJ;

    /** What the field should hold: everything in, minus everything out. */
    public double expectedJ() {
        return sourceJ + surfaceJ + sourceConductedJ + materialJ - deepJ - lostToAirJ - steamJ - takenJ - relaxedJ - catchUpJ - roundedJ;
    }

    public boolean isZero() {
        return sourceJ == 0 && surfaceJ == 0 && sourceConductedJ == 0 && deepJ == 0 && lostToAirJ == 0 && relaxedJ == 0
                && catchUpJ == 0 && materialJ == 0 && rejectedJ == 0 && roundedJ == 0 && steamJ == 0 && takenJ == 0;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("sourceJ", sourceJ);
        o.addProperty("surfaceJ", surfaceJ);
        o.addProperty("sourceConductedJ", sourceConductedJ);
        o.addProperty("deepJ", deepJ);
        o.addProperty("lostToAirJ", lostToAirJ);
        o.addProperty("steamJ", steamJ);
        o.addProperty("takenJ", takenJ);
        o.addProperty("relaxedJ", relaxedJ);
        o.addProperty("catchUpJ", catchUpJ);
        o.addProperty("materialJ", materialJ);
        o.addProperty("rejectedJ", rejectedJ);
        o.addProperty("roundedJ", roundedJ);
        o.addProperty("storedJ", storedJ);
        return o;
    }

    public void load(JsonObject o) throws IOException {
        Json.keys(o, "heat budget", "sourceJ", "surfaceJ", "sourceConductedJ", "deepJ", "lostToAirJ", "steamJ", "takenJ", "relaxedJ",
                "catchUpJ", "materialJ", "rejectedJ", "roundedJ", "storedJ");
        sourceJ = Json.number(o, "sourceJ");
        surfaceJ = Json.number(o, "surfaceJ");
        sourceConductedJ = Json.number(o, "sourceConductedJ");
        deepJ = Json.number(o, "deepJ");
        lostToAirJ = Json.number(o, "lostToAirJ");
        steamJ = Json.number(o, "steamJ");
        takenJ = Json.number(o, "takenJ");
        relaxedJ = Json.number(o, "relaxedJ");
        catchUpJ = Json.number(o, "catchUpJ");
        materialJ = Json.number(o, "materialJ");
        rejectedJ = Json.number(o, "rejectedJ");
        roundedJ = Json.number(o, "roundedJ");
        storedJ = Json.number(o, "storedJ");
    }
}
