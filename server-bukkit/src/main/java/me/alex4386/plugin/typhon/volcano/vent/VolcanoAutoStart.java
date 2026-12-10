package me.alex4386.plugin.typhon.volcano.vent;

import me.alex4386.plugin.typhon.TyphonHost;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.ManualFeed;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;

import org.bukkit.Location;
import org.json.simple.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * The volcano in dynamics mode on Paper: the core's {@code plumbing} engine steps its magma, and
 * this reads what its conduits did ({@code Plumbing.poll}) and what happened ({@link PlumbingEvent})
 * and applies that to the vents' engines by setting the inputs the manual commands set. Nothing
 * here decides a style, a start or a stop; a flank vent is where a dike broke out.
 */
public class VolcanoAutoStart {
    public Volcano volcano;

    /** The conduit coefficients and the books of what is still to place; the core volcano's, kept in volcano.json. */
    public final EruptionDriver driver;
    /** What the followed vent did over the last step, and the volcano's unrest. */
    public VentOutput lastOutput = new VentOutput();
    public Unrest lastUnrest = new Unrest(0, 0, 0, 0);
    /** Name of the conduit the bridge follows (the plumbing's vent name), or null. */
    private String conduitVent = null;
    /** Flank vents dikes opened, not yet made: plumbing vent name to event. */
    private final java.util.Map<String, PlumbingEvent.FlankBreakout> flanks = new java.util.HashMap<>();
    /** Plumbing vent name to the plugin's vent name. */
    private final java.util.Map<String, String> flankVents = new java.util.HashMap<>();
    /** A roof that foundered since the last step: the volume it fell into (m³), or 0. */
    private double collapsedM3 = 0;
    /** False until the magma inputs were set by someone; then they are no longer derived from the vent's manual settings. */
    private boolean seeded = false;

    /** Name of the vent the current eruption comes out of, or null. */
    public String activeVent = null;
    /** The bomb counts the user had set, kept while the physics throws the bombs itself. */
    private int[] userBombCount = null;
    /** True while the eruption on the active vent is ours to drive; false once someone stopped it by hand. */
    private boolean driving = false;
    /** Set when a save file with an eruption under way was loaded: the vent is started again on the next step. */
    private boolean resume = false;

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

    /** The conduit the bridge follows, or null. */
    public ConduitState conduit() {
        Plumbing plumbing = plumbing();
        return plumbing == null || conduitVent == null ? null : plumbing.conduit(conduitVent);
    }

    /** Whether the followed conduit erupts. */
    public boolean erupting() {
        ConduitState c = conduit();
        return c != null && c.system.erupting;
    }

    /** The magma that erupts, or would: that of the followed conduit, else of the volcano's shallowest body. */
    public Magma magma() {
        ConduitState c = conduit();
        Magma m = c != null ? c.magma() : plumbing().primaryFeed().magma();
        return m != null ? m : plumbing().site().supply;
    }

    /** The magma the site is fed with. */
    public Magma supply() {
        return plumbing().site().supply;
    }

    /** Sets what the deep source is fed with (and what a conduit opened by hand erupts). */
    public void setSupplyMagma(double silicaWt, double temperatureC, double waterWt) {
        seeded = true;
        Plumbing plumbing = plumbing();
        if (plumbing == null) return;
        Magma old = plumbing.site().supply;
        synchronized (volcano.runtime()) {
            plumbing.site().supply = new Magma(silicaWt, temperatureC, waterWt, old.co2Wt(), old.sulfurWt(), 0);
            plumbing.manualMagma = plumbing.site().supply;
        }
    }

    /** True while the bridge feeds the eruption on {@link #getActiveVent()} from the physics. */
    public boolean isDriving() {
        return driving;
    }

    /** Derives the magma from the vent's manual knobs: SiO2 from silicateLevel, H2O as gasContent × saturation at the deep source, at its liquidus. */
    private void seedFromVent() {
        VolcanoVent vent = volcano.mainVent;
        double silica = Math.clamp(vent.lavaFlow.settings.silicateLevel * 100, 40, 78);
        double water = vent.lavaFlow.settings.gasContent * Magma.waterSolubilityWt(plumbing().source().lithostaticPa);
        setSupplyMagma(silica, PhaseModel.liquidusC(silica, water), water);
    }

    /** The config to tune; the first touch fixes the magma inputs so enabling no longer derives them from the vent. */
    public MagmaSystemConfig tune() {
        if (!seeded) seedFromVent();
        return driver.config;
    }

