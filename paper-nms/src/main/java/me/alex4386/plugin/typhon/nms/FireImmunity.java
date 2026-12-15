package me.alex4386.plugin.typhon.nms;

import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.Entity;

/**
 * Whether an entity's type is immune to fire (a blaze, a strider, the nether's mobs), as vanilla has it
 * ({@code Entity.fireImmune()}). Paper's API has no call for this.
 */
public final class FireImmunity {
    private FireImmunity() {}

    public static boolean immune(Entity entity) {
        return ((CraftEntity) entity).getHandle().fireImmune();
    }
}
