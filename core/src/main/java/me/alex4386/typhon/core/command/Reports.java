package me.alex4386.typhon.core.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.Dike;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.plumbing.GuidedFeed;
import me.alex4386.typhon.core.plumbing.MagmaBudget;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.plumbing.Sill;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the info and plumbing commands print, as lines and as data. Called under the world's lock.
 */
public final class Reports {
    private Reports() {}

    static String f(String format, Object... args) {
        return String.format(Locale.ROOT, format, args);
    }

    static String low(Enum<?> e) {
        return e == null ? "none" : e.name().toLowerCase(Locale.ROOT);
    }

    static JsonObject magma(Magma m) {
        JsonObject o = new JsonObject();
        o.addProperty("silicaWt", m.silicaWt());
        o.addProperty("temperatureC", m.temperatureC());
        o.addProperty("waterWt", m.waterWt());
        o.addProperty("co2Wt", m.co2Wt());
        o.addProperty("sulfurWt", m.sulfurWt());
        o.addProperty("crystalFraction", m.crystalFraction());
        return o;
    }

    static String magmaText(Magma m) {
        return f("%.1f wt%% SiO2, %.0f C, %.0f %% crystals, %.2f wt%% H2O, %.2f CO2, %.2f S", m.silicaWt(), m.temperatureC(),
                m.crystalFraction() * 100, m.waterWt(), m.co2Wt(), m.sulfurWt());
    }

    static double finite(double d) {
        return Double.isFinite(d) ? d : -1;
    }

    /** The status line of a volcano: mode, paused, alert, erupting vents. */
    static String status(WorldVolcano v) {
        Plumbing p = v.plumbing;
        List<String> erupting = new ArrayList<>();
        for (ConduitState c : p.conduits()) if (c.system.erupting) erupting.add(c.vent);
        String held = p.dikesHeld() && !p.mode().selfErupting() ? ", no self-eruption (" + low(p.mode()) + ")" : p.holdDikes ? ", dikes held" : "";
        return f("%s - %s%s, %s, %s%s", v.name(), low(p.mode()), v.record.enabled ? "" : " (paused)", low(p.alert()),
                erupting.isEmpty() ? "not erupting" : "erupting at " + String.join(", ", erupting), held);
    }

    // ---- /volcano <v> ----

    static Reply volcanoInfo(WorldVolcano v, Sender sender) {
        Plumbing p = v.plumbing;
        GeoScale scale = v.scale();
        Reply.Builder b = Reply.of().line(status(v));
        b.line("At %d %d %d in %s; %d vent(s), %d reservoir(s), %d molten dike(s), %d sill(s)", v.record.ventX, v.record.ventY, v.record.ventZ,
                v.world.name(), v.vents().size(), p.reservoirs().size(), p.dikes().size(), p.sills().size());
        for (ConduitState c : p.conduits()) b.line("  " + conduitLine(v, c));
        Plumbing.SprintStatus sprint = p.sprintStatus();
        if (sprint != null) b.line("Sprint: %.0f of %.0f years%s", sprint.doneYears(), sprint.targetYears(), sprint.through() ? " (through eruptions)" : "");
        for (String hold : p.holds()) b.line("Hold: " + hold);
        if (!p.agedEruptions().isEmpty()) b.line("%d eruption(s) recorded in sprints", p.agedEruptions().size());
        b.line("Supply %.3g m3/s of %s; age %.0f years", p.siteSupplyM3PerS(), magmaText(p.site().supply), p.ageS / Plumbing.YEAR_S);
        b.line("Scale %.2f m/block (%.2f below Y %d), %.2f s/tick", scale.metresPerBlock(), scale.undergroundMetresPerBlock(), scale.datumY(),
                v.settings.get(Settings.SCALE_TIME));
        b.put("volcano", volcanoJson(v));
        return b.build();
    }

    /** One volcano as data: what {@code /typhon list} and remote clients get. */
    public static JsonObject volcanoJson(WorldVolcano v) {
        Plumbing p = v.plumbing;
        JsonObject o = new JsonObject();
        o.addProperty("name", v.name());
        o.addProperty("world", v.world.name());
        o.addProperty("mode", low(p.mode()));
        o.addProperty("paused", !v.record.enabled);
        o.addProperty("alert", p.alert().name());
        boolean erupting = false;
        for (ConduitState c : p.conduits()) erupting |= c.system.erupting;
        o.addProperty("erupting", erupting);
        JsonObject at = new JsonObject();
        at.addProperty("x", v.record.ventX);
        at.addProperty("y", v.record.ventY);
        at.addProperty("z", v.record.ventZ);
        o.add("location", at);
        o.addProperty("mainVent", v.record.ventName);
        JsonArray vents = new JsonArray();
        for (WorldVolcano.Vent vent : v.vents()) vents.add(vent.name());
        o.add("vents", vents);
        o.addProperty("supplyM3PerS", p.siteSupplyM3PerS());
        o.add("supply", magma(p.site().supply));
        o.addProperty("ageYears", p.ageS / Plumbing.YEAR_S);
        o.addProperty("reservoirs", p.reservoirs().size());
        o.addProperty("dikes", p.dikes().size());
        o.addProperty("sills", p.sills().size());
        JsonArray holds = new JsonArray();
        p.holds().forEach(holds::add);
        o.add("holds", holds);
        o.addProperty("agedEruptions", p.agedEruptions().size());
        o.add("unrest", unrestJson(p));
        o.addProperty("datumY", v.scale().datumY());
        return o;
    }

