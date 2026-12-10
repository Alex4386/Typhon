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
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;

import org.bukkit.block.Block;
import org.json.simple.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * The automatic volcano on Paper: the core's {@link EruptionDriver} steps one magma system per volcano
 * on the physical clock, and this applies its results to the vent's engines by setting the inputs the
 * manual commands set. Nothing here decides a style, a start or a stop.
 */
public class VolcanoAutoStart {
    public Volcano volcano;

    /**
     * The magma system and its bookkeeping; host independent. The core volcano's: it is kept in
     * volcano.json, with the volcano's settings, pins and lava.
     */
    public final EruptionDriver driver;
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

    /** Whether the magma system runs the volcano: {@code enabled} of volcano.json, which the Fabric mod reads as running/paused. */
    public boolean canAutoStart() {
        return volcano.core.record.enabled;
    }

    /** Gives the volcano a new magma system, starting from rest. */
    public void reset(MagmaSystemConfig config) {
        driver.reset(config);
        this.seeded = true;
    }

    /** Sets what the chamber is fed with and refills the chamber with it (mixing alone would take centuries). */
    public void setSupplyMagma(double silicaWt, double temperatureC, double waterWt) {
        driver.setSupplyMagma(silicaWt, temperatureC, waterWt);
        seeded = true;
    }

    /** True while the bridge feeds the eruption on {@link #getActiveVent()} from the physics. */
    public boolean isDriving() {
        return driving;
    }

