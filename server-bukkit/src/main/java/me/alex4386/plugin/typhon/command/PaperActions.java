package me.alex4386.plugin.typhon.command;

import me.alex4386.plugin.typhon.TyphonBlueMapUtils;
import me.alex4386.plugin.typhon.TyphonGaia;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.TyphonSounds;
import me.alex4386.plugin.typhon.TyphonToolEvents;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.TyphonWorlds;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.ash.VolcanoPyroclasticFlow;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentBuilderType;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentType;
import me.alex4386.plugin.typhon.web.server.TyphonAPIServer;
import me.alex4386.typhon.core.command.Arg;
import me.alex4386.typhon.core.command.Args;
import me.alex4386.typhon.core.command.CommandException;
import me.alex4386.typhon.core.command.CommandHost;
import me.alex4386.typhon.core.command.ConfigNode;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.plumbing.SeismicEvent;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * What the Paper plugin does for the core's commands: its worlds and global settings, its volcano
 * objects around the core's, the plugin's own engines (bombs, flows, caldera, landslide, builder,
 * recovery), Gaia, the web dashboard and the inspect line. The manual triggers of the engines
 * ({@code erupt ...}) are the legacy ones, kept as they were until the products stage replaces them.
 */
public final class PaperActions implements CommandHost {
    @Override
    public String hostName() {
        return "paper";
    }

    @Override
    public String version() {
        return TyphonPlugin.version;
    }

