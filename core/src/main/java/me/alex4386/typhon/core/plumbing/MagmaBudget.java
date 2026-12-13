package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * Where a volcano's magma came from and went, so that the books close: per entry the dense-rock
 * volume (m³), mass (kg), enthalpy (J, from 0 °C) and the water, CO2 and sulfur it carried (kg).
 * {@code supplied + manualIn + heldIn + assimilated = held + erupted + breached + removed + heldOut + frozen}:
 * magma that froze through is rock again and no longer held; the gas that left bodies
 * ({@code outgassed}) goes on in the world's {@code GasBudget}.
 *
 * <p>Enthalpy is booked by the law the heat field steps magma with ({@link #law}), so that it closes
 * against the heat the plumbing gives the field. Two rows hold only enthalpy: {@code displaced}, the
 * rock (from 0 °C, at its temperature) that magma entering a cell pushed aside, and {@code refilled},
 * the rock at its background that closes in where magma left a cell. With them the energy of the
 * plumbing closes: what came in equals what its sheets and source hold, what left, and what the heat
 * field gained from it ({@code EnergyBooks} and the {@code PlumbingEnergy*Test} classes).
 */
public final class MagmaBudget {
    public static final int SUPPLIED = 0, MANUAL_IN = 1, HELD_IN = 2, HELD_OUT = 3, ERUPTED = 4, FROZEN = 5, ASSIMILATED = 6,
            BREACHED = 7, REMOVED = 8, OUTGASSED = 9, DISPLACED = 10, REFILLED = 11, ENTRIES = 12;
    public static final String[] NAMES = {"supplied", "manualIn", "heldIn", "heldOut", "erupted", "frozen", "assimilated",
            "breached", "removed", "outgassed", "displaced", "refilled"};
    public static final int VOLUME = 0, MASS = 1, ENTHALPY = 2, H2O = 3, CO2 = 4, SULFUR = 5, FIELDS = 6;
    /** Specific heat of magma for the enthalpy books (J/kg/K). */
    public static final double MAGMA_SPECIFIC_HEAT = 1200;

    private final double[] v = new double[ENTRIES * FIELDS];
    /** Enthalpy of a magma per m³ (J/m³, from 0 °C): the heat field's law where there is one, else {@link #enthalpyJPerM3}. */
    public java.util.function.ToDoubleFunction<Magma> law = MagmaBudget::enthalpyJPerM3;

    /** Enthalpy of a magma per m³ (J/m³, from 0 °C) without a heat field: sensible heat plus the latent heat of what is molten. */
    public static double enthalpyJPerM3(Magma m) {
        double rho = m.density();
        return rho * MAGMA_SPECIFIC_HEAT * m.temperatureC() + rho * PhaseModel.LATENT_HEAT_J_PER_KG * (1 - Math.clamp(m.crystalFraction(), 0, 1));
    }

    public void add(int entry, double volumeM3, Magma m) {
        if (volumeM3 == 0 || m == null) return;
        double mass = volumeM3 * m.density();
        add(entry, volumeM3, mass, volumeM3 * law.applyAsDouble(m), mass * m.waterWt() / 100, mass * m.co2Wt() / 100, mass * m.sulfurWt() / 100);
    }

    public void add(int entry, double volumeM3, double massKg, double enthalpyJ, double h2oKg, double co2Kg, double sulfurKg) {
        int i = entry * FIELDS;
        v[i] += volumeM3;
        v[i + 1] += massKg;
        v[i + 2] += enthalpyJ;
        v[i + 3] += h2oKg;
        v[i + 4] += co2Kg;
        v[i + 5] += sulfurKg;
    }

    public double get(int entry, int field) {
        return v[entry * FIELDS + field];
    }

    /** Adds every row of another budget to this one (a coarse sprint's books at its write-back). */
    public void add(MagmaBudget other) {
        for (int i = 0; i < v.length; i++) v[i] += other.v[i];
    }

    /** Only enthalpy: the rock that intruded magma pushed aside, or that closed in where magma left (J). */
    public void energy(int entry, double joules) {
        if (joules != 0) v[entry * FIELDS + ENTHALPY] += joules;
    }

    /**
     * What the books say the volcano's bodies hold of a field: everything in, minus everything out.
     * Magma that froze through is rock ({@code frozen}; it comes back as {@code assimilated} if it
     * melts again), and {@code outgassed} leaves only the volatile fields (the gas has no dense-rock volume).
     */
    public double expected(int field) {
        return get(SUPPLIED, field) + get(MANUAL_IN, field) + get(HELD_IN, field) + get(ASSIMILATED, field)
                - get(HELD_OUT, field) - get(ERUPTED, field) - get(BREACHED, field) - get(REMOVED, field) - get(FROZEN, field)
                - (field >= H2O ? get(OUTGASSED, field) : 0);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        for (int e = 0; e < ENTRIES; e++) {
            JsonArray row = new JsonArray();
            for (int f = 0; f < FIELDS; f++) row.add(v[e * FIELDS + f]);
            o.add(NAMES[e], row);
        }
        return o;
    }

    public void load(JsonObject o) throws IOException {
        Json.keys(o, "magma budget", NAMES);
        for (int e = 0; e < ENTRIES; e++) {
            JsonArray row = Json.array(o, NAMES[e]);
            if (row.size() != FIELDS) throw new IOException("a magma budget row of " + row.size() + " numbers");
            for (int f = 0; f < FIELDS; f++) v[e * FIELDS + f] = row.get(f).getAsDouble();
        }
    }
}