    static JsonObject unrestJson(Plumbing p) {
        Unrest u = p.unrest();
        JsonObject o = new JsonObject();
        o.addProperty("quakesPerDay", u.quakesPerDay());
        o.addProperty("meanQuakesPerDay", u.meanQuakesPerDay());
        o.addProperty("tremorW", u.tremorPowerW());
        o.addProperty("upliftM", u.upliftM());
        o.addProperty("gasKgPerS", u.gasFluxKgPerS());
        o.addProperty("alert", p.alert().name());
        return o;
    }

    static String conduitLine(WorldVolcano v, ConduitState c) {
        String feed = c.feed() instanceof GuidedFeed ? "a solved feed" : c.feedId == ConduitState.SOURCE ? "the deep source" : "reservoir #" + c.feedId;
        if (c.manual != null) feed += f(" (manual: held at %.1f MPa, %.3g m3/s in from below and out, until stop)", c.manual.overpressurePa() / 1e6,
                c.manual.fluxNowM3PerS());
        EruptionClassifier.Style seen = c.system.erupting ? c.system.classifier.style() : null;
        String style = c.guidedStyle != null ? "asked " + low(c.guidedStyle) + ", observed " + low(seen) : "observed " + low(seen);
        String target = c.guidedStyle == null || c.guidedTargetS != c.guidedTargetS ? ""
                : Double.isInfinite(c.guidedTargetS) ? (c.repeats() ? ", repeating" : ", until stopped")
                : c.guidedTargetS > c.system.eruptionElapsedS
                ? ", " + low(c.guidedStyle) + " for about " + Durations.text(c.guidedTargetS - c.system.eruptionElapsedS) + " more"
                // the time asked counts the style only; the decline wanes on after it until physics ends the eruption
                : ", " + low(c.guidedStyle) + " time over" + (c.system.erupting ? ", waning until physics ends it" : "");
        return f("vent %s: %s on %s, %s%s; erupted %.3g m3 in %s", c.vent, c.system.erupting ? "erupting" : "open", feed, style, target,
                c.system.eruptedM3, Durations.text(c.system.eruptionElapsedS));
    }

    // ---- /volcano <v> forecast ----

