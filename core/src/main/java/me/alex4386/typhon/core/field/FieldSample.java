package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.geo.FeatureKind;
import me.alex4386.typhon.core.platform.BlockKind;

/** Everything the fields say about one block, filled by {@link Fields#sample}: what inspect and the debug reports show. */
public final class FieldSample {
    public int x, y, z;
    /** Rock temperature at the block, interpolated between cells, and of the cell itself (°C). */
    public double temperatureC, cellC;
    /** What the cell would be at without any heating (°C), and the highest it reached. */
    public double backgroundC, peakC;
    /** Temperature of the surface of the block's column (°C). */
    public double surfaceC;
    /** Top solid block of the column as the surface model has it, and whether that was observed. */
    public int topY;
    public boolean surfaceObserved;
    /** Air temperature at the datum over the column (°C), and whether the biome was read. */
    public double climateC;
    public boolean climateKnown;
    /** Whether the heat field holds a section at the block; the fields below are only set then. */
    public boolean allocated;
    /** Material the cell is taken to be, and whether a bulk read verified it. */
    public BlockKind material;
    public boolean materialVerified;
    /** The section's step (s) and the clock it is stepped up to (s). */
    public double stepS, steppedToS;
    /** Size of the cell (m) and the id of its domain; the uid of the volcano the domain belongs to, or 0. */
    public double cellDxM, cellDyM;
    public int domainId;
    public long volcanoUid;
    /** Head of the water table (m above the datum), its depth under the floor of the column (m) and the liquid saturation at the block. */
    public double headM, tableDepthM, saturation;
    /** Boiling point of water at the block (°C), the shallow temperature of the column (°C, NaN where nothing warms it) and the steam leaving its ground (kg/m²/s). */
    public double boilingC, shallowC, steamFluxKgPerM2S;
    /** {@code WaterPatch} flags of the column: what holds its head. */
    public int waterFlags;
    /** Gas at the block (ppm by volume), sulfur left in the ground of the column (kg/m²) and the acid gas dose it has taken (ppm·s). */
    public double co2Ppm, so2Ppm, h2sPpm, sulfurKgPerM2, acidDosePpmS;
    /** Lava standing on the column (m), the temperature of its interior (°C, NaN without lava) and its crust (m). */
    public double lavaThicknessM, lavaTemperatureC, lavaCrustM;
    /** Volume fraction of magma in the cell of the block, the crystal fraction and silica of that magma (NaN without magma), and its body id (0: none). */
    public double magmaFraction, crystalFraction, silicaWt;
    public int bodyId;
    /** {@code MagmaCells} flags of the cell. */
    public int magmaFlags;
    /** The geothermal feature on the column ({@code NONE} where there is none). */
    public FeatureKind feature;
    /** Accumulated ground displacement of the column (m): east, north, up. */
    public double eastM, northM, upM;
    /** Whole blocks the deformation wrote at the column (up, east, north) and the blocks up it owes, as of its last scan. */
    public int writtenUp, writtenEast, writtenNorth, owedUp;
    /** The step booked at the column by a failed patch whose trace runs by it (m): up, and its size sideways. */
    public double stepUpM, stepSideM;
    /** Depth of the crack written at the column (blocks, 0 for none) and the blocks of rise it takes from closure at its boundaries. */
    public int crackDepth, ridge;
}