    public void setEnabled(boolean enabled) {
        if (enabled) {
            tune();
            registerTask(); // a volcano created this session was never started up
        }
        if (!enabled) {
            resume = false;
            releaseKnobs(getActiveVent()); // the running eruption is the user's from here on
        }
        synchronized (volcano.runtime()) {
            volcano.core.mode(enabled ? ControlMode.DYNAMICS : ControlMode.MANUAL);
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

    public VolcanoVent getActiveVent() {
        VolcanoVent vent = activeVent == null ? null : volcano.subVents.get(activeVent);
        return vent == null ? volcano.mainVent : vent;
    }

    /** Quakes drained from the plumbing this step, shown after the lock is let go. */
    private final java.util.ArrayList<me.alex4386.typhon.core.plumbing.SeismicEvent> quakes = new java.util.ArrayList<>();

    public void step() {
        VolcanoVent vent = getActiveVent();
        if (!canAutoStart() || vent.builder.isRunning() || volcano.mainVent.builder.isRunning()) return;

        Plumbing plumbing = plumbing();
        GeoScale scale = getScale();
        EruptionDriver.Tick r;
        double seconds;
        Magma magma;
        synchronized (volcano.runtime()) { // the plumbing is the core volcano's, stepped and saved with the world
            plumbing.drainEvents(event -> {
                if (event instanceof PlumbingEvent.FlankBreakout flank) flanks.put(flank.ventName(), flank);
                else if (event instanceof PlumbingEvent.RoofCollapse roof) collapsedM3 = Math.max(collapsedM3, roof.volumeM3());
                else if (event instanceof PlumbingEvent.Quake quake) quakes.add(quake.event());
                else if (event instanceof PlumbingEvent.SprintEnded sprint) volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                        "Sprint ended after %.0f years%s", sprint.yearsDone(), sprint.atEruption() ? ": a dike reached the surface" : ""));
            });
            // the bridge follows one conduit at a time: the one it drives, else the first that physics erupts
            if (conduit() == null || !driving && !erupting()) {
                conduitVent = null;
                for (ConduitState c : plumbing.conduits()) {
                    if (!c.system.erupting || c.feed() instanceof ManualFeed) continue;
                    conduitVent = c.vent;
                    break;
                }
            }
            Plumbing.Poll poll = plumbing.poll(conduitVent == null ? plumbing.mainVent : conduitVent);
            r = poll.tick();
            seconds = poll.seconds();
            magma = magma();
        }
        lastOutput = r.vent();
        lastUnrest = r.unrest();
        boolean erupting = erupting();

        if (r.started()) {
            vent = startEruption();
        } else if (resume && erupting && vent.isStarted()) {
            applyStyle(vent);
            vent.start();
            takeOver(vent);
        } else if (resume) {
            releaseKnobs(vent); // stopped by hand just before the shutdown
        }
        resume = false;
        vent.lavaFlow.settings.silicateLevel = magma.silicaWt() / 100;
        volcano.mainVent.lavaFlow.settings.silicateLevel = magma.silicaWt() / 100;
        boolean wasDriving = driving;
        drive(vent, r.vent(), scale, seconds, magma); // also the last step of an eruption, and one that began and ended within the step
        if (r.ended()) endEruption(vent);

        VolcanoVent main = volcano.mainVent;
        VolcanoVentStatus level = VolcanoVentStatus.valueOf(r.alert().name());
        boolean changed = r.started() || r.ended() || wasDriving != driving;
        if (!main.isStarted() && !main.erupt.isErupting() && !main.caldera.isForming() && main.getStatus() != level) {
            main.setStatus(level);
            changed = true;
        }

        // every quake is shown; nobody near feels nothing
        for (me.alex4386.typhon.core.plumbing.SeismicEvent quake : quakes) main.tremor.quake(quake);
        quakes.clear();

        if (changed) volcano.trySave(true);
    }

    /** The plugin vent of the conduit that began to erupt: the main vent, or the flank vent made where its dike broke out. */
    private VolcanoVent startEruption() {
        VolcanoVent vent = volcano.mainVent;
        PlumbingEvent.FlankBreakout flank = conduitVent == null ? null : flanks.remove(conduitVent);
        if (flank != null) {
            VolcanoVent made = vent.erupt.openFissure(new Location(vent.location.getWorld(), flank.x(), flank.y(), flank.z()), flank.strikeRad(),
                    flank.lengthBlocks());
            if (made != null) {
                flankVents.put(conduitVent, made.name);
                vent = made;
            }
        } else if (conduitVent != null && flankVents.containsKey(conduitVent) && volcano.subVents.get(flankVents.get(conduitVent)) != null) {
            vent = volcano.subVents.get(flankVents.get(conduitVent));
        }
        if (vent.isStarted() || vent.erupt.isErupting()) {
            // started by hand: that eruption stays the user's, the body drains without the bridge touching the vent
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Magma reached the surface; vent " + vent.getName() + " is already erupting by hand");
            activeVent = null;
            return vent;
        }

        activeVent = vent.name;
        userBombCount = new int[] { vent.explosion.settings.minBombCount, vent.explosion.settings.maxBombCount };
        volcano.logger.log(VolcanoLogClass.AUTOSTART, "Magma reached the surface; erupting from vent " + vent.getName());

        applyStyle(vent);
        vent.initialize();
        vent.start();
        takeOver(vent);
        return vent;
    }

