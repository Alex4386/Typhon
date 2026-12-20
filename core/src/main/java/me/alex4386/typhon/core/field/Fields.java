package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.gas.GasField;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.water.Groundwater;

/**
 * The read facade over the subsurface fields of one world: O(1), allocation-free, and the background
 * wherever a field holds nothing. Used under the world lock (engines, commands, inspect); listeners
 * on other threads read {@link FieldView}. Heat, groundwater and gas are here; magma joins with the
 * plumbing.
 */
public final class Fields {
    private final HeatField heat;
    private final SurfaceModel surface;
    private final LavaWorld lava;
    private final HeatField.DomainAt domainAt;
    private final Groundwater water;
    private final GasField gas;
    private me.alex4386.typhon.core.plumbing.MagmaCells magma;
    private me.alex4386.typhon.core.plumbing.Deformation deformation;
    private me.alex4386.typhon.core.plumbing.DeformationWriter written;
    private me.alex4386.typhon.core.geo.Geothermal geo;
    private final double[] vector = new double[3];
    private final int[] blocks = new int[3];

    public Fields(HeatField heat, Groundwater water, GasField gas, SurfaceModel surface, LavaWorld lava, HeatField.DomainAt domainAt) {
        this.heat = heat;
        this.water = water;
        this.gas = gas;
        this.surface = surface;
        this.lava = lava;
        this.domainAt = domainAt;
    }

    /**
     * The plumbing's magma cells, ground displacement and what of it is written to blocks, read by
     * {@link #sample}; set once by the runtime.
     */
    public void magma(me.alex4386.typhon.core.plumbing.MagmaCells magma, me.alex4386.typhon.core.plumbing.Deformation deformation,
            me.alex4386.typhon.core.plumbing.DeformationWriter written) {
        this.magma = magma;
        this.deformation = deformation;
        this.written = written;
    }

    /** Ground displacement of a column up (m); 0 without the plumbing. */
    public double groundUpM(int x, int z) {
        return deformation == null ? 0 : deformation.upM(x, z);
    }

    /** The geothermal features, read by {@link #sample}; set once by the runtime. */
    public void features(me.alex4386.typhon.core.geo.Geothermal geo) {
        this.geo = geo;
    }

    /** Elevation of a block over the datum (m) in the geometry of its column; NaN where the world has none. */
    public double elevationM(int x, int y, int z) {
        ScaleDomain domain = domainAt.at(x, z);
        return domain == null ? Double.NaN : domain.scale.elevationM(y);
    }

    /** Top solid block of a column as the surface model has it; {@code fallback} where the world has no geometry. */
    public int topY(int x, int z, int fallback) {
        ScaleDomain domain = domainAt.at(x, z);
        return domain == null ? fallback : surface.topY(x, z, domain.scale.datumY());
    }

    /** Lava standing on a column (m): the thickest of the world's lava fields there. Reads nothing from the world. */
    public double lavaThicknessM(int x, int z) {
        double best = 0;
        for (me.alex4386.typhon.core.lava.LavaField field : lava.fields()) best = Math.max(best, field.thicknessM(x, z));
        return best;
    }

    /** Volume fraction of magma in the cell of a block, 0 to 1. */
    public double magmaFraction(int x, int y, int z) {
        return magma == null ? 0 : magma.m(x, y, z);
    }

    /** Rock temperature at a block (°C), interpolated between the centres of the cells around it. */
    public double temperatureC(int x, int y, int z) {
        return heat.interpolatedC(x, y, z);
    }

    /**
     * Temperature of the surface of a column (°C): the warmer of the heat field's top cell and the
     * lava or frozen lava standing there, which is the read-out of where a slab's heat sits inside that cell.
     * Reads the column from the world if lava is asked and it is not cached: not for engine steps.
     */
    public double surfaceTemperatureC(int x, int z) {
        return Math.max(groundC(x, z), lava.rockTemperatureC(x, z));
    }

    /**
     * Temperature of the ground surface of a column (°C): the shallow temperature the groundwater
     * works out where heat lies under the column (conduction from the top cell and condensing steam
     * against the loss to the air), else the heat field's cell at the top. Reads nothing from the world.
     */
    public double groundC(int x, int z) {
        double shallow = water.shallowC(x, z);
        if (shallow == shallow) return shallow;
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return surface.climateC(x, z);
        return heat.temperatureC(x, surface.topY(x, z, domain.scale.datumY()), z);
    }

    /** Temperature of the cell holding a block (°C), not interpolated: cheaper, for maps of many blocks. */
    public double cellC(int x, int y, int z) {
        return heat.temperatureC(x, y, z);
    }

    /** Highest temperature the rock at a block reached (°C). */
    public double peakC(int x, int y, int z) {
        return heat.peakC(x, y, z);
    }

    /** Concentration of a gas at a block (ppm by volume). */
    public double ppm(GasSpecies species, int x, int y, int z) {
        return gas.ppm(species, x, y, z);
    }

    /** Depth of the water table under the floor of a column (m); NaN where the world has no geometry. */
    public double waterTableDepthM(int x, int z) {
        return water.tableDepthM(x, z);
    }

