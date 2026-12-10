package me.alex4386.plugin.typhon.volcano.vent;

import me.alex4386.plugin.typhon.TyphonScheduler;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.physics.EruptionClassifier;
import me.alex4386.plugin.typhon.physics.Magma;
import me.alex4386.plugin.typhon.physics.MagmaSystem;
import me.alex4386.plugin.typhon.physics.MagmaSystemConfig;
import me.alex4386.plugin.typhon.physics.Unrest;
import me.alex4386.plugin.typhon.physics.VentEnvironment;
import me.alex4386.plugin.typhon.physics.VentOutput;
import me.alex4386.plugin.typhon.physics.VolcanoScale;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.json.simple.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The automatic volcano: one magma system per volcano, stepped on the physical clock. Its outputs
 * set the knobs the manual commands set; nothing here decides a style, a start or a stop.
 */
public class VolcanoAutoStart {
    /** Alert level (0..3) of {@link Unrest#alertLevel} as a vent status. */
    private static final VolcanoVentStatus[] ALERT_STATUS = {
        VolcanoVentStatus.DORMANT, VolcanoVentStatus.MINOR_ACTIVITY,
        VolcanoVentStatus.MAJOR_ACTIVITY, VolcanoVentStatus.ERUPTION_IMMINENT
    };
    /** The style follows what the eruption did over this much physical time, so the engine shows its current phase (s). */
    public static final double STYLE_WINDOW_S = 6 * 3600;

    public Volcano volcano;

    public boolean canAutoStart = false;
    public MagmaSystemConfig config;
    public MagmaSystem system;
    /** Null until read from the save file or derived from the world height. */
    private VolcanoScale scale;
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
    /** Erupted volume (blocks) the engines have not placed in the world yet: lava and dome, bombs, ash and flows. */
    private double lavaOwed = 0, bombOwed = 0, ashOwed = 0;
    /** The engines' placed-block counters at the last step. */
    private long lavaSeen = 0, bombSeen = 0, ashSeen = 0;
    /** Bombs handed to the engine in this eruption, and its bomb counter when the eruption was taken over. */
    private long bombsThrown = 0, bombStart = 0;
    /** Quakes not yet shown, carried between steps. */
    private double quakes = 0;
    public VentOutput lastOutput = new VentOutput();
    public Unrest lastUnrest = new Unrest(0, 0, 0, 0);

    public int scheduleID = -1;

    public VolcanoAutoStart(Volcano volcano) {
        this.volcano = volcano;
        this.reset(new MagmaSystemConfig());
        this.seeded = false;
    }

    /** Gives the volcano a new magma system, starting from rest. */
    public void reset(MagmaSystemConfig config) {
        this.config = config;
        this.system = new MagmaSystem(config, new Random());
        this.system.classifier.windowS = STYLE_WINDOW_S;
        this.seeded = true;
    }

    /** Sets what the chamber is fed with and refills the chamber with it (mixing alone would take centuries). */
    public void setSupplyMagma(double silicaWt, double temperatureC, double waterWt) {
        config.supply = new Magma(silicaWt, temperatureC, waterWt, 0);
        system.magma = new Magma(silicaWt, temperatureC, waterWt, config.equilibriumCrystals(config.supply));
        seeded = true;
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
        return config;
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
        this.canAutoStart = enabled;
    }

    public VolcanoScale getScale() {
        if (scale == null) {
            World world = volcano.location.getWorld();
            scale = VolcanoScale.forWorld(world.getMinHeight(), world.getMaxHeight())
                    .withSecondsPerTick(VolcanoScale.DAY_PER_MINECRAFT_DAY_SECONDS_PER_TICK);
        }
        return scale;
    }

    public void setScale(VolcanoScale scale) {
        this.scale = scale;
    }

    private long stepTicks() {
        return Math.max(1, volcano.updateRate);
    }

    public void initialize() {
        this.volcano.logger.log(VolcanoLogClass.AUTOSTART, "Intializing Volcano Autostart...");
        if (canAutoStart && !seeded) seedFromVent(); // save file from before the magma system existed
        registerTask();
    }

    private void registerTask() {
        if (scheduleID < 0) scheduleID = TyphonScheduler.registerGlobalTask(this::step, stepTicks());
    }

    public void shutdown() {
        this.volcano.logger.log(VolcanoLogClass.AUTOSTART, "Shutting down Volcano Autostart...");
        if (scheduleID >= 0) {
            TyphonScheduler.unregisterTask(scheduleID);
            scheduleID = -1;
        }
    }

