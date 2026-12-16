package me.alex4386.typhon.fabric;

import com.mojang.math.Transformation;
import eu.pb4.polymer.virtualentity.api.ElementHolder;
import eu.pb4.polymer.virtualentity.api.VirtualEntityUtils;
import eu.pb4.polymer.virtualentity.api.attachment.ManualAttachment;
import eu.pb4.polymer.virtualentity.api.elements.BlockDisplayElement;
import eu.pb4.polymer.virtualentity.api.elements.DisplayElement;
import eu.pb4.polymer.virtualentity.api.elements.ItemDisplayElement;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Brightness;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The core's virtual displays on Fabric, through polymer-virtual-entity: packets only, no entity in the
 * level. Each display a player is sent is one {@link ElementHolder} watched by that player alone, on a
 * {@link ManualAttachment} whose position is the last keyframe: the core decides what each player gets
 * and when (its queued records), and Polymer turns a record into packets (ids from the vanilla counter,
 * the spawn as one bundle, a relative move or a position sync for a keyframe).
 *
 * <p>All of it runs on the server thread: players are reported before the dimensions tick and drained
 * after.
 */
public final class FabricDisplays {
    private FabricDisplays() {}

    /**
     * Wire bytes of Polymer's records for a block display: spawn bundle, entity data, keyframe (a
     * relative move when the step is under 8 blocks), remove packet and each id. Measured by the game test
     * {@code virtualDisplaysReachAVanillaClientAndNotAModClient} with the game's packet codec.
     */
    public static final VirtualDisplay.Costs COSTS = new VirtualDisplay.Costs(112, 17, 11, 0, 5);

    /** What one player has: per core display, its holder and the position of its last keyframe. */
    private static final class Shown {
        ElementHolder holder;
        DisplayElement element;
        Vec3 pos;
    }

    private static final Map<UUID, Int2ObjectOpenHashMap<Shown>> shown = new HashMap<>();
    /** The dimension each player was last reported to. */
    private static final Map<UUID, TyphonMod.Dimension> reported = new HashMap<>();
    private static final Map<String, BlockState> BLOCKS = new HashMap<>();

    /** A dimension's runtime is open: its displays are keyed by ids from the vanilla counter. */
    static void attach(WorldRuntime runtime) {
        runtime.displays.host(VirtualEntityUtils::requestEntityId, COSTS);
    }

