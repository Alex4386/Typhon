package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.world.LavaLevelObserver;
import me.alex4386.typhon.core.world.WorldReads;

import org.bukkit.World;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the vents of one world share in the core: the world's settings layer, its cached world reads
 * and its lava. One per loaded world that has had a vent asking for it.
 *
 * <p>shortcut: the lava is in memory only and the reads are not told about block changes (they are
 * read again every {@code LavaConfig.terrainRefreshSteps}); the world store, its save events and the
 * block listener come with the world runtime of foundation step D, which replaces this class.
 */
public final class TyphonLava {
    /** The settings every world inherits. shortcut: built-in defaults only, until step D reads config.yml. */
    public static final SettingsLayer SETTINGS =
            new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);

    /**
     * @param lava also the lock for everything of this world's lava: vents of a world may be stepped by
     *     different region threads on Folia, and events, commands and the web read it from others
     */
    public record Here(SettingsLayer settings, HostWorld world, WorldReads reads, LavaWorld lava) {}

    private static final Map<UUID, Here> worlds = new ConcurrentHashMap<>();
    private static int taskId = -1;

    private TyphonLava() {}

    public static Here of(World world) {
        Here here = worlds.computeIfAbsent(world.getUID(), id -> {
            HostWorld host = TyphonHost.world(world);
            WorldReads reads = new WorldReads(host);
            return new Here(new SettingsLayer(SettingsLayer.Level.WORLD, world.getName(), SETTINGS,
                    LavaLevelObserver.profile(host)), host, reads, new LavaWorld(reads));
        });
        synchronized (TyphonLava.class) {
            if (taskId == -1) taskId = TyphonScheduler.registerGlobalTask(TyphonLava::tick, 1L);
        }
        return here;
    }

    /** The lava clock of each world runs at its world's time scale, whatever its volcanoes do. */
    private static void tick() {
        for (Here here : worlds.values()) {
            synchronized (here.lava()) {
                here.lava().advance(here.world(), Clock.seconds(here.settings(), 1));
            }
        }
    }

    /** Forgets every world: the plugin is disabled. Lava still molten was frozen by its vents before. */
    public static synchronized void shutdown() {
        if (taskId != -1) {
            TyphonScheduler.unregisterTask(taskId);
            taskId = -1;
        }
        for (Here here : worlds.values()) here.settings().detach();
        worlds.clear();
    }
}
