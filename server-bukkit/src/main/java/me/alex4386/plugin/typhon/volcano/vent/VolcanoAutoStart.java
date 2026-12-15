package me.alex4386.plugin.typhon.volcano.vent;

import me.alex4386.plugin.typhon.TyphonHost;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;

import me.alex4386.typhon.core.world.WorldVolcano;
import org.bukkit.Location;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The volcano's conduits on Paper: the core's {@code plumbing} engine steps its magma, and this
 * reads what every conduit did ({@code Plumbing.poll}) and what happened ({@link PlumbingEvent})
 * and applies that to the plugin vent of each conduit by setting the inputs the manual commands set.
 * Nothing here decides a style, a start or a stop; a flank vent is where a dike broke out, shaped
 * as the core recorded it.
 */
public class VolcanoAutoStart {
    public Volcano volcano;

    /** The conduit coefficients and the main vent's books of what is still to place; the core volcano's, kept in volcano.json. */
    public final EruptionDriver driver;
    /** What the first driven conduit did over the last step, and the volcano's unrest. */
    public VentOutput lastOutput = new VentOutput();
    public Unrest lastUnrest = Unrest.QUIET;
    /** A roof that foundered since the last step: the volume it fell into (m³), or 0. */
    private double collapsedM3 = 0;

    /** One erupting conduit and the plugin vent it comes out of. */
    static final class Drive {
        /** The plumbing's vent name; the plugin vent has the same name (the main vent: its own). */
        final String conduit;
        /** The books of what is still to place; the main vent's are the core volcano's. */
        final EruptionDriver driver;
        /** The bomb counts the user had set, kept while the physics throws the bombs itself. */
        int[] userBombCount;
        /** True while the eruption is ours to drive; false once someone stopped it by hand. */
        boolean driving;
        /** Set when a save file with this eruption under way was loaded: the vent is started again on the next step. */
        boolean resume;

        Drive(String conduit, EruptionDriver driver) {
            this.conduit = conduit;
            this.driver = driver;
        }
    }

    /** Every conduit the bridge drives, by plumbing vent name. */
    final Map<String, Drive> drives = new LinkedHashMap<>();

    /** Cancels the step task, or null while none is registered. */
    private Runnable cancelTask = null;

    public VolcanoAutoStart(Volcano volcano) {
        this.volcano = volcano;
        this.driver = volcano == null ? new EruptionDriver() : volcano.core.driver;
    }

    /** The volcano's plumbing; null only for a bridge without a volcano (tests of its own state). */
    public Plumbing plumbing() {
        return volcano == null ? null : volcano.core.plumbing;
    }

    /** Whether physics runs the volcano: dynamics mode. */
    public boolean canAutoStart() {
        return volcano.core.mode() == ControlMode.DYNAMICS;
    }

    /** The conduit of a plumbing vent name, or null. */
    private ConduitState conduit(String name) {
        Plumbing plumbing = plumbing();
        return plumbing == null || name == null ? null : plumbing.conduit(name);
    }

    /** Whether any conduit the bridge drives erupts. */
    public boolean erupting() {
        for (Drive d : drives.values()) {
            ConduitState c = conduit(d.conduit);
            if (c != null && c.system.erupting) return true;
        }
        return false;
    }

    /** The magma that erupts at a conduit, or would: its own, else that of the volcano's shallowest body. */
    private Magma magma(String name) {
        ConduitState c = conduit(name);
        Magma m = c != null ? c.magma() : plumbing().primaryFeed().magma();
        return m != null ? m : plumbing().site().supply;
    }

    /** The magma the site is fed with. */
    public Magma supply() {
        return plumbing().site().supply;
    }

    /** Sets what the deep source is fed with: the {@code source.*} nodes (which a vent's {@code magma.*} inherit). */
    public void setSupplyMagma(Magma supply) {
        if (volcano == null) return;
        synchronized (volcano.runtime()) {
            volcano.core.node(null, me.alex4386.typhon.core.command.ConfigNodes.SOURCE_SILICA, Double.toString(supply.silicaWt()));
            volcano.core.node(null, me.alex4386.typhon.core.command.ConfigNodes.SOURCE_TEMPERATURE, Double.toString(supply.temperatureC()));
            volcano.core.node(null, me.alex4386.typhon.core.command.ConfigNodes.SOURCE_WATER, Double.toString(supply.waterWt()));
            volcano.core.node(null, me.alex4386.typhon.core.command.ConfigNodes.SOURCE_CO2, Double.toString(supply.co2Wt()));
            volcano.core.node(null, me.alex4386.typhon.core.command.ConfigNodes.SOURCE_SULFUR, Double.toString(supply.sulfurWt()));
        }
    }