    /** Before the dimensions tick: where every player is, where they look, and whether their client has the mod. */
    public static void report(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            TyphonMod.Dimension now = TyphonMod.dimension(player.level()), was = reported.put(id, now);
            if (was != null && was != now) leave(id, was);
            DisplayViewer v = now.runtime().displays.viewer(id);
            v.at(player.getX(), player.getEyeY(), player.getZ(), player.getYRot(), player.getXRot(), player.requestedViewDistance() * 16);
            v.mod(FabricInspect.modPlayers.containsKey(id) || ServerPlayNetworking.canSend(player, VisualPayload.TYPE));
            v.feet(player.getY());
            now.runtime().displays.seen(v);
        }
    }

    /** After the dimensions tick: what the planner queued for each player. */
    public static void drain(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            TyphonMod.Dimension in = reported.get(player.getUUID());
            if (in == null || in.runtime().closed()) continue;
            in.runtime().displays.drain(player.getUUID(), out(player, in.level()));
            // the blocks under the player that a raft covers: an invisible shulker in each (products P15d)
            DisplayViewer v = in.runtime().displays.find(player.getUUID());
            if (v != null) FabricRaftTops.update(player, in.level(), v.tops());
        }
    }

    /** The player left the server. */
    public static void quit(ServerPlayer player) {
        TyphonMod.Dimension was = reported.remove(player.getUUID());
        if (was != null) leave(player.getUUID(), was);
    }

    static void clear() {
        shown.clear();
        reported.clear();
        FabricRaftTops.clearAll();
    }

    /**
     * The player is no longer in a dimension: its client dropped the entities there. The holders let go
     * of the player (a removal the client ignores, or none once the connection is closed).
     */
    private static void leave(UUID id, TyphonMod.Dimension was) {
        Int2ObjectOpenHashMap<Shown> mine = shown.remove(id);
        if (mine != null) for (Shown s : mine.values()) s.holder.destroy();
        FabricRaftTops.clear(id);
        if (!was.runtime().closed()) was.runtime().displays.leave(id);
    }

    /** The displays a player has, for tests. */
    public static int shownCount(UUID player) {
        Int2ObjectOpenHashMap<Shown> mine = shown.get(player);
        return mine == null ? 0 : mine.size();
    }

    /** The entity ids Polymer gave a player's display, for tests; empty if they do not have it. */
    public static it.unimi.dsi.fastutil.ints.IntList entityIds(UUID player, int display) {
        Int2ObjectOpenHashMap<Shown> mine = shown.get(player);
        Shown s = mine == null ? null : mine.get(display);
        return s == null ? it.unimi.dsi.fastutil.ints.IntList.of() : s.holder.getEntityIds();
    }

    static VirtualDisplay.Out out(ServerPlayer player, ServerLevel level) {
        Int2ObjectOpenHashMap<Shown> mine = shown.computeIfAbsent(player.getUUID(), k -> new Int2ObjectOpenHashMap<>());
        return new VirtualDisplay.Out() {
            @Override
            public void spawn(int id, DisplayLook look, double x, double y, double z, int interpolationTicks) {
                Shown old = mine.remove(id);
                if (old != null) old.holder.destroy();
                Shown s = new Shown();
                s.element = element(look);
                apply(s.element, look, interpolationTicks);
                s.holder = new ElementHolder();
                s.holder.addElement(s.element);
                s.pos = new Vec3(x, y, z);
                new ManualAttachment(s.holder, level, () -> s.pos);
                // a tick with nobody watching clears the element's dirty data, which the spawn carries
                // anyway; otherwise the first keyframe would send it all again
                s.holder.tick();
                s.holder.startWatching(player.connection);
                mine.put(id, s);
            }

            @Override
            public void data(int id, DisplayLook look, int interpolationTicks) {
                Shown s = mine.get(id);
                if (s == null) return;
                if (look.shape() == DisplayLook.Shape.BLOCK && s.element instanceof BlockDisplayElement b) b.setBlockState(block(look.id()));
                else if (look.shape() == DisplayLook.Shape.ITEM && s.element instanceof ItemDisplayElement i) i.setItem(item(look));
                apply(s.element, look, interpolationTicks);
                s.holder.tick();
            }

            @Override
            public void move(int id, double x, double y, double z) {
                Shown s = mine.get(id);
                if (s == null) return;
                s.pos = new Vec3(x, y, z);
                s.holder.tick();
            }

            @Override
            public void remove(int[] ids) {
                for (int id : ids) {
                    Shown s = mine.remove(id);
                    if (s != null) s.holder.destroy();
                }
            }
        };
    }

    private static DisplayElement element(DisplayLook look) {
        if (look.shape() == DisplayLook.Shape.BLOCK) return new BlockDisplayElement(block(look.id()));
        return new ItemDisplayElement(item(look));
    }

    private static void apply(DisplayElement e, DisplayLook look, int interpolationTicks) {
        e.setTransformation(new Transformation(new Vector3f(look.tx(), look.ty(), look.tz()),
                new Quaternionf(look.qx(), look.qy(), look.qz(), look.qw()), new Vector3f(look.sx(), look.sy(), look.sz()), new Quaternionf()));
        e.setInterpolationDuration(interpolationTicks);
        e.setTeleportDuration(interpolationTicks);
        e.setBrightness(look.brightness() < 0 ? null : new Brightness(look.brightness(), look.brightness()));
        // vanilla draws a display while it is within 64 × view range blocks (times the client's entity distance)
        e.setViewRange(look.rangeBlocks() / 64f);
    }

    private static BlockState block(String id) {
        return BLOCKS.computeIfAbsent(id, k -> {
            try {
                return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, k, false).blockState();
            } catch (Exception e) {
                return Blocks.STONE.defaultBlockState();
            }
        });
    }

    private static ItemStack item(DisplayLook look) {
        Item item = BuiltInRegistries.ITEM.getOptional(Identifier.tryParse(look.id())).orElse(Items.STONE);
        ItemStack stack = new ItemStack(item);
        if (look.itemModel() != null) stack.set(DataComponents.ITEM_MODEL, Identifier.parse(look.itemModel()));
        return stack;
    }
}
