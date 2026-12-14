package de.oliver.fancysitula.factories;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE). Typhon: cut down to the
// packets of display entities and to the one Minecraft version this module is built for (26.3);
// a new version gets a new impl package here, not a switch on the server version.

import de.oliver.fancysitula.api.packets.FS_ClientboundAddEntityPacket;
import de.oliver.fancysitula.api.packets.FS_ClientboundBundlePacket;
import de.oliver.fancysitula.api.packets.FS_ClientboundPacket;
import de.oliver.fancysitula.api.packets.FS_ClientboundRemoveEntitiesPacket;
import de.oliver.fancysitula.api.packets.FS_ClientboundSetEntityDataPacket;
import de.oliver.fancysitula.api.packets.FS_ClientboundTeleportEntityPacket;
import de.oliver.fancysitula.versions.v26_3.packets.ClientboundAddEntityPacketImpl;
import de.oliver.fancysitula.versions.v26_3.packets.ClientboundBundlePacketImpl;
import de.oliver.fancysitula.versions.v26_3.packets.ClientboundRemoveEntitiesPacketImpl;
import de.oliver.fancysitula.versions.v26_3.packets.ClientboundSetEntityDataPacketImpl;
import de.oliver.fancysitula.versions.v26_3.packets.ClientboundTeleportEntityPacketImpl;
import org.bukkit.entity.EntityType;

import java.util.List;
import java.util.UUID;

public class PacketFactory {

    public FS_ClientboundAddEntityPacket createAddEntityPacket(int entityId, UUID entityUUID, EntityType entityType,
                                                               double x, double y, double z, float yaw, float pitch, float headYaw,
                                                               int velocityX, int velocityY, int velocityZ, int data) {
        return new ClientboundAddEntityPacketImpl(entityId, entityUUID, entityType, x, y, z, yaw, pitch, headYaw, velocityX, velocityY, velocityZ, data);
    }

    public FS_ClientboundSetEntityDataPacket createSetEntityDataPacket(int entityId, List<FS_ClientboundSetEntityDataPacket.EntityData> entityData) {
        return new ClientboundSetEntityDataPacketImpl(entityId, entityData);
    }

    public FS_ClientboundTeleportEntityPacket createTeleportEntityPacket(int entityId, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        return new ClientboundTeleportEntityPacketImpl(entityId, x, y, z, yaw, pitch, onGround);
    }

    public FS_ClientboundRemoveEntitiesPacket createRemoveEntitiesPacket(List<Integer> entityIds) {
        return new ClientboundRemoveEntitiesPacketImpl(entityIds);
    }

    public FS_ClientboundBundlePacket createBundlePacket(List<FS_ClientboundPacket> packets) {
        return new ClientboundBundlePacketImpl(packets);
    }
}
