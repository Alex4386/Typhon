package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.field.Fields;
import me.alex4386.typhon.core.heat.HeatBudget;
import me.alex4386.typhon.core.heat.HeatField;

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
    private final FieldSample sample = new FieldSample();

    public Diagnostics(Fields fields, EngineSet engines, HeatField heat, WorldService service) {
        this.fields = fields;
        this.engines = engines;
        this.heat = heat;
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
        return lines;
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
        lines.add(f("world service: %d sections read (%.1f µs each), %d surfaces, %d chunks queued, %d waiting for a load",
                service.sectionsRead, service.sectionsRead == 0 ? 0.0 : service.readNanos / 1e3 / service.sectionsRead,
                service.surfacesRead, service.pending(), service.waiting()));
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
        lines.add(f("  out: air and water %.4g, deep crust %.4g, freed %.4g, catch-up %.4g, float rounding %.3g; rejected %.4g",
                b.lostToAirJ, b.deepJ, b.relaxedJ, b.catchUpJ, b.roundedJ, b.rejectedJ));
        return lines;
    }
}
