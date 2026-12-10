package me.alex4386.plugin.typhon;

import java.io.File;
import java.io.IOException;
import java.util.*;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.commands.VolcanoCommand;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoConstructionStatus;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentType;
import me.alex4386.plugin.typhon.web.server.TyphonAPIServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.json.simple.parser.ParseException;

import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentConfigNodeManager;
import me.alex4386.typhon.core.settings.Resolved;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.world.WorldRuntime;

public class TyphonCommand {

    public static void createVolcano(
            CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("volcano.create")) {
            TyphonMessage.error(sender, "You don't have enough permission!");
            return;
        }

        if (!(sender instanceof Player)) {
            TyphonMessage.error(
                    sender, "Unable to generate volcano from console!");
            return;
        }

        Location location = ((Player) sender).getLocation();

        if (args.length == 1) {
            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Create Volcano]");
            sender.sendMessage("Gaia is generating adequate volcano at your location.");

            Volcano volcano = TyphonGaia.spawnVolcano(location);

            if (volcano == null) {
                TyphonMessage.error(
                        sender, "Gaia has failed to generate adequate volcano!");
                return;
            }

            sender.sendMessage(ChatColor.DARK_RED + "New volcano has been generated!");
            sender.sendMessage(ChatColor.DARK_RED + "Name : " + volcano.name);
            sender.sendMessage(ChatColor.DARK_RED + "Vent : " + volcano.mainVent.getType().toString());
            for (String line : volcano.autoStart.describe()) sender.sendMessage(ChatColor.DARK_RED + line);
            sender.sendMessage(ChatColor.DARK_RED + "Run /vol " + volcano.name + " autostart enable to let its magma system run it.");
        } else if (args.length >= 2) {
            String volcanoName = args[1];

            try {
                Volcano volcano = Volcano.create(volcanoName, location);

                if (args.length >= 3) {
                    VolcanoEruptStyle style = VolcanoEruptStyle.getVolcanoEruptStyle(args[2]);

                    if (style == null) {
                        TyphonMessage.warn(
                                sender,
                                "Erupt Style "
                                        + args[2]
                                        + " is not valid! skipping configuration.");
                    } else {
                        volcano.mainVent.erupt.setStyle(style);
                        volcano.mainVent.erupt.autoConfig();

                        if (style == VolcanoEruptStyle.HAWAIIAN) {
                            float yaw = -1 * ((Player) sender).getLocation().getYaw();
                            yaw = (yaw % 360 + 360) % 360;

                            volcano.mainVent.fissureAngle = Math.toRadians(yaw);

                            TyphonMessage.info(
                                    sender,
                                    "Fissure angle was setted to your current viewing"
                                            + " direction");

                            volcano.mainVent.setType(VolcanoVentType.FISSURE);
                        }
                    }
                } else {
                    // Diwaly's volcano plugin style.
                    volcano.mainVent.erupt.setStyle(VolcanoEruptStyle.HAWAIIAN);
                    volcano.mainVent.setType(VolcanoVentType.CRATER);
                }

                volcano.trySave(true);
                TyphonMessage.info(sender, "Volcano " + volcanoName + " was generated!");

                TyphonBlueMapUtils.addVolcanoOnMap(volcano);
            } catch (IllegalArgumentException | UnresolvedSettingException e) {
                // the name is taken or cannot be a folder; or the world has no finite height and needs explicit scales
                TyphonMessage.error(sender, "Volcano " + volcanoName + " was not created: " + e.getMessage()
                        + (e instanceof UnresolvedSettingException ? ". Set it with /typhon settings world "
                                + location.getWorld().getName() + " <key> <value>." : ""));
            } catch (IOException | ParseException e) {
                TyphonMessage.error(
                        sender,
                        "I/O Exception was generated during creation of Volcano "
                                + volcanoName
                                + "!");
                e.printStackTrace();
            }
        }
    }

    /**
     * /typhon settings [global | world <name> | volcano <name>] [key] [value]: lists the settings of a
     * layer with where each value comes from, shows one, or sets one. -1 follows the layer above again.
     */
    public static void settings(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("typhon.settings")) {
            TyphonMessage.error(sender, "You don't have enough permission!");
            return;
        }
        // args[0] is "settings"
        int at = 1;
        String scope = args.length > at ? args[at].toLowerCase() : "global";
        SettingsLayer layer;
        java.util.function.BiFunction<Setting, Double, SetResult> set;
        Object lock;
        if (scope.equals("world")) {
            World world = args.length > at + 1 ? Bukkit.getWorld(args[at + 1]) : null;
            if (world == null) {
                TyphonMessage.error(sender, "Usage: /" + label + " settings world <world> [key] [value]"
                        + (args.length > at + 1 ? " (there is no loaded world named " + args[at + 1] + ")" : ""));
                return;
            }
            WorldRuntime runtime = TyphonWorlds.of(world);
            layer = runtime.settings;
            set = layer::set;
            lock = runtime;
            at += 2;
        } else if (scope.equals("volcano")) {
            Volcano volcano = args.length > at + 1 ? TyphonPlugin.listVolcanoes.get(args[at + 1]) : null;
            if (volcano == null) {
                TyphonMessage.error(sender, "Usage: /" + label + " settings volcano <volcano> [key] [value]"
                        + (args.length > at + 1 ? " (there is no volcano named " + args[at + 1] + ")" : ""));
                return;
            }
            layer = volcano.core.settings;
            // through the config node: a re-scale freezes the lava as the plugin's rock first
            set = (setting, value) -> {
                // not a volcano's to hold: the layer says so
                if (VolcanoVentConfigNodeManager.getInfo(setting.key) == null) return volcano.core.settings.set(setting, value);
                String error = VolcanoVentConfigNodeManager.setValue(volcano.mainVent, setting.key, Setting.format(value));
                if (error != null) return new SetResult(false, List.of(error));
                volcano.trySave(true);
                return new SetResult(true, VolcanoVentConfigNodeManager.takeWarnings());
            };
            lock = new Object();
            at += 2;
        } else {
            layer = TyphonWorlds.SETTINGS;
            set = TyphonWorlds::setGlobal;
            lock = TyphonWorlds.class;
            if (scope.equals("global")) at += 1;
        }

        if (args.length <= at) {
            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Typhon settings] " + ChatColor.RESET + layer);
            for (Resolved resolved : layer.resolveAll()) {
                // a volcano lists what a volcano may hold; the world's own settings are the world's
                if (layer.level == SettingsLayer.Level.VOLCANO && resolved.setting().scope != Setting.Scope.VOLCANO) continue;
                sender.sendMessage(resolved.describe());
            }
            return;
        }
        Setting setting = Settings.byKey(args[at]);
        if (setting == null) {
            TyphonMessage.error(sender, "There is no setting named " + args[at] + ".");
            return;
        }
        if (args.length == at + 1) {
            sender.sendMessage(layer.resolve(setting).describe());
            sender.sendMessage(ChatColor.GRAY + setting.description);
            return;
        }
        double value;
        try {
            value = setting.type == Setting.Type.TOGGLE && (args[at + 1].equalsIgnoreCase("true") || args[at + 1].equalsIgnoreCase("false"))
                    ? (Boolean.parseBoolean(args[at + 1]) ? 1 : 0) : Double.parseDouble(args[at + 1]);
        } catch (NumberFormatException e) {
            TyphonMessage.error(sender, args[at + 1] + " is not a number. -1 follows the layer above.");
            return;
        }
        SetResult result;
        synchronized (lock) {
            result = set.apply(setting, value);
        }
        if (!result.applied()) {
            TyphonMessage.error(sender, String.join(" ", result.warnings()));
            return;
        }
        sender.sendMessage(layer.resolve(setting).describe());
        for (String warning : result.warnings()) TyphonMessage.warn(sender, warning);
    }

    public static void nearVolcano(
            CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("volcano.near")) {
            TyphonMessage.error(sender, "You don't have enough permission!");
            return;
        }

        if (sender instanceof Player) {
            Player player = (Player) sender;
            Location location = player.getLocation();

            List<Volcano> volcanoesNearYou = new ArrayList<>();
            List<VolcanoVent> ventsNearYou = new ArrayList<>();

            for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
                if (volcano.manager.isInAnyBombAffected(location)
                        || volcano.manager.isInAnyLavaFlow(location)) {
                    // yes you are near.
                    volcanoesNearYou.add(volcano);
                }
            }

            for (Volcano volcano : volcanoesNearYou) {
                for (VolcanoVent vent : volcano.manager.getVents()) {
                    if (vent.getTwoDimensionalDistance(location)
                            <= vent.craterRadius + vent.longestFlowLength + 100) {
                        if (vent.isBombAffected(location) || vent.isInLavaFlow(location)) {
                            ventsNearYou.add(vent);
                        }
                    }
                }
            }

            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Near-by Volcanoes]");
            if (volcanoesNearYou.size() != 0) {
                for (Volcano volcano : volcanoesNearYou) {
                    sender.sendMessage(
                            ChatColor.DARK_RED
                                    + " - "
                                    + volcano.manager.getVolcanoChatColor()
                                    + volcano.name);
                }
            }
            sender.sendMessage("");

            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Near-by Vents]");
            if (volcanoesNearYou.size() != 0) {
                for (VolcanoVent vent : ventsNearYou) {
                    sender.sendMessage(
                            ChatColor.DARK_RED
                                    + " - "
                                    + vent.volcano.manager.getVentChatColor(vent)
                                    + (vent.name == null ? "main" : vent.name)
                                    + " from "
                                    + vent.volcano.name
                                    + " : "
                                    + String.format(
                                            "%.2f", vent.getTwoDimensionalDistance(location))
                                    + "m");
                    if (vent.isBombAffected(location)) {
                        sender.sendMessage(
                                "   -> Bombs Affected   : "
                                        + String.format("%.2f", vent.bombs.maxDistance)
                                        + "m");
                        sender.sendMessage(
                                "   -> LavaFlow Affected: "
                                        + String.format("%.2f", vent.longestFlowLength)
                                        + "m");
                    }
                }
            }
            sender.sendMessage("");

        } else {
            TyphonMessage.error(sender, "This command can not be triggered from console.");
        }
    }

    public static String[] getDebugCommands(CommandSender sender) {
        String[] blank = {};
        if (sender.hasPermission("typhon.debug")) {
            String[] commands = {};

            return commands;
        }
        return blank;
    }

    public static void showConstructions(
            CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("volcano.constructions")) {
            TyphonMessage.error(sender, "You don't have enough permission!");
            return;
        }

        Volcano volcano = null;
        if (args.length == 2) {
            String volcanoName = args[1];
            volcano = TyphonPlugin.listVolcanoes.get(volcanoName);
        }

        List<VolcanoConstructionStatus> statuses = new ArrayList<>();

        if (volcano != null) {
            for (VolcanoConstructionStatus status : TyphonPlugin.constructionStatuses) {
                if (status.volcano.name.equals(volcano.name)) {
                    statuses.add(status);
                }
            }

            sender.sendMessage(
                    ChatColor.DARK_RED
                            + ""
                            + ChatColor.BOLD
                            + "[Constructions of Volcano "
                            + volcano.name
                            + "]");
        } else {
            statuses = TyphonPlugin.constructionStatuses;
            sender.sendMessage(
                    ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Volcano Constructions]");
        }

        for (VolcanoConstructionStatus status : statuses) {
            if (volcano == null)
                sender.sendMessage(ChatColor.GOLD + "Volcano " + status.volcano.name);
            sender.sendMessage(
                    ChatColor.YELLOW
                            + status.jobName
                            + ChatColor.GRAY
                            + ": "
                            + status.currentStage
                            + "/"
                            + status.totalStages
                            + " ("
                            + String.format(
                                    "%.2f", status.currentStage * 100 / (double) status.totalStages)
                            + "%)");
            if (status.hasSubStage) {
                sender.sendMessage(
                        ChatColor.GOLD
                                + "SubStage: "
                                + status.currentSubStage
                                + "/"
                                + status.totalSubStage
                                + " ("
                                + String.format(
                                        "%.2f",
                                        status.currentSubStage
                                                * 100
                                                / (double) status.totalSubStage)
                                + "%)");
            }
            if (volcano == null) sender.sendMessage("");
        }
    }

    public static List<String> search(String key, List<String> haystack) {
        List<String> searchResult = new ArrayList<>();
        for (String word : haystack) {
            if (word.startsWith(key)) {
                searchResult.add(word);
            }
        }

        return searchResult;
    }

    public static List<String> search(String key, Set<String> haystack) {
        List<String> searchResult = new ArrayList<>();
        for (String word : haystack) {
            if (word.startsWith(key)) {
                searchResult.add(word);
            }
        }

        return searchResult;
    }

    public static List<String> onTabComplete(
            CommandSender sender, Command command, String label, String[] args) {
        String commandName = label.toLowerCase();

        if (commandName.equals("typhon")) {
            if (args.length == 1) {
                return TyphonCommand.search(args[0], TyphonCommandAction.listAll(sender));
            } else if (args.length >= 2) {
                TyphonCommandAction action = TyphonCommandAction.getAction(args[0]);
                if (action == null) return null;

                if (args.length >= 2) {
                    if (action.equals(TyphonCommandAction.CONSTRUCTIONS)) {
                        if (args.length == 2) return searchVolcano(args[1]);
                    } else if (action.equals(TyphonCommandAction.CREATE)) {
                        if (args.length == 2) {
                            String[] str = {"<name>"};
                            return Arrays.asList(str);
                        } else if (args.length == 3) {
                            List<String> str = new ArrayList<>();
                            for (VolcanoEruptStyle style : VolcanoEruptStyle.values()) {
                                str.add(style.toString());
                            }
                            return search(args[2], str);
                        }
                    } else if (action.equals(TyphonCommandAction.SETTINGS)) {
                        // settings [global | world <world> | volcano <volcano>] [key] [value]
                        List<String> options = new ArrayList<>();
                        String scope = args.length > 2 ? args[1].toLowerCase() : "";
                        boolean named = scope.equals("world") || scope.equals("volcano");
                        if (args.length == 2) {
                            options.addAll(List.of("global", "world", "volcano"));
                        } else if (args.length == 3 && scope.equals("world")) {
                            for (World world : Bukkit.getWorlds()) options.add(world.getName());
                        } else if (args.length == 3 && scope.equals("volcano")) {
                            options.addAll(TyphonPlugin.listVolcanoes.keySet());
                        } else if (args.length == (named ? 4 : 3)) {
                            for (Setting setting : Settings.all()) options.add(setting.key);
                        }
                        return search(args[args.length - 1], options);
                    } else if (action.equals(TyphonCommandAction.GAIA)) {
                        return TyphonGaia.onTabComplete(args);
                    } else if (action.equals(TyphonCommandAction.DEBUG)) {
                        if (args.length == 2) {
                            if (TyphonDebugCommand.canRunDebug(sender)) {
                                return TyphonDebugCommand.onTabComplete(
                                        sender, TyphonDebugCommand.convertToDebugNewArgs(args));
                            }
                        }
                    }
                }
            }
        } else if (commandName.equals("volcano") || commandName.equals("vol")) {
            if (args.length > 0) {
                if (args.length == 1) {
                    if (hasPermission(sender, "volcano.list")) {
                        return searchVolcano(args[0]);
                    } else {
                        return null;
                    }
                } else {
                    Volcano volcano = TyphonPlugin.listVolcanoes.get(args[0]);
                    if (volcano != null) {
                        VolcanoCommand cmd = new VolcanoCommand(volcano);
                        return cmd.onTabComplete(sender, command, label, args);
                    }
                }
            }
        }

        return null;
    }

    public static boolean onCommand(
            CommandSender sender, Command command, String label, String[] args) {
        String commandName = label.toLowerCase();

        if (commandName.equals("typhon")) {
            if (args.length >= 1) {
                TyphonCommandAction action = TyphonCommandAction.getAction(args[0]);
                switch (action) {
                    case CREATE:
                        createVolcano(sender, command, label, args);
                        break;
                    case NEAR:
                        nearVolcano(sender, command, label, args);
                        break;
                    case SETTINGS:
                        settings(sender, label, args);
                        break;
                    case CONSTRUCTIONS:
                        showConstructions(sender, command, label, args);
                        break;
                    case GAIA:
                        return TyphonGaia.onCommand(sender, args);
                    case DEBUG:
                        if (TyphonDebugCommand.canRunDebug(sender)) {
                            return TyphonDebugCommand.onCommand(
                                    sender, TyphonDebugCommand.convertToDebugNewArgs(args));
                        }
                        break;
                    case SUCCESSOR: {
                        if (!sender.hasPermission("typhon.successor")) {
                            TyphonMessage.error(sender, "You don't have enough permission!");
                            return true;
                        }

                        if (!(sender instanceof Player)) {
                            TyphonMessage.error(sender, "This command can not be triggered from console.");
                            return true;
                        }
                        Player player = (Player) sender;

                        if (args.length == 1) {
                            boolean isEnabled = TyphonToolEvents.successorEnabled.containsKey(sender);
                            TyphonMessage.info(
                                    sender,
                                    "Successor tool is "
                                            + (isEnabled ? "enabled" : "disabled")
                                            + " for you.");
                        } else if (args.length == 2) {
                            String subCommand = args[1];
                            if (subCommand.equalsIgnoreCase("enable")) {
                                ItemStack stack = new ItemStack(Material.WOODEN_SHOVEL);

                                ItemMeta meta = stack.getItemMeta();
                                if (meta != null) {
                                    meta.setItemName("Successor");
                                    meta.setRarity(ItemRarity.EPIC);
                                    meta.setDisplayName("Successor");
                                    meta.setLore(
                                            Arrays.asList(
                                                    "Primary Successor Tool",
                                                    "Use this tool to run primary succession on the ground."));
                                    stack.setItemMeta(meta);
                                }

                                player.getInventory().addItem(stack);
                                TyphonToolEvents.registerSuccessor(player);
                                TyphonMessage.info(sender, "Successor tool has been given to you.");
                            } else if (subCommand.equalsIgnoreCase("disable")) {
                                TyphonToolEvents.unregisterSuccessor(player);
                                TyphonMessage.info(sender, "Successor tool has been disabled for you.");
                            }
                        }
                        break;
                    }
                    case WEB:
                        handleWebCommand(sender, args);
                        break;
                    default:
                        break;
                }
            } else {
                sender.sendMessage(
                        ChatColor.RED
                                + ""
                                + ChatColor.BOLD
                                + "[Typhon Plugin] "
                                + ChatColor.GOLD
                                + "v."
                                + TyphonPlugin.version);
                sender.sendMessage(ChatColor.GRAY + "Developed by Alex4386");
                sender.sendMessage(ChatColor.GRAY + "Originally developed by diwaly");
                sender.sendMessage(ChatColor.GRAY + "Distributed under GPLv3");
                sender.sendMessage("");
                sender.sendMessage(
                        ChatColor.YELLOW
                                + "/typhon create <name> <?style>"
                                + ChatColor.GRAY
                                + " : Create a volcano");
                sender.sendMessage(
                        ChatColor.YELLOW
                                + "/typhon near"
                                + ChatColor.GRAY
                                + " : get near-by volcanoes");
            }
        } else if (commandName.equals("volcano") || commandName.equals("vol")) {
            if (args.length >= 1) {

                Volcano volcano = TyphonPlugin.listVolcanoes.get(args[0]);
                if (volcano != null) {
                    VolcanoCommand cmd = new VolcanoCommand(volcano);
                    return cmd.onCommand(sender, command, label, args);
                } else {
                    TyphonMessage.error(sender, "Volcano " + args[0] + " was not found!");
                }

            } else {
                if (TyphonCommand.hasPermission(sender, "volcano.list")) {
                    sender.sendMessage(
                            ChatColor.RED
                                    + ""
                                    + ChatColor.BOLD
                                    + "[Typhon Plugin] "
                                    + ChatColor.GOLD
                                    + "Volcanoes");

                    if (TyphonPlugin.listVolcanoes.size() == 0) {
                        sender.sendMessage(ChatColor.GRAY + "No Volcano found");

                    } else {
                        for (Map.Entry<String, Volcano> entry :
                                TyphonPlugin.listVolcanoes.entrySet()) {
                            String name = entry.getKey();
                            Volcano volcano = entry.getValue();
                            sender.sendMessage(
                                    " - " + volcano.manager.getVolcanoChatColor() + name);
                        }
                    }
                }
            }
        }

        return true;
    }

    private static final String TYPHON_UI_BASE = "https://typhon-ui.alex4386.me";

    public static void handleWebCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("typhon.web")) {
            TyphonMessage.error(sender, "You don't have enough permission!");
            return;
        }

        TyphonAPIServer apiServer = TyphonPlugin.apiServer;
        if (apiServer == null || !apiServer.isEnabled()) {
            TyphonMessage.error(sender, "Web features are not enabled. Configure web section in config.yml and reload.");
            return;
        }

        if (!apiServer.isRunning()) {
            TyphonMessage.error(sender, "Web API server is not running. Check server logs for errors.");
            return;
        }

        // /typhon web token [duration] — issue a token only
        if (args.length >= 2 && args[1].equalsIgnoreCase("token")) {
            if (!apiServer.isIssueTempTokenEnabled()) {
                TyphonMessage.error(sender, "Temporary token issuance is disabled.");
                return;
            }

            long duration = 2 * 60 * 60 * 1000L; // default 2h
            String durationLabel = "2 hours";

            if (args.length >= 3) {
                long parsed = parseDuration(args[2]);
                if (parsed <= 0) {
                    TyphonMessage.error(sender, "Invalid duration: " + args[2] + ". Use formats like 30s, 30m, 2h, 7d");
                    return;
                }
                duration = parsed;
                durationLabel = args[2];
            }

            String token = apiServer.getAuth().createTempToken(duration);
            sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Typhon Web]");
            sender.sendMessage(ChatColor.GRAY + "Token (expires in " + durationLabel + "):");
            sender.sendMessage(ChatColor.GREEN + token);
            return;
        }

        sender.sendMessage(ChatColor.DARK_RED + "" + ChatColor.BOLD + "[Typhon Web]");

        String serverUrl = apiServer.getPublicUrl();
        boolean hasPlaceholder = serverUrl.contains("<your-server-ip>");

        boolean isConsole = !(sender instanceof Player);

        if (apiServer.isServeBundled()) {
            String bundledUrl = serverUrl + "/web/";
            sender.sendMessage(ChatColor.GRAY + "Bundled Dashboard:");
            if (isConsole || hasPlaceholder) {
                sender.sendMessage(ChatColor.AQUA + bundledUrl);
            } else {
                Component bundledLink = Component.text(bundledUrl)
                        .color(NamedTextColor.AQUA)
                        .decorate(TextDecoration.UNDERLINED)
                        .clickEvent(ClickEvent.openUrl(bundledUrl));
                sender.sendMessage(bundledLink);
            }
        }

        StringBuilder connectUrl = new StringBuilder(TYPHON_UI_BASE);
        connectUrl.append("/#/connect?server=").append(serverUrl);

        if (apiServer.isIssueTempTokenEnabled()) {
            String token = apiServer.getAuth().createTempToken(2 * 60 * 60 * 1000L);
            connectUrl.append("&token=").append(token);
        }

        sender.sendMessage(ChatColor.GRAY + "Remote Dashboard" +
                (apiServer.isIssueTempTokenEnabled() ? " (expires in 2 hours):" : ":"));
        if (isConsole) {
            sender.sendMessage(ChatColor.GREEN + connectUrl.toString());
        } else {
            Component link = Component.text("[Open Typhon Dashboard]")
                    .color(NamedTextColor.GREEN)
                    .decorate(TextDecoration.BOLD)
                    .clickEvent(ClickEvent.openUrl(connectUrl.toString()));
            sender.sendMessage(link);
        }

        if (hasPlaceholder) {
            sender.sendMessage(ChatColor.YELLOW + "Note: Replace <your-server-ip> with your server's public IP.");
        }
    }

    /**
     * Parse a duration string like "30s", "30m", "2h", "7d" into milliseconds.
     * Plain numbers are treated as minutes.
     */
    private static long parseDuration(String input) {
        input = input.trim().toLowerCase();
        if (input.isEmpty()) return -1;

        char suffix = input.charAt(input.length() - 1);
        try {
            if (Character.isDigit(suffix)) {
                return Long.parseLong(input) * 60 * 1000L;
            }
            long number = Long.parseLong(input.substring(0, input.length() - 1));
            if (number <= 0) return -1;
            switch (suffix) {
                case 's': return number * 1000L;
                case 'm': return number * 60 * 1000L;
                case 'h': return number * 60 * 60 * 1000L;
                case 'd': return number * 24 * 60 * 60 * 1000L;
                default: return -1;
            }
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static boolean hasPermission(CommandSender sender, String actionName) {
        return sender.hasPermission("typhon." + actionName);
    }

    public static List<String> searchVolcano(String key) {
        return me.alex4386.plugin.typhon.TyphonCommand.search(
                key, TyphonPlugin.listVolcanoes.keySet());
    }
}
