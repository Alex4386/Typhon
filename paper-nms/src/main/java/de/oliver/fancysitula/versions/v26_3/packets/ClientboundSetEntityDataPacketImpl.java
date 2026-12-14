package de.oliver.fancysitula.versions.v26_3.packets;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE), trimmed for Typhon: only the
// entity and display classes are kept, with the conversions their values need (text, item, block
// state). The animal, villager and player conversions are cut. Errors go to the vendored logger.

import de.oliver.fancysitula.api.IFancySitula;
import de.oliver.fancysitula.api.entities.FS_RealPlayer;
import de.oliver.fancysitula.api.packets.FS_ClientboundSetEntityDataPacket;
import de.oliver.fancysitula.api.utils.reflections.ReflectionUtils;
import de.oliver.fancysitula.versions.v26_3.utils.VanillaPlayerAdapter;
import io.papermc.paper.adventure.PaperAdventure;
import net.kyori.adventure.text.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import org.bukkit.block.BlockState;
import org.bukkit.craftbukkit.block.CraftBlockState;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public class ClientboundSetEntityDataPacketImpl extends FS_ClientboundSetEntityDataPacket {

    // Pre-populated class registry to bypass Paper's reflection remapper
    private static final ConcurrentMap<String, Class<?>> ENTITY_CLASS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, net.minecraft.network.syncher.EntityDataAccessor<Object>> ENTITY_ACCESSOR_CACHE = new ConcurrentHashMap<>();

    static {
        ENTITY_CLASS_CACHE.put("net.minecraft.world.entity.Entity", Entity.class);
        ENTITY_CLASS_CACHE.put("net.minecraft.world.entity.Display", Display.class);
        ENTITY_CLASS_CACHE.put("net.minecraft.world.entity.Display$TextDisplay", Display.TextDisplay.class);
        ENTITY_CLASS_CACHE.put("net.minecraft.world.entity.Display$BlockDisplay", Display.BlockDisplay.class);
        ENTITY_CLASS_CACHE.put("net.minecraft.world.entity.Display$ItemDisplay", Display.ItemDisplay.class);
    }

    public ClientboundSetEntityDataPacketImpl(int entityId, List<EntityData> entityData) {
        super(entityId, entityData);
    }

    private static Class<?> getEntityClassCached(String className) throws ClassNotFoundException {
        Class<?> cached = ENTITY_CLASS_CACHE.get(className);
        if (cached != null) {
            return cached;
        }
        ClassLoader classLoader = MinecraftServer.class.getClassLoader();
        Class<?> resolved = classLoader.loadClass(className);
        ENTITY_CLASS_CACHE.put(className, resolved);
        return resolved;
    }

    private static net.minecraft.network.syncher.EntityDataAccessor<Object> getAccessorCached(String entityClassName, String fieldName) throws ClassNotFoundException, NoSuchFieldException, IllegalAccessException {
        String key = entityClassName + "#" + fieldName;
        net.minecraft.network.syncher.EntityDataAccessor<Object> cached = ENTITY_ACCESSOR_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Class<?> entityClass = getEntityClassCached(entityClassName);
        net.minecraft.network.syncher.EntityDataAccessor<Object> accessor = ReflectionUtils.getStaticField(entityClass, fieldName);
        ENTITY_ACCESSOR_CACHE.put(key, accessor);
        return accessor;
    }

    @Override
    public Object createPacket() {
        List<SynchedEntityData.DataValue<?>> dataValues = new ArrayList<>();
        for (EntityData data : entityData) {
            try {
                if (data.getValue() == null) {
                    continue;
                }
                net.minecraft.network.syncher.EntityDataAccessor<Object> accessor =
                        getAccessorCached(data.getAccessor().entityClassName(), data.getAccessor().accessorFieldName());

                Object vanillaValue = data.getValue();

                if (data.getValue() instanceof Component c) {
                    vanillaValue = PaperAdventure.asVanilla(c);
                }

                // Optional<Component> for custom names
                if (data.getValue() instanceof Optional<?> opt) {
                    if (opt.isPresent() && opt.get() instanceof Component c) {
                        vanillaValue = Optional.of(PaperAdventure.asVanilla(c));
                    } else {
                        vanillaValue = Optional.empty();
                    }
                }

                if (data.getValue() instanceof ItemStack i) {
                    vanillaValue = CraftItemStack.asNMSCopy(i);
                }

                if (data.getValue() instanceof BlockState b) {
                    vanillaValue = ((CraftBlockState) b).getHandle();
                }

                // Typhon: a vanilla block state given directly
                if (data.getValue() instanceof net.minecraft.world.level.block.state.BlockState b) {
                    vanillaValue = b;
                }

                dataValues.add(SynchedEntityData.DataValue.create(accessor, vanillaValue));
            } catch (ClassNotFoundException | NoSuchFieldException | IllegalAccessException e) {
                IFancySitula.LOGGER.log(System.Logger.Level.WARNING, "Entity data " + data.getAccessor() + " not found", e);
            }
        }

        return new ClientboundSetEntityDataPacket(entityId, dataValues);
    }

    @Override
    public void sendPacketTo(FS_RealPlayer player) {
        ClientboundSetEntityDataPacket packet = (ClientboundSetEntityDataPacket) createPacket();

        ServerPlayer vanillaPlayer = VanillaPlayerAdapter.asVanilla(player.getBukkitPlayer());
        vanillaPlayer.connection.send(packet);
    }
}