    /** What the volcano is expected to do ({@link Forecast}): lines, and the same figures as data. */
    static Reply forecast(WorldVolcano v, String vent) {
        Plumbing p = v.plumbing;
        Forecast fc = Forecast.of(p, vent);
        var flank = v.world.products.flank();
        if (flank != null) fc = fc.withFlanks(flank.flanks(v.uid()));
        Reply.Builder b = Reply.of().line("Forecast of %s: an estimate of the reduced model, not what will happen. Every figure is a range.", v.name());
        JsonObject o = new JsonObject();
        o.addProperty("estimate", true);
        o.addProperty("volumeFactor", Plumbing.COARSE_VOLUME_FACTOR);
        JsonArray erupting = new JsonArray();
        for (Forecast.Erupting e : fc.erupting()) {
            b.line("Vent %s is erupting. Time left: %s; volume left: %s.", e.vent(), Forecast.span(e.remainingS()), volumes(e.remainingM3()));
            List<String> phases = new ArrayList<>();
            for (Forecast.Phase ph : e.phases()) phases.add(low(ph.style()) + (ph.fromS() > 0 ? " from " + Durations.text(ph.fromS()) : ""));
            if (!phases.isEmpty()) b.line("  Phases: %s.", String.join(", then ", phases));
            b.line("  Highest column: %s. Lava: %s.%s", metres(e.columnM()), lavaText(e.lavaLengthM()), currentsText(e.pdcReachM()));
            b.line("  It ends by %s.", e.ends());
            JsonObject j = new JsonObject();
            j.addProperty("vent", e.vent());
            j.add("remainingS", range(e.remainingS()));
            j.add("remainingM3", range(e.remainingM3()));
            JsonArray ph = new JsonArray();
            for (Forecast.Phase x : e.phases()) {
                JsonObject q = new JsonObject();
                q.addProperty("style", low(x.style()));
                q.addProperty("fromS", x.fromS());
                ph.add(q);
            }
            j.add("phases", ph);
            j.add("columnM", range(e.columnM()));
            j.add("lavaLengthM", range(e.lavaLengthM()));
            j.add("pdcReachM", range(e.pdcReachM()));
            j.addProperty("ends", e.ends());
            erupting.add(j);
        }
        o.add("erupting", erupting);
        Forecast.Next n = fc.next();
        if (n != null) {
            b.line("Next eruption in %s, at %s.", Forecast.span(n.inS()), n.where());
            if (n.ruptureS() == n.ruptureS()) b.line("  The next dike leaves a body in about %s.", Durations.text(n.ruptureS()));
            b.line("  Style %s, %s, column %s, lava %s.%s", low(n.style()), volumes(n.volumeM3()), metres(n.columnM()), lavaText(n.lavaLengthM()),
                    currentsText(n.pdcReachM()));
            JsonObject j = new JsonObject();
            j.add("inS", range(n.inS()));
            j.addProperty("ruptureS", finite(n.ruptureS()));
            j.add("volumeM3", range(n.volumeM3()));
            j.addProperty("style", low(n.style()));
            j.add("columnM", range(n.columnM()));
            j.add("lavaLengthM", range(n.lavaLengthM()));
            j.add("pdcReachM", range(n.pdcReachM()));
            j.addProperty("x", n.x());
            j.addProperty("z", n.z());
            j.addProperty("flank", n.flank());
            j.addProperty("where", n.where());
            o.add("next", j);
        }
        if (fc.why() == Forecast.Why.COMPUTING) {
            // the model runs over the volcano's steps, not in the command
            b.line("The next eruption is being worked out: the model has looked %.0f of %.0f years ahead. Ask again in a moment.",
                    fc.computedYears(), Forecast.HORIZON_YEARS);
            o.addProperty("computingYears", fc.computedYears());
        } else if (fc.why() != null) {
            b.line("No eruption expected: %s.", Forecast.reason(fc.why()));
            o.addProperty("noEruption", fc.why().name().toLowerCase(Locale.ROOT));
        }
        JsonArray zones = new JsonArray();
        if (fc.zones().isEmpty()) b.line("Stress: no cells of the rock are tracked yet.");
        for (Forecast.Zone z : fc.zones()) {
            b.line("Stress: %s, %.0f m deep, %.2f of strength (%d cells).", z.place(), z.depthM(), z.ratio(), z.cells());
            JsonObject j = new JsonObject();
            j.addProperty("place", z.place());
            j.addProperty("depthM", z.depthM());
            j.addProperty("ratio", finite(z.ratio()));
            j.addProperty("cells", z.cells());
            zones.add(j);
        }
        o.add("stressedZones", zones);
        JsonArray flanks = new JsonArray();
        for (Forecast.Flank fl : fc.flanks()) {
            b.line("Flank: %s, F %.2f, %.2g km3 above its least stable surface%s.", fl.place(), fl.factorOfSafety(), fl.volumeM3() / 1e9,
                    fl.factorOfSafety() < 1 ? ", failing" : "");
            JsonObject j = new JsonObject();
            j.addProperty("place", fl.place());
            j.addProperty("factorOfSafety", finite(fl.factorOfSafety()));
            j.addProperty("volumeM3", finite(fl.volumeM3()));
            j.addProperty("areaM2", finite(fl.areaM2()));
            flanks.add(j);
        }
        o.add("flanks", flanks);
        return b.put("forecast", o).build();
    }

    private static JsonObject range(Forecast.Range r) {
        JsonObject o = new JsonObject();
        o.addProperty("low", finite(r.low()));
        o.addProperty("mid", finite(r.mid()));
        o.addProperty("high", finite(r.high()));
        return o;
    }

    private static String volumes(Forecast.Range r) {
        return r.mid() == r.mid() ? f("%.2g to %.2g m3", r.low(), r.high()) : "not bounded";
    }

    private static String metres(Forecast.Range r) {
        return r.mid() > 0 ? f("%.2g to %.2g m", r.low(), r.high()) : "none";
    }

    private static String lavaText(Forecast.Range r) {
        if (!(r.mid() == r.mid())) return "none, or not cooling-limited";
        return r.mid() > 0 ? f("runs %.2g to %.2g m before it cools to a stop", r.low(), r.high()) : "piles up at the vent (flat ground)";
    }

    /** " Density currents from its collapse run 1.2 to 3.4 km from the vent (energy line)." where a collapse is forecast, else "". */
    private static String currentsText(Forecast.Range r) {
        if (!(r.mid() == r.mid())) return "";
        return f(" Density currents from its collapse run %s to %s from the vent (energy line).", Forecast.distance(r.low()),
                Forecast.distance(r.high()));
    }

    // ---- /volcano <v> vent <vent> ----

