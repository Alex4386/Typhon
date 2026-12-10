package me.alex4386.typhon.core.gas;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * Where the gas of one volcano (or, for uid 0, of nobody in particular) came from and went, in
 * kilograms per {@link GasSpecies} ordinal, kept in double. The first three rows are filled by the
 * magma plumbing; the rest by the gas field.
 *
 * <p>What leaves the ground mixes in the air with the gas of every other source, so what the wind
 * takes ({@link #ventilatedKg}) is counted for the world as a whole, in the budget of uid 0.
 */
public final class GasBudget {
    private static final int N = GasSpecies.values().length;

    /** Exsolved in reservoirs, leaked through their roofs, vented by conduits: booked by the plumbing. */
    public final double[] exsolvedKg = new double[N], leakedKg = new double[N], ventedKg = new double[N];
    /** Put into the ground at depth and onto the surface layer. */
    public final double[] injectedSubsurfaceKg = new double[N], injectedSurfaceKg = new double[N];
    /** Removed from rising gas by groundwater. */
    public final double[] scrubbedKg = new double[N];
    /** Gained (or, negative, lost) where sulfur gas changed between SO2 and H2S on leaving the ground. */
    public final double[] convertedKg = new double[N];
    /** Left the ground into the air. */
    public final double[] releasedKg = new double[N];
    /** Carried off by the air above the gas layer. Counted in the budget of uid 0 only. */
    public final double[] ventilatedKg = new double[N];
    /** Sulfur left in the ground by scrubbed SO2 (kg of S). */
    public double depositedSulfurKg;

    /** What was put in and has not left: in transit underground and in the surface layer. */
    public double expectedHeldKg(GasSpecies species) {
        int s = species.ordinal();
        return injectedSubsurfaceKg[s] + injectedSurfaceKg[s] + convertedKg[s] - scrubbedKg[s] - ventilatedKg[s];
    }

    void add(GasBudget other) {
        for (int s = 0; s < N; s++) {
            exsolvedKg[s] += other.exsolvedKg[s];
            leakedKg[s] += other.leakedKg[s];
            ventedKg[s] += other.ventedKg[s];
            injectedSubsurfaceKg[s] += other.injectedSubsurfaceKg[s];
            injectedSurfaceKg[s] += other.injectedSurfaceKg[s];
            scrubbedKg[s] += other.scrubbedKg[s];
            convertedKg[s] += other.convertedKg[s];
            releasedKg[s] += other.releasedKg[s];
            ventilatedKg[s] += other.ventilatedKg[s];
        }
        depositedSulfurKg += other.depositedSulfurKg;
    }

    private static final String[] ROWS = {"exsolved", "leaked", "vented", "injectedSubsurface", "injectedSurface", "scrubbed", "converted",
            "released", "ventilated"};

    private double[][] rows() {
        return new double[][] {exsolvedKg, leakedKg, ventedKg, injectedSubsurfaceKg, injectedSurfaceKg, scrubbedKg, convertedKg, releasedKg,
                ventilatedKg};
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        double[][] rows = rows();
        for (int r = 0; r < ROWS.length; r++) {
            JsonArray values = new JsonArray();
            for (double v : rows[r]) values.add(v);
            o.add(ROWS[r], values);
        }
        o.addProperty("depositedSulfur", depositedSulfurKg);
        return o;
    }

    public void load(JsonObject o) throws IOException {
        String[] keys = java.util.Arrays.copyOf(ROWS, ROWS.length + 1);
        keys[ROWS.length] = "depositedSulfur";
        Json.keys(o, "gas budget", keys);
        double[][] rows = rows();
        for (int r = 0; r < ROWS.length; r++) {
            JsonArray values = Json.array(o, ROWS[r]);
            if (values.size() != N) throw new IOException("a gas budget row of " + values.size() + " species");
            for (int s = 0; s < N; s++) {
                if (!values.get(s).isJsonPrimitive() || !Double.isFinite(values.get(s).getAsDouble())) throw new IOException("a gas budget that is not a number");
                rows[r][s] = values.get(s).getAsDouble();
            }
        }
        depositedSulfurKg = Json.number(o, "depositedSulfur");
    }
}
