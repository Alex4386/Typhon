package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.visual.BombsState;
import me.alex4386.typhon.core.visual.EffectsState;
import me.alex4386.typhon.core.visual.FeaturesState;
import me.alex4386.typhon.core.visual.GasState;
import me.alex4386.typhon.core.visual.HeatSlice;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.InspectCells;
import me.alex4386.typhon.core.visual.InspectState;
import me.alex4386.typhon.core.visual.MagmaCellsState;
import me.alex4386.typhon.core.visual.PaletteSection;
import me.alex4386.typhon.core.visual.PdcState;
import me.alex4386.typhon.core.visual.PlumbingState;
import me.alex4386.typhon.core.visual.Reassembler;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualMessage;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.visual.VolcanoVisual;
import me.alex4386.typhon.fabric.TyphonMod;
import me.alex4386.typhon.fabric.VisualPayload;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The client half of the mod: says hello to the server, keeps the eruption state it sends, and draws
 * from it. The server is the integrated one, a Fabric server with this mod, or a Paper server with
 * the Typhon plugin; all three speak {@link VisualProtocol}.
 *
 * Drawn so far: the eruption column and its umbrella as a raymarched volume ({@link ColumnRenderer}; as particles
 * along the solved centreline where that pass is off), the lava fountain as particles, the bombs ({@link ClientBombs}), the inspect panel
 * ({@link InspectHud}), the mod's blocks in place of a server's stand-ins ({@link ClientPalette}), and density currents: their
 * cells as particles, their co-PDC plumes as columns ({@link #pdc}).
 * Not drawn: lava cells, and the subsurface streams (plumbing, magma cells, heat slices, gas), the features and the effects, although
 * they are received and kept ({@link #subsurface}) for the screens and renderers of later stages.
 */
public final class TyphonClient implements ClientModInitializer {
    /**
     * A state older than this many client ticks is no longer drawn: the server stopped sending it (volcano deleted).
     * Ticks, not seconds: they slow down with {@code /tick rate} as the server's sending does, and stop in a paused game.
     * shortcut: a server lagging below 2 ticks per second still outruns it, since the client cannot tell that
     * from silence; send the removal itself when the protocol next changes.
     */
    private static final long STALE_TICKS = 100;

    /** A volcano's last state and when it arrived ({@link #ticks}). */
    public record Received(VolcanoVisual visual, long atTick) {}

    public static TyphonConfig config = new TyphonConfig();
    /** Last state of each volcano, by name. Client thread only. */
    public static final Map<String, Received> volcanoes = new LinkedHashMap<>();
    /** What the server called itself in its hello, or null while it has not answered. */
    public static String serverSoftware = null;

    /** The last message of each subsurface stream by its key (volcano uid, section or patch key), and the features and effects. Client thread only. */
    public static final Map<Long, PlumbingState> plumbing = new java.util.HashMap<>();
    public static final Map<Long, MagmaCellsState> magma = new java.util.HashMap<>();
    public static final Map<Long, HeatSlice> heat = new java.util.HashMap<>();
    public static final Map<Long, GasState> gas = new java.util.HashMap<>();
    public static FeaturesState features;
    public static EffectsState effects;
    /** The density currents last sent ({@code PDC}), or null, and their co-PDC plumes as vents the column renderer draws. */
    public static PdcState pdc;
    private static List<VentVisual> coPlumes = List.of();
    private static long pdcAt;
    private static final Reassembler parts = new Reassembler();

    private static boolean helloPending = false;
    /** Client ticks of running game so far. */
    private static long ticks = 0;
    /** The level the kept states belong to: a state does not say its dimension, the server sends only the player's. */
    private static ClientLevel stateLevel = null;
    private static final Random RANDOM = new Random();

    @Override
    public void onInitializeClient() {
        config = TyphonConfig.load();

        ClientPlayNetworking.registerGlobalReceiver(VisualPayload.TYPE, (payload, context) -> onMessage(payload));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> helloPending = true);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            volcanoes.clear();
            subsurface();
            parts.clear();
            InspectHud.clear();
            ClientPalette.clear();
            ClientBombs.clear();
            serverSoftware = null;
            helloPending = false;
        });
        ClientChunkEvents.CHUNK_LOAD.register(ClientPalette::chunkLoaded);
        ClientTickEvents.END_CLIENT_TICK.register(TyphonClient::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "debug"), TyphonClient::debugOverlay);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "inspect"), InspectHud::draw);
        InspectHud.registerKeys();
        ColumnRenderer.register();
    }

    private static void onMessage(VisualPayload payload) {
        try {
            VisualMessage message = parts.accept(payload.data(), System.currentTimeMillis());
            if (message == null) return; // a piece of a longer message
            // a state is taken without a hello before it: only this client's hello makes a server send one
            if (!(message instanceof Hello)) keepFor(Minecraft.getInstance().level); // before the first tick in a new dimension too
            switch (message) {
                case Hello hello -> {
                    serverSoftware = hello.software();
                    TyphonMod.LOGGER.info("Server runs {} and speaks visual protocol {}", hello.software(), hello.version());
                }
                case VolcanoVisual visual -> volcanoes.put(visual.volcano(), new Received(visual, ticks));
                case InspectState state -> InspectHud.received(state, ticks);
                case InspectCells cells -> InspectHud.overlay.cells(cells);
                case PlumbingState p -> plumbing.put(p.volcanoUid(), p);
                case MagmaCellsState m -> magma.put(m.sectionKey(), m);
                case HeatSlice h -> heat.put(h.sectionKey(), h);
                case GasState g -> gas.put(g.patchKey(), g);
                case FeaturesState f -> features = f;
                case EffectsState e -> effects = e;
                case PaletteSection p -> ClientPalette.received(Minecraft.getInstance().level, p);
                case BombsState b -> {
                    if (config.render) ClientBombs.received(Minecraft.getInstance().level, b);
                }
                case PdcState p -> {
                    boolean none = p.cells().isEmpty() && p.plumes().isEmpty();
                    pdc = none ? null : p;
                    pdcAt = ticks;
                    java.util.ArrayList<VentVisual> vents = new java.util.ArrayList<>(p.plumes().size());
                    for (PdcState.CoPlume c : p.plumes())
                        vents.add(new VentVisual("co-pdc", c.x(), c.y(), c.z(), c.plume().baseRadius(), true, null,
                                new VentVisual.UnrestVisual(0, 0, 0, 0), c.plume(), null, List.of()));
                    coPlumes = List.copyOf(vents);
                }
                default -> {} // nothing else is sent to a client
            }
        } catch (IOException e) {
            TyphonMod.LOGGER.warn("Dropped a {} message that could not be read: {}", VisualProtocol.CHANNEL, e.getMessage());
        }
    }

    /** Forgets the subsurface streams and the density currents: another server or dimension. */
    private static void subsurface() {
        plumbing.clear();
        magma.clear();
        heat.clear();
        gas.clear();
        features = null;
        effects = null;
        pdc = null;
        coPlumes = List.of();
    }

    /** The co-PDC plumes now, as vents: the column renderer and the particle fallback draw them as a vent's column. */
    public static List<VentVisual> coPlumes() {
        return coPlumes;
    }

    /** Drops what was kept for another dimension (or none): it is at that one's coordinates. */
    private static void keepFor(ClientLevel level) {
        if (level == stateLevel) return;
        volcanoes.clear();
        subsurface();
        InspectHud.clear();
        ClientPalette.clear(); // the new level's chunks arrive fresh, and the server sends its sections again
        parts.clear(); // a stream the old dimension's viewer did not finish never will
        ClientBombs.clear();
        stateLevel = level;
    }

    /**
     * Dev check without a world (environment TYPHON_COLUMN_SHADER_CHECK=1): once the resources have loaded, compile
     * the column pipelines, log the result and quit.
     */
    private static boolean shaderCheck = "1".equals(System.getenv("TYPHON_COLUMN_SHADER_CHECK"));

    private static void tick(Minecraft client) {
        if (shaderCheck && client.isGameLoadFinished()) {
            shaderCheck = false;
            TyphonMod.LOGGER.info("Typhon column shader check: {}", ColumnRenderer.precompile() ? "compiled" : "FAILED");
            client.stop();
        }
        if (helloPending && client.getConnection() != null) {
            // One tick after joining, not in the join event: a Paper server only sends on channels the client has
            // registered, and Fabric sends that registration right after the join event. A server without Typhon
            // ignores the hello.
            helloPending = false;
            ClientPlayNetworking.send(new VisualPayload(new Hello(VisualProtocol.VERSION, "typhon-fabric " + TyphonMod.version())));
        }

        ClientLevel level = client.level;
        keepFor(level);
        if (level == null || client.player == null || client.isPaused()) return;
        ticks++;
        InspectHud.keys(ticks);
        volcanoes.values().removeIf(received -> ticks - received.atTick() > STALE_TICKS);
        if (pdc != null && ticks - pdcAt > STALE_TICKS) {
            pdc = null;
            coPlumes = List.of();
        }
        ClientBombs.tick(level);
        if (!config.render) return;

        double reach = client.options.getEffectiveRenderDistance() * 16.0;
        boolean volume = ColumnRenderer.drawing();
        for (Received received : volcanoes.values()) {
            for (VentVisual vent : received.visual().vents()) {
                double dx = vent.x() - client.player.getX(), dz = vent.z() - client.player.getZ();
                if (dx * dx + dz * dz > reach * reach) continue;
                if (vent.plume() != null && !volume) plume(level, vent, vent.plume());
                if (vent.fountain() != null) {
                    if (vent.fountain().segments().isEmpty()) column(level, ParticleTypes.FLAME, vent, vent.fountain().height(), vent.craterRadius(), 0, 0.1);
                    else curtain(level, vent, vent.fountain());
                }
            }
        }
        if (!volume) for (VentVisual plume : coPlumes) plume(level, plume, plume.plume());
        if (pdc != null) currents(level, pdc);
    }

    /**
     * The cells a density current is passing, as particles spread over them: grey ash up to the surge's height, thicker
     * where it is denser, and dark smoke low over the dense layer. {@code plumeParticlesPerTick} in all, shared by the cells.
     */
    private static void currents(ClientLevel level, PdcState state) {
        List<PdcState.Cell> cells = state.cells();
        if (cells.isEmpty()) return;
        int side = state.cellBlocks();
        for (int i = 0; i < config.plumeParticlesPerTick; i++) {
            PdcState.Cell c = cells.get(RANDOM.nextInt(cells.size()));
            double x = c.x() + RANDOM.nextDouble() * side, z = c.z() + RANDOM.nextDouble() * side;
            if (c.denseHeight() > 0 && (c.surgeHeight() <= 0 || RANDOM.nextBoolean())) {
                level.addAlwaysVisibleParticle(ParticleTypes.LARGE_SMOKE, true, x, c.y() + 1 + RANDOM.nextDouble() * Math.max(1, c.denseHeight()), z,
                        0, 0.02, 0);
            } else if (c.surgeHeight() > 0) {
                // a denser surge is drawn more often: a share by its density against a kilogram per cubic metre (presentation)
                if (RANDOM.nextDouble() > Math.min(1, c.surgeDensity())) continue;
                level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, true, x, c.y() + 1 + RANDOM.nextDouble() * c.surgeHeight(), z,
                        0, 0.01, 0);
            }
        }
    }

    /**
     * The fallback where {@link ColumnRenderer} is off or cannot run: the column as particles along the centreline
     * the server solved, as wide as the plume is there, and the umbrella as a disc at the neutral height; steam-rich
     * columns white, ash grey. Limited to the render distance.
     */
    private static void plume(ClientLevel level, VentVisual vent, VentVisual.Plume plume) {
        List<VentVisual.PlumePoint> line = plume.centreline();
        if (line.size() < 2) return;
        ParticleOptions particle = plume.steamShare() > 0.5 ? ParticleTypes.CLOUD : ParticleTypes.CAMPFIRE_SIGNAL_SMOKE;
        int umbrella = plume.neutralHeight() > 0 && plume.umbrellaRadius() > 0 ? config.plumeParticlesPerTick / 3 : 0;
        for (int i = 0; i < config.plumeParticlesPerTick - umbrella; i++) {
            double f = RANDOM.nextDouble() * (line.size() - 1);
            int j = (int) f;
            double w = f - j;
            VentVisual.PlumePoint a = line.get(j), b = line.get(j + 1);
            double r = (a.radius() + w * (b.radius() - a.radius())) * Math.sqrt(RANDOM.nextDouble()), angle = RANDOM.nextDouble() * 2 * Math.PI;
            // always visible: vanilla drops ordinary particles beyond 32 blocks
            level.addAlwaysVisibleParticle(particle, true, vent.x() + a.dx() + w * (b.dx() - a.dx()) + r * Math.cos(angle),
                    vent.y() + a.dy() + w * (b.dy() - a.dy()), vent.z() + a.dz() + w * (b.dz() - a.dz()) + r * Math.sin(angle), 0, 0.07, 0);
        }
        // the umbrella centres on the axis where it crosses the neutral height
        double cx = 0, cz = 0;
        for (int j = 0; j + 1 < line.size(); j++) {
            VentVisual.PlumePoint a = line.get(j), b = line.get(j + 1);
            if (b.dy() >= plume.neutralHeight()) {
                double w = b.dy() > a.dy() ? (plume.neutralHeight() - a.dy()) / (b.dy() - a.dy()) : 0;
                cx = a.dx() + w * (b.dx() - a.dx());
                cz = a.dz() + w * (b.dz() - a.dz());
                break;
            }
        }
        for (int i = 0; i < umbrella; i++) {
            double r = plume.umbrellaRadius() * Math.sqrt(RANDOM.nextDouble()), angle = RANDOM.nextDouble() * 2 * Math.PI;
            double h = plume.neutralHeight() + (RANDOM.nextDouble() - 0.5) * plume.umbrellaThickness();
            level.addAlwaysVisibleParticle(particle, true, vent.x() + cx + r * Math.cos(angle), vent.y() + h,
                    vent.z() + cz + r * Math.sin(angle), plume.windX() * 0.05, 0, plume.windZ() * 0.05);
        }
    }

    /**
     * shortcut: a column of the simulated height and spread, filled with vanilla particles spread evenly over
     * its height, so a tall plume is thin; replace with a mesh or custom particles when the plume gets its own look.
     */
    private static void column(ClientLevel level, ParticleOptions particle, VentVisual vent, double height,
            double baseRadius, double spread, double riseSpeed) {
        for (int i = 0; i < config.plumeParticlesPerTick; i++) {
            double h = RANDOM.nextDouble() * height;
            double r = (baseRadius + spread * h) * Math.sqrt(RANDOM.nextDouble()), angle = RANDOM.nextDouble() * 2 * Math.PI;
            // always visible: vanilla drops ordinary particles beyond 32 blocks
            level.addAlwaysVisibleParticle(particle, true, vent.x() + r * Math.cos(angle), vent.y() + h,
                    vent.z() + r * Math.sin(angle), 0, riseSpeed, 0);
        }
    }

    /**
     * A fissure's curtain of fire: flame particles along each segment, up to the fountain's height. The
     * particles a vent gets ({@code plumeParticlesPerTick}) are shared among the segments by the flow each
     * carries, so the wide middle of a fissure burns brightest; some are lava drops thrown off it.
     */
    private static void curtain(ClientLevel level, VentVisual vent, VentVisual.Fountain fountain) {
        List<VentVisual.CurtainSegment> segments = fountain.segments();
        double total = 0;
        for (VentVisual.CurtainSegment s : segments) total += Math.max(0, s.share());
        if (!(total > 0)) return;
        for (int i = 0; i < config.plumeParticlesPerTick; i++) {
            // a segment by its share of the flow
            double pick = RANDOM.nextDouble() * total;
            VentVisual.CurtainSegment s = segments.get(segments.size() - 1);
            for (VentVisual.CurtainSegment c : segments) {
                pick -= Math.max(0, c.share());
                if (pick < 0) {
                    s = c;
                    break;
                }
            }
            double along = (2 * RANDOM.nextDouble() - 1) * s.halfLength(), across = RANDOM.nextDouble() - 0.5;
            double cos = Math.cos(s.strike()), sin = Math.sin(s.strike());
            double x = vent.x() + s.dx() + along * cos - across * sin, z = vent.z() + s.dz() + along * sin + across * cos;
            double h = RANDOM.nextDouble() * fountain.height();
            // always visible: vanilla drops ordinary particles beyond 32 blocks
            level.addAlwaysVisibleParticle(i % 8 == 0 ? ParticleTypes.LAVA : ParticleTypes.FLAME, true, x, vent.y() + h, z, 0, 0.1, 0);
        }
    }

    private static void debugOverlay(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft client = Minecraft.getInstance();
        if (!config.debugOverlay || client.player == null || client.getDebugOverlay().showDebugScreen()) return;
        int y = 4;
        graphics.text(client.font, "Typhon: server " + (serverSoftware == null ? "has not answered" : serverSoftware)
                + ", " + volcanoes.size() + " volcano(es), " + ClientBombs.count() + " bomb(s), " + ClientPalette.overlay.size() + " palette section(s), "
                + ClientPalette.swaps + " block(s) swapped", 4, y, 0xFFFFFFFF, true);
        for (Received received : volcanoes.values()) {
            for (VentVisual vent : received.visual().vents()) {
                y += 10;
                VentVisual.UnrestVisual unrest = vent.unrest();
                graphics.text(client.font, String.format("%s/%s: %s, alert %d, %.1f quakes/day, uplift %.3f m, gas %.1f kg/s,"
                                + " plume %s, fountain %s, %.0f blocks away", received.visual().volcano(), vent.name(),
                        vent.erupting() ? "erupting " + (vent.style() == null ? "" : vent.style()) : "quiet",
                        unrest.alertLevel(), unrest.quakesPerDay(), unrest.upliftM(), unrest.gasFluxKgPerS(),
                        vent.plume() == null ? "none" : String.format("%.0f blocks", vent.plume().height()),
                        vent.fountain() == null ? "none" : String.format("%.0f blocks", vent.fountain().height()),
                        Math.sqrt(client.player.distanceToSqr(vent.x(), vent.y(), vent.z()))), 4, y, 0xFFFFFFFF, true);
            }
        }
    }
}