    static Reply ventInfo(WorldVolcano v, WorldVolcano.Vent vent, Sender sender) {
        Plumbing p = v.plumbing;
        ConduitState c = p.conduit(vent.name());
        Reply.Builder b = Reply.of().line("Vent %s of %s%s: %s at %d %d %d", vent.name(), v.name(), vent.main() ? " (main)" : "",
                vent.shape(), vent.x(), vent.y(), vent.z());
        b.line("Alert %s; %s", low(p.alert()), c == null ? "no conduit" : conduitLine(v, c));
        String genesis = genesis(v, vent);
        b.line("Genesis: " + genesis);
        LavaField lava = v.lava(vent.name());
        if (lava != null) {
            LavaField.Stats s = lava.stats();
            b.line("Lava: %.0f m3 molten in %d columns (%d moving), %.0f m3 frozen, reached %.0f m", s.fieldM3(), s.cells(), s.activeCells(),
                    s.solidifiedM3(), s.lengthM());
            LavaField.Pile pile = lava.pile(vent.x(), vent.z());
            if (pile.heightM() > 0)
                b.line("Over the vent: lava %.1f m thick, %.0f m3 in a pile reaching %.0f m out", pile.heightM(), pile.volumeM3(), pile.radiusM());
        }
        me.alex4386.typhon.core.products.BombField bombs = v.world.products.bombs();
        double reach = bombs == null ? 0 : bombs.reachM(v.uid(), vent.name());
        if (reach > 0) b.line("Bombs land up to %.0f m (%.0f blocks) from the vent", reach, v.scale().metresToBlocks(reach));
        int[] summit = summit(v, vent);
        if (summit != null) {
            String from = "";
            if (sender.placed() && v.world.name().equals(sender.world())) {
                double dx = summit[0] + 0.5 - sender.x(), dz = summit[2] + 0.5 - sender.z();
                from = f(", %.0f blocks %s of you", Math.hypot(dx, dz), compass(dx, dz));
            }
            b.line("Summit: %d %d %d%s", summit[0], summit[1], summit[2], from);
        }
        b.line("Manual start holds %s; own magma (intrusions, guided without a reservoir): %s", v.ventFlux(vent.name()) > 0
                ? f("%.3g m3/s", v.ventFlux(vent.name())) : "the conduit's own flux", magmaText(v.ventMagma(vent.name())));
        if (v.ventStyle(vent.name()) != null) b.line("Guided style asked for by default: " + low(v.ventStyle(vent.name())));
        b.put("vent", ventJson(v, vent));
        return b.build();
    }

    /** Polygenetic while a reservoir is connected under the vent; monogenetic when a dike fed it straight from the source. */
    static String genesis(WorldVolcano v, WorldVolcano.Vent vent) {
        ConduitState c = v.plumbing.conduit(vent.name());
        Reservoir under = reservoirUnder(v, vent);
        if (under != null) return "polygenetic: reservoir #" + under.id + " lies under it, so its conduit can reopen";
        if (c != null && c.feedId == ConduitState.SOURCE)
            return "monogenetic: fed by a dike straight from the deep source; once it freezes the next pulse breaks out elsewhere";
        return "monogenetic: no reservoir lies under it";
    }

    /** Whether a vent can erupt again: a reservoir lies under it. Derived, never stored. */
    public static boolean polygenetic(WorldVolcano v, WorldVolcano.Vent vent) {
        return reservoirUnder(v, vent) != null;
    }

    private static Reservoir reservoirUnder(WorldVolcano v, WorldVolcano.Vent vent) {
        return v.reservoirUnder(vent);
    }

    static JsonObject ventJson(WorldVolcano v, WorldVolcano.Vent vent) {
        Plumbing p = v.plumbing;
        ConduitState c = p.conduit(vent.name());
        JsonObject o = new JsonObject();
        o.addProperty("name", vent.name());
        o.addProperty("main", vent.main());
        o.addProperty("shape", vent.shape());
        o.addProperty("origin", vent.origin());
        JsonObject at = new JsonObject();
        at.addProperty("x", vent.x());
        at.addProperty("y", vent.y());
        at.addProperty("z", vent.z());
        o.add("location", at);
        o.addProperty("alert", p.alert().name());
        o.addProperty("erupting", c != null && c.system.erupting);
        o.addProperty("style", c != null && c.guidedStyle != null ? c.guidedStyle.name() : null);
        EruptionClassifier.Style seen = c != null && c.system.erupting ? c.system.classifier.style() : null;
        o.addProperty("classifiedStyle", seen == null ? null : seen.name());
        o.addProperty("genesis", genesis(v, vent));
        JsonObject geometry = new JsonObject();
        int[] summit = summit(v, vent);
        geometry.addProperty("summitY", summit == null ? vent.y() : summit[1]);
        geometry.addProperty("baseY", vent.y());
        geometry.addProperty("lowestCoreY", vent.y());
        geometry.addProperty("averageVentHeight", vent.y());
        geometry.addProperty("craterRadius", c == null ? 0 : v.scale().metresToBlocks(c.radiusM));
        // the caldera whose floor the vent stands on (products P21.3): its ring at the ground
        me.alex4386.typhon.core.plumbing.Caldera caldera = p.calderaAt(vent.x(), vent.z(), null);
        geometry.addProperty("calderaRadius", caldera == null ? -1 : v.scale().metresToBlocks(caldera.surfaceRadiusM()));
        geometry.addProperty("caldera", caldera != null);
        o.add("geometry", geometry);
        JsonObject lava = new JsonObject();
        LavaField field = v.lava(vent.name());
        LavaField.Stats s = field == null ? null : field.stats();
        lava.addProperty("flowing", s != null && s.activeCells() > 0);
        lava.addProperty("currentFlowLength", s == null ? 0 : v.scale().metresToBlocks(s.lengthM()));
        lava.addProperty("longestFlowLength", s == null ? 0 : v.scale().metresToBlocks(s.lengthM()));
        lava.addProperty("moltenM3", s == null ? 0 : s.fieldM3());
        lava.addProperty("frozenM3", s == null ? 0 : s.solidifiedM3());
        // the observed dome: the molten pile over the vent (products P16e)
        LavaField.Pile pile = field == null ? LavaField.Pile.NONE : field.pile(vent.x(), vent.z());
        lava.addProperty("pileHeightM", pile.heightM());
        lava.addProperty("pileRadiusM", pile.radiusM());
        lava.addProperty("pileVolumeM3", pile.volumeM3());
        o.add("lava", lava);
        Magma m = c != null && c.feed() != null && c.feed().magma() != null ? c.feed().magma() : v.ventMagma(vent.name());
        JsonObject magma = magma(m);
        o.add("magma", magma);
        if (c != null) o.add("conduit", conduitJson(c));
        return o;
    }

