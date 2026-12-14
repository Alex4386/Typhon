package de.oliver.fancysitula.versions.v26_3.utils;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE), unchanged unless noted.

import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

public class VanillaPlayerAdapter {

    public static ServerPlayer asVanilla(Player p) {
        return ((CraftPlayer) p).getHandle();
    }
}