    @Override
    public Collection<WorldRuntime> runtimes() {
        List<WorldRuntime> list = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) list.add(TyphonWorlds.of(world));
        return list;
    }

    @Override
    public SettingsLayer globalSettings() {
        return TyphonWorlds.SETTINGS;
    }

    @Override
    public SetResult setGlobal(Setting setting, double value) {
        synchronized (TyphonWorlds.class) {
            return TyphonWorlds.setGlobal(setting, value);
        }
    }

    // ---- objects of the plugin around a core volcano ----

    static Volcano plugin(WorldVolcano v) throws CommandException {
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) if (volcano.core == v) return volcano;
        throw new CommandException(v.name() + " has no engines on this server yet");
    }

    /** The plugin's vent of a core vent name: the main vent, a vent of that name, or none. */
    static VolcanoVent vent(Volcano volcano, String name) throws CommandException {
        if (name == null || name.equals(volcano.core.record.ventName)) return volcano.mainVent;
        VolcanoVent vent = volcano.subVents.get(name);
        if (vent == null) throw new CommandException("vent " + name + " has no engines on this server yet");
        return vent;
    }

    private static VolcanoVent vent(Args args) throws CommandException {
        Volcano volcano = plugin(args.get("volcano"));
        return vent(volcano, args.word("vent"));
    }

    private static Player player(Sender sender) {
        return sender instanceof PaperSender p ? p.bukkitPlayer() : sender.player() == null ? null : Bukkit.getPlayer(sender.player());
    }

    @Override
    public WorldVolcano createVolcano(WorldRuntime runtime, String name, int x, int y, int z) throws Exception {
        World world = Bukkit.getWorld(runtime.name());
        if (world == null) throw new IllegalArgumentException("there is no loaded world named " + runtime.name());
        Block base = TyphonUtils.getHighestRocklikes(new Location(world, x, y, z));
        Volcano volcano = Volcano.create(name, base.getLocation());
        volcano.mainVent.setType(VolcanoVentType.CRATER);
        TyphonBlueMapUtils.addVolcanoOnMap(volcano);
        return volcano.core;
    }

    @Override
    public String deleteVolcano(WorldVolcano v) throws Exception {
        Volcano volcano = plugin(v);
        for (VolcanoVent vent : volcano.manager.getVents()) vent.lavaFlow.cooldownAll();
        long waiting = 0;
        for (VolcanoVent vent : volcano.manager.getVents()) waiting += vent.lavaFlow.waitingBlocks();
        if (waiting > 0) {
            synchronized (v.world) {
                v.enabled(false);
            }
            return waiting + " blocks of its lava are in chunks that are not loaded or are protected. It is paused and kept until they are"
                    + " written as rock: run the command again then.";
        }
        volcano.delete();
        return null;
    }

    @Override
    public void renameVolcano(WorldVolcano v, String name) throws Exception {
        plugin(v).rename(name);
    }

    @Override
    public void ventAdded(WorldVolcano v, String name) {
        try {
            Volcano volcano = plugin(v);
            WorldVolcano.Vent at = v.vent(name);
            World world = Bukkit.getWorld(v.world.name());
            VolcanoVent vent = new VolcanoVent(volcano, new Location(world, at.x(), at.y(), at.z()), name);
            vent.setType(at.shape().equals("fissure") ? VolcanoVentType.FISSURE : VolcanoVentType.CRATER);
            if (at.shape().equals("fissure")) {
                vent.fissureAngle = at.angleRad();
                vent.fissureLength = Math.max(1, at.length());
            }
            volcano.addVolcanoVent(vent);
            vent.initialize();
        } catch (CommandException e) {
            // a volcano without plugin objects: the core's vent stands alone
        }
    }

    @Override
    public void ventRemoved(WorldVolcano v, String name) {
        try {
            Volcano volcano = plugin(v);
            VolcanoVent vent = volcano.subVents.get(name);
            if (vent != null) vent.delete();
        } catch (CommandException e) {
            // nothing of the plugin's to remove
        }
    }

    @Override
    public void mainVentChanged(WorldVolcano v, String name) {
        try {
            Volcano volcano = plugin(v);
            VolcanoVent next = volcano.subVents.remove(name);
            if (next == null) return;
            VolcanoVent old = volcano.mainVent;
            // the old main vent keeps the name the core gave it as an ordinary vent
            String oldName = v.vents().stream().filter(w -> !w.main()).map(WorldVolcano.Vent::name).filter(n -> n.equals("main")
                    || volcano.subVents.get(n) == null).findFirst().orElse("main");
            old.name = oldName;
            volcano.subVents.put(oldName, old);
            next.name = null;
            volcano.mainVent = next;
            volcano.trySave(true);
        } catch (CommandException e) {
            // nothing of the plugin's to switch
        }
    }

    @Override
    public void changed(WorldVolcano v) {
        try {
            plugin(v).trySave(true);
        } catch (CommandException e) {
            // a core volcano alone is saved with its world
        }
    }

    @Override
    public void beforeRescale(WorldVolcano v) {
        try {
            for (VolcanoVent vent : plugin(v).manager.getVents()) vent.lavaFlow.cooldownAll();
        } catch (CommandException e) {
            // no plugin lava to count as rock
        }
    }

    // ---- nodes kept by the plugin's engines ----

    @Override
    public String node(WorldVolcano v, String ventName, ConfigNode node) {
        Volcano volcano;
        VolcanoVent vent;
        try {
            volcano = plugin(v);
            vent = node.kind() == ConfigNode.Kind.VENT ? vent(volcano, ventName) : volcano.mainVent;
        } catch (CommandException e) {
            return null;
        }
        return switch (node.key()) {
            case "lava.acceptPoured" -> onOff(volcano.mainVent.lavaFlow.settings.usePouredLava);
            case "lava.allowPickUp" -> onOff(volcano.mainVent.lavaFlow.settings.allowPickUp);
            case "recovery.enabled" -> node.kind() == ConfigNode.Kind.VOLCANO ? onOff(volcano.succession.isEnabled()) : onOff(vent.enableSuccession);
            case "recovery.soilChance" -> ConfigNode.fmt(volcano.mainVent.successionProbability);
            case "recovery.treeChance" -> ConfigNode.fmt(volcano.mainVent.successionTreeProbability);
            case "bombs.power.min" -> ConfigNode.fmt(vent.bombs.minBombPower);
            case "bombs.power.max" -> ConfigNode.fmt(vent.bombs.maxBombPower);
            case "bombs.radius.min" -> Integer.toString(vent.bombs.minBombRadius);
            case "bombs.radius.max" -> Integer.toString(vent.bombs.maxBombRadius);
            case "bombs.interval" -> Integer.toString(vent.bombs.bombDelay);
            case "bombs.baseY" -> vent.bombs.baseY == Integer.MIN_VALUE ? "auto" : Integer.toString(vent.bombs.baseY);
            case "bombs.count.min" -> Integer.toString(vent.explosion.settings.minBombCount);
            case "bombs.count.max" -> Integer.toString(vent.explosion.settings.maxBombCount);
            case "explosion.size" -> Integer.toString(vent.explosion.settings.explosionSize);
            case "explosion.damageSize" -> Integer.toString(vent.explosion.settings.damagingExplosionSize);
            case "vent.radius" -> Integer.toString(vent.craterRadius);
            case "vent.shape" -> vent.getType() == VolcanoVentType.FISSURE ? "fissure" : "crater";
            case "vent.fissure.length" -> Integer.toString(vent.fissureLength);
            case "vent.fissure.angle" -> ConfigNode.fmt(Math.round(Math.toDegrees(vent.fissureAngle) * 100) / 100.0);
            case "slide.angle" -> vent.landslide.landslideAngle == 0 ? "auto" : ConfigNode.fmt(Math.round(Math.toDegrees(vent.landslide.landslideAngle) * 100) / 100.0);
            default -> null;
        };
    }

    private static String onOff(boolean b) {
        return b ? "on" : "off";
    }

    @Override
    public String setNode(WorldVolcano v, String ventName, ConfigNode node, String value, Sender sender) {
        Volcano volcano;
        VolcanoVent vent;
        try {
            volcano = plugin(v);
            vent = node.kind() == ConfigNode.Kind.VENT ? vent(volcano, ventName) : volcano.mainVent;
        } catch (CommandException e) {
            return e.getMessage();
        }
        boolean on = "on".equals(value);
        switch (node.key()) {
            case "lava.acceptPoured" -> volcano.manager.getVents().forEach(w -> w.lavaFlow.settings.usePouredLava = on);
            case "lava.allowPickUp" -> volcano.manager.getVents().forEach(w -> w.lavaFlow.settings.allowPickUp = on);
            case "recovery.enabled" -> {
                if (node.kind() == ConfigNode.Kind.VOLCANO) volcano.succession.setEnabled(on);
                else vent.enableSuccession = value.equals("inherit") ? volcano.succession.isEnabled() : on;
            }
            case "recovery.soilChance" -> volcano.manager.getVents().forEach(w -> w.successionProbability = Double.parseDouble(value));
            case "recovery.treeChance" -> volcano.manager.getVents().forEach(w -> w.successionTreeProbability = Double.parseDouble(value));
            case "bombs.power.min" -> vent.bombs.minBombPower = Float.parseFloat(value);
            case "bombs.power.max" -> vent.bombs.maxBombPower = Float.parseFloat(value);
            case "bombs.radius.min" -> vent.bombs.minBombRadius = Integer.parseInt(value);
            case "bombs.radius.max" -> vent.bombs.maxBombRadius = Integer.parseInt(value);
            case "bombs.interval" -> vent.bombs.bombDelay = Integer.parseInt(value);
            case "bombs.baseY" -> {
                if (value.equals("auto")) vent.bombs.resetBaseY();
                else vent.bombs.baseY = (int) Double.parseDouble(value);
            }
            case "bombs.count.min" -> vent.explosion.settings.minBombCount = Integer.parseInt(value);
            case "bombs.count.max" -> vent.explosion.settings.maxBombCount = Integer.parseInt(value);
            case "explosion.size" -> vent.explosion.settings.explosionSize = Integer.parseInt(value);
            case "explosion.damageSize" -> vent.explosion.settings.damagingExplosionSize = Integer.parseInt(value);
            case "vent.radius" -> {
                vent.setRadius(Integer.parseInt(value));
                vent.flushCache();
            }
            case "vent.shape" -> {
                vent.setType(value.equals("fissure") ? VolcanoVentType.FISSURE : VolcanoVentType.CRATER);
                vent.flushCache();
            }
            case "vent.fissure.length" -> {
                vent.fissureLength = Integer.parseInt(value);
                vent.flushCache();
            }
            case "vent.fissure.angle" -> {
                if (value.equals("auto")) {
                    if (sender.player() == null) return "auto is the direction you look in: give degrees from the console or the web";
                    vent.fissureAngle = Math.toRadians(-sender.yaw());
                } else {
                    vent.fissureAngle = Math.toRadians(Double.parseDouble(value));
                }
                vent.flushCache();
            }
            case "slide.angle" -> vent.landslide.landslideAngle = value.equals("auto") ? 0 : Math.toRadians(Double.parseDouble(value));
            default -> {
                return node.key() + " is not simulated on this host";
            }
        }
        volcano.trySave(true);
        return null;
    }

    // ---- host verbs ----

    @Override
    public boolean supports(Verb verb) {
        return true;
    }

    @Override
    public Reply act(Verb verb, Sender sender, Args args) throws CommandException {
        String action = args.word("action");
        return switch (verb) {
            case TELEPORT -> teleport(sender, args);
            case COOL -> cool(args);
            case DOME -> dome(args);
            case FLOW -> flow(sender, args);
            case COLLAPSE -> collapse(args);
            case SLIDE -> slide(sender, args);
            case QUAKE -> quake(args);
            case BUILD -> build(args);
            case RECOVER_TOOL -> recoverTool(sender, args);
            case RECOVER -> recover(sender, args);
            case WEB -> web(sender, args);
            case MAP -> map(args);
            case GAIA -> GaiaCommands.run(action, sender, args);
            case INSPECT -> inspect(sender, args);
            case NEAR -> near(sender, args);
        };
    }

    private Reply teleport(Sender sender, Args args) throws CommandException {
        Volcano volcano = plugin(args.get("volcano"));
        VolcanoVent vent = vent(volcano, args.word("vent"));
        String who = args.word("player");
        Player target = who != null ? Bukkit.getPlayerExact(who) : player(sender);
        if (target == null) throw new CommandException(who != null ? who + " is not online" : "from the console or the web name the player to move");
        if (args.has("summit")) {
            Block summit = vent.getSummitBlock();
            target.teleportAsync(summit.getLocation().add(0.5, 1, 0.5));
        } else {
            vent.teleport(target);
        }
        return Reply.of().line("%s is at %s%s of %s.", target.getName(), args.has("summit") ? "the summit of vent " : "vent ",
                vent.getName() == null ? "main" : vent.getName(), volcano.name).build();
    }

    private Reply cool(Args args) throws CommandException {
        Volcano volcano = plugin(args.get("volcano"));
        if (args.has("vent")) {
            VolcanoVent vent = vent(volcano, args.word("vent"));
            vent.lavaFlow.cooldownAll();
            vent.bombs.shutdown();
            return Reply.of().line("Froze the lava of vent %s.", args.word("vent")).build();
        }
        volcano.quickCool();
        return Reply.of().line("Froze all lava of %s.", volcano.name).build();
    }

    private Reply dome(Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        switch (args.word("action")) {
            case "start" -> {
                vent.erupt.setStyle(VolcanoEruptStyle.LAVA_DOME);
                vent.start();
                return Reply.of().line("The lava dome eruption has started.").build();
            }
            case "stop" -> {
                vent.stop();
                return Reply.of().line("The lava dome eruption has stopped.").build();
            }
            default -> {
                TyphonSounds.EARTH_CRACKING.play(vent.getSummitBlock().getLocation(), SoundCategory.BLOCKS, 2f, 0f);
                vent.ash.triggerPyroclasticFlow();
                return Reply.of().line("The lava dome broke apart and released pyroclastic flows.").build();
            }
        }
    }

    private Reply flow(Sender sender, Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        int count = args.get("count", 1);
        boolean full = args.has("full");
        Arg.Position at = args.get("at");
        Block from = null;
        if (at != null) {
            World world = Bukkit.getWorld(at.world());
            if (world != null) from = world.getBlockAt(at.x(), at.y(), at.z());
        } else if (player(sender) != null) {
            from = player(sender).getLocation().getBlock();
        }
        for (int i = 0; i < count; i++) {
            VolcanoPyroclasticFlow flow = from != null ? vent.ash.triggerPyroclasticFlow(from)
                    : vent.caldera.isForming() ? vent.caldera.doEruptionPyroclasticFlows() : vent.ash.triggerPyroclasticFlow();
            if (full && flow != null) flow.setFull(true);
        }
        return Reply.of().line("%d pyroclastic flow(s) set off %s.", count, from != null ? "at " + from.getX() + " " + from.getY() + " " + from.getZ()
                : "at the vent").build();
    }

    private Reply collapse(Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        switch (args.word("action")) {
            case "start" -> {
                if (vent.isCaldera()) throw new CommandException("this vent has a caldera already; cancel it first");
                if (!vent.caldera.canCreateCaldera()) throw new CommandException("this vent is too small for a caldera");
                if (args.has("radius") && args.has("depth")) vent.caldera.autoSetup(args.get("radius"), args.get("depth"));
                else if (args.has("radius")) vent.caldera.autoSetup((int) args.get("radius"));
                else if (!vent.caldera.isSettedUp()) throw new CommandException("give the radius: erupt collapse start <radius> [depth]");
                vent.caldera.startErupt();
                return Reply.of().line("The caldera collapse has started.").build();
            }
            case "cancel" -> {
                vent.calderaRadius = -1;
                vent.getVolcano().trySave(true);
                return Reply.of().line("The caldera of this vent is cleared.").build();
            }
            default -> {
                return Reply.of().line("Caldera: ring %d of %d, %.1f %% done.", vent.caldera.currentRadius, vent.caldera.radius,
                        vent.caldera.getProgress() * 100).build();
            }
        }
    }

    private Reply slide(Sender sender, Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        switch (args.word("action")) {
            case "start" -> {
                String angle = args.word("angle");
                if (angle != null && !angle.equalsIgnoreCase("auto")) {
                    try {
                        vent.landslide.landslideAngle = Math.toRadians(Double.parseDouble(angle));
                    } catch (NumberFormatException e) {
                        throw new CommandException("the angle is degrees or auto, not " + angle);
                    }
                } else if (angle != null) {
                    vent.landslide.landslideAngle = 0;
                }
                vent.landslide.configure();
                vent.landslide.start();
                return Reply.of().line("The landslide has started towards %.0f degrees.", Math.toDegrees(vent.landslide.landslideAngle)).build();
            }
            case "cancel" -> {
                vent.landslide.clear();
                return Reply.of().line("The landslide is cleared.").build();
            }
            default -> {
                return Reply.of().line("Landslide: angle %.0f degrees, %s.", Math.toDegrees(vent.landslide.landslideAngle),
                        vent.landslide.isConfigured() ? "set up" : "not started").build();
            }
        }
    }

    private Reply quake(Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        double magnitude = args.number("magnitude", 2);
        Block at = TyphonUtils.getHighestRocklikes(vent.location.getBlock());
        vent.tremor.quake(new SeismicEvent(at.getX(), at.getY(), at.getZ(), magnitude));
        return Reply.of().line("A magnitude %.1f quake under vent %s.", magnitude, vent.getName() == null ? "main" : vent.getName()).build();
    }

    private Reply build(Args args) throws CommandException {
        VolcanoVent vent = vent(args);
        String action = args.word("action");
        if ("off".equals(action)) {
            vent.builder.setEnabled(false);
            return Reply.of().line("The builder is off.").build();
        }
        if ("height".equals(action)) {
            if (!args.has("y")) throw new CommandException("give the height: build height <y>");
            vent.builder.setType(VolcanoVentBuilderType.Y_THRESHOLD);
            vent.builder.setArguments(new String[] {Integer.toString(args.get("y"))});
            vent.builder.setEnabled(true);
            return Reply.of().line("The builder erupts until the summit reaches Y %d.", (int) args.get("y")).build();
        }
        Reply.Builder b = Reply.of().line("Builder: %s, %s.", vent.builder.getType() == null ? "not set" : vent.builder.getType().getName(),
                vent.builder.isRunning() ? "on" : "off");
        if (vent.builder.getArgumentMap() != null) vent.builder.getArgumentMap().forEach((k, value) -> b.line("  %s = %s", k, value));
        return b.build();
    }

    private Reply recoverTool(Sender sender, Args args) throws CommandException {
        Player p = player(sender);
        if (p == null) throw new CommandException("only a player can hold the recovery tool");
        Boolean state = args.get("state");
        boolean has = TyphonToolEvents.recoveryEnabled(p);
        if (state == null) return Reply.of().line("The recovery tool is %s for you.", has ? "on" : "off").build();
        if (state) {
            ItemStack stack = new ItemStack(Material.WOODEN_SHOVEL);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setItemName("Recovery");
                meta.setRarity(ItemRarity.EPIC);
                meta.lore(List.of(net.kyori.adventure.text.Component.text("Use it on ground to let plants return there.")));
                TyphonToolEvents.tag(meta, TyphonToolEvents.RECOVERY);
                stack.setItemMeta(meta);
            }
            p.getInventory().addItem(stack);
            TyphonToolEvents.registerRecovery(p);
            return Reply.of().line("The recovery tool is in your inventory.").build();
        }
        TyphonToolEvents.unregisterRecovery(p);
        return Reply.of().line("The recovery tool is off for you.").build();
    }

    private Reply recover(Sender sender, Args args) throws CommandException {
        Volcano volcano = plugin(args.get("volcano"));
        if (!args.has("here")) {
            return Reply.of().line("Recovery of %s: %s (recovery.enabled).", volcano.name, volcano.succession.isEnabled() ? "on" : "off").build();
        }
        Arg.Position p = Arg.where(sender, args);
        World world = Bukkit.getWorld(p.world());
        if (world == null) throw new CommandException("there is no loaded world named " + p.world());
        volcano.succession.runSuccession(world.getBlockAt(p.x(), p.y(), p.z()), true);
        return Reply.of().line("Recovery ran at %d %d %d.", p.x(), p.y(), p.z()).build();
    }

    private static final String TYPHON_UI_BASE = "https://typhon-ui.alex4386.me";

    private Reply web(Sender sender, Args args) throws CommandException {
        TyphonAPIServer server = TyphonPlugin.apiServer;
        if (server == null || !server.isEnabled()) throw new CommandException("the web features are off: configure the web section of config.yml and reload");
        if (!server.isRunning()) throw new CommandException("the web API is not running: see the server log");
        if (args.has("token")) {
            if (!server.isIssueTempTokenEnabled()) throw new CommandException("temporary tokens are switched off");
            long ms = 2 * 60 * 60 * 1000L;
            String label = "2 hours";
            if (args.has("duration")) {
                double s = me.alex4386.typhon.core.settings.Durations.parse(args.word("duration"), 0.05);
                if (!(s > 0)) throw new CommandException("not a duration: " + args.word("duration") + " (30s, 30m, 2h, 7d)");
                ms = (long) (s * 1000);
                label = args.word("duration");
            }
            String token = server.getAuth().createTempToken(ms);
            return Reply.of().line("Token (expires in %s):", label).line(token).put("token", token).build();
        }
        String url = server.getPublicUrl();
        Reply.Builder b = Reply.of();
        if (server.isServeBundled()) b.line("Bundled dashboard: " + url + "/web/");
        StringBuilder connect = new StringBuilder(TYPHON_UI_BASE).append("/#/connect?server=").append(url);
        if (server.isIssueTempTokenEnabled()) connect.append("&token=").append(server.getAuth().createTempToken(2 * 60 * 60 * 1000L));
        b.line("Remote dashboard%s: %s", server.isIssueTempTokenEnabled() ? " (expires in 2 hours)" : "", connect);
        if (url.contains("<your-server-ip>")) b.line("Replace <your-server-ip> with your server's public address.");
        return b.put("url", connect.toString()).build();
    }

    private Reply map(Args args) throws CommandException {
        Volcano volcano = plugin(args.get("volcano"));
        if (!TyphonBlueMapUtils.getBlueMapAvailable()) throw new CommandException("BlueMap is not available");
        TyphonBlueMapUtils.reRenderVolcano(volcano);
        return Reply.of().line("The map of %s is queued for rendering.", volcano.name).build();
    }

    private Reply inspect(Sender sender, Args args) throws CommandException {
        Player p = player(sender);
        if (p == null) throw new CommandException("only a player can inspect: the display is about the block you look at");
        InspectLayer layer;
        if ("layer".equals(args.word("action"))) {
            layer = InspectLayer.of(args.word("layer"));
        } else {
            Boolean on = args.get("state");
            InspectLayer now = me.alex4386.plugin.typhon.TyphonInspect.layer(p);
            layer = (on == null ? now == null : on) ? (now != null ? now : InspectLayer.HEAT) : null;
        }
        me.alex4386.plugin.typhon.TyphonInspect.set(p, layer);
        return Reply.of().line(layer == null ? "Inspect is off." : "Inspecting " + layer.name().toLowerCase(Locale.ROOT) + ": look at a block.").build();
    }

    private Reply near(Sender sender, Args args) throws CommandException {
        Arg.Position p = Arg.where(sender, args);
        World world = Bukkit.getWorld(p.world());
        Reply.Builder b = Reply.of();
        if (world == null) return b.build();
        Location at = new Location(world, p.x(), p.y(), p.z());
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (!volcano.location.getWorld().equals(world)) continue;
            for (VolcanoVent vent : volcano.manager.getVents()) {
                if (vent.isBombAffected(at)) b.line("  bombs of %s/%s reach here (%.0f blocks)", volcano.name, vent.getName(), vent.bombs.maxDistance);
                if (vent.isInLavaFlow(at)) b.line("  lava of %s/%s reaches here (%.0f blocks)", volcano.name, vent.getName(), vent.longestFlowLength);
            }
        }
        return b.build();
    }

    /** The Gaia commands. */
    static final class GaiaCommands {
        private GaiaCommands() {}

        static Reply run(String action, Sender sender, Args args) throws CommandException {
            switch (action) {
                case "enable", "disable" -> {
                    WorldRuntime r = args.get("world");
                    World world = Bukkit.getWorld(r.name());
                    TyphonGaia.setWorldEnabled(world, action.equals("enable"));
                    return Reply.of().line("Gaia %s %s.", action.equals("enable") ? "now places volcanoes in" : "no longer places volcanoes in",
                            world.getName()).build();
                }
                case "spacing" -> {
                    if (args.has("blocks")) {
                        TyphonGaia.bubbleRadius = args.get("blocks");
                        TyphonGaia.saveConfig();
                    }
                    return Reply.of().line("Gaia keeps volcanoes %d blocks apart.", TyphonGaia.bubbleRadius).build();
                }
                case "spawn" -> {
                    String where = args.word("where");
                    Volcano made;
                    if ("here".equals(where)) {
                        Arg.Position p = Arg.where(sender, args);
                        World world = Bukkit.getWorld(p.world());
                        if (world == null) throw new CommandException("there is no loaded world named " + p.world());
                        made = TyphonGaia.spawnSite(new Location(world, p.x(), p.y(), p.z()));
                    } else {
                        World world = where != null ? Bukkit.getWorld(where) : sender.world() != null ? Bukkit.getWorld(sender.world()) : null;
                        if (world == null) throw new CommandException("give the world: gaia spawn <world>");
                        made = TyphonGaia.spawnRandomVolcano(world);
                    }
                    if (made == null) throw new CommandException("Gaia found no place for a volcano");
                    return Reply.of().line("Gaia created %s (dynamics) at %d %d %d; it lives through its history in the background.", made.name,
                            made.location.getBlockX(), made.location.getBlockY(), made.location.getBlockZ()).build();
                }
                default -> {
                    Reply.Builder b = Reply.of().line("Gaia places new volcanoes as worlds grow; each runs on its own plumbing.");
                    for (World world : TyphonGaia.enabledWorlds) {
                        b.line("- %s: %d of %d volcanoes", world.getName(), me.alex4386.plugin.typhon.volcano.VolcanoManager.getVolcanoesOnWorld(world).size(),
                                TyphonGaia.getAdequateVolcanoCount(world));
                    }
                    if (TyphonGaia.enabledWorlds.isEmpty()) b.line("No world is enabled: /typhon gaia enable <world>");
                    b.line("Spacing %d blocks.", TyphonGaia.bubbleRadius);
                    return b.build();
                }
            }
        }
    }
}