    /** The highest observed floor within a few crater radii of a vent, or null where nothing is observed. */
    static int[] summit(WorldVolcano v, WorldVolcano.Vent vent) {
        int best = Integer.MIN_VALUE, bx = 0, bz = 0, r = 32;
        for (int dx = -r; dx <= r; dx += 2) {
            for (int dz = -r; dz <= r; dz += 2) {
                if (dx * dx + dz * dz > r * r) continue;
                int x = vent.x() + dx, z = vent.z() + dz;
                if (!v.world.reads.cached(x, z)) continue;
                int y = v.world.reads.floorY(x, z, vent.y());
                if (y > best) {
                    best = y;
                    bx = x;
                    bz = z;
                }
            }
        }
        return best == Integer.MIN_VALUE ? null : new int[] {bx, best, bz};
    }

    static String compass(double dx, double dz) {
        String[] names = {"south", "south-west", "west", "north-west", "north", "north-east", "east", "south-east"};
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        return names[(int) Math.floorMod(Math.round(yaw / 45), 8)];
    }

    static JsonObject conduitJson(ConduitState c) {
        JsonObject o = new JsonObject();
        o.addProperty("vent", c.vent);
        o.addProperty("feed", c.feedId);
        o.addProperty("lengthM", c.lengthM);
        o.addProperty("radiusM", c.radiusM);
        o.addProperty("openness", c.openness());
        o.addProperty("erupting", c.system.erupting);
        o.addProperty("held", c.held);
        o.addProperty("ascentMPerS", c.lastOutput.ascentSpeedMPerS);
        o.addProperty("fluxM3PerS", c.lastOutput.drainM3PerS);
        o.addProperty("neededFluxM3PerS", c.sustainingFluxM3PerS());
        o.addProperty("overpressurePa", c.feed() == null ? 0 : c.feed().overpressurePa());
        o.addProperty("eruptedM3", c.system.eruptedM3);
        o.addProperty("elapsedS", c.system.eruptionElapsedS);
        o.addProperty("waterMagmaRatio", c.lastOutput.waterMagmaRatio);
        o.addProperty("guidedTargetS", finite(c.guidedTargetS));
        return o;
    }

    // ---- /volcano <v> plumbing ----

    static Reply plumbing(WorldVolcano v) {
        Plumbing p = v.plumbing;
        Reply.Builder b = Reply.of().line(status(v));
        double repose = p.reposeEstimateS();
        b.line("Supply    %.3g m3/s delivered (site %.3g m3/s, pace x%s); source at %.1f / %.1f MPa, repose %s%s", p.supplyRateM3PerS(),
                p.siteSupplyM3PerS(), ConfigNode.fmt(v.settings.get(Settings.SPEED_PLUMBING)), p.source().overpressurePa() / 1e6,
                p.sourceLimitPa() / 1e6, Durations.text(repose), p.sourceBlocked() ? " (at its limit with dikes held: supply stopped)" : "");
        for (Reservoir r : p.reservoirs()) b.line("Reservoir #%d  %s", r.id, reservoirLine(v, r));
        int propagating = 0;
        for (Dike d : p.dikes()) if (d.state == Dike.State.PROPAGATING) propagating++;
        b.line("Dikes     %d molten (%d propagating), %d sill(s), %d cap hits", p.dikes().size(), propagating, p.sills().size(), p.dikeCapHits);
        if (p.conduits().isEmpty()) b.line("Conduit   none open");
        for (ConduitState c : p.conduits()) b.line("Conduit   " + conduitLine(v, c));
        Unrest u = p.unrest();
        b.line("Unrest    %.1f quakes/day, uplift %.3g m, gas %.3g kg/s", u.quakesPerDay(), u.upliftM(), u.gasFluxKgPerS());
        JsonObject o = volcanoJson(v);
        o.addProperty("supplyDeliveredM3PerS", p.supplyRateM3PerS());
        o.addProperty("reposeS", finite(repose));
        o.addProperty("sourceOverpressurePa", p.source().overpressurePa());
        o.addProperty("sourceLimitPa", p.sourceLimitPa());
        o.addProperty("sourceBlocked", p.sourceBlocked());
        JsonArray rs = new JsonArray();
        for (Reservoir r : p.reservoirs()) rs.add(reservoirJson(v, r));
        o.add("reservoirList", rs);
        JsonArray cs = new JsonArray();
        for (ConduitState c : p.conduits()) cs.add(conduitJson(c));
        o.add("conduits", cs);
        return b.put("plumbing", o).build();
    }