    /** From here the eruption on the vent is ours to drive; nothing is owed and what is already placed is not ours. */
    private void takeOver(VolcanoVent vent) {
        driving = true;
        synchronized (volcano.runtime()) {
            driver.takeOver(placed(vent));
        }
    }

    /** The engines' placed-block counters. */
    private static EruptionDriver.Placed placed(VolcanoVent vent) {
        return new EruptionDriver.Placed(vent.lavaFlow.lavaBlocksPlaced,
                vent.bombs.blocksPlaced, vent.ash.blocksPlaced);
    }

    /** The style field shows the classifier's estimate; the engine renders lava, bombs and ash by it. */
    private void applyStyle(VolcanoVent vent) {
        ConduitState conduit = conduit();
        EruptionClassifier.Style estimate = conduit == null ? null : conduit.system.classifier.style();
        if (estimate == null || vent.caldera.isForming()) return;
        VolcanoEruptStyle style = VolcanoEruptStyle.valueOf(estimate.name());
        if (vent.erupt.getStyle() != style) vent.erupt.setStyle(style);
    }

    private void drive(VolcanoVent vent, VentOutput out, GeoScale scale, double seconds, Magma magma) {
        if (!driving) return;
        if (!vent.erupt.isErupting() && !vent.caldera.isForming()) {
            // stopped by hand, or by a caldera that finished collapsing: leave the vent alone
            releaseKnobs(vent);
            return;
        }
        applyStyle(vent);
        if (!vent.caldera.isForming() && vent.getStatus() != VolcanoVentStatus.ERUPTING) {
            vent.setStatus(VolcanoVentStatus.ERUPTING);
        }

        // What erupted is owed to the world in blocks; the driver feeds each engine only while its debt is open.
        long ticks = stepTicks();
        int queued = vent.explosion.queuedBombs;
        EruptionDriver.Feed feed;
        synchronized (volcano.runtime()) {
            feed = driver.feed(out, scale, seconds, ticks, placed(vent), queued + vent.bombs.bombMap.size(),
                    vent.explosion.settings.queueSize * ticks - queued,
                    Math.max(1, (vent.bombs.minBombRadius + vent.bombs.maxBombRadius) / 2.0));
        }

        // Lava and dome: the erupted volume goes into the lava field as it is, at the magma's temperature;
        // the field's supplied volume, in blocks, is what pays the driver's lava debt.
        if (!vent.lavaFlow.settings.flowing && !vent.caldera.isForming()) vent.erupt.startFlowingLava();
        vent.lavaFlow.setSupply(out.lavaM3PerS() + out.domeM3PerS(), magma.temperatureC());

        // Bombs: the engine's own per-style count is switched off and the erupted bomb volume is thrown instead.
        vent.explosion.settings.minBombCount = 0;
        vent.explosion.settings.maxBombCount = 0;
        if (feed.bombs() > 0) vent.explosion.explode(feed.bombs());

        // Ash and pyroclastic flows: a plume rains ash while it lives, a flow leaves its deposit.
        if (!vent.caldera.isForming()) {
            if (feed.pdc() && vent.ash.activePyroclasticFlows() == 0) vent.ash.triggerPyroclasticFlow();
            if (feed.ashPlume()) vent.ash.createAshPlume();
        }

        // Caldera: the roof foundered into the drained reservoir; its cone-shaped bowl (about radius/1.75 deep) holds what was withdrawn.
        int radius = collapsedM3 > 0 ? (int) Math.cbrt(5.25 * scale.cubicMetresToBlocks(collapsedM3) / Math.PI) : 0;
        collapsedM3 = 0;
        if (radius > vent.craterRadius && !vent.caldera.isForming() && vent.caldera.canCreateCaldera()) {
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Reservoir roof failed; caldera of radius " + radius + " collapsing");
            vent.caldera.autoSetup(radius);
            vent.caldera.startErupt();
        }
    }

    private void endEruption(VolcanoVent vent) {
        volcano.logger.log(VolcanoLogClass.AUTOSTART, "Eruption of vent " + vent.getName() + " is over");
        if (driving && !vent.caldera.isForming()) vent.stop(); // a collapsing caldera finishes on its own
        releaseKnobs(vent);
        if (!vent.isMainVent()) {
            vent.setStatus(vent.genesis.canEruptAgain() ? VolcanoVentStatus.DORMANT : VolcanoVentStatus.EXTINCT);
        }
        activeVent = null;
        conduitVent = null;
    }

