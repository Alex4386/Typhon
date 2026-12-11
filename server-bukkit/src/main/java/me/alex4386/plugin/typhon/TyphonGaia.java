package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.SiteSurvey;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoNamer;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.util.*;

/**
 * Gaia places new volcanoes in the enabled worlds, {@link #spacing} blocks apart, at the best
 * elevated lava pocket the cave observer has seen ({@link SiteSurvey}). It only gives a volcano its
 * magma (composition, water, supply rate); what that magma does is up to the volcano's magma system.
 */
public class TyphonGaia {
    public static int spacing = 4000;
    public static Set<World> enabledWorlds = new HashSet<>();

    public static int scheduleId = -1;
    /** How often to look whether an enabled world has grown enough for another volcano (ticks). */
    public static long interval = 20 * 60 * 60;

    public static void initialize() {
        if (scheduleId == -1) scheduleId = TyphonScheduler.registerGlobalTask(TyphonGaia::runVolcanoSpawn, interval);
    }

    public static void shutdown() {
        if (scheduleId >= 0) {
            TyphonScheduler.unregisterTask(scheduleId);
            scheduleId = -1;
        }
    }

    public static void setWorldEnabled(World world, boolean enabled) {
        if (enabled) enabledWorlds.add(world);
        else enabledWorlds.remove(world);
        saveConfig();
    }

    public static void loadConfig(FileConfiguration config) {
        enabledWorlds.clear();
        for (String worldString : config.getStringList("gaia.worlds")) {
            World world = Bukkit.getWorld(worldString);
            if (world != null) enabledWorlds.add(world);
        }
        spacing = config.getInt("gaia.spacing", 4000);

        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Loaded Gaia enabled worlds! " + enabledWorlds.size() + " worlds loaded.");
    }

    public static void saveConfig() {
        List<String> worldRawStrings = new ArrayList<>();
        for (World world : enabledWorlds) worldRawStrings.add(world.getName());

        TyphonPlugin.plugin.getConfig().set("gaia.worlds", worldRawStrings);
        TyphonPlugin.plugin.getConfig().set("gaia.spacing", spacing);
        TyphonPlugin.plugin.saveConfig();
    }

    public static long getAdequateVolcanoCount(World world) {
        return (TyphonUtils.getWorldArea(world) / ((long) spacing * spacing)) + 1;
    }