    static String reservoirLine(WorldVolcano v, Reservoir r) {
        double surface = v.scale().elevationM(v.record.ventY + 1);
        return f("%.2f km deep, %.3g km3, %.1f / %.1f MPa, %.1f wt%% SiO2, %.0f C, %.0f %% crystals%s", (surface - r.topM) / 1000, r.volumeM3 / 1e9,
                r.overpressurePa() / 1e6, r.ruptureLimitPa / 1e6, r.magma.silicaWt(), r.magma.temperatureC(), r.magma.crystalFraction() * 100,
                r.heldSupplyM3PerS > 0 ? f(", held recharge %.3g m3/s", r.heldSupplyM3PerS) : "");
    }

    static JsonObject reservoirJson(WorldVolcano v, Reservoir r) {
        JsonObject o = new JsonObject();
        o.addProperty("id", r.id);
        o.addProperty("cells", r.cells());
        o.addProperty("volumeM3", r.volumeM3);
        o.addProperty("topM", r.topM);
        o.addProperty("bottomM", r.bottomM);
        o.addProperty("depthM", v.scale().elevationM(v.record.ventY + 1) - r.topM);
        o.addProperty("overpressurePa", r.overpressurePa());
        o.addProperty("ruptureLimitPa", r.ruptureLimitPa);
        o.addProperty("convecting", r.convecting);
        o.add("magma", magma(r.magma));
        o.addProperty("heldSupplyM3PerS", r.heldSupplyM3PerS);
        return o;
    }

    static Reply chamber(WorldVolcano v, Integer id) throws CommandException {
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        for (Reservoir r : v.plumbing.reservoirs()) {
            if (id != null && r.id != id) continue;
            double pressure = r.lithostaticPa + r.overpressurePa();
            double gas = r.magma.density() * r.magma.gasVolumePerKg(Math.max(1e5, pressure));
            b.line("Reservoir #%d: %s", r.id, reservoirLine(v, r));
            b.line("  %d cells, centre at %.0f %.0f, %s, H2O %.2f CO2 %.2f S %.2f wt%%, gas %.2f vol%%", r.cells(), r.centreX, r.centreZ,
                    r.convecting ? "convecting" : "not convecting", r.magma.waterWt(), r.magma.co2Wt(), r.magma.sulfurWt(), 100 * gas / (1 + gas));
            list.add(reservoirJson(v, r));
        }
        if (list.isEmpty()) {
            if (id != null) throw new CommandException(v.name() + " has no reservoir #" + id);
            b.line("No reservoir yet. Use \"/volcano " + v.name() + " sprint <years>\" to run its history ahead, or wait.");
        }
        return b.put("reservoirs", list).build();
    }

    static Reply dikes(WorldVolcano v) {
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        double surface = v.scale().elevationM(v.record.ventY + 1);
        for (Dike d : v.plumbing.dikes()) {
            String from = d.feed == 0 ? "the deep source" : d.feed > 0 ? "reservoir #" + d.feed : "your intrusion";
            b.line("#%d %s tip %.0f m deep, opening %.2f m, %.3g m/s, from %s%s", d.id, d.state, surface - d.tipM, d.openingM, d.speedMPerS, from,
                    d.arrest == Dike.Arrest.NONE ? "" : ", arrest " + d.arrest);
            JsonObject o = new JsonObject();
            o.addProperty("id", d.id);
            o.addProperty("state", d.state.name());
            o.addProperty("arrest", d.arrest.name());
            o.addProperty("tipDepthM", surface - d.tipM);
            o.addProperty("openingM", d.openingM);
            o.addProperty("speedMPerS", d.speedMPerS);
            o.addProperty("feed", d.feed);
            o.addProperty("volumeM3", d.volumeM3);
            list.add(o);
        }
        for (Sill s : v.plumbing.sills()) {
            b.line("sill #%d %.0f m deep, radius %.0f m, %.2f m thick", s.id, s.depthM, s.radiusM, s.thicknessM());
            JsonObject o = new JsonObject();
            o.addProperty("sill", s.id);
            o.addProperty("depthM", s.depthM);
            o.addProperty("radiusM", s.radiusM);
            o.addProperty("thicknessM", s.thicknessM());
            list.add(o);
        }
        if (list.isEmpty()) b.line("No molten dike or sill.");
        b.line("Cap hits (the coldest waiting dike made cells to free a place): %d", v.plumbing.dikeCapHits);
        return b.put("dikes", list).build();
    }

    static Reply conduits(WorldVolcano v) {
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        for (ConduitState c : v.plumbing.conduits()) {
            b.line(conduitLine(v, c));
            b.line("  length %.0f m, radius %.2f m, openness %.2f, ascent %.3g m/s; flux %.3g m3/s, needs %.3g m3/s to stay open%s", c.lengthM,
                    c.radiusM, c.openness(), c.lastOutput.ascentSpeedMPerS, c.lastOutput.drainM3PerS, c.sustainingFluxM3PerS(),
                    c.lastOutput.wetKgPerS > 0 ? f("; groundwater %.3g kg/s", c.lastOutput.wetKgPerS) : "");
            list.add(conduitJson(c));
        }
        if (list.isEmpty()) b.line("No conduit is open.");
        return b.put("conduits", list).build();
    }

