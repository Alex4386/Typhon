package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * The meltwater vault of a vent under snow and ice (products P26d), and its books: the heat the magma gave it, the ice that
 * melted, the steam that left, and the blocks of the ice cauldron sunk over it.
 *
 * <ul>
 *   <li>Melt: the heat over L_f + c_i (0 − T_ice) per kg (J/kg), T_ice the air's over the vent, at most 0 °C (flag).
 *   <li>The water stays in the vault: what the conduit draws comes back, but for the steam that leaves and what drains
 *       away under the ice along Shreve's potential (products P26e, {@code products.lahar.Jokulhlaups}: {@link #drainedKg},
 *       the flood through the seal {@link #floodM3PerS}).
 *   <li>The ice over the vault sinks by the volume of ice that melted, over the vault's footprint {@link #areaM2}: blocks
 *       are taken from the top of the ice, the vent's column first, then ring by ring around it ({@link #cursor}).
 * </ul>
 *
 * Books, which close to rounding: {@code meltKg − steamKg − drainedKg = waterKg} and {@code sunkM3 + owedM3 + widenedM3 = meltM3}.
 */
public final class SubglacialVault {
    /** The footprint of the vault, over which the ice sinks (m²). */
    public final double areaM2;
    /** Meltwater in the vault (kg). */
    public double waterKg;
    /** Heat the magma left in the vault (J), ice melted by it (kg) and its volume as ice (m³), steam that left (kg). */
    public double heatJ, meltKg, meltM3, steamKg;
    /**
     * Ice sunk as blocks (m³), ice melted but not sunk yet (m³), and ice melted that found no snow or ice left over the
     * footprint to sink (m³): the vault widened past it (flag).
     */
    public double sunkM3, owedM3, widenedM3;
    /** Where the cauldron sinks next: an index into the rings around the vent ({@link #ring}). */
    public int cursor;
    /** Water that drained away under the ice (kg), and the discharge of the flood draining it now (m³/s; 0 while sealed). */
    public double drainedKg, floodM3PerS;

    /** Latent heat of melting ice (J/kg) and the specific heat of ice (J/kg/K): standard values. */
    public static final double LATENT_FUSION = 3.34e5, ICE_HEAT = 2100;

    public SubglacialVault(double areaM2) {
        if (!(areaM2 > 0)) throw new IllegalArgumentException("a vault of " + areaM2 + " m²");
        this.areaM2 = areaM2;
    }

    /** Heat a kg of ice at {@code iceC} (°C) takes to melt (J/kg): warmed to 0 °C, then melted. */
    public static double meltJPerKg(double iceC) {
        return LATENT_FUSION + ICE_HEAT * Math.max(0, -iceC);
    }

    /**
     * One step: {@code heatJ} of the magma's heat reaches the vault and {@code steamKg} of its water leaves as steam, carrying
     * {@code steamJPerKg} each over water at 0 °C. What is left melts ice at {@code iceC} of density {@code iceDensity}.
     * The steam is at most the water the vault holds and melts in the step.
     *
     * @return the ice melted (kg)
     */
    public double melt(double heatJ, double steamKg, double steamJPerKg, double iceC, double iceDensity) {
        double perKg = meltJPerKg(iceC), heat = Math.max(0, heatJ), s = Math.max(0, steamJPerKg);
        // the steam can take no more water than the vault has, with what this step melts by the heat it leaves, and no more
        // heat than the magma gave
        double steam = Math.min(Math.max(0, steamKg), (waterKg + heat / perKg) / (1 + s / perKg));
        if (s > 0) steam = Math.min(steam, heat / s);
        double left = Math.max(0, heat - steam * s);
        double melt = left / perKg;
        this.heatJ += left;
        meltKg += melt;
        this.steamKg += steam;
        waterKg = Math.max(0, waterKg + melt - steam);
        double m3 = melt / iceDensity;
        meltM3 += m3;
        owedM3 += m3;
        return melt;
    }

    /**
     * The {@code n}th column of the rings around a vent, as {@code dx, dz} in {@code out}: ring k (Chebyshev distance k
     * from the vent) holds 8k columns, walked from its corner at (−k, −k) along x, then up z, back along x and down z;
     * ring 0 is the vent's own column.
     */
    public static void ring(int n, int[] out) {
        if (n <= 0) {
            out[0] = 0;
            out[1] = 0;
            return;
        }
        int k = (int) Math.ceil((Math.sqrt(n + 1.0) - 1) / 2);
        while ((2 * k + 1) * (2 * k + 1) <= n) k++;
        while (k > 0 && (2 * k - 1) * (2 * k - 1) > n) k--;
        int i = n - (2 * k - 1) * (2 * k - 1), side = i / (2 * k), t = i % (2 * k);
        switch (side) {
            case 0 -> { out[0] = -k + t; out[1] = -k; }
            case 1 -> { out[0] = k; out[1] = -k + t; }
            case 2 -> { out[0] = k - t; out[1] = k; }
            default -> { out[0] = -k; out[1] = k - t; }
        }
    }

    /** Columns in the rings out to Chebyshev distance {@code k}: (2k + 1)². */
    public static int ringColumns(int k) {
        return (2 * k + 1) * (2 * k + 1);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("areaM2", areaM2);
        o.addProperty("waterKg", waterKg);
        o.addProperty("heatJ", heatJ);
        o.addProperty("meltKg", meltKg);
        o.addProperty("meltM3", meltM3);
        o.addProperty("steamKg", steamKg);
        o.addProperty("sunkM3", sunkM3);
        o.addProperty("owedM3", owedM3);
        o.addProperty("widenedM3", widenedM3);
        o.addProperty("cursor", cursor);
        o.addProperty("drainedKg", drainedKg);
        o.addProperty("floodM3PerS", floodM3PerS);
        return o;
    }

    static SubglacialVault fromJson(JsonObject o) throws IOException {
        Json.keys(o, "vault", "areaM2", "waterKg", "heatJ", "meltKg", "meltM3", "steamKg", "sunkM3", "owedM3", "widenedM3", "cursor", "drainedKg",
                "floodM3PerS");
        double area = Json.number(o, "areaM2");
        if (!(area > 0)) throw new IOException("vault: area " + area);
        SubglacialVault v = new SubglacialVault(area);
        v.waterKg = Json.number(o, "waterKg");
        v.heatJ = Json.number(o, "heatJ");
        v.meltKg = Json.number(o, "meltKg");
        v.meltM3 = Json.number(o, "meltM3");
        v.steamKg = Json.number(o, "steamKg");
        v.sunkM3 = Json.number(o, "sunkM3");
        v.owedM3 = Json.number(o, "owedM3");
        v.widenedM3 = Json.number(o, "widenedM3");
        v.cursor = Json.int32(o, "cursor");
        v.drainedKg = Json.number(o, "drainedKg");
        v.floodM3PerS = Json.number(o, "floodM3PerS");
        for (double d : new double[] {v.waterKg, v.heatJ, v.meltKg, v.meltM3, v.steamKg, v.sunkM3, v.owedM3, v.widenedM3, v.drainedKg, v.floodM3PerS})
            if (!(d >= 0) || Double.isInfinite(d)) throw new IOException("vault: a book is " + d);
        if (v.cursor < 0) throw new IOException("vault: cursor " + v.cursor);
        return v;
    }
}