    /** True while the bridge feeds an eruption from the physics. */
    public boolean isDriving() {
        for (Drive d : drives.values()) if (d.driving) return true;
        return false;
    }

    /** Dynamics mode on, or back to guided (a user-created volcano's mode). */
    public void setEnabled(boolean enabled) {
        if (enabled) registerTask(); // a volcano created this session was never started up
        if (!enabled) {
            // the running eruptions are the user's from here on
            for (Drive d : new ArrayList<>(drives.values())) {
                VolcanoVent vent = pluginVent(d.conduit);
                if (vent != null) releaseKnobs(d, vent);
            }
            drives.clear();
        }
        synchronized (volcano.runtime()) {
            volcano.core.mode(enabled ? ControlMode.DYNAMICS : ControlMode.GUIDED);
        }
    }

    /** The volcano's settings: what it overrides of its world's, and its pinned geometry. */
    public SettingsLayer settings() {
        return volcano.core.settings;
    }

    /** The volcano's pinned geometry. Time is not in it: see {@link #seconds}. */
    public GeoScale getScale() {
        return volcano.core.scale();
    }

    /** Physical seconds that {@code ticks} server ticks stand for at this volcano now ({@code scale.time}, live). */
    public double seconds(long ticks) {
        return Clock.seconds(settings(), ticks);
    }

    private long stepTicks() {
        return Math.max(1, volcano.updateRate);
    }

    public void initialize() {
        this.volcano.logger.log(VolcanoLogClass.AUTOSTART, "Intializing Volcano Autostart...");
        registerTask();
    }

    private void registerTask() {
        if (cancelTask == null) cancelTask = TyphonHost.INSTANCE.repeat(this::step, stepTicks());
    }

    public void shutdown() {
        this.volcano.logger.log(VolcanoLogClass.AUTOSTART, "Shutting down Volcano Autostart...");
        if (cancelTask != null) {
            cancelTask.run();
            cancelTask = null;
        }
    }

    /** The plugin vent of a plumbing vent name, or null. */
    private VolcanoVent pluginVent(String name) {
        if (name == null) return null;
        Plumbing plumbing = plumbing();
        if (plumbing != null && name.equals(plumbing.mainVent)) return volcano.mainVent;
        return volcano.subVents.get(name);
    }

    /** Fissures that focused and vents the core retired this step, applied to the plugin's vents after the lock is let go. */
    private final java.util.ArrayList<PlumbingEvent.FissureFocused> focused = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> retired = new java.util.ArrayList<>();

    /** Quakes drained from the plumbing this step, shown after the lock is let go. */
    private final java.util.ArrayList<me.alex4386.typhon.core.plumbing.SeismicEvent> quakes = new java.util.ArrayList<>();

    /** What one conduit did since the last step. */
    private record Polled(String conduit, EruptionDriver.Tick tick, double seconds, Magma magma, boolean erupting) {}