    /** Legacy gate of the manual "create flank" command. */
    public boolean canDoFlankEruption() {
        return volcano.mainVent.lavaFlow.settings.silicateLevel <= 0.53;
    }

    private VolcanoVent getActiveVent() {
        VolcanoVent vent = activeVent == null ? null : volcano.subVents.get(activeVent);
        return vent == null ? volcano.mainVent : vent;
    }

    public void step() {
        VolcanoVent vent = getActiveVent();
        if (!canAutoStart || vent.builder.isRunning() || volcano.mainVent.builder.isRunning()) return;

        VolcanoScale scale = getScale();
        double dtS = scale.ticksToSeconds(stepTicks());
        // The surroundings only matter while magma is on its way out.
        boolean rising = system.erupting || system.overpressurePa >= system.wallStrengthPa;
        MagmaSystem.Step r = system.step(dtS, rising ? new VentEnvironment(waterDepthM(vent, scale)) : VentEnvironment.DRY);
        lastOutput = r.vent();
        lastUnrest = r.unrest();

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
        boolean frozen = config.supplyRateM3PerS <= 0 && system.magma.crystalFraction() >= Magma.MAX_PACKING;
        VolcanoVentStatus level = frozen ? VolcanoVentStatus.EXTINCT
                : ALERT_STATUS[r.unrest().alertLevel(config.backgroundQuakesPerDay)];
        boolean changed = r.started() || r.ended() || wasDriving != driving;
        if (!main.isStarted() && !main.erupt.isErupting() && !main.caldera.isForming() && main.getStatus() != level) {
            main.setStatus(level);
            changed = true;
        }

        quakes += r.unrest().quakesPerDay() * dtS / 86400;
        if (quakes >= 1) {
            quakes -= Math.floor(quakes);
            if (!main.location.getWorld().getPlayers().isEmpty()) main.tremor.runTremorCycle();
        }

        if (changed) volcano.trySave(true);
    }

    /** Water standing over the vent (m). */
    private double waterDepthM(VolcanoVent vent, VolcanoScale scale) {
        Block rock = vent.getLowestCoreBlock();
        if (!TyphonUtils.containsLiquidWater(rock.getRelative(BlockFace.UP))) return 0;
        int surface = rock.getWorld().getHighestBlockYAt(rock.getX(), rock.getZ());
        return scale.blocksToMetres(Math.max(0, surface - rock.getY()));
    }

