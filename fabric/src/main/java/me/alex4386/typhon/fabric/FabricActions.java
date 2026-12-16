package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.command.Args;
import me.alex4386.typhon.core.command.CommandException;
import me.alex4386.typhon.core.command.CommandHost;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * What the Fabric mod does for the core's commands: its worlds (one runtime per dimension), its
 * global settings file, its volcano objects, and the few host verbs it has (teleport, freezing
 * lava, the inspect line, the web app's handshake). The Paper plugin's own engines (bombs, flows, caldera, landslide,
 * builder, recovery, Gaia) are not here: those commands say so. {@code /typhon web} is the remote module's.
 */
final class FabricActions implements CommandHost {
    private static MinecraftServer server() {
        return TyphonMod.server;
    }

    @Override
    public String hostName() {
        return "fabric";
    }

    @Override
    public String version() {
        return TyphonMod.version();
    }

    @Override
    public Collection<WorldRuntime> runtimes() {
        List<WorldRuntime> list = new ArrayList<>();
        for (TyphonMod.Dimension in : TyphonMod.dimensions()) list.add(in.runtime());
        return list;
    }

    @Override
    public SettingsLayer globalSettings() {
        return TyphonMod.SETTINGS;
    }

    @Override
    public SetResult setGlobal(Setting setting, double value) {
        SetResult result = TyphonMod.SETTINGS.set(setting, value);
        if (result.applied()) TyphonMod.saveSettings();
        return result;
    }

    private ServerLevel level(WorldRuntime runtime) {
        for (TyphonMod.Dimension in : TyphonMod.dimensions()) if (in.runtime() == runtime) return in.level();
        throw new IllegalStateException("no level for " + runtime.name());
    }

    private static FabricVolcano of(WorldVolcano v) {
        FabricVolcano f = TyphonMod.volcanoes.get(v.name());
        if (f == null || f.core != v) throw new IllegalStateException(v.name() + " is not a volcano of this server");
        return f;
    }

    // ---- life of a volcano ----

    @Override
    public WorldVolcano createVolcano(WorldRuntime runtime, String name, int x, int y, int z) {
        return TyphonMod.create(name, level(runtime), x, z).core;
    }

    @Override
    public String deleteVolcano(WorldVolcano v) {
        FabricVolcano f = of(v);
        // lava still molten freezes where it stands: left as vanilla lava it would start to run
        int waiting = 0;
        synchronized (v.world) {
            for (LavaField field : v.lavaFields()) field.freezeAll(f.in.world());
            for (LavaField field : v.lavaFields()) {
                LavaField.Stats left = field.stats();
                waiting += left.cells() + left.waitingCells();
            }
        }
        if (waiting > 0) {
            f.enabled(false);
            return "Its lava is frozen; " + waiting + " columns of it are still to be written as rock (a budget's worth each tick,"
                    + " and only in loaded chunks). It is paused and kept until then: run the command again in a moment.";
        }
        TyphonMod.remove(f);
        return null;
    }

    @Override
    public void renameVolcano(WorldVolcano v, String name) {
        FabricVolcano f = of(v);
        if (TyphonMod.find(name) != null && TyphonMod.find(name) != f) throw new IllegalArgumentException("a volcano named " + name + " exists already");
        String old = v.name();
        v.world.rename(v, name);
        TyphonMod.volcanoes.remove(old);
        TyphonMod.volcanoes.put(name, new FabricVolcano(v, f.in));
    }

    @Override
    public void mainVentChanged(WorldVolcano v, String vent) {
        FabricVolcano f = of(v);
        TyphonMod.volcanoes.put(v.name(), new FabricVolcano(v, f.in));
    }

    // ---- a vent's line ----

    /**
     * The shape, length and angle of a vent, kept in the core's vent record: the core lays a fissure's conduit along them
     * (products P10), so they are set here as Paper sets them, through {@link WorldVolcano#reshapeVent}. The main vent is a
     * crater. Other host nodes have no engine here.
     */
    @Override
    public String node(WorldVolcano v, String vent, me.alex4386.typhon.core.command.ConfigNode node) {
        WorldVolcano.Vent w = v.vent(vent);
        if (w == null) return null;
        return switch (node.key()) {
            case "vent.shape" -> w.shape();
            case "vent.fissure.length" -> Integer.toString(w.length() > 0 ? w.length() : DEFAULT_FISSURE_LENGTH);
            case "vent.fissure.angle" -> me.alex4386.typhon.core.command.ConfigNode.fmt(Math.round(Math.toDegrees(w.angleRad()) * 100) / 100.0);
            default -> null;
        };
    }

    @Override
    public String setNode(WorldVolcano v, String vent, me.alex4386.typhon.core.command.ConfigNode node, String value, Sender sender) {
        String key = node.key();
        if (!key.equals("vent.shape") && !key.startsWith("vent.fissure.")) return key + " is not simulated on this host";
        WorldVolcano.Vent w = v.vent(vent);
        if (w == null) return "there is no vent \"" + vent + "\"";
        if (w.main()) return "the main vent is a crater";
        String shape = w.shape();
        double angle = w.angleRad();
        int length = w.length() > 0 ? w.length() : DEFAULT_FISSURE_LENGTH;
        try {
            switch (key) {
                case "vent.shape" -> shape = value.equals("fissure") ? "fissure" : "crater";
                case "vent.fissure.length" -> length = Integer.parseInt(value);
                case "vent.fissure.angle" -> {
                    if (value.equals("auto")) {
                        if (sender.player() == null) return "auto is the direction you look in: give degrees from the console or the web";
                        angle = Math.toRadians(-sender.yaw());
                    } else {
                        angle = Math.toRadians(Double.parseDouble(value));
                    }
                }
                default -> {
                    return key + " is not simulated on this host";
                }
            }
        } catch (NumberFormatException e) {
            return key + " is not a number: " + value;
        }
        synchronized (v.world) {
            try {
                v.reshapeVent(vent, shape, angle, length);
            } catch (IllegalArgumentException e) {
                return e.getMessage();
            }
        }
        return null;
    }

    /** The length a fissure has where none was given: the node's default, as {@code vent add} gives one. */
    private static final int DEFAULT_FISSURE_LENGTH = Integer.parseInt(me.alex4386.typhon.core.command.ConfigNodes.VENT_FISSURE_LENGTH.defaultText());

    // ---- host verbs ----

    @Override
    public boolean supports(Verb verb) {
        return verb == Verb.TELEPORT || verb == Verb.COOL || verb == Verb.INSPECT || verb == Verb.QUAKE || verb == Verb.PALETTE || verb == Verb.WEB;
    }

    @Override
    public Reply act(Verb verb, Sender sender, Args args) throws CommandException {
        return switch (verb) {
            case TELEPORT -> teleport(sender, args);
            case COOL -> cool(args);
            case INSPECT -> inspect(sender, args);
            case QUAKE -> quake(args);
            case PALETTE -> palette(sender, args);
            case WEB -> me.alex4386.typhon.remote.WebCommand.run(FabricRemote.remote, sender, FabricRemote.invoker(sender), args.word("action"),
                    args.word("offer"), args.word("id"));
            default -> Reply.error("not simulated on this host");
        };
    }

    /** {@code /typhon palette vanilla}: the mod's blocks of a world written as their stand-ins. */
    private Reply palette(Sender sender, Args args) throws CommandException {
        WorldRuntime r = args.get("world");
        if (r == null && sender.world() != null) r = runtime(sender.world());
        if (r == null) throw new CommandException("give the world: from the console there is no world you are in");
        ServerLevel level = level(r);
        String line;
        try {
            java.util.UUID who = sender.player();
            line = FabricPaletteConversion.start(level, message -> {
                TyphonMod.LOGGER.info(message);
                ServerPlayer player = who == null ? null : server().getPlayerList().getPlayer(who);
                if (player != null) player.sendSystemMessage(net.minecraft.network.chat.Component.literal("[Typhon] " + message));
            });
        } catch (java.io.IOException e) {
            throw new CommandException("cannot read the region files of " + r.name() + ": " + e.getMessage());
        }
        Reply.Builder b = Reply.of().line(line);
        if (TyphonBlocks.registered() && !TyphonBlocks.placeStandIns())
            b.line("Typhon still writes its own blocks from now on. Remove the mod, or turn on vanilla-compatibility mode, before more is written.");
        return b.build();
    }

    /** A felt earthquake under a vent, at its floor. */
    private Reply quake(Args args) {
        WorldVolcano v = args.get("volcano");
        String vent = args.has("vent") ? args.word("vent") : v.record.ventName;
        WorldVolcano.Vent at = v.vent(vent);
        double magnitude = args.number("magnitude", 2);
        int y;
        synchronized (v.world) {
            y = v.ventFloor(at);
        }
        FabricTremor.quake(level(v.world), v.scale(), new me.alex4386.typhon.core.plumbing.SeismicEvent(at.x(), y, at.z(), magnitude));
        return Reply.of().line("A magnitude %.1f quake under vent %s.", magnitude, vent).build();
    }

    private Reply teleport(Sender sender, Args args) throws CommandException {
        WorldVolcano v = args.get("volcano");
        String vent = args.has("vent") ? args.word("vent") : v.record.ventName;
        WorldVolcano.Vent at = v.vent(vent);
        String who = args.word("player");
        ServerPlayer player = who != null ? server().getPlayerList().getPlayerByName(who)
                : sender.player() == null ? null : server().getPlayerList().getPlayer(sender.player());
        if (player == null) throw new CommandException(who != null ? who + " is not online" : "from the console or the web name the player to move");
        int x = at.x(), z = at.z(), y;
        synchronized (v.world) {
            y = v.ventFloor(at) + 1;
            if (args.has("summit")) {
                int best = Integer.MIN_VALUE;
                for (int dx = -32; dx <= 32; dx += 2) for (int dz = -32; dz <= 32; dz += 2) {
                    if (!v.world.reads.cached(at.x() + dx, at.z() + dz)) continue;
                    int floor = v.world.reads.floorY(at.x() + dx, at.z() + dz, at.y());
                    if (floor > best) {
                        best = floor;
                        x = at.x() + dx;
                        z = at.z() + dz;
                        y = floor + 1;
                    }
                }
            }
        }
        ServerLevel level = level(v.world);
        player.teleportTo(level, x + 0.5, y, z + 0.5, java.util.Set.of(), player.getYRot(), player.getXRot(), true);
        return Reply.of().line("%s is at %s%s of %s.", player.getScoreboardName(), args.has("summit") ? "the summit near " : "vent ", vent, v.name()).build();
    }

    private Reply cool(Args args) {
        WorldVolcano v = args.get("volcano");
        FabricVolcano f = of(v);
        int frozen = 0;
        synchronized (v.world) {
            for (LavaField field : v.lavaFields()) {
                if (args.has("vent") && !field.id.equals(args.word("vent"))) continue;
                field.freezeAll(f.in.world());
                frozen++;
            }
        }
        return Reply.of().line("Froze the lava of %s%s (%d field(s)).", v.name(), args.has("vent") ? " at vent " + args.word("vent") : "", frozen).build();
    }

    /** {@code /typhon inspect on|off}: the core has switched the session; the tool goes into the inventory. */
    private Reply inspect(Sender sender, Args args) throws CommandException {
        ServerPlayer player = sender.player() == null ? null : server().getPlayerList().getPlayer(sender.player());
        if (player == null) throw new CommandException("only a player can inspect: the tool shows the block you look at");
        if (!"on".equals(args.word("action"))) return Reply.of().build();
        return FabricInspect.give(player) ? Reply.of().line("The inspect tool is in your inventory.").build() : Reply.of().build();
    }
}
