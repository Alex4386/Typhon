package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import me.alex4386.typhon.core.physics.VentOutput;

import java.io.IOException;

/**
 * What the products of an eruption that ran inside a sprint are built from (products plan P8): its record,
 * and the launch of its bombs and the release of its tephra as the conduit solved them. Kept until the
 * products engine took it ({@link AgedListener}), and saved until then; the record stays after.
 *
 * <p>{@link #launch} holds rates whose product with the record's duration is the record's bomb mass, and
 * the sizes, speeds and pressures of the representative output (the eruption's opening, its highest flux).
 */
public final class AgedProducts {
    public final Plumbing.AgedEruption eruption;
    /** The conduit's radius (m), the magma's temperature (°C) and bubble-free density (kg/m³). */
    public final double radiusM, magmaC, magmaDensityKgPerM3;
    /** The bombs' launch: rates (kg/s) over the record's duration, and the output's sizes, speeds and pressures. */
    public final VentOutput launch;
    /** The column's source radius (m) and the share of what goes up it that falls back; NaN without a column. */
    public final double sourceRadiusM, fallShare;
    /** The column's release as the tephra phases weigh it, per kg ({@code Tephra.summary}); null without ash. */
    public final double[] tephra;
    /** The collapse as the density-current phases weigh it, per kg of its solids ({@code PdcListener.summary}); null without one. */
    public final double[] pdc;

    public AgedProducts(Plumbing.AgedEruption eruption, double radiusM, double magmaC, double magmaDensityKgPerM3, VentOutput launch,
                        double sourceRadiusM, double fallShare, double[] tephra, double[] pdc) {
        this.eruption = eruption;
        this.radiusM = radiusM;
        this.magmaC = magmaC;
        this.magmaDensityKgPerM3 = magmaDensityKgPerM3;
        this.launch = launch;
        this.sourceRadiusM = sourceRadiusM;
        this.fallShare = fallShare;
        this.tephra = tephra;
        this.pdc = pdc;
    }

    /**
     * The products of a recorded eruption from its representative output: the bomb rates are that output's
     * split of the bombs (fountain, column fall-back, bursts), scaled to the record's bomb mass over its duration.
     */
    static AgedProducts of(Plumbing.AgedEruption e, VentOutput rep, double radiusM, double magmaC, double magmaDensityKgPerM3, double[] tephra,
                           double[] pdc) {
        VentOutput l = new VentOutput();
        double s = e.durationS() > 0 ? e.durationS() : 1;
        double bombs = e.bombKg() / s;
        double f = rep.bombKgPerS > 0 ? bombs / rep.bombKgPerS : 0;
        l.bombKgPerS = bombs;
        l.fountainKgPerS = rep.fountainKgPerS * f;
        l.burstKgPerS = rep.burstKgPerS * f;
        l.columnFallKgPerS = rep.columnFallKgPerS * f;
        l.fountainHotShare = rep.fountainHotShare;
        l.fallHotShare = rep.fallHotShare;
        l.exitTemperatureK = rep.exitTemperatureK;
        l.exitGasFraction = rep.exitGasFraction;
        l.fragmentationDepthM = rep.fragmentationDepthM;
        l.ascentSpeedMPerS = rep.ascentSpeedMPerS;
        l.porosity = rep.porosity;
        l.magmaDensityKgPerM3 = rep.magmaDensityKgPerM3;
        l.grainMedianM = rep.grainMedianM;
        l.grainSigmaPhi = rep.grainSigmaPhi;
        l.carriedSizeM = rep.carriedSizeM;
        l.jetSpeedMPerS = rep.jetSpeedMPerS;
        l.columnGrainMedianM = rep.columnGrainMedianM;
        l.columnSpeedMPerS = rep.columnSpeedMPerS;
        l.burstSpeedMPerS = rep.burstSpeedMPerS;
        l.exitViscosityPaS = rep.exitViscosityPaS;
        double srcR = rep.column != null ? rep.column.sourceRadiusM() : Double.NaN;
        double fall = rep.column != null ? rep.column.fallShare() : Double.NaN;
        return new AgedProducts(e, radiusM, magmaC, magmaDensityKgPerM3, l, srcR, fall, tephra, pdc);
    }

