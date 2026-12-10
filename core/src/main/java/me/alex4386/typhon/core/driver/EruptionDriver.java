package me.alex4386.typhon.core.driver;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.physics.VolcanoScale;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;

import java.util.Random;
import java.util.function.Supplier;

/**
 * The automatic volcano without a host: one magma system stepped on the physical clock, and its
 * output turned into what a host has to do, in blocks and ticks. Nothing here decides a style, a
 * start or a stop; the host applies the results to whatever engines it has.
 */
public final class EruptionDriver {
    /** The style follows what the eruption did over this much physical time, so it names the current phase (s). */
    public static final double STYLE_WINDOW_S = 6 * 3600;

    /** How restless the volcano is while it is not erupting. Same names as the plugin's vent status. */
    public enum Alert { DORMANT, MINOR_ACTIVITY, MAJOR_ACTIVITY, ERUPTION_IMMINENT, EXTINCT }

    /** By {@link Unrest#alertLevel}. */
    private static final Alert[] BY_LEVEL = {
        Alert.DORMANT, Alert.MINOR_ACTIVITY, Alert.MAJOR_ACTIVITY, Alert.ERUPTION_IMMINENT
    };

    /**
     * One step of the volcano.
     *
     * @param alert what the unrest amounts to; EXTINCT once the chamber froze with no supply
     * @param quake whether a felt quake falls into this step
     */
    public record Tick(VentOutput vent, Unrest unrest, boolean started, boolean ended, Alert alert, boolean quake) {}

    /** Blocks the host's engines have placed so far, by product; only the differences between calls matter. */
    public record Placed(long lava, long bombs, long ash) {}

    /**
     * What the host's engines should do until the next step.
     *
     * @param lavaBlocksPerS lava and dome supply at the vent (blocks per real second)
     * @param bombs bombs to throw now
     * @param ashPlume whether ash is owed and the column carries ash
     * @param pdc whether ash is owed and pyroclastic flows are running
     */
    public record Feed(double lavaBlocksPerS, int bombs, boolean ashPlume, boolean pdc) {}

    public MagmaSystemConfig config;
    public MagmaSystem system;
    public VentOutput lastOutput = new VentOutput();
    public Unrest lastUnrest = new Unrest(0, 0, 0, 0);

    /** Erupted volume (blocks) the host has not placed in the world yet: lava and dome, bombs, ash and flows. */
    private double lavaOwed = 0, bombOwed = 0, ashOwed = 0;
    /** The host's placed-block counters at the last step. */
    private Placed seen = new Placed(0, 0, 0);
    /** Bombs handed to the host in this eruption, and its bomb counter when the eruption was taken over. */
    private long bombsThrown = 0, bombStart = 0;
    /** Quakes not yet shown, carried between steps. */
    private double quakes = 0;

    public EruptionDriver() {
        reset(new MagmaSystemConfig());
    }

    /** Gives the volcano a new magma system, starting from rest. */
    public void reset(MagmaSystemConfig config) {
        this.config = config;
        this.system = new MagmaSystem(config, new Random());
        this.system.classifier.windowS = STYLE_WINDOW_S;
    }

    /** Sets what the chamber is fed with and refills the chamber with it (mixing alone would take centuries). */
    public void setSupplyMagma(double silicaWt, double temperatureC, double waterWt) {
        config.supply = new Magma(silicaWt, temperatureC, waterWt, 0);
        system.magma = new Magma(silicaWt, temperatureC, waterWt, config.equilibriumCrystals(config.supply));
    }

    /**
     * Advances the magma system by {@code ticks} server ticks.
     *
     * @param ventFloor the solid floor of the vent; only asked for while magma is on its way out
     */
    public Tick step(long ticks, VolcanoScale scale, HostWorld world, Supplier<BlockPos> ventFloor) {
        double dtS = scale.ticksToSeconds(ticks);
        // The surroundings only matter while magma is on its way out.
        boolean rising = system.erupting || system.overpressurePa >= system.wallStrengthPa;
        MagmaSystem.Step r = system.step(dtS, rising
                ? new VentEnvironment(scale.blocksToMetres(world.waterDepth(ventFloor.get()))) : VentEnvironment.DRY);
        lastOutput = r.vent();
        lastUnrest = r.unrest();

        boolean frozen = config.supplyRateM3PerS <= 0 && system.magma.crystalFraction() >= Magma.MAX_PACKING;
        Alert alert = frozen ? Alert.EXTINCT : BY_LEVEL[r.unrest().alertLevel(config.backgroundQuakesPerDay)];

        quakes += r.unrest().quakesPerDay() * dtS / 86400;
        boolean quake = quakes >= 1;
        if (quake) quakes -= Math.floor(quakes);
        return new Tick(r.vent(), r.unrest(), r.started(), r.ended(), alert, quake);
    }

