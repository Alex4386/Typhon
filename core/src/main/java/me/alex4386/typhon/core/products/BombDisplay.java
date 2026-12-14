package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayMotion;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.visual.BombsState;
import me.alex4386.typhon.core.visual.VisualFeed;

import java.util.PriorityQueue;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * The bombs' display tier on a world (products plan P4, decision D4): each drawn bomb becomes a
 * virtual block display for players without the mod ({@link Displays}, which queues and prioritises
 * per player) and a launch record for players with it ({@link VisualFeed#bomb}).
 *
 * <p>The display is a block of the size of the clast, one block per metre like players
 * ({@code display.bombTrueSize} off) or at the world's scale. It is {@code magma_block} at full
 * brightness while its surface glows ({@link BombFlight#DRAPER_C}) and the vent's scoria after; the
 * change is one data update at the tick it cools. Under the world lock, like the planner.
 */
public final class BombDisplay implements BombField.Display {
    /**
     * Angle one pixel spans on a 1080-line screen at vanilla's default 70° vertical field of view: a
     * display is sent no farther than it covers a pixel (flagged: the common screen, not a measurement).
     */
    public static final double PIXEL_RAD = Math.toRadians(70) / 1080;

    private final Displays displays;
    private final VisualFeed feed;
    private final DepositLedger ledger;
    private final SettingsLayer settings;
    private final LongSupplier tick;
    private final DoubleSupplier clockS;

    private record Change(long tick, int id, DisplayLook look) {}

    private final PriorityQueue<Change> changes = new PriorityQueue<>((a, b) -> a.tick != b.tick ? Long.compare(a.tick, b.tick)
            : Integer.compare(a.id, b.id));

    /** Bombs handed to the displays, and columns held for them, since this was made. */
    public long launched, held;

    public BombDisplay(Displays displays, VisualFeed feed, DepositLedger ledger, SettingsLayer settings, LongSupplier tick, DoubleSupplier clockS) {
        this.displays = displays;
        this.feed = feed;
        this.ledger = ledger;
        this.settings = settings;
        this.tick = tick;
        this.clockS = clockS;
    }

    @Override
    public boolean wanted() {
        return !displays.viewers().isEmpty() || feed.anyMod();
    }

    @Override
    public long tick() {
        return tick.getAsLong();
    }

    @Override
    public int perTick() {
        return (int) settings.get(Settings.DISPLAY_BOMBS_PER_TICK);
    }

    @Override
    public double secondsPerTick(double secondsPerTick) {
        return BombFlight.secondsPerTick(secondsPerTick, settings.get(Settings.DISPLAY_BOMB_TIME_SCALE));
    }

    /** The size a clast is drawn at (blocks). */
    float sizeBlocks(double diameterM, double metresPerBlock) {
        return (float) (settings.get(Settings.DISPLAY_BOMB_TRUE_SIZE) > 0 ? diameterM / metresPerBlock : diameterM);
    }

    @Override
    public void launch(BombLaunch b) {
        long now = b.tick();
        int ticks = b.ticks();
        double mpb = b.metresPerBlock();
        float[] path = b.path(), blocks = new float[path.length];
        for (int i = 0; i < path.length; i++) blocks[i] = (float) (path[i] / mpb);
        float size = sizeBlocks(b.diameterM(), mpb);
        float range = (float) Math.max(1, size / PIXEL_RAD);
        Palette.SilicaClass silica = Palette.SilicaClass.of(b.silicaWt());
        DisplayLook cold = DisplayLook.block(BlockKind.SCORIA, silica, size, size, size, 0, 0, 0, 1, -1, range);
        // the tick its surface falls under the Draper point; past the flight it glows to the end
        long glowTicks = b.glowS() >= ticks * b.secondsPerTick() ? ticks + 1 : (long) Math.ceil(b.glowS() / b.secondsPerTick());
        DisplayLook hot = glowTicks > 0 ? DisplayLook.block("minecraft:magma_block", size, size, size, 0, 0, 0, 1, 15, range) : cold;
        double ox = b.x() + 0.5, oy = b.y(), oz = b.z() + 0.5;
        int id = displays.add(hot, DisplayMotion.path(ox, oy, oz, blocks, now), now + ticks + 1);
        if (glowTicks > 0 && glowTicks <= ticks) changes.add(new Change(now + glowTicks, id, cold));
        launched++;
        int last = path.length - 3;
        int landX = b.x() + (int) Math.floor(path[last] / mpb + 0.5), landZ = b.z() + (int) Math.floor(path[last + 2] / mpb + 0.5);
        if (settings.get(Settings.DISPLAY_BOMB_LANDING_WAIT) > 0) {
            // the deposit's block appears when the drawn bomb is seen landing; the ledger has booked it already
            ledger.hold(landX, landZ, clockS.getAsDouble() + (ticks + 1) * settings.get(Settings.SCALE_TIME));
            held++;
        }
        int levels = levels(b);
        feed.bomb(record(b, size), java.util.List.of(b.air(), levels, mpb), () -> air(b), landX + 0.5, landZ + 0.5);
    }

    /** The launch record the mod gets of a drawn bomb (its air table index 0). */
    public static BombsState.Launch record(BombLaunch b, float sizeBlocks) {
        return new BombsState.Launch(b.x(), b.y(), b.z(), 0, (float) b.diameterM(), (float) b.densityKgPerM3(),
                (float) b.drag(), (float) b.speedMPerS(), (float) b.polarRad(), (float) b.azimuthRad(), (float) b.reducedDragM(),
                (float) b.landYM(), (float) b.temperatureC(), (float) Math.min(b.glowS(), Float.MAX_VALUE), sizeBlocks, (float) b.secondsPerTick(),
                Palette.SilicaClass.of(b.silicaWt()).ordinal(), 0);
    }

    /** Levels of the air table a launch is sent with: past the top of its flight, so the client reads the air the server flew it through. */
    static int levels(BombLaunch b) {
        return Math.min(255, (int) Math.ceil(b.apexM() / BombsState.SPACING_M) + 2);
    }

    /** The air table the mod gets with a launch. */
    public static BombsState.Air air(BombLaunch b) {
        return BombsState.Air.of(b.metresPerBlock(), b.air()::at, levels(b));
    }

    /** Bombs that cooled under the Draper point show their cold look. Before the displays' planner, each tick. */
    public void tick(long now) {
        while (!changes.isEmpty() && changes.peek().tick <= now) {
            Change c = changes.poll();
            if (displays.contains(c.id)) displays.look(c.id, c.look);
        }
    }

    /** Looks waiting to change. */
    public int pending() {
        return changes.size();
    }
}
