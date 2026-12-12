package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * Magma in a crack far thinner than a cell: the common state of a {@link Dike} and a {@link Sill}.
 * Averaged into a 40 m cell a 2 m sheet would read as frozen at once, so the sheet owns its magma
 * while it is thin: volume, area, composition and its own enthalpy, hence its own temperature and
 * crystal fraction. It loses heat to the cells it crosses by the half-space solution, and ends by
 * being handed to those cells (frozen, or as resolved magma) or by merging into a reservoir.
 */
public abstract class Sheet {
    /** Sheet age at which the first heat is delivered (s), and the ratio of the geometric schedule after it (about 30 deliveries per life). */
    static final double FIRST_DELIVERY_S = 600, DELIVERY_RATIO = 1.26;

    public final int id;
    /** Composition; its temperature and crystals are derived from the enthalpy ({@link #magma(MagmaCells)}). */
    public Magma composition;
    public double volumeM3;
    /** Area of one face (m²). */
    public double areaM2;
    /** Enthalpy (J, from 0 °C) by the law of the magma's kind. */
    public double enthalpyJ;
    /** Time the sheet has been losing heat, in conduction time (s), and the age its heat is delivered up to. */
    public double ageS, deliveredToS;
    /** Volume already booked as deformation (m³). */
    double deformedM3;
    /** The cells the sheet is drawn into ({@code sheetM}), to take the marks back: a block of each and the fraction drawn. Not saved. */
    int[] markedX, markedY, markedZ;
    float markedFraction;
    int marked;
    /** The heat delivery under way, worked within the step budget ({@link CoolPass}); null between deliveries. Not saved as such. */
    CoolPass cooling;
    /** Heat a delivery cut short by a save still owes the walls (J): the next delivery gives it with its own. */
    double owedJ;

    Sheet(int id, Magma composition) {
        this.id = id;
        this.composition = composition;
    }

    public double thicknessM() {
        return areaM2 > 0 ? volumeM3 / areaM2 : 0;
    }

    public double temperatureC(MagmaCells cells) {
        if (!(volumeM3 > 0)) return composition.temperatureC();
        return cells.heat.temperatureOf(MagmaCells.law(composition.silicaWt()), enthalpyJ / volumeM3);
    }

    public double crystalFraction(MagmaCells cells) {
        return 1 - PhaseModel.meltFraction(temperatureC(cells), composition.silicaWt(), composition.waterWt());
    }

    /** The magma as it is now. */
    public Magma magma(MagmaCells cells) {
        double t = temperatureC(cells);
        return composition.withTemperature(t, 1 - PhaseModel.meltFraction(t, composition.silicaWt(), composition.waterWt()));
    }

    /** Adds magma: the volume and its enthalpy; composition mixes by volume. */
    public void add(double m3, Magma magma, MagmaCells cells) {
        if (!(m3 > 0)) return;
        double total = volumeM3 + m3, a = volumeM3 / total, b = m3 / total;
        composition = new Magma(composition.silicaWt() * a + magma.silicaWt() * b, composition.temperatureC() * a + magma.temperatureC() * b,
                composition.waterWt() * a + magma.waterWt() * b, composition.co2Wt() * a + magma.co2Wt() * b,
                composition.sulfurWt() * a + magma.sulfurWt() * b, 0, Magma.Metals.mix(composition.metals(), a, magma.metals(), b));
        enthalpyJ += m3 * cells.enthalpyJPerM3(magma);
        volumeM3 = total;
    }

    /** Visits the cells the sheet crosses: a block of each, and the share of the sheet's area in it. */
    public interface CellVisitor {
        void cell(int x, int y, int z, double share);
    }

    public abstract void forEachCell(MagmaCells cells, CellVisitor visitor);

    /** The cells {@link #forEachCell} visits, in its order, as arrays (pure arithmetic: no field is read). */
    static final class Footprint {
        int n;
        int[] x = new int[16], y = new int[16], z = new int[16];
        double[] share = new double[16];

        void add(int cx, int cy, int cz, double s) {
            if (n == x.length) {
                int size = n * 2;
                x = java.util.Arrays.copyOf(x, size);
                y = java.util.Arrays.copyOf(y, size);
                z = java.util.Arrays.copyOf(z, size);
                share = java.util.Arrays.copyOf(share, size);
            }
            x[n] = cx;
            y[n] = cy;
            z[n] = cz;
            share[n++] = s;
        }
    }

    Footprint footprint(MagmaCells cells) {
        Footprint f = new Footprint();
        forEachCell(cells, f::add);
        return f;
    }

    /**
     * Builds a {@link Footprint} a piece at a time within the step budget. The sheet's geometry is
     * taken when the builder is made, so a sheet that moves meanwhile does not mix two shapes.
     */
    interface FootprintBuilder {
        /** Adds cells while the budget lasts (some at least); the footprint once complete, else null. */
        Footprint step(me.alex4386.typhon.core.job.StepBudget work);
    }

    /** A builder of the footprint {@link #forEachCell} visits now; this one takes it whole (overridden where it can be large). */
    FootprintBuilder footprintBuilder(MagmaCells cells) {
        Footprint f = footprint(cells);
        return work -> f;
    }

    /** A builder over cells numbered 0 to {@code total}, each visited by {@code visit} (cells to add to). */
    static FootprintBuilder builder(long total, java.util.function.LongPredicate visit, Footprint f) {
        long[] at = {0};
        return work -> {
            while (at[0] < total) {
                if (visit.test(at[0]++)) work.work(1);
                if ((at[0] & 15) == 0 && work.spent() && at[0] < total) return null;
            }
            return f;
        };
    }

    /** Share of a crossed cell's volume the sheet fills. */
    public abstract double cellFraction(MagmaCells cells);

    void write(JsonObject o) {
        o.addProperty("id", id);
        o.add("magma", Plumbing.magma(composition));
        o.addProperty("volumeM3", volumeM3);
        o.addProperty("areaM2", areaM2);
        o.addProperty("enthalpyJ", enthalpyJ);
        o.addProperty("ageS", ageS);
        o.addProperty("deliveredToS", deliveredToS);
        o.addProperty("deformedM3", deformedM3);
        // a delivery cut short: the heat it gave is out of the sheet already, the rest is owed to the next one
        double owed = owedJ;
        if (cooling != null && cooling.giving()) {
            o.addProperty("deliveredToS", cooling.toAgeS);
            owed += cooling.left();
        }
        if (owed > 0) o.addProperty("owedJ", owed);
    }

    /** Takes the optional {@code owedJ} out of a sheet's JSON (so that its strict key check holds), and gives it. */
    static double takeOwed(JsonObject o) throws IOException {
        if (!o.has("owedJ")) return 0;
        double owed = Json.number(o, "owedJ");
        if (!(owed >= 0)) throw new IOException("a sheet that owes heat that cannot be");
        o.remove("owedJ");
        return owed;
    }

    void read(JsonObject o) throws IOException {
        volumeM3 = Json.number(o, "volumeM3");
        areaM2 = Json.number(o, "areaM2");
        enthalpyJ = Json.number(o, "enthalpyJ");
        ageS = Json.number(o, "ageS");
        deliveredToS = Json.number(o, "deliveredToS");
        deformedM3 = Json.number(o, "deformedM3");
    }
}
