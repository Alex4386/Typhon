package me.alex4386.typhon.core.field;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * The crust over one site as layers of rock, from the surface down: what a dike has to lift and
 * break on its way up. Built from block kinds and kept per site, so that ascent under chunks that
 * are not loaded works. Elevations are metres over the datum (negative below it); pressures are
 * lithostatic, from the top of the column.
 */
public final class CrustColumn {
    public static final double GRAVITY = 9.81;

    /** Elevation of the top of each layer, falling; the last layer reaches down without end. */
    private final double[] topM;
    private final byte[] kind;
    private final double[] density, pressureAtTop;

    /** @param kinds the {@code BlockKind} of each layer; void kinds are not rock and are not allowed */
    public CrustColumn(double[] topElevationM, BlockKind[] kinds) {
        if (topElevationM.length == 0 || topElevationM.length != kinds.length) throw new IllegalArgumentException("a crust column needs one kind per layer");
        topM = topElevationM.clone();
        kind = new byte[kinds.length];
        density = new double[kinds.length];
        pressureAtTop = new double[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            if (RockTable.isVoid(kinds[i])) throw new IllegalArgumentException(kinds[i] + " is not rock");
            if (i > 0 && !(topM[i] < topM[i - 1])) throw new IllegalArgumentException("layer tops must fall with depth");
            kind[i] = (byte) kinds[i].ordinal();
            density[i] = RockTable.density(kinds[i]);
            if (i > 0) pressureAtTop[i] = pressureAtTop[i - 1] + density[i - 1] * GRAVITY * (topM[i - 1] - topM[i]);
        }
    }

    /** The same layers of the same rock: a column read again from the same blocks equals the one before. */
    @Override
    public boolean equals(Object o) {
        return o instanceof CrustColumn c && java.util.Arrays.equals(topM, c.topM) && java.util.Arrays.equals(kind, c.kind);
    }

    @Override
    public int hashCode() {
        return 31 * java.util.Arrays.hashCode(topM) + java.util.Arrays.hashCode(kind);
    }

    public static CrustColumn uniform(double surfaceElevationM, BlockKind kind) {
        return new CrustColumn(new double[] {surfaceElevationM}, new BlockKind[] {kind});
    }

    /** Elevation of the ground surface (m). */
    public double surfaceM() {
        return topM[0];
    }

    public int layers() {
        return topM.length;
    }

    public double layerTopM(int layer) {
        return topM[layer];
    }

    private int layerAt(double elevationM) {
        int i = 0;
        while (i + 1 < topM.length && elevationM <= topM[i + 1]) i++;
        return i;
    }

    public BlockKind kindAt(double elevationM) {
        return BlockKind.of(kind[layerAt(elevationM)]);
    }

    public double densityAt(double elevationM) {
        return density[layerAt(elevationM)];
    }

    /** Tensile strength of the rock mass at an elevation (Pa): {@link RockTable#tensileStrengthPa}. */
    public double tensileStrengthPa(double elevationM) {
        return RockTable.tensileStrengthPa(kindAt(elevationM));
    }

    /**
     * Tensile strength of intact rock at an elevation (Pa): {@link RockTable#intactTensileStrengthPa}. What a
     * dike nucleates and rises against (flagged: with the rock mass's strength the dikes come out too small
     * to reach the surface, see {@code docs/ai/s8-design.md}).
     */
    public double intactTensileStrengthPa(double elevationM) {
        return RockTable.intactTensileStrengthPa(kindAt(elevationM));
    }

    /** Cohesion of the rock mass at an elevation (Pa): {@link RockTable#cohesionPa}. */
    public double cohesionPa(double elevationM) {
        return RockTable.cohesionPa(kindAt(elevationM));
    }

    /** Whether the ground at an elevation slips stably, without quakes: {@link RockTable#velocityStrengthening}. */
    public boolean velocityStrengtheningAt(double elevationM) {
        return RockTable.velocityStrengthening(kindAt(elevationM));
    }

    /**
     * Temperature above which the rock at an elevation creeps instead of breaking in quakes (°C):
     * {@link RockTable#plasticOnsetC}.
     *
     * @param silicaWt SiO2 (wt%) of a kind for the world's settings ({@link RockTable#silicaWt})
     */
    public double plasticOnsetCAt(double elevationM, java.util.function.ToDoubleFunction<BlockKind> silicaWt) {
        BlockKind k = kindAt(elevationM);
        return RockTable.plasticOnsetC(k, silicaWt.applyAsDouble(k));
    }

    /** Lithostatic pressure at an elevation (Pa), 0 at and above the surface. */
    public double pressurePa(double elevationM) {
        if (elevationM >= topM[0]) return 0;
        int i = layerAt(elevationM);
        return pressureAtTop[i] + density[i] * GRAVITY * (topM[i] - elevationM);
    }

    /** Inverse of {@link #pressurePa}. */
    public double elevationAtPressure(double pressurePa) {
        if (!(pressurePa > 0)) return topM[0];
        int i = 0;
        while (i + 1 < topM.length && pressureAtTop[i + 1] <= pressurePa) i++;
        return topM[i] - (pressurePa - pressureAtTop[i]) / (density[i] * GRAVITY);
    }

    /** Mean density of the rock between two elevations (kg/m³). */
    public double meanDensity(double lowerM, double upperM) {
        double top = Math.min(upperM, topM[0]);
        if (!(top > lowerM)) return densityAt(lowerM);
        return (pressurePa(lowerM) - pressurePa(top)) / (GRAVITY * (top - lowerM));
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        JsonArray tops = new JsonArray(), kinds = new JsonArray();
        for (int i = 0; i < topM.length; i++) {
            tops.add(topM[i]);
            kinds.add(BlockKind.values()[kind[i]].name());
        }
        o.add("topM", tops);
        o.add("kinds", kinds);
        return o;
    }

    public static CrustColumn fromJson(JsonObject o) throws IOException {
        Json.keys(o, "crust column", "topM", "kinds");
        JsonArray tops = Json.array(o, "topM"), kinds = Json.array(o, "kinds");
        if (tops.size() != kinds.size() || tops.size() == 0) throw new IOException("a crust column without layers");
        double[] t = new double[tops.size()];
        BlockKind[] k = new BlockKind[t.length];
        try {
            for (int i = 0; i < t.length; i++) {
                t[i] = tops.get(i).getAsDouble();
                k[i] = BlockKind.valueOf(kinds.get(i).getAsString());
            }
            return new CrustColumn(t, k);
        } catch (RuntimeException e) {
            throw new IOException("a crust column that cannot be: " + e.getMessage());
        }
    }
}