    public static boolean isTooCloseToAVolcano(Location location) {
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (!volcano.location.getWorld().equals(location.getWorld())) continue;
            VolcanoVent nearestVent = volcano.manager.getNearestVent(location);
            if (nearestVent != null && TyphonUtils.getTwoDimensionalDistance(
                    nearestVent.getNearestCoreBlock(location).getLocation(), location) < spacing) {
                return true;
            }
        }
        return false;
    }

    public static void runVolcanoSpawn() {
        for (World world : enabledWorlds) {
            long missing = getAdequateVolcanoCount(world) - VolcanoManager.getActiveVolcanoesOnWorld(world).size();
            for (long i = 0; i < missing; i++) spawnRandomVolcano(world);
        }
    }

    /**
     * A volcano Gaia makes runs itself: its plumbing is given the years of {@code gaia.siteAge} to
     * live through (a sprint, in the background), so that what players find has a history. The site
     * is the best elevated lava pocket seen so far that keeps the spacing; only while none is known,
     * a column drawn from the world's seed.
     */
    public static Volcano spawnRandomVolcano(World world) {
        WorldRuntime runtime = TyphonWorlds.opened(world);
        if (runtime != null) {
            SiteSurvey.Candidate best;
            synchronized (runtime) {
                List<WorldVolcano> volcanoes = new ArrayList<>(runtime.volcanoes());
                int[] sites = new int[volcanoes.size() * 2];
                for (int i = 0; i < volcanoes.size(); i++) {
                    sites[2 * i] = volcanoes.get(i).record.ventX;
                    sites[2 * i + 1] = volcanoes.get(i).record.ventZ;
                }
                int lavaY = runtime.profile().lavaLevelObserved() ? runtime.profile().lavaLevelY() : runtime.world.minY();
                best = SiteSurvey.choose(runtime.caves.lavaPockets(), sites, lavaY, spacing);
            }
            if (best != null) {
                Location at = new Location(world, best.x(), best.y(), best.z());
                if (!isTooCloseToAVolcano(at)) return spawnSite(at);
            }
        }
        int made = VolcanoManager.getActiveVolcanoesOnWorld(world).size();
        for (int attempt = 0; attempt < 999; attempt++) {
            Location target = seededLocation(world, made, attempt);
            if (target == null || isTooCloseToAVolcano(target)) continue;

            return spawnSite(target);
        }
        return null;
    }

    /**
     * A Gaia site at a location: the volcano is made with the site's magma and supply, in dynamics
     * mode, and lives through {@code gaia.siteAge} years in the background (a sprint through its
     * eruptions, which places no blocks).
     */
    public static Volcano spawnSite(Location target) {
        Volcano volcano = spawnVolcano(target);
        if (volcano == null) return null;
        volcano.autoStart.setEnabled(true);
        synchronized (volcano.runtime()) {
            volcano.autoStart.plumbing().sprint(volcano.autoStart.settings().get(Settings.GAIA_SITE_AGE), true, false);
        }
        volcano.trySave(true);
        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Gaia has created a new volcano: " + volcano.name);
        return volcano;
    }

    /**
     * Creates a volcano at the location, fed with the magma and the supply its site has (a function of
     * the world's seed and the column: {@link SiteSurvey}).
     */
    public static Volcano spawnVolcano(Location target) {
        Block baseBlock = TyphonUtils.getHighestRocklikes(target);
        String name = VolcanoNamer.generate();
        try {
            Volcano volcano = Volcano.create(name, baseBlock.getLocation());

            long seed = target.getWorld().getSeed();
            int x = baseBlock.getX(), z = baseBlock.getZ();
            Magma supply = SiteSurvey.supplyMagma(seed, x, z);
            volcano.autoStart.setSupplyMagma(supply);
            volcano.autoStart.settings().set(Settings.PLUMBING_SUPPLY, SiteSurvey.supplyM3PerS(seed, x, z));
            volcano.mainVent.lavaFlow.settings.silicateLevel = supply.silicaWt() / 100;
            // no style and no status are set: the classifier styles what erupts, and the alert follows the unrest

            volcano.trySave(true);
            TyphonBlueMapUtils.addVolcanoOnMap(volcano);

            return volcano;
        } catch (Exception e) {
            // a name that is taken, a world that needs an explicit scale first, a folder that cannot be written
            TyphonPlugin.logger.warn(VolcanoLogClass.GAIA, "Gaia could not create a volcano: " + e.getMessage());
            return null;
        }
    }

    /**
     * A column near the middle of a region file the world has generated, both drawn from the seed
     * with the number of volcanoes and the attempt: world generation, the same for the same world.
     */
    private static Location seededLocation(World world, int made, int attempt) {
        List<File> regionFiles = new ArrayList<>(TyphonUtils.getAllChunkFiles(world));
        if (regionFiles.isEmpty()) return null;
        regionFiles.sort(Comparator.comparing(File::getName));
        long seed = world.getSeed();

        // r.<x>.<z>.mca
        String[] parts = regionFiles.get((int) (SiteSurvey.draw(seed, made, attempt, 6) * regionFiles.size())).getName().split("\\.");
        if (parts.length != 4 || !parts[0].equals("r") || !parts[3].equalsIgnoreCase("mca")) return null;

        try {
            // a region file holds 32x32 chunks; its middle, then 214 to 412 blocks out
            int cx = (Integer.parseInt(parts[1]) * 32 + 16) * 16 + 8, cz = (Integer.parseInt(parts[2]) * 32 + 16) * 16 + 8;
            double distance = 214 + 198 * SiteSurvey.draw(seed, made, attempt, 7), angle = 2 * Math.PI * SiteSurvey.draw(seed, made, attempt, 8);
            Block column = world.getBlockAt(cx + (int) Math.round(distance * Math.cos(angle)), 0, cz + (int) Math.round(distance * Math.sin(angle)));
            return TyphonUtils.getHighestRocklikes(column).getLocation();
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