    /** Derives the magma from the vent's manual knobs: SiO2 from silicateLevel, H2O as gasContent × saturation at the chamber. */
    private void seedFromVent() {
        VolcanoVent vent = volcano.mainVent;
        MagmaSystemConfig defaults = new MagmaSystemConfig();
        double chamberPressure = defaults.crustDensityKgPerM3 * Magma.GRAVITY * defaults.chamberDepthM;
        this.reset(MagmaSystemConfig.forMagma(
                Math.clamp(vent.lavaFlow.settings.silicateLevel * 100, 40, 78),
                vent.lavaFlow.settings.gasContent * Magma.waterSolubilityWt(chamberPressure),
                defaults.supplyRateM3PerS));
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
        volcano.core.record.enabled = enabled;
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

    /** Legacy gate of the manual "create flank" command. */
    public boolean canDoFlankEruption() {
        return volcano.mainVent.lavaFlow.settings.silicateLevel <= 0.53;
    }

    public VolcanoVent getActiveVent() {
        VolcanoVent vent = activeVent == null ? null : volcano.subVents.get(activeVent);
        return vent == null ? volcano.mainVent : vent;
    }

    public void step() {
        VolcanoVent vent = getActiveVent();
        if (!canAutoStart() || vent.builder.isRunning() || volcano.mainVent.builder.isRunning()) return;

        MagmaSystem system = driver.system;
        GeoScale scale = getScale();
        VolcanoVent stepped = vent;
        EruptionDriver.Tick r;
        synchronized (volcano.runtime()) { // the driver is the core volcano's, saved with the world
            r = driver.step(seconds(stepTicks()), scale, volcano.runtime().world, () -> {
                Block rock = stepped.getLowestCoreBlock();
                return new BlockPos(rock.getX(), rock.getY(), rock.getZ());
            });
        }

        if (r.started()) {
            vent = startEruption(scale);
        } else if (resume && system.erupting && vent.isStarted()) {
            applyStyle(vent);
            vent.start();
            takeOver(vent);
        } else if (resume) {
            releaseKnobs(vent); // stopped by hand just before the shutdown
        }
        resume = false;
        vent.lavaFlow.settings.silicateLevel = system.magma.silicaWt() / 100;
        volcano.mainVent.lavaFlow.settings.silicateLevel = system.magma.silicaWt() / 100;
        boolean wasDriving = driving;
        drive(vent, r.vent(), scale); // also the last step of an eruption, and one that began and ended within the step
        if (r.ended()) endEruption(vent);

        VolcanoVent main = volcano.mainVent;
        VolcanoVentStatus level = VolcanoVentStatus.valueOf(r.alert().name());
        boolean changed = r.started() || r.ended() || wasDriving != driving;
        if (!main.isStarted() && !main.erupt.isErupting() && !main.caldera.isForming() && main.getStatus() != level) {
            main.setStatus(level);
            changed = true;
        }

        if (r.quake() && !main.location.getWorld().getPlayers().isEmpty()) main.tremor.runTremorCycle();

        if (changed) volcano.trySave(true);
    }

    private VolcanoVent startEruption(GeoScale scale) {
        VolcanoVent vent = volcano.mainVent;
        if (vent.isStarted() || vent.erupt.isErupting()) {
            // started by hand: that eruption stays the user's, the chamber drains without the bridge touching the vent
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Chamber wall failed; vent " + vent.getName() + " is already erupting by hand");
            activeVent = null;
            return vent;
        }
        double edificeM = scale.blocksToMetres(Math.max(0, vent.getSummitBlock().getY() - vent.location.getBlockY()));
        boolean spent = !vent.genesis.canEruptAgain() && vent.record.getTotalEjecta() > 0;
        if (driver.opensOnFlank(edificeM, spent)) {
            VolcanoVent flank = vent.erupt.openFissure();
            if (flank != null) vent = flank;
        }

        activeVent = vent.name;
        userBombCount = new int[] { vent.explosion.settings.minBombCount, vent.explosion.settings.maxBombCount };
        volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                "Chamber wall failed at %.1f MPa; erupting from vent %s", driver.system.wallStrengthPa / 1e6, vent.getName()));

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
        EruptionClassifier.Style estimate = driver.system.classifier.style();
        if (estimate == null || vent.caldera.isForming()) return;
        VolcanoEruptStyle style = VolcanoEruptStyle.valueOf(estimate.name());
        if (vent.erupt.getStyle() != style) vent.erupt.setStyle(style);
    }

    private void drive(VolcanoVent vent, VentOutput out, GeoScale scale) {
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
            feed = driver.feed(out, scale, seconds(ticks), ticks, placed(vent), queued + vent.bombs.bombMap.size(),
                    vent.explosion.settings.queueSize * ticks - queued,
                    Math.max(1, (vent.bombs.minBombRadius + vent.bombs.maxBombRadius) / 2.0));
        }

        // Lava and dome: the erupted volume goes into the lava field as it is, at the magma's temperature;
        // the field's supplied volume, in blocks, is what pays the driver's lava debt.
        if (!vent.lavaFlow.settings.flowing && !vent.caldera.isForming()) vent.erupt.startFlowingLava();
        vent.lavaFlow.setSupply(out.lavaM3PerS() + out.domeM3PerS(), driver.system.magma.temperatureC());

        // Bombs: the engine's own per-style count is switched off and the erupted bomb volume is thrown instead.
        vent.explosion.settings.minBombCount = 0;
        vent.explosion.settings.maxBombCount = 0;
        if (feed.bombs() > 0) vent.explosion.explode(feed.bombs());

        // Ash and pyroclastic flows: a plume rains ash while it lives, a flow leaves its deposit.
        if (!vent.caldera.isForming()) {
            if (feed.pdc() && vent.ash.activePyroclasticFlows() == 0) vent.ash.triggerPyroclasticFlow();
            if (feed.ashPlume()) vent.ash.createAshPlume();
        }

        // Caldera: the roof founders into the drained chamber.
        int radius = driver.calderaRadiusBlocks(scale);
        if (radius > vent.craterRadius && !vent.caldera.isForming() && vent.caldera.canCreateCaldera()) {
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Chamber roof failed; caldera of radius " + radius + " collapsing");
            vent.caldera.autoSetup(radius);
            vent.caldera.startErupt();
        }
    }

    private void endEruption(VolcanoVent vent) {
        volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                "Conduit of vent %s froze; eruption over (VEI %d)", vent.getName(), driver.system.classifier.vei()));
        if (driving && !vent.caldera.isForming()) vent.stop(); // a collapsing caldera finishes on its own
        releaseKnobs(vent);
        if (!vent.isMainVent()) {
            vent.setStatus(vent.genesis.canEruptAgain() ? VolcanoVentStatus.DORMANT : VolcanoVentStatus.EXTINCT);
        }
        activeVent = null;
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
        MagmaSystem system = driver.system;
        MagmaSystemConfig config = driver.config;
        VentOutput lastOutput = driver.lastOutput;
        Unrest lastUnrest = driver.lastUnrest;
        Magma m = system.magma;
        GeoScale s = getScale();
        lines.add("AutoStart: " + (canAutoStart() ? "enabled" : "disabled"));
        lines.add(String.format("Chamber: %.2f / %.2f MPa overpressure, supply %.4f m3/s",
                system.overpressurePa / 1e6, system.wallStrengthPa / 1e6, config.supplyRateM3PerS));
        lines.add(String.format("Magma: %.1f wt%% SiO2, %.0f C, %.2f wt%% H2O, %.0f%% crystals",
                m.silicaWt(), m.temperatureC(), m.waterWt(), m.crystalFraction() * 100));
        lines.add(String.format("Unrest: %.1f quakes/day, uplift %.3f m, gas %.1f kg/s",
                lastUnrest.quakesPerDay(), lastUnrest.upliftM(), lastUnrest.gasFluxKgPerS()));
        if (system.erupting) {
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
        this.resume = driver.system.erupting && (boolean) TyphonUtils.need(configData, "driving");
        long min = (long) TyphonUtils.need(configData, "userBombCountMin"), max = (long) TyphonUtils.need(configData, "userBombCountMax");
        this.userBombCount = min < 0 ? null : new int[] { (int) min, (int) max };
    }

    @SuppressWarnings("unchecked")
    public JSONObject exportConfig() {
        JSONObject configData = new JSONObject();
        configData.put("seeded", seeded);
        configData.put("activeVent", activeVent);
        configData.put("driving", driving || resume);
        // -1: the user's bomb counts are not held back
        configData.put("userBombCountMin", userBombCount == null ? -1L : (long) userBombCount[0]);
        configData.put("userBombCountMax", userBombCount == null ? -1L : (long) userBombCount[1]);
        return configData;
    }
}
