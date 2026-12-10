package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSession;
import me.alex4386.typhon.core.inspect.InspectView;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.InspectControl;
import me.alex4386.typhon.core.visual.Viewer;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.visual.VisualMessage;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;

import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.BlockEvents;
import net.fabricmc.fabric.api.event.player.ItemEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The Fabric side of the core's visual feed and inspect tool. Every tick, each player whose client
 * said hello or who has inspect on is reported to their dimension's feed (position, view distance,
 * the block they look at) and handed what the feed has for them: payloads for the mod, and for a
 * vanilla client the inspect view as action bar, boss bar and dust on the marked blocks, sent to that
 * player only. The inspect tool is a recovery compass tagged in its custom data: right click = next
 * layer (sneaking: previous), left click on a block = pin, sneak + scroll = probe depth. Server
 * thread only.
 */
public final class FabricInspect {
    private FabricInspect() {}

    /** The custom-data key and value that make an item the inspect tool. */
    public static final String TAG = "typhon_tool", TOOL = "inspect";

    /** Players who said hello, with the protocol version agreed with them. */
    static final Map<UUID, Integer> modPlayers = new HashMap<>();
    /** The dimension each reported player's viewer lives in. */
    private static final Map<UUID, TyphonMod.Dimension> reported = new HashMap<>();
    private static final Map<UUID, ServerBossEvent> bars = new HashMap<>();
    /** The hotbar slot each inspecting player had selected last tick. */
    private static final Map<UUID, Integer> slots = new HashMap<>();
    private static final BossEvent.BossBarColor[] COLOURS = BossEvent.BossBarColor.values();
    /** Messages sent by this server since it started, for tests. */
    public static long sent;