    static Reply gas(WorldVolcano v) {
        MagmaBudget budget = v.plumbing.budget();
        Reply.Builder b = Reply.of();
        VentOutput sum = new VentOutput();
        for (ConduitState c : v.plumbing.conduits()) sum.add(c.lastOutput, 1);
        b.line("At the vents now: H2O %.3g, CO2 %.3g, SO2 %.3g, H2S %.3g, HCl %.3g, HF %.3g kg/s", sum.h2oKgPerS, sum.co2KgPerS, sum.so2KgPerS,
                sum.h2sKgPerS, sum.hclKgPerS, sum.hfKgPerS);
        b.line("Left the bodies so far: H2O %.4g, CO2 %.4g, S %.4g kg", budget.get(MagmaBudget.OUTGASSED, MagmaBudget.H2O),
                budget.get(MagmaBudget.OUTGASSED, MagmaBudget.CO2), budget.get(MagmaBudget.OUTGASSED, MagmaBudget.SULFUR));
        b.line("Surface flux (unrest): %.3g kg/s", v.plumbing.unrest().gasFluxKgPerS());
        JsonObject o = new JsonObject();
        o.addProperty("h2oKgPerS", sum.h2oKgPerS);
        o.addProperty("co2KgPerS", sum.co2KgPerS);
        o.addProperty("so2KgPerS", sum.so2KgPerS);
        o.addProperty("h2sKgPerS", sum.h2sKgPerS);
        o.addProperty("hclKgPerS", sum.hclKgPerS);
        o.addProperty("hfKgPerS", sum.hfKgPerS);
        o.addProperty("outgassedH2oKg", budget.get(MagmaBudget.OUTGASSED, MagmaBudget.H2O));
        o.addProperty("outgassedCo2Kg", budget.get(MagmaBudget.OUTGASSED, MagmaBudget.CO2));
        o.addProperty("outgassedSulfurKg", budget.get(MagmaBudget.OUTGASSED, MagmaBudget.SULFUR));
        return b.put("gas", o).build();
    }

    static Reply unrest(WorldVolcano v) {
        Plumbing p = v.plumbing;
        Unrest u = p.unrest();
        return Reply.of().line("%s: %.1f quakes/day (year mean %.2f), tremor %.3g W, uplift %.3g m, gas %.3g kg/s; alert %s", v.name(),
                u.quakesPerDay(), u.meanQuakesPerDay(), u.tremorPowerW(), u.upliftM(), u.gasFluxKgPerS(), low(p.alert())).put("unrest", unrestJson(p)).build();
    }

    /** The magma books of a volcano. */
    static Reply magmaBudget(WorldVolcano v) {
        MagmaBudget budget = v.plumbing.budget();
        Reply.Builder b = Reply.of().line("magma budget of %s (m3 dense rock; J from 0 C):", v.name());
        JsonObject o = new JsonObject();
        for (int e = 0; e < MagmaBudget.ENTRIES; e++) {
            b.line("  %-12s %.6g m3, %.4g kg, %.4g J", MagmaBudget.NAMES[e], budget.get(e, MagmaBudget.VOLUME), budget.get(e, MagmaBudget.MASS),
                    budget.get(e, MagmaBudget.ENTHALPY));
            o.addProperty(MagmaBudget.NAMES[e] + "M3", budget.get(e, MagmaBudget.VOLUME));
        }
        double held = v.plumbing.heldM3(), expected = budget.expected(MagmaBudget.VOLUME);
        b.line("  holds %.6g m3, books say %.6g m3, difference %.3g", held, expected, held - expected);
        o.addProperty("heldM3", held);
        o.addProperty("expectedM3", expected);
        return b.put("budget", o).build();
    }

    /** Everything of a volcano's plumbing as JSON: what {@code debug dump} writes. */
    static JsonObject dump(WorldVolcano v) {
        JsonObject o = new JsonObject();
        o.add("volcano", volcanoJson(v));
        o.add("plumbing", v.plumbing.toJson());
        JsonArray rs = new JsonArray();
        for (Reservoir r : v.plumbing.reservoirs()) rs.add(reservoirJson(v, r));
        o.add("reservoirs", rs);
        JsonArray cs = new JsonArray();
        for (ConduitState c : v.plumbing.conduits()) cs.add(conduitJson(c));
        o.add("conduits", cs);
        o.add("unrest", unrestJson(v.plumbing));
        JsonObject settings = new JsonObject();
        v.settings.overrides().forEach(settings::addProperty);
        o.add("settingOverrides", settings);
        return o;
    }

    // ---- cross-sections ----