    public void step() {
        Plumbing plumbing = plumbing();
        GeoScale scale = getScale();
        List<Polled> polled = new ArrayList<>();
        EruptionDriver.Tick main = null;
        synchronized (volcano.runtime()) { // the plumbing is the core volcano's, stepped and saved with the world
            plumbing.drainEvents(event -> {
                if (event instanceof PlumbingEvent.RoofCollapse roof) collapsedM3 = Math.max(collapsedM3, roof.volumeM3());
                else if (event instanceof PlumbingEvent.Quake quake) quakes.add(quake.event());
                else if (event instanceof PlumbingEvent.HydrothermalExplosion blast) volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                        "Hydrothermal explosion at %d %d %d: a crater %.0f m across", blast.x(), blast.y(), blast.z(), 2 * blast.craterRadiusM()));
                else if (event instanceof PlumbingEvent.FissureFocused focus) focused.add(focus);
                else if (event instanceof PlumbingEvent.VentRetired gone) retired.add(gone.vent());
                else if (event instanceof PlumbingEvent.PdcStarted pdc) volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                        "Pyroclastic density current from vent %s: %.3g t, %.0f m runout, surge over %.2f km², %.3g t lofted", pdc.vent(),
                        pdc.massKg() / 1000, pdc.runoutM(), pdc.surgeAreaM2() / 1e6, pdc.loftedKg() / 1000));
                else if (event instanceof PlumbingEvent.LittoralBlast blast) volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                        "Littoral blast at %d %d %d from vent %s: %.3g t/s of steam over %.2f km², past %.3g kg/m²/s under %.1f m of flow", blast.x(),
                        blast.y(), blast.z(), blast.vent(), blast.steamKgPerS() / 1000, blast.areaM2() / 1e6, blast.criticalKgPerM2S(),
                        blast.flowThicknessM()));
                else if (event instanceof PlumbingEvent.SprintEnded sprint) volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                        "Sprint ended after %.0f years%s", sprint.yearsDone(), sprint.atEruption() ? ": a dike reached the surface" : ""));
            });
            // every conduit is read each step, those that are gone too: an end is never missed, nothing erupts unseen
            LinkedHashSet<String> names = new LinkedHashSet<>();
            names.add(plumbing.mainVent);
            for (ConduitState c : plumbing.conduits()) names.add(c.vent);
            names.addAll(drives.keySet());
            for (String name : names) {
                Plumbing.Poll poll = plumbing.poll(name);
                ConduitState c = plumbing.conduit(name);
                polled.add(new Polled(name, poll.tick(), poll.seconds(), magma(name), c != null && c.system.erupting));
                if (name.equals(plumbing.mainVent)) main = poll.tick();
            }
        }
        lastUnrest = main.unrest();
        lastOutput = main.vent();
        boolean changed = false, first = true;

        for (Polled p : polled) {
            EruptionDriver.Tick r = p.tick();
            Drive d = drives.get(p.conduit());
            VolcanoVent vent = pluginVent(p.conduit());
            if (r.started()) {
                if (d != null && vent != null) releaseKnobs(d, vent); // a new eruption on a vent still marked as ours
                drives.remove(p.conduit());
                d = startEruption(p.conduit());
                vent = pluginVent(p.conduit());
                changed = true;
            } else if (d != null && d.resume) {
                d.resume = false;
                if (p.erupting() && vent != null && vent.isStarted()) {
                    applyStyle(vent, p.conduit());
                    vent.start();
                    takeOver(d, vent);
                } else if (vent != null) {
                    releaseKnobs(d, vent); // stopped by hand just before the shutdown
                }
            }
            if (d == null || vent == null) {
                if (d != null) drives.remove(p.conduit());
                continue;
            }
            vent.lavaFlow.settings.silicateLevel = p.magma().silicaWt() / 100;
            boolean wasDriving = d.driving;
            drive(d, vent, r.vent(), scale, p.seconds(), p.magma()); // also the last step of an eruption, and one that began and ended within the step
            if (d.driving && first) {
                lastOutput = r.vent();
                first = false;
            }
            // the conduit ended, or is gone without a word (its volcano's plumbing was rebuilt): the eruption is over
            if (r.ended() || conduit(p.conduit()) == null) {
                endEruption(d, vent);
                drives.remove(p.conduit());
                changed = true;
            }
            changed |= wasDriving != d.driving;
        }

        VolcanoVent mainVent = volcano.mainVent;
        VolcanoVentStatus level = VolcanoVentStatus.valueOf(main.alert().name());
        if (!mainVent.isStarted() && !mainVent.erupt.isErupting() && !mainVent.caldera.isForming() && mainVent.getStatus() != level) {
            mainVent.setStatus(level);
            changed = true;
        }

        for (PlumbingEvent.FissureFocused f : focused) {
            VolcanoVent v = f.vent().equals(plumbing.mainVent) ? null : volcano.subVents.get(f.vent());
            if (v != null) v.focus(f.x(), f.y(), f.z());
        }
        focused.clear();
        for (String name : retired) {
            Drive gone = drives.remove(name);
            VolcanoVent v = volcano.subVents.get(name);
            if (v == null) continue;
            if (gone != null) releaseKnobs(gone, v);
            v.retire();
            changed = true;
        }
        retired.clear();

        // every quake is shown; nobody near feels nothing
        for (me.alex4386.typhon.core.plumbing.SeismicEvent quake : quakes) mainVent.tremor.quake(quake);
        quakes.clear();

        if (changed) volcano.trySave(true);
    }

    /**
     * The plugin vent of a conduit that began to erupt, taken over: the main vent, a vent a user
     * added, or the flank vent the core recorded where its dike broke out. Null if the eruption is
     * not the bridge's (the vent was started by hand) or the vent cannot be made.
     */
    private Drive startEruption(String conduit) {
        VolcanoVent vent = pluginVent(conduit);
        if (vent == null) {
            WorldVolcano.Vent at;
            synchronized (volcano.runtime()) {
                at = volcano.core.vent(conduit);
            }
            if (at == null) return null;
            vent = VolcanoVent.fromCore(volcano, at);
            volcano.addVolcanoVent(vent);
        }
        if (vent.isStarted() || vent.erupt.isErupting()) {
            // started by hand: that eruption stays the user's, the body drains without the bridge touching the vent
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Magma reached the surface; vent " + vent.getName() + " is already erupting by hand");
            return null;
        }

        Drive d = new Drive(conduit, vent.isMainVent() ? driver : new EruptionDriver(driver.config));
        d.userBombCount = new int[] { vent.explosion.settings.minBombCount, vent.explosion.settings.maxBombCount };
        drives.put(conduit, d);
        volcano.logger.log(VolcanoLogClass.AUTOSTART, "Magma reached the surface; erupting from vent " + vent.getName());

        applyStyle(vent, conduit);
        vent.initialize();
        vent.start();
        takeOver(d, vent);
        return d;
    }

    /** From here the eruption on the vent is ours to drive; nothing is owed and what is already placed is not ours. */
    private void takeOver(Drive d, VolcanoVent vent) {
        d.driving = true;
        synchronized (volcano.runtime()) {
            d.driver.takeOver(placed(vent));
        }
    }

    /** The engines' placed-block counters. */
    private static EruptionDriver.Placed placed(VolcanoVent vent) {
        return new EruptionDriver.Placed(vent.lavaFlow.lavaBlocksPlaced, vent.ash.blocksPlaced);
    }

    /** The style field shows the classifier's estimate; the engine renders lava, bombs and ash by it. */
    private void applyStyle(VolcanoVent vent, String conduitName) {
        ConduitState conduit = conduit(conduitName);
        EruptionClassifier.Style estimate = conduit == null ? null : conduit.system.classifier.style();
        if (estimate == null || vent.caldera.isForming()) return;
        VolcanoEruptStyle style = VolcanoEruptStyle.valueOf(estimate.name());
        if (vent.erupt.getStyle() != style) vent.erupt.setStyle(style);
    }

    private void drive(Drive d, VolcanoVent vent, VentOutput out, GeoScale scale, double seconds, Magma magma) {
        if (!d.driving) return;
        if (!vent.erupt.isErupting() && !vent.caldera.isForming()) {
            // stopped by hand, or by a caldera that finished collapsing: leave the vent alone
            releaseKnobs(d, vent);
            return;
        }
        applyStyle(vent, d.conduit);
        if (!vent.caldera.isForming() && vent.getStatus() != VolcanoVentStatus.ERUPTING) {
            vent.setStatus(VolcanoVentStatus.ERUPTING);
        }

        // What erupted is owed to the world in blocks; the driver feeds each engine only while its debt is open.
        long ticks = stepTicks();
        EruptionDriver.Feed feed;
        synchronized (volcano.runtime()) {
            feed = d.driver.feed(out, scale, seconds, ticks, placed(vent));
        }

        // Lava and dome: the erupted volume goes into the lava field as it is, at the magma's temperature, whether
        // the vent's chunk is loaded or not; the field keeps what a closed vent column cannot take yet.
        if (!vent.lavaFlow.settings.flowing && !vent.caldera.isForming()) vent.erupt.startFlowingLava();
        vent.lavaFlow.setSupply(out.lavaM3PerS() + out.domeM3PerS(), magma.temperatureC());

        // Bombs: the engine's own per-style count is switched off; core lands the erupted bombs as deposits (products P3).
        vent.explosion.settings.minBombCount = 0;
        vent.explosion.settings.maxBombCount = 0;

        // Pyroclastic flows leave their deposit. The column is the core's (physics.Column), drawn by the mod and the displays;
        // its ash falls with the tephra step (products P6).
        if (!vent.caldera.isForming() && feed.pdc() && vent.ash.activePyroclasticFlows() == 0) vent.ash.triggerPyroclasticFlow();

        // Caldera: the roof foundered into the drained reservoir; its cone-shaped bowl (about radius/1.75 deep) holds what was withdrawn.
        int radius = collapsedM3 > 0 ? (int) Math.cbrt(5.25 * scale.cubicMetresToBlocks(collapsedM3) / Math.PI) : 0;
        if (radius > 0) collapsedM3 = 0;
        if (radius > vent.craterRadius && !vent.caldera.isForming() && vent.caldera.canCreateCaldera()) {
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Reservoir roof failed; caldera of radius " + radius + " collapsing");
            vent.caldera.autoSetup(radius);
            vent.caldera.startErupt();
        }
    }

    private void endEruption(Drive d, VolcanoVent vent) {
        volcano.logger.log(VolcanoLogClass.AUTOSTART, "Eruption of vent " + vent.getName() + " is over");
        if (d.driving && !vent.caldera.isForming()) vent.stop(); // a collapsing caldera finishes on its own
        releaseKnobs(d, vent);
        if (!vent.isMainVent()) {
            // a vent with a reservoir under it can open again; one a dike fed straight from the source cannot
            boolean fed;
            synchronized (volcano.runtime()) {
                WorldVolcano.Vent at = volcano.core.vent(d.conduit);
                fed = at != null && me.alex4386.typhon.core.command.Reports.polygenetic(volcano.core, at);
            }
            vent.setStatus(fed ? VolcanoVentStatus.DORMANT : VolcanoVentStatus.EXTINCT);
        }
    }

    /** Lets go of the vent and hands the knobs the physics was holding back to the user. */
    private void releaseKnobs(Drive d, VolcanoVent vent) {
        if (d.driving) vent.explosion.queuedBombs = 0; // ours, not thrown yet
        d.driving = false;
        vent.lavaFlow.setSupply(-1, 0);
        if (d.userBombCount != null) {
            vent.explosion.settings.minBombCount = d.userBombCount[0];
            vent.explosion.settings.maxBombCount = d.userBombCount[1];
            d.userBombCount = null;
        }
    }

    /**
     * What only the plugin keeps of the automatic volcano, in the {@code autoStart} object of
     * paper/core.json: the eruptions the bridge drives. Everything else is the core's. Strict:
     * every key is required.
     */
    public void importConfig(JSONObject configData) {
        Object list = TyphonUtils.need(configData, "drives");
        if (!(list instanceof JSONArray array) || configData.size() != 1) throw new IllegalArgumentException("autoStart: only \"drives\" is kept");
        drives.clear();
        for (Object o : array) {
            JSONObject e = (JSONObject) o;
            String conduit = (String) TyphonUtils.need(e, "conduit");
            // the main vent's books are the core volcano's; another vent's are kept here
            boolean own = e.containsKey("books");
            EruptionDriver books = own ? new EruptionDriver(driver.config) : driver;
            if (own) {
                try {
                    books.load(com.google.gson.JsonParser.parseString((String) TyphonUtils.need(e, "books")).getAsJsonObject());
                } catch (java.io.IOException | RuntimeException ex) {
                    throw new IllegalArgumentException("autoStart: the books of " + conduit + ": " + ex.getMessage());
                }
            }
            Drive d = new Drive(conduit, books);
            d.resume = (boolean) TyphonUtils.need(e, "driving"); // let go at the first step unless its conduit still erupts
            long min = (long) TyphonUtils.need(e, "userBombCountMin"), max = (long) TyphonUtils.need(e, "userBombCountMax");
            d.userBombCount = min < 0 ? null : new int[] { (int) min, (int) max };
            drives.put(conduit, d);
        }
    }

    @SuppressWarnings("unchecked")
    public JSONObject exportConfig() {
        JSONArray list = new JSONArray();
        for (Drive d : drives.values()) {
            JSONObject e = new JSONObject();
            e.put("conduit", d.conduit);
            e.put("driving", d.driving || d.resume);
            // -1: the user's bomb counts are not held back
            e.put("userBombCountMin", d.userBombCount == null ? -1L : (long) d.userBombCount[0]);
            e.put("userBombCountMax", d.userBombCount == null ? -1L : (long) d.userBombCount[1]);
            if (d.driver != driver) e.put("books", d.driver.save().toString()); // the main vent's are in volcano.json
            list.add(e);
        }
        JSONObject configData = new JSONObject();
        configData.put("drives", list);
        return configData;
    }
}
