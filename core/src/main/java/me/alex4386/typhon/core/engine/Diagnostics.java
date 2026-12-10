package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.field.Fields;
import me.alex4386.typhon.core.heat.HeatBudget;
import me.alex4386.typhon.core.gas.GasBudget;
import me.alex4386.typhon.core.gas.GasField;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.water.CaveObserver;
import me.alex4386.typhon.core.water.Groundwater;
import me.alex4386.typhon.core.water.WaterBudget;
import me.alex4386.typhon.core.water.WaterPatch;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plain text reports of the subsurface engines, host-free, so that every step before the command
 * system can be looked at in game: each host prints these lines from its existing debug command.
 * Call under the world lock.
 */
public final class Diagnostics {
    private final Fields fields;
    private final EngineSet engines;
    private final HeatField heat;
    private final WorldService service;
    private final BlockWriter writes;
    private final Groundwater water;
    private final GasField gas;
    private final CaveObserver caves;
    private final FieldSample sample = new FieldSample();

    public Diagnostics(Fields fields, EngineSet engines, HeatField heat, Groundwater water, GasField gas, CaveObserver caves, WorldService service, BlockWriter writes) {
        this.writes = writes;
        this.fields = fields;
        this.engines = engines;
        this.heat = heat;
        this.water = water;
        this.gas = gas;
        this.caves = caves;
        this.service = service;
    }

    private static String f(String format, Object... values) {
        return String.format(Locale.ROOT, format, values);
    }

    /** Every raw value the fields hold for one block. */
    public List<String> cell(int x, int y, int z) {
        FieldSample s = sample;
        fields.sample(x, y, z, s);
        List<String> lines = new ArrayList<>();
        lines.add(f("Block %d %d %d", x, y, z));
        lines.add(f("  rock %.2f °C (cell %.2f, background %.2f, peak %.1f)", s.temperatureC, s.cellC, s.backgroundC, s.peakC));
        lines.add(f("  column: top Y %d (%s), ground %.2f °C, air at the datum %.1f °C (%s)", s.topY,
                s.surfaceObserved ? "observed" : "estimated", s.surfaceC, s.climateC, s.climateKnown ? "biome" : "estimated"));
        if (s.allocated) {
            lines.add(f("  heat cell: %s (%s), %.1f × %.1f m, domain %d%s", s.material, s.materialVerified ? "read" : "assumed",
                    s.cellDxM, s.cellDyM, s.domainId, s.volcanoUid == 0 ? "" : " of volcano " + Long.toHexString(s.volcanoUid)));
            lines.add(f("  section steps every %s s, stepped to %.0f s", stepText(s.stepS), s.steppedToS));
        } else {
            lines.add("  no heat section here: the ground is at its background");
        }
        lines.add(f("  water: head %.2f m, table %.2f m under the floor (%s), saturation %.2f, boils at %.1f °C here", s.headM, s.tableDepthM,
                waterText(s.waterFlags), s.saturation, s.boilingC));
        lines.add(f("  shallow ground %s, steam %.3g kg/m²/s", s.shallowC == s.shallowC ? f("%.2f °C", s.shallowC) : "not warmed", s.steamFluxKgPerM2S));
        lines.add(f("  gas: CO2 %.4g ppm, SO2 %.4g ppm, H2S %.4g ppm; sulfur in the ground %.4g kg/m², acid dose %.4g ppm·s", s.co2Ppm, s.so2Ppm,
                s.h2sPpm, s.sulfurKgPerM2, s.acidDosePpmS));
        return lines;
    }

    /** What holds the head of a column, from its flags. */
    public static String waterText(int flags) {
        if ((flags & WaterPatch.ASSUMED) != 0) return "floor never seen: at its estimate";
        if ((flags & WaterPatch.FIXED_SURFACE) != 0) return "held by surface water";
        if ((flags & WaterPatch.FIXED_AQUIFER) != 0) return "held by a flooded cave";
        if ((flags & WaterPatch.AQUIFER_FLOOR) != 0) return "free, at least as high as a flooded cave";
        return "free";
    }

    private static String stepText(double seconds) {
        return seconds >= 1e9 ? "∞ (quiet)" : f("%.3g", seconds);
    }