    // ---- saved while unbuilt ----

    /** Values of a launch: the fields {@link #launchValues} lists. */
    private static final int LAUNCH = 20;

    private static double[] launchValues(VentOutput o) {
        return new double[] {o.bombKgPerS, o.burstKgPerS, o.columnFallKgPerS, o.fallHotShare, o.exitTemperatureK, o.exitGasFraction,
                o.fragmentationDepthM, o.ascentSpeedMPerS, o.porosity, o.magmaDensityKgPerM3, o.grainMedianM, o.grainSigmaPhi, o.carriedSizeM,
                o.jetSpeedMPerS, o.columnGrainMedianM, o.columnSpeedMPerS, o.burstSpeedMPerS, o.exitViscosityPaS, o.fountainKgPerS,
                o.fountainHotShare};
    }

    private static VentOutput launchOf(double[] v) {
        VentOutput o = new VentOutput();
        o.bombKgPerS = v[0];
        o.burstKgPerS = v[1];
        o.columnFallKgPerS = v[2];
        o.fallHotShare = v[3];
        o.exitTemperatureK = v[4];
        o.exitGasFraction = v[5];
        o.fragmentationDepthM = v[6];
        o.ascentSpeedMPerS = v[7];
        o.porosity = v[8];
        o.magmaDensityKgPerM3 = v[9];
        o.grainMedianM = v[10];
        o.grainSigmaPhi = v[11];
        o.carriedSizeM = v[12];
        o.jetSpeedMPerS = v[13];
        o.columnGrainMedianM = v[14];
        o.columnSpeedMPerS = v[15];
        o.burstSpeedMPerS = v[16];
        o.exitViscosityPaS = v[17];
        o.fountainKgPerS = v[18];
        o.fountainHotShare = v[19];
        return o;
    }

    /** A flat array: the record, then radius, magma temperature and density, column source radius and fall share (null for none), launch, tephra, collapse. */
    JsonArray toJson() {
        JsonArray a = new JsonArray();
        a.add(Plumbing.agedJson(eruption));
        a.add(radiusM);
        a.add(magmaC);
        a.add(magmaDensityKgPerM3);
        a.add(CoarseSprint.maybe(sourceRadiusM));
        a.add(CoarseSprint.maybe(fallShare));
        a.add(array(launchValues(launch)));
        a.add(tephra == null ? new JsonArray() : array(tephra));
        a.add(pdc == null ? new JsonArray() : array(pdc));
        return a;
    }

    static AgedProducts fromJson(JsonElement el) throws IOException {
        if (!el.isJsonArray() || el.getAsJsonArray().size() != 9) throw new IOException("aged products that are not 9 values");
        JsonArray a = el.getAsJsonArray();
        if (!a.get(6).isJsonArray() || !a.get(7).isJsonArray() || !a.get(8).isJsonArray()) throw new IOException("aged products without a launch, tephra or collapse");
        double[] launch = values(a.get(6).getAsJsonArray());
        if (launch.length != LAUNCH) throw new IOException("aged products: a launch of " + launch.length + " values");
        double[] tephra = values(a.get(7).getAsJsonArray()), pdc = values(a.get(8).getAsJsonArray());
        return new AgedProducts(Plumbing.agedOf(a.get(0)), number(a.get(1)), number(a.get(2)), number(a.get(3)), launchOf(launch), maybe(a.get(4)),
                maybe(a.get(5)), tephra.length == 0 ? null : tephra, pdc.length == 0 ? null : pdc);
    }

    private static double number(JsonElement e) throws IOException {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IOException("aged products: a value that is not a number");
        return e.getAsDouble();
    }

    private static double maybe(JsonElement e) throws IOException {
        return e.isJsonNull() ? Double.NaN : number(e);
    }

    private static JsonArray array(double[] v) {
        JsonArray a = new JsonArray();
        for (double d : v) a.add(d);
        return a;
    }

    private static double[] values(JsonArray a) throws IOException {
        double[] v = new double[a.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = number(a.get(i));
        }
        return v;
    }
}