    private VolcanoVent startEruption(VolcanoScale scale) {
        VolcanoVent vent = volcano.mainVent;
        if (vent.isStarted() || vent.erupt.isErupting()) {
            // started by hand: that eruption stays the user's, the chamber drains without the bridge touching the vent
            volcano.logger.log(VolcanoLogClass.AUTOSTART, "Chamber wall failed; vent " + vent.getName() + " is already erupting by hand");
            activeVent = null;
            return vent;
        }
        double edificeM = scale.blocksToMetres(Math.max(0, vent.getSummitBlock().getY() - vent.location.getBlockY()));
        boolean spent = !vent.genesis.canEruptAgain() && vent.record.getTotalEjecta() > 0;
        if (spent || !system.reachesSummit(edificeM)) {
            VolcanoVent flank = vent.erupt.openFissure();
            if (flank != null) vent = flank;
        }

        activeVent = vent.name;
        userBombCount = new int[] { vent.explosion.settings.minBombCount, vent.explosion.settings.maxBombCount };
        volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                "Chamber wall failed at %.1f MPa; erupting from vent %s", system.wallStrengthPa / 1e6, vent.getName()));

        applyStyle(vent);
        vent.initialize();
        vent.start();
        takeOver(vent);
        return vent;
    }

    /** From here the eruption on the vent is ours to drive; nothing is owed and what is already placed is not ours. */
    private void takeOver(VolcanoVent vent) {
        driving = true;
        lavaOwed = bombOwed = ashOwed = 0;
        lavaSeen = lavaPlaced(vent);
        bombSeen = bombStart = vent.bombs.blocksPlaced;
        bombsThrown = 0;
        ashSeen = vent.ash.blocksPlaced;
    }

    private static long lavaPlaced(VolcanoVent vent) {
        return vent.lavaFlow.lavaBlocksPlaced + vent.lavadome.getPlumbedLava();
    }

    /** The style field shows the classifier's estimate; the engine renders lava, bombs and ash by it. */
    private void applyStyle(VolcanoVent vent) {
        EruptionClassifier.Style estimate = system.classifier.style();
        if (estimate == null || vent.caldera.isForming()) return;
        VolcanoEruptStyle style = VolcanoEruptStyle.valueOf(estimate.name());
        if (vent.erupt.getStyle() != style) vent.erupt.setStyle(style);
    }

    private void drive(VolcanoVent vent, VentOutput out, VolcanoScale scale) {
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

        // The erupted volume is owed to the world in blocks; what the engines report as placed pays it off.
        // An engine unit (a lava source that spreads, a bomb, a plume) places an unknown number of blocks,
        // so each engine is fed only while its debt is open.
        // shortcut: on/off control, so the placed volume runs ahead by what is already under way (one bomb,
        // one plume, the lava still spreading); feed in proportion to a measured blocks-per-unit if that shows.
        long ticks = stepTicks();
        long lavaNow = lavaPlaced(vent), bombNow = vent.bombs.blocksPlaced, ashNow = vent.ash.blocksPlaced;
        double lava = scale.dischargeToBlocksPerTick(out.lavaM3PerS() + out.domeM3PerS()) * ticks;
        lavaOwed += lava - Math.max(0, lavaNow - lavaSeen); // the dome's counter starts again with a new dome
        bombOwed += scale.dischargeToBlocksPerTick(out.bombKgPerS / config.clastDensityKgPerM3) * ticks - (bombNow - bombSeen);
        ashOwed += scale.dischargeToBlocksPerTick((out.ashKgPerS + out.pdcKgPerS) / config.clastDensityKgPerM3) * ticks
                - (ashNow - ashSeen);
        lavaSeen = lavaNow;
        bombSeen = bombNow;
        ashSeen = ashNow;

        // Lava and dome: sources per second into the existing flow engine, whatever the style is called.
        // A source leaves at least one block, so never more sources than the blocks that erupted.
        if (!vent.lavaFlow.settings.flowing && !vent.caldera.isForming()) vent.erupt.startFlowingLava();
        vent.lavaFlow.setLavaInflux(Math.clamp(lavaOwed, 0, lava) * 20 / ticks);

        // Bombs: the engine's own per-style count is switched off and the erupted bomb volume is thrown instead.
        vent.explosion.settings.minBombCount = 0;
        vent.explosion.settings.maxBombCount = 0;
        if (bombOwed >= 1) {
            int queued = vent.explosion.queuedBombs;
            int underWay = queued + vent.bombs.bombMap.size();
            // What a bomb of this eruption has placed so far; before the first lands, a sphere of the mid radius.
            long landed = bombsThrown - underWay;
            double bombRadius = Math.max(1, (vent.bombs.minBombRadius + vent.bombs.maxBombRadius) / 2.0);
            double blocksPerBomb = landed > 0 && bombNow > bombStart ? Math.max(1, (double) (bombNow - bombStart) / landed)
                    : 4.0 / 3 * Math.PI * bombRadius * bombRadius * bombRadius;
            // no more than the engine throws before the next step; the rest stays owed
            long room = vent.explosion.settings.queueSize * ticks - queued;
            int bombs = (int) Math.min(room, Math.ceil(bombOwed / blocksPerBomb) - underWay);
            if (bombs > 0) {
                bombsThrown += bombs;
                vent.explosion.explode(bombs);
            }
        }

        // Ash and pyroclastic flows: a plume rains ash while it lives, a flow leaves its deposit.
        if (ashOwed >= 1 && !vent.caldera.isForming()) {
            if (out.pdcKgPerS > 0 && vent.ash.activePyroclasticFlows() == 0) vent.ash.triggerPyroclasticFlow();
            if (out.ashKgPerS > 0) vent.ash.createAshPlume();
        }

        // Caldera: the roof founders into the drained chamber; its bowl holds the fragmented magma erupted so far.
        if (system.roofFails() && !vent.caldera.isForming() && vent.caldera.canCreateCaldera()) {
            double eruptedBlocks = scale.cubicMetresToBlocks(system.classifier.tephraKg / system.magma.density());
            int radius = (int) Math.cbrt(5.25 * eruptedBlocks / Math.PI); // cone-shaped bowl about radius/1.75 deep
            if (radius > vent.craterRadius) {
                volcano.logger.log(VolcanoLogClass.AUTOSTART, "Chamber roof failed; caldera of radius " + radius + " collapsing");
                vent.caldera.autoSetup(radius);
                vent.caldera.startErupt();
            }
        }
    }

    private void endEruption(VolcanoVent vent) {
        volcano.logger.log(VolcanoLogClass.AUTOSTART, String.format(
                "Conduit of vent %s froze; eruption over (VEI %d)", vent.getName(), system.classifier.vei()));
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
        vent.lavaFlow.setLavaInflux(-1);
        if (userBombCount != null) {
            vent.explosion.settings.minBombCount = userBombCount[0];
            vent.explosion.settings.maxBombCount = userBombCount[1];
            userBombCount = null;
        }
    }

    /** One line per fact, for the status command. */
    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        Magma m = system.magma;
        VolcanoScale s = scale;
        lines.add("AutoStart: " + (canAutoStart ? "enabled" : "disabled"));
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
        if (s != null) lines.add(String.format("Scale: %.2f m/block, %.2f s/tick, %.0f m3/block",
                s.metresPerBlock(), s.secondsPerTick(), s.cubicMetresPerBlock()));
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

    private static double number(JSONObject json, String key, double fallback) {
        return json.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    /** Old files (canAutoStart, eruptionTimer, statusCheckInterval, probability, ...) load too: unknown keys are ignored. */
    public void importConfig(JSONObject configData) {
        this.canAutoStart = Boolean.TRUE.equals(configData.get("canAutoStart"));

        if (configData.get("scale") instanceof JSONObject s) {
            try {
                this.scale = new VolcanoScale(number(s, "metresPerBlock", 0), number(s, "secondsPerTick", 0),
                        number(s, "cubicMetresPerBlock", 0));
            } catch (IllegalArgumentException e) {
                this.scale = null; // derived from the world again
            }
        }

        if (!(configData.get("magma") instanceof JSONObject magma)) return;
        MagmaSystemConfig c = new MagmaSystemConfig();
        try {
            for (Field field : tunables()) field.setDouble(c, number(magma, field.getName(), field.getDouble(c)));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        Magma d = c.supply;
        c.supply = new Magma(number(magma, "supplySilicaWt", d.silicaWt()),
                number(magma, "supplyTemperatureC", d.temperatureC()), number(magma, "supplyWaterWt", d.waterWt()), 0);
        this.reset(c);

        if (configData.get("state") instanceof JSONObject state) {
            Magma m = system.magma;
            system.magma = new Magma(number(state, "silicaWt", m.silicaWt()), number(state, "temperatureC", m.temperatureC()),
                    number(state, "waterWt", m.waterWt()), number(state, "crystalFraction", m.crystalFraction()));
            system.overpressurePa = number(state, "overpressurePa", 0);
            system.wallStrengthPa = number(state, "wallStrengthPa", system.wallStrengthPa);
            system.erupting = Boolean.TRUE.equals(state.get("erupting"));
            system.eruptionElapsedS = number(state, "eruptionElapsedS", 0);
            this.activeVent = (String) state.get("activeVent");
            this.resume = system.erupting && Boolean.TRUE.equals(state.get("driving"));
            if (state.get("userBombCountMin") instanceof Number min && state.get("userBombCountMax") instanceof Number max) {
                this.userBombCount = new int[] { min.intValue(), max.intValue() };
            }
        }
    }

    @SuppressWarnings("unchecked")
    public JSONObject exportConfig() {
        JSONObject configData = new JSONObject();
        configData.put("canAutoStart", this.canAutoStart);

        if (scale != null) {
            JSONObject s = new JSONObject();
            s.put("metresPerBlock", scale.metresPerBlock());
            s.put("secondsPerTick", scale.secondsPerTick());
            s.put("cubicMetresPerBlock", scale.cubicMetresPerBlock());
            configData.put("scale", s);
        }

        if (!seeded) return configData;
        JSONObject magma = new JSONObject();
        try {
            for (Field field : tunables()) magma.put(field.getName(), field.getDouble(config));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        magma.put("supplySilicaWt", config.supply.silicaWt());
        magma.put("supplyTemperatureC", config.supply.temperatureC());
        magma.put("supplyWaterWt", config.supply.waterWt());
        configData.put("magma", magma);

        JSONObject state = new JSONObject();
        state.put("silicaWt", system.magma.silicaWt());
        state.put("temperatureC", system.magma.temperatureC());
        state.put("waterWt", system.magma.waterWt());
        state.put("crystalFraction", system.magma.crystalFraction());
        state.put("overpressurePa", system.overpressurePa);
        state.put("wallStrengthPa", system.wallStrengthPa);
        state.put("erupting", system.erupting);
        state.put("eruptionElapsedS", system.eruptionElapsedS);
        state.put("activeVent", activeVent);
        state.put("driving", driving || resume);
        if (userBombCount != null) {
            state.put("userBombCountMin", userBombCount[0]);
            state.put("userBombCountMax", userBombCount[1]);
        }
        configData.put("state", state);

        return configData;
    }
}
