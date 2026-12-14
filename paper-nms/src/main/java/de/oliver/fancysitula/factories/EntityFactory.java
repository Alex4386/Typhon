package de.oliver.fancysitula.factories;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE). Typhon: the add-entity and
// entity-data packets of a spawn go as one bundle, so the client never draws the entity without its
// data for a frame; the equipment and player parts are cut.

import de.oliver.fancysitula.api.entities.FS_Entity;
import de.oliver.fancysitula.api.entities.FS_RealPlayer;
import de.oliver.fancysitula.api.packets.FS_ClientboundPacket;

import java.util.ArrayList;
import java.util.List;

public class EntityFactory {

    private final PacketFactory packets;

    public EntityFactory(PacketFactory packets) {
        this.packets = packets;
    }

    public void spawnEntityFor(FS_RealPlayer player, FS_Entity entity) {
        if (entity == null) {
            return;
        }
        List<FS_ClientboundPacket> bundle = new ArrayList<>(2);
        bundle.add(packets.createAddEntityPacket(
                entity.getId(),
                entity.getUuid(),
                entity.getType(),
                entity.getX(),
                entity.getY(),
                entity.getZ(),
                entity.getYaw(),
                entity.getPitch(),
                entity.getHeadYaw(),
                entity.getVelocityX(),
                entity.getVelocityY(),
                entity.getVelocityZ(),
                entity.getData()
        ));
        if (!entity.getEntityData().isEmpty()) {
            bundle.add(packets.createSetEntityDataPacket(entity.getId(), entity.getEntityData()));
        }
        packets.createBundlePacket(bundle).send(player);
    }

    public void despawnEntitiesFor(FS_RealPlayer player, List<Integer> ids) {
        if (ids.isEmpty()) {
            return;
        }
        packets.createRemoveEntitiesPacket(ids).send(player);
    }

    public void setEntityDataFor(FS_RealPlayer player, FS_Entity entity) {
        if (entity == null) {
            return;
        }

        if (entity.getEntityData().isEmpty()) {
            return;
        }

        packets.createSetEntityDataPacket(
                entity.getId(),
                entity.getEntityData()
        ).send(player);
    }

    public void teleportEntityFor(FS_RealPlayer player, FS_Entity entity) {
        if (entity == null) {
            return;
        }
        packets.createTeleportEntityPacket(entity.getId(), entity.getX(), entity.getY(), entity.getZ(),
                entity.getYaw(), entity.getPitch(), false).send(player);
    }
}