    /** The cost and size of every engine, the heat budget and the world service. */
    public List<String> engines() {
        List<String> lines = new ArrayList<>();
        lines.add("engine    last µs   mean µs  active cells  quiet cells    lag s  skipped s  awaiting");
        for (int i = 0; i < engines.engines().size(); i++) {
            EngineStats s = engines.stats(i);
            lines.add(f("%-8s %8.1f  %8.1f  %12d  %11d  %7.0f  %9.0f  %8d", engines.engines().get(i).id(), s.lastNanos() / 1e3,
                    s.avgNanos() / 1e3, s.activeCells(), s.sleepingCells(), s.lagS(), s.skippedS(), s.cellsAwaitingLoad()));
        }
        lines.add(f("heat: %d sections (%d active), %d steps, %d caught up, %d allocated, %d freed", heat.sectionCount(),
                heat.sectionsActive(), heat.steps(), heat.caughtUp(), heat.allocated(), heat.freed()));
        lines.addAll(heatBudget());
        lines.addAll(waterBudget());
        lines.addAll(gasBudget());
        lines.add(f("caves: %d sections asked for, %d seen, %d flooded columns, %d lava pockets", caves.asked, caves.observed, caves.flooded,
                caves.lavaPockets().size()));
        lines.add(f("world service: %d sections read (%.1f µs each), %d surfaces, %d chunks queued, %d waiting for a load",
                service.sectionsRead, service.sectionsRead == 0 ? 0.0 : service.readNanos / 1e3 / service.sectionsRead,
                service.surfacesRead, service.pending(), service.waiting()));
        lines.add(f("block writer: %d per tick (peak %d queued), %d waiting; written lava %d, magma %d, feature %d, alter %d; refused %d, %d, %d, %d",
                writes.limit(), writes.peakPerTick, writes.pending(), writes.written(BlockWriter.LAVA), writes.written(BlockWriter.MAGMA),
                writes.written(BlockWriter.FEATURE), writes.written(BlockWriter.ALTER), writes.refused(BlockWriter.LAVA),
                writes.refused(BlockWriter.MAGMA), writes.refused(BlockWriter.FEATURE), writes.refused(BlockWriter.ALTER)));
        return lines;
    }

    /** Where the groundwater of the patches in memory came from and went. */
    public List<String> waterBudget() {
        WaterBudget b = water.totalBudget();
        double[] balance = water.balanceKg();
        List<String> lines = new ArrayList<>();
        lines.add(f("water budget (kg, %d patches, %d steps): stores %.6g, booked %.6g, difference %.2g", water.patchCount(), water.steps(),
                balance[0], balance[1], balance[0] - balance[1]));
        lines.add(f("  in: rain %.4g, held levels %.4g, unseen ground %.4g, other patches %.4g, seated %.4g", b.rainKg, b.fixedKg, b.edgeKg, b.faceKg,
                b.seatedKg));
        lines.add(f("  out: boiled %.4g, conduits %.4g, springs %.4g, pools %.4g; steam condensed on the way up %.4g", b.boiledKg, b.conduitKg,
                b.springKg, b.poolsKg, water.hydrothermal == null ? 0.0 : water.hydrothermal.condensedKg));
        return lines;
    }

    /** Where the gas came from and went, species by species. */
    public List<String> gasBudget() {
        GasBudget b = gas.totalBudget();
        List<String> lines = new ArrayList<>();
        lines.add(f("gas budget (kg, %d patches, %d layer steps): sulfur left in the ground %.4g", gas.patchCount(), gas.steps(), b.depositedSulfurKg));
        for (GasSpecies species : GasSpecies.values()) {
            int i = species.ordinal();
            double held = gas.heldKg(species), expected = b.expectedHeldKg(species);
            lines.add(f("  %-3s in: underground %.4g, surface %.4g, converted %.4g; out: scrubbed %.4g, to the air %.4g; holds %.4g, difference %.2g",
                    species, b.injectedSubsurfaceKg[i], b.injectedSurfaceKg[i], b.convertedKg[i], b.scrubbedKg[i], b.ventilatedKg[i], held,
                    held - expected));
        }
        return lines;
    }

    /** Where the heat field's energy came from and went. */
    public List<String> heatBudget() {
        HeatBudget b = heat.budget;
        double held = heat.energyJ(), expected = b.expectedJ();
        List<String> lines = new ArrayList<>();
        lines.add(f("heat budget (J above background): holds %.4g, booked %.4g, difference %.2g", held, expected, held - expected));
        lines.add(f("  in: sources %.4g, surface %.4g, deep melt %.4g, material corrections %.4g", b.sourceJ, b.surfaceJ,
                b.sourceConductedJ, b.materialJ));
        lines.add(f("  out: air and water %.4g, steam %.4g, magma taken out %.4g, deep crust %.4g, freed %.4g, catch-up %.4g, float rounding %.3g; rejected %.4g",
                b.lostToAirJ, b.steamJ, b.takenJ, b.deepJ, b.relaxedJ, b.catchUpJ, b.roundedJ, b.rejectedJ));
        return lines;
    }
}