    /** Liquid saturation of the ground at a block, 0 to 1. */
    public double saturation(int x, int y, int z) {
        return water.saturation(x, y, z);
    }

    /** Steam leaving the ground of a column (kg/m²/s). */
    public double steamFluxKgPerM2S(int x, int z) {
        return water.steamFluxKgPerM2S(x, z);
    }

    /** uid of the volcano whose domain holds the heat at the surface of a column, or 0. */
    public long volcanoAt(int x, int z) {
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return 0;
        HeatSection sec = heat.section(Keys.sectionOf(x, surface.topY(x, z, domain.scale.datumY()), z));
        return sec == null ? 0 : sec.domain.ownerUid();
    }

    /** Everything at once. Reads nothing from the world. */
    public void sample(int x, int y, int z, FieldSample out) {
        out.x = x;
        out.y = y;
        out.z = z;
        out.temperatureC = heat.interpolatedC(x, y, z);
        out.cellC = heat.temperatureC(x, y, z);
        out.backgroundC = heat.backgroundC(x, y, z);
        out.peakC = heat.peakC(x, y, z);
        out.surfaceC = groundC(x, z);
        out.surfaceObserved = surface.observed(x, z);
        out.climateC = surface.climateC(x, z);
        out.climateKnown = surface.climateKnown(x, z);
        HeatSection sec = heat.section(Keys.sectionOf(x, y, z));
        ScaleDomain domain = sec != null ? sec.domain : domainAt.at(x, z);
        out.topY = domain == null ? y : surface.topY(x, z, domain.scale.datumY());
        out.allocated = sec != null;
        out.material = heat.material(x, y, z);
        out.materialVerified = sec != null && sec.materialVerified();
        out.stepS = sec == null ? 0 : sec.stepS();
        out.steppedToS = sec == null ? 0 : heat.steppedToS(sec);
        out.cellDxM = domain == null ? 0 : domain.grid.dxM();
        out.cellDyM = domain == null ? 0 : domain.grid.dyM(y);
        out.domainId = domain == null ? 0 : domain.id;
        out.volcanoUid = domain == null ? 0 : domain.ownerUid();
        if (sec != null) out.backgroundC = heat.backgroundOf(sec, x, y, z);
        out.headM = water.headM(x, z);
        out.tableDepthM = water.tableDepthM(x, z);
        out.saturation = water.saturation(x, y, z);
        out.boilingC = water.boilingPointC(x, y, z);
        out.shallowC = water.shallowC(x, z);
        out.steamFluxKgPerM2S = water.steamFluxKgPerM2S(x, z);
        out.waterFlags = water.flags(x, z);
        out.co2Ppm = gas.ppm(GasSpecies.CO2, x, y, z);
        out.so2Ppm = gas.ppm(GasSpecies.SO2, x, y, z);
        out.h2sPpm = gas.ppm(GasSpecies.H2S, x, y, z);
        out.sulfurKgPerM2 = gas.sulfurKgPerM2(x, z);
        out.acidDosePpmS = gas.acidDosePpmS(x, z);
        out.lavaThicknessM = 0;
        out.lavaTemperatureC = Double.NaN;
        out.lavaCrustM = 0;
        for (me.alex4386.typhon.core.lava.LavaField field : lava.fields()) {
            double thickness = field.thicknessM(x, z);
            if (!(thickness > out.lavaThicknessM)) continue;
            out.lavaThicknessM = thickness;
            out.lavaTemperatureC = field.temperatureC(x, z);
            out.lavaCrustM = field.crustM(x, z);
        }
        if (magma != null) {
            out.magmaFraction = magma.m(x, y, z);
            out.crystalFraction = magma.crystalFraction(x, y, z);
            out.silicaWt = magma.silicaWt(x, y, z);
            out.bodyId = magma.body(x, y, z);
            out.magmaFlags = magma.flags(x, y, z);
        } else {
            out.magmaFraction = 0;
            out.crystalFraction = out.silicaWt = Double.NaN;
            out.bodyId = out.magmaFlags = 0;
        }
        out.feature = geo == null ? me.alex4386.typhon.core.geo.FeatureKind.NONE : geo.kindAt(x, z);
        if (deformation != null) {
            deformation.vector(x, z, vector);
            out.eastM = vector[0];
            out.northM = vector[1];
            out.upM = vector[2];
        } else {
            out.eastM = out.northM = out.upM = 0;
        }
        if (written != null) {
            written.written(x, z, blocks);
            out.writtenUp = blocks[0];
            out.writtenEast = blocks[1];
            out.writtenNorth = blocks[2];
            written.owed(x, z, blocks);
            out.owedUp = blocks[0];
            written.step(x, z, vector);
            out.stepUpM = vector[2];
            out.stepSideM = Math.hypot(vector[0], vector[1]);
            out.crackDepth = written.crackDepth(x, z);
            out.ridge = written.ridge(x, z);
        } else {
            out.writtenUp = out.writtenEast = out.writtenNorth = out.owedUp = out.crackDepth = out.ridge = 0;
            out.stepUpM = out.stepSideM = 0;
        }
    }
}
