package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.platform.Keys;

/**
 * The read facade over the subsurface fields of one world: O(1), allocation-free, and the background
 * wherever a field holds nothing. Used under the world lock (engines, commands, inspect); listeners
 * on other threads read {@link FieldView}. This step has the heat part; water, gas and magma join
 * with their engines.
 */
public final class Fields {
    private final HeatField heat;
    private final SurfaceModel surface;
    private final LavaWorld lava;
    private final HeatField.DomainAt domainAt;

    public Fields(HeatField heat, SurfaceModel surface, LavaWorld lava, HeatField.DomainAt domainAt) {
        this.heat = heat;
        this.surface = surface;
        this.lava = lava;
        this.domainAt = domainAt;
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

    /** Temperature of the heat field's cell at the top of a column (°C). Reads nothing from the world. */
    public double groundC(int x, int z) {
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return surface.climateC(x, z);
        return heat.temperatureC(x, surface.topY(x, z, domain.scale.datumY()), z);
    }

    /** Highest temperature the rock at a block reached (°C). */
    public double peakC(int x, int y, int z) {
        return heat.peakC(x, y, z);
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
    }
}