    /** Columns of each layer's cross-section file. */
    static String header(String layer) {
        return switch (layer) {
            case "heat" -> "distanceM\ty\televationM\ttemperatureC\tpeakC\tbackgroundC\tmelt\tmagma";
            case "water" -> "distanceM\ty\televationM\theadM\ttableDepthM\tsaturation\tboilingC\tsteamKgPerM2S";
            case "gas" -> "distanceM\ty\televationM\tco2Ppm\tso2Ppm\th2sPpm\tsulfurKgPerM2";
            default -> "distanceM\ty\televationM\tmagma\tcrystals\tsilicaWt\tbody\ttemperatureC";
        };
    }

    /**
     * A vertical cross-section of a layer along a line, one row per block column and cell height,
     * from the bottom of the world (or, in a world without one, the top of the melt source) to a
     * little above the surface. A column whose surface is not observed in a world without a top is
     * left out.
     *
     * @return the rows (header first) and how many cells were sampled
     * @throws CommandException if no column of the line has a known top
     */
    /**
     * The rows of {@code debug section} along a line, a column at a time within the budget of each
     * step: a job of the world ({@link WorldRuntime#jobs}). Its result is every row, header first.
     * Fails with a {@link CommandException} when no column of the line has a known surface.
     */
    static final class SectionJob implements me.alex4386.typhon.core.job.ResumableJob<List<String>> {
        private final WorldRuntime runtime;
        private final String layer;
        private final int x1, z1, x2, z2, steps, maxY;
        private int minY;
        private int i, columns;
        private final List<String> rows = new ArrayList<>();
        private final FieldSample s = new FieldSample();

        SectionJob(WorldRuntime runtime, String layer, int x1, int z1, int x2, int z2) {
            this.runtime = runtime;
            this.layer = layer;
            this.x1 = x1;
            this.z1 = z1;
            this.x2 = x2;
            this.z2 = z2;
            this.steps = Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1));
            rows.add(header(layer));
            int unknown = me.alex4386.typhon.core.platform.HostWorld.UNKNOWN;
            minY = runtime.world.minY();
            maxY = runtime.world.maxY();
            // no bottom: the deepest the simulation reaches is the melt source, where magma is drawn
            if (minY == unknown) minY = runtime.plumbing.floorY();
        }

        /** Columns of the line. */
        int columns() {
            return steps + 1;
        }

        @Override
        public boolean step(me.alex4386.typhon.core.job.StepBudget budget) {
            int unknown = me.alex4386.typhon.core.platform.HostWorld.UNKNOWN;
            do {
                if (i > steps) break;
                double t = steps == 0 ? 0 : (double) i / steps;
                i++;
                int x = (int) Math.round(x1 + (x2 - x1) * t), z = (int) Math.round(z1 + (z2 - z1) * t);
                var domain = runtime.domainAt(x, z);
                double hm = domain == null ? 1 : domain.scale.horizontalMetresPerBlock();
                double distance = Math.hypot(x - x1, z - z1) * hm;
                int floor = runtime.reads.cached(x, z) ? runtime.reads.floorY(x, z, maxY) : unknown;
                int top = floor != unknown ? (maxY != unknown ? Math.min(maxY, floor + 16) : floor + 16) : maxY;
                budget.work(1);
                if (top == unknown) continue; // neither the surface nor the world's top is known here
                columns++;
                for (int y = minY; y <= top; y += 4) {
                    rows.add(row(x, y, z, distance, domain == null ? y : domain.scale.elevationM(y)));
                    budget.work(4);
                }
            } while (!budget.spent());
            if (i <= steps) return false;
            if (columns == 0) throw new IllegalStateException("no column of the line has a known surface, and the world has no top: walk along it first");
            return true;
        }

        private String row(int x, int y, int z, double distance, double elevation) {
            runtime.fields.sample(x, y, z, s);
            return switch (layer) {
                case "heat" -> f("%.1f\t%d\t%.1f\t%.2f\t%.2f\t%.2f\t%s\t%.3f", distance, y, elevation, s.temperatureC, s.peakC, s.backgroundC,
                        s.material == null ? "" : s.material.name(), runtime.plumbing.cells.m(x, y, z));
                case "water" -> f("%.1f\t%d\t%.1f\t%.2f\t%.2f\t%.3f\t%.1f\t%.4g", distance, y, elevation, s.headM, s.tableDepthM, s.saturation,
                        s.boilingC, s.steamFluxKgPerM2S);
                case "gas" -> f("%.1f\t%d\t%.1f\t%.3g\t%.3g\t%.3g\t%.4g", distance, y, elevation, s.co2Ppm, s.so2Ppm, s.h2sPpm, s.sulfurKgPerM2);
                default -> f("%.1f\t%d\t%.1f\t%.3f\t%.3f\t%.2f\t%d\t%.1f", distance, y, elevation, runtime.plumbing.cells.m(x, y, z),
                        runtime.plumbing.cells.crystalFraction(x, y, z), runtime.plumbing.cells.silicaWt(x, y, z),
                        runtime.plumbing.cells.body(x, y, z), s.temperatureC);
            };
        }

        @Override
        public List<String> result() {
            return rows;
        }

        @Override
        public String name() {
            return "debug section";
        }
    }

    static GeoScale scale(WorldVolcano v) {
        return v.scale();
    }
}