    /** Lets go of the vent and hands the knobs the physics was holding back to the user. */
    private void releaseKnobs(VolcanoVent vent) {
        if (driving) vent.explosion.queuedBombs = 0; // ours, not thrown yet
        driving = false;
        vent.lavaFlow.setSupply(-1, 0);
        if (userBombCount != null) {
            vent.explosion.settings.minBombCount = userBombCount[0];
            vent.explosion.settings.maxBombCount = userBombCount[1];
            userBombCount = null;
        }
    }

    /** One line per fact, for the status command. */
    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        Plumbing plumbing = plumbing();
        ConduitState conduit = conduit();
        boolean erupting = erupting();
        Magma m = magma();
        GeoScale s = getScale();
        lines.add("Mode: " + (canAutoStart() ? "dynamics" : "manual"));
        lines.add(String.format("Deep source: %.2f / %.2f MPa overpressure, supply %.4f m3/s; %d dikes, %d sills, %d reservoirs, %d conduits",
                plumbing.source().overpressurePa() / 1e6, plumbing.sourceLimitPa() / 1e6, plumbing.siteSupplyM3PerS(),
                plumbing.dikes().size(), plumbing.sills().size(), plumbing.reservoirs().size(), plumbing.conduits().size()));
        if (plumbing.sprintStatus() != null) lines.add(String.format("Sprint: %.0f of %.0f years", plumbing.sprintStatus().doneYears(),
                plumbing.sprintStatus().targetYears()));
        for (String hold : plumbing.holds()) lines.add("Hold: " + hold);
        lines.add(String.format("Magma: %.1f wt%% SiO2, %.0f C, %.2f wt%% H2O, %.0f%% crystals",
                m.silicaWt(), m.temperatureC(), m.waterWt(), m.crystalFraction() * 100));
        lines.add(String.format("Unrest: %.1f quakes/day, uplift %.3f m, gas %.1f kg/s",
                lastUnrest.quakesPerDay(), lastUnrest.upliftM(), lastUnrest.gasFluxKgPerS()));
        if (erupting) {
            MagmaSystem system = conduit.system;
            lines.add(String.format("Erupting from %s: %s (%s), VEI %d so far", getActiveVent().getName(),
                    system.classifier.style(), system.classifier.cause(), system.classifier.vei()));
            lines.add(String.format("Lava %.1f m3/s, bombs %.0f kg/s, ash %.0f kg/s, flows %.0f kg/s, plume %.0f m",
                    lastOutput.lavaM3PerS() + lastOutput.domeM3PerS(), lastOutput.bombKgPerS,
                    lastOutput.ashKgPerS, lastOutput.pdcKgPerS, lastOutput.plumeHeightM));
        }
        lines.add(String.format("Scale: %.2f m/block (%.2f below Y %d), %.2f s/tick, %.0f m3/block",
                s.metresPerBlock(), s.undergroundMetresPerBlock(), s.datumY(), settings().get(Settings.SCALE_TIME),
                s.cubicMetresPerBlock()));
        return lines;
    }

    /** Every numeric tunable of {@link MagmaSystemConfig}, by field name. */
    public static List<Field> tunables() {
        List<Field> fields = new ArrayList<>();
        for (Field field : MagmaSystemConfig.class.getFields()) {
            if (field.getType() == double.class && !Modifier.isStatic(field.getModifiers())) fields.add(field);
        }
        return fields;
    }

    /**
     * What only the plugin keeps of the automatic volcano, in the {@code autoStart} object of
     * paper/core.json: how the bridge stands to the vents. Everything else is the core's. Strict:
     * every key is required.
     */
    public void importConfig(JSONObject configData) {
        this.seeded = (boolean) TyphonUtils.need(configData, "seeded");
        this.activeVent = (String) configData.get("activeVent"); // null: no eruption of ours
        this.resume = (boolean) TyphonUtils.need(configData, "driving"); // let go at the first step unless its conduit still erupts
        this.conduitVent = (String) configData.get("conduitVent"); // null: the bridge follows no conduit
        long min = (long) TyphonUtils.need(configData, "userBombCountMin"), max = (long) TyphonUtils.need(configData, "userBombCountMax");
        this.userBombCount = min < 0 ? null : new int[] { (int) min, (int) max };
    }

    @SuppressWarnings("unchecked")
    public JSONObject exportConfig() {
        JSONObject configData = new JSONObject();
        configData.put("seeded", seeded);
        configData.put("activeVent", activeVent);
        configData.put("conduitVent", conduitVent);
        configData.put("driving", driving || resume);
        // -1: the user's bomb counts are not held back
        configData.put("userBombCountMin", userBombCount == null ? -1L : (long) userBombCount[0]);
        configData.put("userBombCountMax", userBombCount == null ? -1L : (long) userBombCount[1]);
        return configData;
    }
}