    public static ItemStack tool() {
        ItemStack stack = new ItemStack(Items.RECOVERY_COMPASS);
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG, TOOL);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.ITEM_NAME, Component.literal("Inspect"));
        stack.set(DataComponents.RARITY, Rarity.EPIC);
        return stack;
    }

    public static boolean isTool(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && TOOL.equals(data.copyTag().getStringOr(TAG, ""));
    }

    /** Puts the tool into the player's inventory unless they carry one. */
    public static boolean give(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (isTool(inventory.getItem(i))) return false;
        return inventory.add(tool());
    }

    /** Server tick of each player's last right click on a block with the tool: the use-item packet that follows it is the same click. */
    private static final java.util.Map<java.util.UUID, Integer> clickedBlock = new java.util.HashMap<>();

    static void register() {
        // these run on a client with the mod too (singleplayer, or a modded client): there they only let the click through to the server
        ItemEvents.USE.register((level, player, hand) -> {
            if (!(player instanceof ServerPlayer sp) || !isTool(player.getItemInHand(hand))) return null;
            Integer at = clickedBlock.remove(sp.getUUID());
            if (at == null || at != tick(sp)) cycle(sp);
            return InteractionResult.SUCCESS_SERVER;
        });
        BlockEvents.USE_ITEM_ON.register((stack, state, level, pos, player, hand, hit) -> {
            if (!isTool(stack)) return null;
            // on the client: consumed, so no second (use-item) packet follows the block click
            if (!(player instanceof ServerPlayer sp)) return InteractionResult.SUCCESS;
            clickedBlock.put(sp.getUUID(), tick(sp)); // a vanilla client sends the use-item packet anyway
            cycle(sp);
            return InteractionResult.SUCCESS_SERVER;
        });
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> {
            if (!isTool(player.getItemInHand(hand))) return InteractionResult.PASS;
            // on the client: consumed, so the attack is sent to the server, which pins and breaks nothing
            if (!(player instanceof ServerPlayer sp)) return InteractionResult.SUCCESS;
            pin(sp, pos.getX(), pos.getY(), pos.getZ());
            return InteractionResult.FAIL; // the tool never breaks a block
        });
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> !isTool(player.getMainHandItem()));
    }

    private static int tick(ServerPlayer player) {
        return ((net.minecraft.server.level.ServerLevel) player.level()).getServer().getTickCount();
    }

    /** The session of a player who has inspect on, or null. */
    private static InspectSession on(ServerPlayer player) {
        InspectSession s = TyphonMod.dimension(player.level()).runtime().inspect.find(player.getUUID());
        return s != null && s.on ? s : null;
    }

    private static void cycle(ServerPlayer player) {
        WorldRuntime runtime = TyphonMod.dimension(player.level()).runtime();
        if (on(player) == null) {
            player.sendOverlayMessage(Component.literal("Inspect is off: /typhon inspect on"));
            return;
        }
        InspectLayer layer = runtime.inspect.cycle(player.getUUID(), player.isShiftKeyDown() ? -1 : 1);
        player.sendOverlayMessage(Component.literal("Inspect: " + Inspector.title(layer)));
    }

    private static void pin(ServerPlayer player, int x, int y, int z) {
        InspectSession s = on(player);
        if (s == null) return;
        int n = TyphonMod.dimension(player.level()).runtime().inspect.togglePin(player.getUUID(), x, y - s.probeDepth, z);
        player.sendSystemMessage(Component.literal(n > 0 ? "Pin " + n + " at " + x + " " + (y - s.probeDepth) + " " + z + "."
                : n < 0 ? "Removed pin " + -n + "." : "All pins are taken: /typhon inspect unpin <n|all>"));
    }

    /** A message from a client: its hello, or an inspect control. */
    public static void onMessage(ServerPlayer player, VisualPayload payload) {
        VisualMessage message;
        try {
            message = VisualProtocol.decode(payload.data());
        } catch (IOException e) {
            return; // broken: ignore, as any other unknown payload
        }
        if (message instanceof Hello hello) {
            int version = VisualProtocol.agree(hello.version());
            if (version == 0) return;
            modPlayers.put(player.getUUID(), version);
            ServerPlayNetworking.send(player, new VisualPayload(new Hello(version, "typhon-fabric " + TyphonMod.version())));
            viewer(player).mod(version);
        } else if (message instanceof InspectControl control && modPlayers.containsKey(player.getUUID())) {
            boolean permitted = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(player.createCommandSourceStack());
            TyphonMod.dimension(player.level()).runtime().inspect.control(player.getUUID(), control, permitted, System.currentTimeMillis());
        }
    }

    /** The viewer of a player in their dimension's feed, moved along with their session when they changed dimensions. */
    static Viewer viewer(ServerPlayer player) {
        UUID id = player.getUUID();
        TyphonMod.Dimension now = TyphonMod.dimension(player.level()), was = reported.put(id, now);
        WorldRuntime runtime = now.runtime();
        if (was != now) {
            InspectSession session = null;
            if (was != null && !was.runtime().closed()) {
                session = was.runtime().inspect.take(id);
                was.runtime().feed.remove(id);
            }
            runtime.feed.viewer(id).mod(modPlayers.getOrDefault(id, 0));
            if (session != null) {
                runtime.inspect.adopt(id, session);
                runtime.inspect.toggle(id, session.on);
            }
        }
        return runtime.feed.viewer(id);
    }

    /** Before the dimensions tick: where each reported player is and what they look at. */
    public static void report(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            InspectSession s = TyphonMod.dimension(player.level()).runtime().inspect.find(id);
            boolean inspecting = s != null && s.on;
            if (!inspecting && !modPlayers.containsKey(id) && !reported.containsKey(id)) continue;
            Viewer v = viewer(player);
            v.at(player.getX(), player.getEyeY(), player.getZ(), player.requestedViewDistance() * 16);
            if (inspecting) {
                HitResult hit = player.pick(Inspector.REACH, 1f, true);
                boolean block = hit instanceof BlockHitResult found && found.getType() == HitResult.Type.BLOCK;
                net.minecraft.core.BlockPos at = block ? ((BlockHitResult) hit).getBlockPos() : net.minecraft.core.BlockPos.ZERO;
                v.look(block, at.getX(), at.getY(), at.getZ());
                scroll(player, s);
            } else {
                slots.remove(id);
            }
            TyphonMod.dimension(player.level()).runtime().feed.seen(v);
        }
    }

    /** Sneaking and scrolling away from the tool: one block deeper or shallower, and the tool stays in hand. */
    private static void scroll(ServerPlayer player, InspectSession s) {
        int now = player.getInventory().getSelectedSlot();
        Integer before = slots.put(player.getUUID(), now);
        if (before == null || before == now || !player.isShiftKeyDown() || !isTool(player.getInventory().getItem(before))) return;
        int step = Math.floorMod(now - before + 4, 9) - 4;
        int depth = TyphonMod.dimension(player.level()).runtime().inspect.depth(player.getUUID(), s.probeDepth + Integer.signum(step));
        player.getInventory().setSelectedSlot(before);
        player.connection.send(new ClientboundSetHeldSlotPacket(before));
        slots.put(player.getUUID(), before);
        player.sendOverlayMessage(Component.literal(depth == 0 ? "Probe: the block you look at" : "Probe: " + depth + " blocks below"));
    }

    /** After the dimensions tick: what the feed has for each reported player. */
    public static void drain(MinecraftServer server) {
        for (var it = reported.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, TyphonMod.Dimension> e = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null || e.getValue().runtime().closed()) {
                it.remove();
                continue;
            }
            WorldRuntime runtime = e.getValue().runtime();
            runtime.feed.drain(e.getKey(), out(player));
            InspectSession s = runtime.inspect.find(e.getKey());
            if ((s == null || !s.on) && !modPlayers.containsKey(e.getKey()) && !bars.containsKey(e.getKey())) {
                runtime.feed.remove(e.getKey());
                it.remove();
            }
        }
    }

    private static VisualFeed.Out out(ServerPlayer player) {
        return new VisualFeed.Out() {
            @Override
            public void send(byte[] message) {
                sent++;
                ServerPlayNetworking.send(player, new VisualPayload(message));
            }

            @Override
            public void show(InspectView view) {
                FabricInspect.show(player, view);
            }

            @Override
            public void hide() {
                ServerBossEvent bar = bars.remove(player.getUUID());
                if (bar != null) bar.removeAllPlayers();
            }
        };
    }

    /** The view of a vanilla client: action bar, boss bar, and dust on the edges of the marked blocks, for this player only. */
    static void show(ServerPlayer player, InspectView view) {
        player.sendOverlayMessage(Component.literal(view.actionBar()));
        BossEvent.BossBarColor colour = COLOURS[Math.clamp(view.barColour(), 0, COLOURS.length - 1)];
        ServerBossEvent bar = bars.get(player.getUUID());
        if (bar == null) {
            bar = new ServerBossEvent(UUID.randomUUID(), Component.literal(view.barTitle()), colour, BossEvent.BossBarOverlay.PROGRESS);
            bars.put(player.getUUID(), bar);
            bar.addPlayer(player);
        } else {
            bar.setName(Component.literal(view.barTitle()));
            bar.setColor(colour);
        }
        bar.setProgress(Math.clamp(view.barFraction(), 0f, 1f));
        ServerLevel level = player.level();
        int[] m = view.markers();
        for (int i = 0; i + 3 < m.length; i += 4) {
            DustParticleOptions dust = new DustParticleOptions(m[i + 3] & 0xFFFFFF, 0.7f);
            for (int a = 0; a <= 2; a++)
                for (int b = 0; b <= 2; b++)
                    for (int c = 0; c <= 2; c++) {
                        if ((a == 1 ? 1 : 0) + (b == 1 ? 1 : 0) + (c == 1 ? 1 : 0) > 1) continue; // corners and edge midpoints
                        level.sendParticles(player, dust, true, false, m[i] + a * 0.5, m[i + 1] + b * 0.5, m[i + 2] + c * 0.5, 1, 0, 0, 0, 0);
                    }
        }
    }

    /** The player left the server. */
    public static void quit(ServerPlayer player) {
        UUID id = player.getUUID();
        modPlayers.remove(id);
        slots.remove(id);
        ServerBossEvent bar = bars.remove(id);
        if (bar != null) bar.removeAllPlayers();
        TyphonMod.Dimension in = reported.remove(id);
        if (in != null && !in.runtime().closed()) {
            in.runtime().inspect.quit(id);
            in.runtime().feed.remove(id);
        }
        TyphonMod.Dimension now = TyphonMod.opened(player.level());
        if (now != null && now != in) now.runtime().inspect.quit(id);
    }

    static void clear() {
        modPlayers.clear();
        reported.clear();
        bars.clear();
        slots.clear();
        clickedBlock.clear();
    }

    /** Whether a player is reported to the feed (has the mod or inspect on), for tests. */
    public static boolean reported(UUID player) {
        return reported.containsKey(player);
    }

    /** Pretends a player's client said hello (game tests have no client). */
    public static void hello(ServerPlayer player, int version) {
        modPlayers.put(player.getUUID(), version);
        viewer(player).mod(version);
    }

    /** Whether a player is shown the inspect boss bar, for tests. */
    public static boolean barShown(UUID player) {
        return bars.containsKey(player);
    }
}
