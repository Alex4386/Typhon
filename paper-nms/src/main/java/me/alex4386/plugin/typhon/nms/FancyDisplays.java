package me.alex4386.plugin.typhon.nms;

import de.oliver.fancysitula.api.entities.FS_BlockDisplay;
import de.oliver.fancysitula.api.entities.FS_Display;
import de.oliver.fancysitula.api.entities.FS_ItemDisplay;
import de.oliver.fancysitula.api.entities.FS_RealPlayer;
import de.oliver.fancysitula.factories.EntityFactory;
import de.oliver.fancysitula.factories.PacketFactory;
import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.display.VirtualDisplay;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The core's virtual displays on Paper, through the vendored FancySitula: packets only, no entity in
 * the world. Ids come from the server's own entity counter. A keyframe is a teleport (owner decision of
 * 2026-12-11: teleport-only first, relative moves only if the measurements ask for them).
 */
public final class FancyDisplays {
    private FancyDisplays() {}

    private static final PacketFactory PACKETS = new PacketFactory();
    private static final EntityFactory ENTITIES = new EntityFactory(PACKETS);
    /** UUIDs of our displays: a fixed high half ("TyphonDV") and the entity id, the same every run. */
    private static final long UUID_HIGH = 0x547970686f6e4456L;

    private static final Map<String, BlockState> BLOCKS = new ConcurrentHashMap<>();
    private static final Map<String, ItemStack> ITEMS = new ConcurrentHashMap<>();

    /** Ids of a world's displays from the server's counter. */
    public static VirtualDisplay host(World world) {
        return () -> Bukkit.getUnsafe().nextEntityId(world);
    }

    /** What the records cost: a teleport per keyframe (the core's measured {@link Displays#TELEPORT_COSTS}). */
    public static VirtualDisplay.Costs costs() {
        return Displays.TELEPORT_COSTS;
    }

    /** Sends one player their records. On a thread that may send to the player. */
    public static VirtualDisplay.Out out(Player player) {
        FS_RealPlayer to = new FS_RealPlayer(player);
        return new VirtualDisplay.Out() {
            @Override
            public void spawn(int id, DisplayLook look, double x, double y, double z, int interpolationTicks) {
                FS_Display d = display(id, look, interpolationTicks);
                d.setLocation(x, y, z);
                ENTITIES.spawnEntityFor(to, d);
            }

            @Override
            public void data(int id, DisplayLook look, int interpolationTicks) {
                ENTITIES.setEntityDataFor(to, display(id, look, interpolationTicks));
            }

            @Override
            public void move(int id, double x, double y, double z) {
                FS_BlockDisplay d = new FS_BlockDisplay();
                d.setId(id);
                d.setLocation(x, y, z);
                ENTITIES.teleportEntityFor(to, d);
            }

            @Override
            public void remove(int[] ids) {
                List<Integer> list = new ArrayList<>(ids.length);
                for (int id : ids) list.add(id);
                ENTITIES.despawnEntitiesFor(to, list);
            }
        };
    }

    /** The entity of a display, with every data field its look sets. */
    static FS_Display display(int id, DisplayLook look, int interpolationTicks) {
        FS_Display d;
        if (look.shape() == DisplayLook.Shape.BLOCK) {
            FS_BlockDisplay b = new FS_BlockDisplay();
            b.setBlock(BLOCKS.computeIfAbsent(look.id(), k -> Bukkit.createBlockData(k).createBlockState()));
            d = b;
        } else {
            FS_ItemDisplay i = new FS_ItemDisplay();
            i.setItem(ITEMS.computeIfAbsent(look.id() + "|" + look.itemModel(), k -> item(look)));
            d = i;
        }
        d.setId(id);
        d.setUuid(new UUID(UUID_HIGH, id));
        d.setTransformationInterpolationStartDeltaTicks(0);
        d.setTransformationInterpolationDuration(interpolationTicks);
        d.setPosRotInterpolationDuration(interpolationTicks);
        d.setTranslation(new Vector3f(look.tx(), look.ty(), look.tz()));
        d.setScale(new Vector3f(look.sx(), look.sy(), look.sz()));
        d.setLeftRotation(new Quaternionf(look.qx(), look.qy(), look.qz(), look.qw()));
        d.setRightRotation(new Quaternionf());
        // vanilla packs block light into bits 4-7 and sky light into bits 20-23; -1 is "no override"
        d.setBrightnessOverride(look.brightness() < 0 ? -1 : look.brightness() << 4 | look.brightness() << 20);
        // vanilla draws a display while it is within 64 × view range blocks (times the client's entity distance)
        d.setViewRange(look.rangeBlocks() / 64f);
        return d;
    }

    private static ItemStack item(DisplayLook look) {
        Material m = Material.matchMaterial(look.id());
        ItemStack stack = new ItemStack(m == null ? Material.STONE : m);
        if (look.itemModel() != null) {
            ItemMeta meta = stack.getItemMeta();
            meta.setItemModel(NamespacedKey.fromString(look.itemModel()));
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