    /**
     * Whether the eruption that just started breaks out on the flank instead of the summit.
     *
     * @param edificeHeightM height of the summit above the vent's base (m)
     * @param summitSpent whether the summit vent has erupted and cannot erupt again
     */
    public boolean opensOnFlank(double edificeHeightM, boolean summitSpent) {
        return summitSpent || !system.reachesSummit(edificeHeightM);
    }

    /** From here the eruption is ours to feed; nothing is owed and what is already placed is not ours. */
    public void takeOver(Placed placed) {
        lavaOwed = bombOwed = ashOwed = 0;
        seen = placed;
        bombStart = placed.bombs();
        bombsThrown = 0;
    }

    /**
     * Books one step's output as volume owed to the world and says how to feed the host's engines.
     * The erupted volume is owed in blocks; what the engines report as placed pays it off. An engine
     * unit (a lava source that spreads, a bomb, a plume) places an unknown number of blocks, so each
     * engine is fed only while its debt is open.
     * shortcut: on/off control, so the placed volume runs ahead by what is already under way (one bomb,
     * one plume, the lava still spreading); feed in proportion to a measured blocks-per-unit if that shows.
     *
     * @param placed the engines' counters now
     * @param bombsUnderWay bombs queued or flying
     * @param bombRoom most bombs the host can still take before the next step
     * @param bombRadiusBlocks radius a bomb is assumed to have until the first ones have landed
     */
    public Feed feed(VentOutput out, VolcanoScale scale, long ticks, Placed placed,
            int bombsUnderWay, long bombRoom, double bombRadiusBlocks) {
        double lava = scale.dischargeToBlocksPerTick(out.lavaM3PerS() + out.domeM3PerS()) * ticks;
        lavaOwed += lava - Math.max(0, placed.lava() - seen.lava()); // the dome's counter starts again with a new dome
        bombOwed += scale.dischargeToBlocksPerTick(out.bombKgPerS / config.clastDensityKgPerM3) * ticks
                - (placed.bombs() - seen.bombs());
        ashOwed += scale.dischargeToBlocksPerTick((out.ashKgPerS + out.pdcKgPerS) / config.clastDensityKgPerM3) * ticks
                - (placed.ash() - seen.ash());
        seen = placed;

        int bombs = 0;
        if (bombOwed >= 1) {
            // What a bomb of this eruption has placed so far; before the first lands, a sphere of the given radius.
            long landed = bombsThrown - bombsUnderWay;
            double blocksPerBomb = landed > 0 && placed.bombs() > bombStart
                    ? Math.max(1, (double) (placed.bombs() - bombStart) / landed)
                    : 4.0 / 3 * Math.PI * bombRadiusBlocks * bombRadiusBlocks * bombRadiusBlocks;
            // no more than the host throws before the next step; the rest stays owed
            bombs = (int) Math.max(0, Math.min(bombRoom, Math.ceil(bombOwed / blocksPerBomb) - bombsUnderWay));
            bombsThrown += bombs;
        }

        // A source leaves at least one block, so never more sources than the blocks that erupted.
        return new Feed(Math.clamp(lavaOwed, 0, lava) * 20 / ticks, bombs,
                ashOwed >= 1 && out.ashKgPerS > 0, ashOwed >= 1 && out.pdcKgPerS > 0);
    }

    /**
     * Radius (blocks) of the caldera the foundering chamber roof leaves, or 0 while the roof holds.
     * Its bowl holds the fragmented magma erupted so far.
     */
    public int calderaRadiusBlocks(VolcanoScale scale) {
        if (!system.roofFails()) return 0;
        double eruptedBlocks = scale.cubicMetresToBlocks(system.classifier.tephraKg / system.magma.density());
        return (int) Math.cbrt(5.25 * eruptedBlocks / Math.PI); // cone-shaped bowl about radius/1.75 deep
    }
}
