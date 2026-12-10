package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentStatus;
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
 * Gaia places new volcanoes in the enabled worlds, one per "bubble". It only gives a volcano its
 * magma (composition, water, supply rate); what that magma does is up to the volcano's magma system.
 */
public class TyphonGaia {
    public static int bubbleRadius = 4000;
    public static Set<World> enabledWorlds = new HashSet<>();

    public static int scheduleId = -1;
    /** How often to look whether an enabled world has grown enough for another volcano (ticks). */
    public static long interval = 20 * 60 * 60;

    /** Basalt to rhyolite (wt% SiO2). */
    public static double minSilicaWt = 48, maxSilicaWt = 75;
    /** Dry hotspot basalt to wet arc magma (wt% H2O). */
    public static double minWaterWt = 0.2, maxWaterWt = 6;
    /** Long-term magma supply of most volcanoes, drawn log-uniformly (m³/s). */
    public static double minSupplyM3PerS = 0.001, maxSupplyM3PerS = 0.1;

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
        bubbleRadius = config.getInt("gaia.bubbleRadius", 4000);

        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Loaded Gaia enabled worlds! " + enabledWorlds.size() + " worlds loaded.");
    }

    public static void saveConfig() {
        List<String> worldRawStrings = new ArrayList<>();
        for (World world : enabledWorlds) worldRawStrings.add(world.getName());

        TyphonPlugin.plugin.getConfig().set("gaia.worlds", worldRawStrings);
        TyphonPlugin.plugin.getConfig().set("gaia.bubbleRadius", bubbleRadius);
        TyphonPlugin.plugin.saveConfig();
    }

    public static long getAdequateVolcanoCount(World world) {
        return (TyphonUtils.getWorldArea(world) / ((long) bubbleRadius * bubbleRadius)) + 1;
    }

    public static boolean isObstructingOtherVolcanosBubble(Location location) {
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (!volcano.location.getWorld().equals(location.getWorld())) continue;
            VolcanoVent nearestVent = volcano.manager.getNearestVent(location);
            if (nearestVent != null && TyphonUtils.getTwoDimensionalDistance(
                    nearestVent.getNearestCoreBlock(location).getLocation(), location) < bubbleRadius) {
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

    /** A volcano is born where its chamber first fails: it runs itself and erupts on its first step. */
    public static Volcano spawnRandomVolcano(World world) {
        for (int i = 0; i < 999; i++) {
            Location target = pickRandomLocation(world);
            if (target == null || isObstructingOtherVolcanosBubble(target)) continue;

            Volcano volcano = spawnVolcano(target);
            if (volcano == null) return null;
            volcano.autoStart.driver.system.overpressurePa = volcano.autoStart.driver.system.wallStrengthPa;
            volcano.autoStart.setEnabled(true);
            volcano.trySave(true);
            TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Gaia has created a new volcano: " + volcano.name);
            return volcano;
        }
        return null;
    }

    /**
     * Creates a volcano with randomly drawn magma at the location; it stays manual until autostart is
     * enabled, set up for a manual start the way it always was.
     */
    public static Volcano spawnVolcano(Location target) {
        Block baseBlock = TyphonUtils.getHighestRocklikes(target);
        String name = VolcanoNamer.generate();
        try {
            Volcano volcano = Volcano.create(name, baseBlock.getLocation());

            Random random = new Random();
            MagmaSystemConfig magma = MagmaSystemConfig.forMagma(
                    minSilicaWt + random.nextDouble() * (maxSilicaWt - minSilicaWt),
                    minWaterWt + random.nextDouble() * (maxWaterWt - minWaterWt),
                    minSupplyM3PerS * Math.pow(maxSupplyM3PerS / minSupplyM3PerS, random.nextDouble()));
            volcano.autoStart.reset(magma);
            volcano.mainVent.lavaFlow.settings.silicateLevel = magma.supply.silicaWt() / 100;

            // Manual defaults only, by rule of thumb; an automatic eruption is styled by what it does.
            VolcanoEruptStyle style = magma.supply.silicaWt() >= 55 ? VolcanoEruptStyle.VULCANIAN
                    : random.nextDouble() < 0.2 ? VolcanoEruptStyle.STROMBOLIAN : VolcanoEruptStyle.HAWAIIAN;
            volcano.mainVent.erupt.setStyle(style);
            volcano.mainVent.erupt.autoConfig(false);
            volcano.mainVent.setStatus(VolcanoVentStatus.MAJOR_ACTIVITY);

            volcano.trySave(true);
            TyphonBlueMapUtils.addVolcanoOnMap(volcano);

            return volcano;
        } catch (Exception e) {
            // a name that is taken, a world that needs an explicit scale first, a folder that cannot be written
            TyphonPlugin.logger.warn(VolcanoLogClass.GAIA, "Gaia could not create a volcano: " + e.getMessage());
            return null;
        }
    }

    /** A random spot around a random region file the world has already generated. */
    private static Location pickRandomLocation(World world) {
        List<File> regionFiles = TyphonUtils.getAllChunkFiles(world);
        if (regionFiles.isEmpty()) return null;

        // r.<x>.<z>.mca
        String[] parts = regionFiles.get(new Random().nextInt(regionFiles.size())).getName().split("\\.");
        if (parts.length != 4 || !parts[0].equals("r") || !parts[3].equalsIgnoreCase("mca")) return null;

        try {
            // a region file holds 32x32 chunks; take its middle
            Chunk chunk = world.getChunkAt(Integer.parseInt(parts[1]) * 32 + 16, Integer.parseInt(parts[2]) * 32 + 16);
            int distance = 150 + (int) (Math.random() * 150) + 16 * (4 + (int) (Math.random() * 3));
            return TyphonUtils.getFairRandomBlockInRange(chunk.getBlock(8, 0, 8), distance, distance).getLocation();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /* ====== /typhon gaia ====== */

    public static boolean onCommand(CommandSender sender, String[] args) {
        String cmd = args.length >= 2 ? args[1].toLowerCase() : "";
        World world = args.length >= 3 ? Bukkit.getWorld(args[2]) : null;

        if (!sender.hasPermission("typhon.gaia")) {
            error(sender, "You do not have permission to use this command.");
        } else if (cmd.equals("enable-world") || cmd.equals("disable-world")) {
            String action = cmd.replace("-world", "");
            if (!sender.hasPermission("typhon.gaia.worlds." + action)) {
                error(sender, "You do not have permission to use this command.");
            } else if (world == null) {
                error(sender, "The specified world does not exist.");
            } else {
                setWorldEnabled(world, action.equals("enable"));
                sender.sendMessage(ChatColor.DARK_GREEN + "The specified world (" + world.getName() + ") has been " + action + "d.");
            }
        } else if (cmd.equals("worlds") && args.length >= 3) {
            if (!sender.hasPermission("typhon.gaia.worlds")) {
                error(sender, "You do not have permission to use this command.");
            } else if (world == null) {
                error(sender, "The specified world does not exist.");
            } else if (!enabledWorlds.contains(world)) {
                error(sender, "The World " + world.getName() + " is not enabled.");
                sender.sendMessage("Enable it with /typhon gaia enable-world " + world.getName());
            } else if (args.length >= 4 && args[3].equalsIgnoreCase("volcano")) {
                header(sender);
                for (Volcano volcano : VolcanoManager.getActiveVolcanoesOnWorld(world)) {
                    sender.sendMessage(ChatColor.DARK_RED + " - " + volcano.manager.getVolcanoChatColor() + volcano.name);
                }
            } else if (args.length >= 4 && args[3].equalsIgnoreCase("balance")) {
                runVolcanoSpawn();
                sender.sendMessage("Gaia just balanced the world with adequate amount of volcanoes.");
            } else if (args.length >= 4 && args[3].equalsIgnoreCase("spawn")) {
                Volcano volcano = spawnRandomVolcano(world);
                sender.sendMessage(volcano == null ? "Gaia found no place for a new volcano."
                        : "Gaia created volcano " + volcano.name + ".");
            } else {
                header(sender);
                sender.sendMessage("World Chunk count  : " + TyphonUtils.getChunkCount(world));
                sender.sendMessage("Adequate volcanoes : " + getAdequateVolcanoCount(world));
                sender.sendMessage("Current Volcanoes  : " + VolcanoManager.getVolcanoesOnWorld(world).size());
                sender.sendMessage("Active Volcanoes   : " + VolcanoManager.getActiveVolcanoesOnWorld(world).size());
                sender.sendMessage("/typhon gaia worlds <world> volcano: List active volcanoes.");
                sender.sendMessage("/typhon gaia worlds <world> balance: Fill the world up to its adequate number of volcanoes.");
                sender.sendMessage("/typhon gaia worlds <world> spawn  : Create one volcano now.");
            }
        } else if (cmd.equals("bubble")) {
            if (args.length >= 3) {
                try {
                    int value = Integer.parseInt(args[2]);
                    if (value <= 0) throw new NumberFormatException();
                    bubbleRadius = value;
                    saveConfig();
                } catch (NumberFormatException e) {
                    error(sender, "Value must be a number greater than 0.");
                    return true;
                }
            }
            sender.sendMessage(ChatColor.DARK_RED + "Gaia Volcano Bubble Radius: " + bubbleRadius);
        } else {
            header(sender);
            sender.sendMessage("Places new volcanoes as the world grows; each runs on its own magma system.");
            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "Enabled Worlds:");
            for (World enabled : enabledWorlds) sender.sendMessage("- " + enabled.getName());
            sender.sendMessage("");
            sender.sendMessage("/typhon gaia worlds <world>: Show the world's volcano quota and its commands.");
            sender.sendMessage("/typhon gaia bubble <?value>: Get/Set the distance kept between volcanoes.");
            sender.sendMessage("/typhon gaia enable-world <world>: Let Gaia create volcanoes in the world.");
            sender.sendMessage("/typhon gaia disable-world <world>: Stop Gaia creating volcanoes in the world.");
        }
        return true;
    }

    /** Completions for the arguments after "gaia". */
    public static List<String> onTabComplete(String[] args) {
        if (args.length == 2) {
            return TyphonCommand.search(args[1], Arrays.asList("worlds", "bubble", "enable-world", "disable-world"));
        }
        if (args.length == 3 && !args[1].equalsIgnoreCase("bubble")) {
            List<String> worlds = new ArrayList<>();
            for (World world : Bukkit.getWorlds()) worlds.add(world.getName());
            return TyphonCommand.search(args[2], worlds);
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("worlds")) {
            return TyphonCommand.search(args[3], Arrays.asList("volcano", "balance", "spawn"));
        }
        return null;
    }

    private static void header(CommandSender sender) {
        sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Typhon Gaia]");
    }

    private static void error(CommandSender sender, String message) {
        header(sender);
        sender.sendMessage(message);
    }
}
