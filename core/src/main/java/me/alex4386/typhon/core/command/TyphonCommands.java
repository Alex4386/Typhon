package me.alex4386.typhon.core.command;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSession;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.inspect.Pin;
import me.alex4386.typhon.core.command.Arg.Position;
import me.alex4386.typhon.core.command.HostActions.Verb;
import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.gas.GasHazard;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.plumbing.Campaign;
import me.alex4386.typhon.core.plumbing.CampaignPreview;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.plumbing.SiteSurvey;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static me.alex4386.typhon.core.command.Reports.f;
import static me.alex4386.typhon.core.command.Reports.low;

/**
 * The one definition of Typhon's commands: {@code /typhon}, {@code /volcano} and its alias
 * {@code /vol}. Paper and Fabric register this tree with their own command systems, and remote clients
 * run the same executors; nothing about a command is defined anywhere else.
 */
public final class TyphonCommands {
    private final CommandHost host;
    private CommandTree tree;

    private TyphonCommands(CommandHost host) {
        this.host = host;
    }

    public static CommandTree build(CommandHost host) {
        TyphonCommands c = new TyphonCommands(host);
        CommandTree tree = new CommandTree(host);
        c.tree = tree;
        tree.root(c.typhon(tree)).root(c.volcano()).alias("vol", "volcano");
        return tree;
    }

    private static final Permission ROOT = Permission.op("typhon");

    // ======================================================================== /typhon

    private Node typhon(CommandTree tree) {
        Node settings = Node.literal("settings").help("server, world and volcano settings, with what each inherits").perm("typhon.settings").then(
                Node.literal("global").help("list / show / set a server-wide setting")
                        .args(Arg.setting("key").opt(), Arg.value("value").opt()).run(this::settingsGlobal),
                Node.literal("world").help("list / show / set a setting of a world (yours without one)")
                        .args(Arg.world("world").opt(), Arg.setting("key").opt(), Arg.value("value").opt()).run(this::settingsWorld),
                Node.literal("volcano").help("list / show / set a setting or node of a volcano").then(
                        Node.param(Arg.volcano("volcano")).help("list / show / set a setting or node of this volcano")
                                .args(Arg.key("key", ConfigNode.Kind.VOLCANO).opt(), Arg.value("value").opt()).run(this::settingsVolcano)));
        Node gaia = Node.literal("gaia").help("Gaia, which places new volcanoes: enabled worlds and quotas").perm("typhon.gaia")
                .run((s, a) -> host.supports(Verb.GAIA) ? hostVerb(Verb.GAIA, "status").run(s, a)
                        : Reply.of().line("Gaia does not place volcanoes on this host; /typhon gaia candidates lists the lava pockets seen.").build()).then(
                        Node.literal("enable").help("let Gaia place volcanoes in a world").perm("typhon.gaia.worlds").needs(Verb.GAIA)
                                .args(Arg.world("world")).run(hostVerb(Verb.GAIA, "enable")),
                        Node.literal("disable").help("stop Gaia placing volcanoes in a world").perm("typhon.gaia.worlds").needs(Verb.GAIA)
                                .args(Arg.world("world")).run(hostVerb(Verb.GAIA, "disable")),
                        Node.literal("spawn").help("here: a site at the position; else survey a world and pick").perm("typhon.gaia.spawn").needs(Verb.GAIA)
                                .args(Arg.choice("where", ctx -> spawnChoices(ctx)).as("here|<world>").opt(), Arg.position()).run(hostVerb(Verb.GAIA, "spawn")),
                        Node.literal("candidates").help("lava pockets seen in loaded chunks, with their scores")
                                .args(Arg.world("world").opt()).run(this::candidates),
                        Node.literal("spacing").help("get or set the least distance between two volcanoes").needs(Verb.GAIA)
                                .args(Arg.integer("blocks", 1, 1_000_000).opt()).run(hostVerb(Verb.GAIA, "spacing")));
        Node debug = Node.literal("debug").help("engine costs, budgets, dumps and cross-sections").perm("typhon.debug").then(
                Node.literal("engines").help("per-engine tick cost, active and quiet cells, lag, writes")
                        .args(Arg.choice("reset", "reset").opt(), Arg.world("world").opt()).run(this::debugEngines),
                Node.literal("budget").help("energy, water, gas or magma books and their imbalance")
                        .args(Arg.choice("layer", "heat", "water", "gas", "magma"), Arg.volcano("volcano").opt(), Arg.world("world").opt())
                        .run(this::debugBudget),
                Node.literal("section").help("cross-section of a layer along a line, written to a file")
                        .args(Arg.choice("layer", "heat", "water", "gas", "magma"), Arg.integer("x1", -30_000_000, 30_000_000),
                                Arg.integer("z1", -30_000_000, 30_000_000), Arg.integer("x2", -30_000_000, 30_000_000),
                                Arg.integer("z2", -30_000_000, 30_000_000), Arg.world("world").opt(), Arg.word("file").opt())
                        .run(this::debugSection),
                Node.literal("dump").help("a volcano's whole plumbing as JSON, written to a file")
                        .args(Arg.volcano("volcano"), Arg.word("file").opt()).run(this::debugDump),
                Node.literal("cell").help("everything the fields hold for one block (default: the one you look at)")
                        .args(Arg.position()).run(this::debugCell),
                Node.literal("displays").help("display entities: players, bytes each is sent; a test load of bombs where you stand")
                        .args(Arg.choice("action", "test", "stop").opt(), Arg.integer("count", 1, 10_000).opt(),
                                Arg.integer("seconds", 1, 3600).opt(), Arg.world("world").opt()).run(this::debugDisplays),
                Node.literal("map").help("re-render a volcano on the web map").needs(Verb.MAP)
                        .args(Arg.volcano("volcano")).run(hostVerb(Verb.MAP, "render")));
        Node inspect = Node.literal("inspect").help("the inspect tool: live values of the block you look at").perm("typhon.inspect")
                .args(Arg.toggle("state").opt()).run(this::inspectToggle).then(
                        Node.literal("layer").help("what the tool shows")
                                .args(Arg.choice("layer", "overview", "heat", "water", "gas", "lava", "magma", "stress", "ground", "plants", "wind", "ash", "airborne_ash")).run(this::inspectLayer),
                        Node.literal("depth").help("probe that far below the block you look at")
                                .args(Arg.word("blocks").as("blocks|off")).run(this::inspectDepth),
                        Node.literal("overlay").help("colour the cells around the block you look at (clients with the mod)")
                                .args(Arg.toggle("state").opt()).run(this::inspectOverlay),
                        Node.literal("pin").help("pin the block you look at, or a position (at most 8)")
                                .args(Arg.label("label").opt(), Arg.position()).run(this::inspectPin),
                        Node.literal("unpin").help("remove a pin, or all")
                                .args(Arg.word("n").as("n|all")).run(this::inspectUnpin),
                        Node.literal("pins").help("table of the pinned points and their values").run(this::inspectPins),
                        Node.literal("watch").help("how the pins changed over a window (default 60 s)")
                                .args(Arg.integer("seconds", 1, Pin.HISTORY * Inspector.PIN_TICKS / 20).opt()).run(this::inspectWatch));
        return Node.literal("typhon").perm(ROOT).help("Typhon: version and the commands you may use").run((s, a) -> info(tree, s)).then(
                Node.literal("help").help("usage of any command path").args(Arg.text("path").opt())
                        .run((s, a) -> Reply.of().lines(tree.help(s, a.has("path") ? CommandTree.tokens(a.word("path"), false) : new String[0])).build()),
                Node.literal("create").help("a volcano with a site and a main vent").perm("typhon.create")
                        .args(Arg.word("name"), Arg.choice("mode", "dynamics", "guided", "manual").opt(), Arg.position()).run(this::create),
                Node.literal("list").help("volcanoes: mode, alert, erupting, distance").perm(Permission.everyone("typhon.list"))
                        .args(Arg.world("world").opt()).run(this::list),
                Node.literal("near").help("volcanoes and vents near a position, and the hazards there").perm(Permission.everyone("typhon.near"))
                        .args(Arg.position()).run(this::near),
                inspect,
                settings,
                gaia,
                Node.literal("sprint").help("run the history of every dynamics volcano of a world ahead (coarse)").perm("typhon.sprint")
                        .args(Arg.number("years", 0.001, 1e9), Arg.world("world").opt()).run(this::sprintWorld),
                Node.literal("recover").help("the recovery tool").perm("typhon.recover").needs(Verb.RECOVER_TOOL)
                        .args(Arg.toggle("state").opt()).run(hostVerb(Verb.RECOVER_TOOL, "toggle")),
                Node.literal("web").help("connect the web app: run the command its page shows").perm("typhon.web").needs(Verb.WEB)
                        .args(Arg.word("offer").opt()).run(hostVerb(Verb.WEB, "offer")).then(
                                Node.literal("list").help("your web sessions; every one from the console").needs(Verb.WEB).run(hostVerb(Verb.WEB, "list")),
                                Node.literal("revoke").help("end a web session, or all of them").needs(Verb.WEB)
                                        .args(Arg.word("id")).run(hostVerb(Verb.WEB, "revoke"))),
                Node.literal("palette").help("the blocks Typhon writes").perm("typhon.palette").needs(Verb.PALETTE).then(
                        Node.literal("vanilla").help("write the mod's own blocks of a world as their vanilla stand-ins, before the mod is removed")
                                .needs(Verb.PALETTE).args(Arg.world("world").opt()).run(hostVerb(Verb.PALETTE, "vanilla"))),
                debug);
    }

    private Node.Executor hostVerb(Verb verb, String action) {
        return (s, a) -> {
            a.put("action", a.has("action") ? a.get("action") : action);
            return host.act(verb, s, a);
        };
    }

    private static List<String> spawnChoices(Arg.Ctx ctx) {
        List<String> list = new ArrayList<>();
        list.add("here");
        for (WorldRuntime r : ctx.host().runtimes()) list.add(r.name());
        return list;
    }

    private Reply info(CommandTree tree, Sender s) {
        Reply.Builder b = Reply.of().line("Typhon %s on %s: real volcanoes, simulated in SI units.", host.version(), host.hostName());
        b.put("version", host.version()).put("host", host.hostName());
        for (Node r : tree.roots()) b.lines(tree.usageLines(s, r));
        return b.build();
    }

    private WorldRuntime worldOf(Sender s, Args a) throws CommandException {
        WorldRuntime r = a.get("world");
        if (r != null) return r;
        r = s.world() == null ? null : host.runtime(s.world());
        if (r == null) throw new CommandException("give the world: from the console or the web there is no world you are in");
        return r;
    }

    // ---- inspect ----

    /** The world runtime of a player who inspects, and their uuid. */
    private record Inspecting(WorldRuntime runtime, UUID player) {}

    private Inspecting inspecting(Sender s) throws CommandException {
        if (s.player() == null || s.world() == null) throw new CommandException("only a player can inspect: the tool shows the block you look at");
        WorldRuntime r = host.runtime(s.world());
        if (r == null) throw new CommandException("there is no loaded world named " + s.world());
        return new Inspecting(r, s.player());
    }

    private Reply inspectToggle(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        boolean on;
        synchronized (in.runtime) {
            InspectSession now = in.runtime.inspect.find(in.player);
            Boolean want = a.get("state");
            on = in.runtime.inspect.toggle(in.player, want != null ? want : now == null || !now.on);
        }
        a.put("action", on ? "on" : "off");
        Reply host = this.host.supports(Verb.INSPECT) ? this.host.act(Verb.INSPECT, s, a) : null;
        Reply.Builder b = Reply.of();
        if (on) {
            InspectLayer layer;
            synchronized (in.runtime) {
                layer = in.runtime.inspect.session(in.player).layer;
            }
            b.line("Inspect is on (%s). Right click with the tool: next layer, sneaking: previous; left click: pin; sneak and scroll: probe depth.",
                    layer.lower());
        } else {
            b.line("Inspect is off.");
        }
        if (host != null && host.lines() != null) b.lines(host.lines());
        return b.put("on", on).build();
    }

    private Reply inspectLayer(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        InspectLayer layer = InspectLayer.of(a.word("layer"));
        synchronized (in.runtime) {
            in.runtime.inspect.layer(in.player, layer);
        }
        return Reply.of().line("Inspect shows %s.", layer.lower()).put("layer", layer.lower()).build();
    }

    private Reply inspectDepth(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        String word = a.word("blocks");
        int blocks;
        if (word.equalsIgnoreCase("off")) {
            blocks = 0;
        } else {
            try {
                blocks = Integer.parseInt(word);
            } catch (NumberFormatException e) {
                throw new CommandException("the depth is a number of blocks or off, not " + word);
            }
            if (blocks < 0 || blocks > Inspector.MAX_DEPTH) throw new CommandException("the depth is 0 to " + Inspector.MAX_DEPTH + " blocks");
        }
        synchronized (in.runtime) {
            blocks = in.runtime.inspect.depth(in.player, blocks);
        }
        return Reply.of().line(blocks == 0 ? "Inspect samples the block you look at." : "Inspect samples " + blocks + " blocks below the block you look at.")
                .put("depth", blocks).build();
    }

    private Reply inspectOverlay(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        boolean on;
        synchronized (in.runtime) {
            Boolean want = a.get("state");
            on = want != null ? want : !in.runtime.inspect.session(in.player).overlay;
            in.runtime.inspect.overlay(in.player, on);
        }
        return Reply.of().line(on ? "The overlay is on: a client with the mod colours the cells around the block you look at."
                : "The overlay is off.").put("overlay", on).build();
    }

    private Reply inspectPin(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        Position p = a.get("at");
        if (p != null && !p.world().equals(s.world())) throw new CommandException("pins are in the world you are in");
        int n;
        int[] at;
        synchronized (in.runtime) {
            at = p != null ? new int[] {p.x(), p.y(), p.z()} : in.runtime.inspect.target(in.player);
            if (at == null) at = s.lookTarget(Inspector.REACH);
            if (at == null) throw new CommandException("look at a block, or give the position: pin [label] at <x> <y> <z>");
            n = in.runtime.inspect.pin(in.player, at[0], at[1], at[2], a.has("label") ? a.word("label") : null);
        }
        if (n == 0) throw new CommandException("all " + InspectSession.MAX_PINS + " pins are taken: /typhon inspect unpin <n|all>");
        return Reply.of().line("Pin %d at %d %d %d.", n, at[0], at[1], at[2]).put("pin", n).build();
    }

    private Reply inspectUnpin(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        String which = a.word("n");
        synchronized (in.runtime) {
            if (which.equalsIgnoreCase("all")) return Reply.of().line("Removed %d pin(s).", in.runtime.inspect.unpinAll(in.player)).build();
            int n;
            try {
                n = Integer.parseInt(which);
            } catch (NumberFormatException e) {
                throw new CommandException("give the pin's number or all, not " + which);
            }
            if (!in.runtime.inspect.unpin(in.player, n)) throw new CommandException("there is no pin " + n);
            return Reply.of().line("Removed pin %d.", n).build();
        }
    }

    private Reply inspectPins(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        synchronized (in.runtime) {
            return Reply.of().lines(in.runtime.inspect.pinsTable(in.player)).build();
        }
    }

    private Reply inspectWatch(Sender s, Args a) throws CommandException {
        Inspecting in = inspecting(s);
        int seconds = a.has("seconds") ? (Integer) a.get("seconds") : 60;
        synchronized (in.runtime) {
            return Reply.of().lines(in.runtime.inspect.watch(in.player, seconds)).build();
        }
    }

    // ---- create, list, near ----

    private Reply create(Sender s, Args a) throws CommandException {
        String name = a.word("name");
        ControlMode mode = a.has("mode") ? ControlMode.of(a.word("mode")) : ControlMode.GUIDED;
        Position p = Arg.where(s, a);
        WorldRuntime runtime = host.runtime(p.world());
        if (runtime == null) throw new CommandException("there is no loaded world named " + p.world());
        if (host.volcano(name) != null) throw new CommandException("a volcano named " + name + " exists already");
        WorldVolcano v;
        try {
            v = host.createVolcano(runtime, name, p.x(), p.y(), p.z());
        } catch (UnresolvedSettingException e) {
            throw new CommandException("cannot create " + name + ": " + e.getMessage() + ". Set it with /typhon settings world " + runtime.name()
                    + " <key> <value>");
        } catch (Exception e) {
            throw new CommandException("cannot create " + name + ": " + e.getMessage());
        }
        synchronized (runtime) {
            v.mode(mode);
        }
        host.changed(v);
        Reply.Builder b = Reply.of().line("Created volcano \"%s\" (%s) at %d, %d, %d.", name, low(mode), p.x(), p.y(), p.z());
        synchronized (runtime) {
            Plumbing pl = v.plumbing;
            b.line("Site: supply %.3g m3/s of %s at pace x%s; melt source %.0f m below the datum.", v.settings.get(Settings.PLUMBING_SUPPLY),
                    Reports.magmaText(pl.site().supply), ConfigNode.fmt(v.settings.get(Settings.SPEED_PLUMBING)), -pl.source().elevationM);
            double repose = pl.reposeEstimateS();
            if (Double.isFinite(repose))
                b.line("The source sends a pulse about every %s (%s of uptime at this pace).", Durations.text(repose),
                        Durations.text(repose / v.settings.get(Settings.SPEED_PLUMBING) / v.settings.get(Settings.SCALE_TIME) * 0.05));
            b.line(switch (mode) {
                case DYNAMICS -> "Physics decides when it erupts. No reservoir yet. Use \"/volcano " + name + " sprint <years>\" to run its history ahead, or wait.";
                case GUIDED -> "Start an eruption with \"/volcano " + name + " start <style>\"; the solver finds how, physics runs it.";
                case MANUAL -> "Start it with \"/volcano " + name + " start\": the body under the vent is held so that it erupts lava.supply until you stop it.";
            });
            b.put("volcano", Reports.volcanoJson(v));
        }
        return b.build();
    }

    private Reply list(Sender s, Args a) {
        WorldRuntime only = a.get("world");
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        for (WorldVolcano v : host.volcanoes()) {
            if (only != null && v.world != only) continue;
            String distance = "";
            synchronized (v.world) {
                if (s.placed() && v.world.name().equals(s.world()))
                    distance = f(", %.0f blocks away", Math.hypot(v.record.ventX + 0.5 - s.x(), v.record.ventZ + 0.5 - s.z()));
                b.line("- " + Reports.status(v) + " (" + v.world.name() + distance + ")");
                list.add(Reports.volcanoJson(v));
            }
        }
        if (list.isEmpty()) b.line(only == null ? "No volcanoes. Create one with /typhon create <name>." : "No volcanoes in " + only.name() + ".");
        return b.put("volcanoes", list).build();
    }

    private Reply near(Sender s, Args a) throws CommandException {
        Position p = Arg.where(s, a);
        WorldRuntime runtime = host.runtime(p.world());
        if (runtime == null) throw new CommandException("there is no loaded world named " + p.world());
        Reply.Builder b = Reply.of().line("Near %d %d %d in %s:", p.x(), p.y(), p.z(), p.world());
        JsonArray near = new JsonArray();
        synchronized (runtime) {
            for (WorldVolcano v : runtime.volcanoes()) {
                WorldVolcano.Vent nearest = null;
                double best = Double.POSITIVE_INFINITY;
                for (WorldVolcano.Vent vent : v.vents()) {
                    double d = Math.hypot(vent.x() - p.x(), vent.z() - p.z());
                    if (d < best) {
                        best = d;
                        nearest = vent;
                    }
                }
                if (nearest == null || best > 4096) continue;
                b.line("- %s: vent %s %.0f blocks %s", Reports.status(v), nearest.name(), best,
                        Reports.compass(nearest.x() - p.x(), nearest.z() - p.z()));
                JsonObject o = new JsonObject();
                o.addProperty("volcano", v.name());
                o.addProperty("vent", nearest.name());
                o.addProperty("distance", best);
                near.add(o);
            }
            FieldSample sample = new FieldSample();
            runtime.fields.sample(p.x(), p.y(), p.z(), sample);
            int level = GasHazard.level(sample.co2Ppm, sample.so2Ppm, sample.h2sPpm);
            b.line("Here: ground %.0f C, CO2 %.0f ppm, SO2 %.1f ppm, H2S %.1f ppm: %s", sample.temperatureC, sample.co2Ppm, sample.so2Ppm,
                    sample.h2sPpm, level == GasHazard.DAMAGE ? "gas that hurts" : level == GasHazard.NAUSEA ? "gas that sickens" : "air is safe");
            if (runtime.view().holds(p.x(), p.y(), p.z())) b.line("Here: lava.");
            b.put("temperatureC", sample.temperatureC).put("gasLevel", level);
        }
        if (near.isEmpty()) b.line("No volcano within 4096 blocks.");
        b.put("near", near);
        if (host.supports(Verb.NEAR)) {
            Reply extra = host.act(Verb.NEAR, s, a);
            b.lines(extra.lines());
        }
        return b.build();
    }

    // ---- settings ----

    private Reply settingsGlobal(Sender s, Args a) throws CommandException {
        Setting key = a.get("key");
        return Setter.layer(host.globalSettings(), key == null ? null : key.key, a.word("value"), host::setGlobal, null);
    }

    private Reply settingsWorld(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        Setting key = a.get("key");
        return Setter.layer(r.settings, key == null ? null : key.key, a.word("value"), (setting, v) -> {
            synchronized (r) {
                return r.settings.set(setting, v);
            }
        }, Setting.Scope.WORLD);
    }

    private Reply settingsVolcano(Sender s, Args a) throws CommandException {
        return Setter.volcano(host, a.get("volcano"), a.word("key"), a.word("value"), s);
    }

    // ---- gaia, sprint ----

    private Reply candidates(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        synchronized (r) {
            var pockets = r.caves.lavaPockets();
            List<WorldVolcano> volcanoes = new ArrayList<>(r.volcanoes());
            int[] sites = new int[volcanoes.size() * 2];
            for (int i = 0; i < volcanoes.size(); i++) {
                sites[2 * i] = volcanoes.get(i).record.ventX;
                sites[2 * i + 1] = volcanoes.get(i).record.ventZ;
            }
            int lavaY = r.profile().lavaLevelObserved() ? r.profile().lavaLevelY() : r.world.minY();
            for (var pocket : pockets) {
                SiteSurvey.Candidate c = SiteSurvey.best(List.of(pocket), sites, lavaY, pocket.x(), pocket.z(), 0);
                if (c == null) continue;
                b.line("%d %d %d: %d blocks of lava, score %.2f", pocket.x(), pocket.y(), pocket.z(), pocket.blocks(), c.score());
                JsonObject o = new JsonObject();
                o.addProperty("x", pocket.x());
                o.addProperty("y", pocket.y());
                o.addProperty("z", pocket.z());
                o.addProperty("blocks", pocket.blocks());
                o.addProperty("score", c.score());
                list.add(o);
            }
        }
        if (list.isEmpty()) b.line("No lava pocket seen in " + r.name() + " yet: they are read from loaded chunks.");
        return b.put("candidates", list).build();
    }

    private Reply sprintWorld(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        double years = a.number("years", 0);
        List<String> names = new ArrayList<>();
        synchronized (r) {
            for (WorldVolcano v : r.volcanoes()) {
                if (v.mode() != ControlMode.DYNAMICS || !v.record.enabled) continue;
                v.plumbing.sprint(years, false, false);
                names.add(v.name());
            }
        }
        if (names.isEmpty()) throw new CommandException("no running dynamics volcano in " + r.name());
        return Reply.of().line("Sprinting %s by %s years (coarse); each stops at its own first eruption.", String.join(", ", names), ConfigNode.fmt(years))
                .line(COARSE_NOTE).put("volcanoes", String.join(",", names)).put("coarse", true).build();
    }

    // ---- debug ----

    private Reply debugEngines(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        List<String> lines;
        synchronized (r) {
            if (a.has("reset")) r.engines.resetStats();
            lines = new ArrayList<>(r.diagnostics.engines());
        }
        jobLines(lines, "world jobs", r.jobs.stats(), r.jobs.pending());
        jobLines(lines, "host jobs", host.hostJobs(), -1);
        return Reply.of().line("Engines of " + r.name() + (a.has("reset") ? " (costs reset)" : "") + ":").lines(lines).build();
    }

    /** A table of what each kind of job has cost: steps, ended, mean and worst ms per step. */
    private static void jobLines(List<String> lines, String title, List<me.alex4386.typhon.core.job.JobScheduler.Stats> stats, long pending) {
        if (stats.isEmpty() && pending <= 0) return;
        lines.add(title + (pending >= 0 ? " (" + pending + " queued)" : "") + ":");
        for (var st : stats) {
            lines.add(String.format(java.util.Locale.ROOT, "  %-18s steps %d  ended %d  mean %.3f ms  worst %.3f ms", st.name(), st.steps(), st.finished(),
                    st.meanMillis(), st.worstNanos() / 1e6));
        }
    }

    private Reply debugDisplays(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        String action = a.has("action") ? a.word("action") : "";
        synchronized (r) {
            if (action.equals("test")) {
                if (s.player() == null) throw new CommandException("a test load is thrown where you stand: run it as a player");
                int count = (int) a.number("count", 100);
                int seconds = (int) a.number("seconds", 30);
                r.displays.test(count, s.x(), s.y(), s.z(), r.tickCount() + 20L * seconds);
                return Reply.of().line("Throwing " + count + " test bombs from here for " + seconds + " s; /typhon debug displays shows what each player is sent.").build();
            }
            if (action.equals("stop")) r.displays.test(0, 0, 0, 0, 0);
            return Reply.of().line("Displays of " + r.name() + ":").lines(r.displays.report()).build();
        }
    }

    private Reply debugBudget(Sender s, Args a) throws CommandException {
        String layer = a.word("layer");
        if (layer.equals("magma")) {
            WorldVolcano v = a.get("volcano");
            if (v == null) throw new CommandException("the magma budget is per volcano: /typhon debug budget magma <volcano>");
            synchronized (v.world) {
                return Reports.magmaBudget(v);
            }
        }
        WorldVolcano v = a.get("volcano");
        WorldRuntime r = v != null ? v.world : worldOf(s, a);
        synchronized (r) {
            List<String> lines = switch (layer) {
                case "heat" -> r.diagnostics.heatBudget();
                case "water" -> r.diagnostics.waterBudget();
                default -> r.diagnostics.gasBudget();
            };
            return Reply.of().lines(lines).build();
        }
    }

    /** A file in the world's {@code typhon/dumps} folder; only a plain name is accepted. */
    private static Path dumpFile(WorldRuntime r, String name, String fallback) throws CommandException {
        if (r.store == null) throw new CommandException("this world keeps no files");
        String file = name == null ? fallback : name;
        if (!file.matches("[A-Za-z0-9._-]{1,64}") || file.startsWith(".")) throw new CommandException("a file name is letters, digits, . - and _");
        return r.store.directory().resolve("dumps").resolve(file);
    }

    /** Pretty JSON of {@code debug dump}; made once (its first use costs a hundred ms). */
    private static final com.google.gson.Gson PRETTY = new GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues().create();

    /** Writes a report file on the world's store writer thread, never on the thread that runs commands. */
    private static me.alex4386.typhon.core.job.ResumableJob<Path> write(WorldRuntime r, Path file, java.util.function.Supplier<String> text) {
        return me.alex4386.typhon.core.job.IoJob.of(r.ioExecutor(), () -> {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text.get(), StandardCharsets.UTF_8);
            return file;
        });
    }

    /** Tells the sender how a report job ended. */
    private static <T> void report(Sender s, me.alex4386.typhon.core.job.JobHandle<T> h, java.util.function.Function<T, String> done) {
        h.whenFinished(x -> {
            if (x.succeeded()) s.tell(done.apply(x.result()));
            else if (x.failure() != null) s.tell("Typhon: " + x.name() + " failed: " + x.failure().getMessage());
        });
    }

    /**
     * Samples the line as a job of the world (a budget's worth of columns a tick) and writes the
     * file on the store's writer; the sender is told when it is written.
     */
    private Reply debugSection(Sender s, Args a) throws CommandException {
        WorldRuntime r = worldOf(s, a);
        String layer = a.word("layer");
        int x1 = a.get("x1"), z1 = a.get("z1"), x2 = a.get("x2"), z2 = a.get("z2");
        if (Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1)) > 4096) throw new CommandException("a section is at most 4096 blocks long");
        Path file = dumpFile(r, a.word("file"), "section-" + layer + "-" + System.currentTimeMillis() / 1000 + ".tsv");
        Reports.SectionJob section;
        synchronized (r) {
            section = new Reports.SectionJob(r, layer, x1, z1, x2, z2);
        }
        int[] cells = new int[1];
        var job = section.then(rows -> {
            cells[0] = rows.size() - 1;
            return write(r, file, () -> String.join("\n", rows) + "\n");
        }).named("debug section");
        report(s, r.jobs.submit(job), f -> String.format("Wrote %d cells to %s (columns: %s)", cells[0], f, Reports.header(layer).replace('\t', ' ')));
        return Reply.of().line("Sampling %d columns along the line into %s; you are told when it is written.", section.columns(), file)
                .put("file", file.toString()).put("columns", section.columns()).build();
    }

    /** Takes the plumbing's JSON in the world's next tick and writes it on the store's writer. */
    private Reply debugDump(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        Path file = dumpFile(v.world, a.word("file"), "dump-" + v.name() + "-" + System.currentTimeMillis() / 1000 + ".json");
        var job = me.alex4386.typhon.core.job.Jobs.supply(() -> Reports.dump(v))
                .then(dump -> write(v.world, file, () -> PRETTY.toJson(dump))).named("debug dump");
        report(s, v.world.jobs.submit(job), f -> "Wrote the plumbing of " + v.name() + " to " + f);
        return Reply.of().line("Writing the plumbing of %s to %s; you are told when it is written.", v.name(), file).put("file", file.toString()).build();
    }

    private Reply debugCell(Sender s, Args a) throws CommandException {
        Position p = a.get("at");
        if (p == null) {
            int[] look = s.lookTarget(100);
            if (look == null) {
                if (!s.placed()) throw new CommandException("from the console or the web give the block: at <x> <y> <z> <world>");
                look = new int[] {(int) Math.floor(s.x()), (int) Math.floor(s.y()) - 1, (int) Math.floor(s.z())};
            }
            p = new Position(look[0], look[1], look[2], s.world());
        }
        WorldRuntime r = host.runtime(p.world());
        if (r == null) throw new CommandException("there is no loaded world named " + p.world());
        List<String> lines;
        me.alex4386.typhon.core.inspect.InspectSample sample;
        synchronized (r) {
            lines = r.diagnostics.cell(p.x(), p.y(), p.z());
            sample = r.inspect.sample(p.x(), p.y(), p.z());
        }
        for (InspectLayer layer : InspectLayer.values()) lines.add("  " + layer.lower() + ": " + Inspector.line(layer, sample));
        Reply.Builder b = Reply.of().lines(lines);
        b.put("x", p.x()).put("y", p.y()).put("z", p.z()).put("world", p.world()).put("volcano", sample.volcano)
                .put("reservoir", sample.reservoirId).put("material", sample.f.material == null ? "unknown" : low(sample.f.material))
                .put("feature", low(sample.f.feature));
        float[] slots = sample.slots();
        for (int i = 0; i < slots.length; i++) {
            if (i == me.alex4386.typhon.core.inspect.InspectSample.FEATURE) continue;
            if (Float.isFinite(slots[i])) b.put(me.alex4386.typhon.core.inspect.InspectSample.SLOT_NAMES[i], slots[i]);
        }
        return b.build();
    }

    // ======================================================================== /volcano

    private Node volcano() {
        Node ventNode = Node.param(Arg.vent("vent")).help("a vent: alert, styles asked and observed, genesis, lava, summit").perm(Permission.everyone("typhon.volcano.info")).run(this::ventInfo).then(
                Node.literal("help").help("what can be done with this vent").run((s, a) -> Reply.of()
                        .lines(helpOf(s, "volcano", a)).build()),
                Node.literal("set").help("vent nodes, with what each inherits").perm("typhon.volcano.vent.set")
                        .args(Arg.key("key", ConfigNode.Kind.VENT).opt(), Arg.value("value").opt())
                        .run((s, a) -> Setter.vent(host, a.get("volcano"), a.word("vent"), a.word("key"), a.word("value"), s)),
                Node.literal("style").help("solve the conditions for a style on the reservoir under the vent").perm("typhon.volcano.vent.style")
                        .args(Arg.style("style"), Arg.choice("apply", "apply").opt()).run(this::ventStyle),
                Node.literal("extend").help("change how long a guided eruption runs, counted from now").perm("typhon.volcano.vent.extend")
                        .args(Arg.span("duration")).run(this::extend),
                Node.literal("main").help("make it the main vent").perm("typhon.volcano.vent.main").run(this::makeMain),
                Node.literal("goto").help("teleport yourself or a player to it or its summit").perm("typhon.volcano.goto").needs(Verb.TELEPORT)
                        .args(Arg.choice("summit", "summit").opt(), Arg.player("player").opt()).run(hostVerb(Verb.TELEPORT, "goto")),
                Node.literal("cool").help("freeze this vent's lava").perm("typhon.volcano.cool").needs(Verb.COOL).run(hostVerb(Verb.COOL, "vent")),
                Node.literal("remove").help("remove this vent").perm("typhon.volcano.vent.remove").run(this::removeVent),
                Node.literal("erupt").help("manual products of the host's engines").perm("typhon.volcano.vent.erupt").then(
                        Node.literal("dome").help("lava dome: start or stop it").needs(Verb.DOME)
                                .args(Arg.choice("action", "start", "stop")).run(hostVerb(Verb.DOME, "start")),
                        Node.literal("collapse").help("caldera collapse: start, status, cancel").needs(Verb.COLLAPSE)
                                .args(Arg.choice("action", "start", "status", "cancel"), Arg.integer("radius", 1, 10_000).opt(),
                                        Arg.integer("depth", 1, 10_000).opt()).run(hostVerb(Verb.COLLAPSE, "status")),
                        Node.literal("slide").help("landslide or lateral blast: start, status, cancel").needs(Verb.SLIDE)
                                .args(Arg.choice("action", "start", "status", "cancel"), Arg.word("angle").as("degrees|auto").opt()).run(hostVerb(Verb.SLIDE, "status")),
                        Node.literal("quake").help("a felt earthquake at the vent").needs(Verb.QUAKE)
                                .args(Arg.number("magnitude", -2, 9).opt()).run(hostVerb(Verb.QUAKE, "quake"))));
        Node vents = Node.literal("vent").help("the vents of the volcano").perm("typhon.volcano.vent").run(this::ventList).then(
                Node.literal("add").help("a vent at your position").perm("typhon.volcano.vent.add")
                        .args(Arg.word("name"), Arg.choice("shape", "crater", "fissure").opt(), Arg.word("angle").as("degrees|auto").opt(), Arg.position())
                        .run(this::addVent),
                ventNode);
        Node plumbing = Node.literal("plumbing").help("supply, source, reservoirs, dikes, conduits, unrest").perm("typhon.volcano.plumbing")
                .run(lockedV(Reports::plumbing)).then(
                        Node.literal("chamber").help("pressure, volume, depth, composition, crystals, gas of a reservoir")
                                .args(Arg.integer("id", 1, Integer.MAX_VALUE).opt()).run((s, a) -> {
                                    WorldVolcano v = a.get("volcano");
                                    synchronized (v.world) {
                                        return Reports.chamber(v, a.get("id"));
                                    }
                                }),
                        Node.literal("dikes").help("dikes and sills: state, depth, opening, speed, arrest").run(lockedV(Reports::dikes)),
                        Node.literal("conduit").help("per vent: feed, length, radius, openness, ascent, flux needed to stay open")
                                .run(lockedV(Reports::conduits)),
                        Node.literal("gas").help("what the volcano's gas did").run(lockedV(Reports::gas)),
                        Node.literal("unrest").help("quakes, tremor, uplift, gas flux, alert").run(lockedV(Reports::unrest)),
                        Node.literal("freeze").help("turn all magma of this volcano to rock").perm("typhon.volcano.plumbing.freeze").run(this::freeze));
        Node hold = Node.literal("hold").help("constraints you impose on the plumbing; alone: the list").perm("typhon.volcano.hold").run(this::holds).then(
                Node.literal("dikes").help("no new dike leaves the volcano's bodies").args(Arg.toggle("state").opt()).run(this::holdDikes),
                Node.literal("conduit").help("a vent's conduit cannot close").args(Arg.vent("vent"), Arg.toggle("state").opt()).run(this::holdConduit),
                Node.literal("pressure").help("a reservoir is held at an overpressure").args(Arg.integer("reservoir", 1, Integer.MAX_VALUE),
                        Arg.word("mpa").as("MPa|off")).run(this::holdPressure),
                Node.literal("state").help("a reservoir's temperature, crystals and composition stay as they are")
                        .args(Arg.integer("reservoir", 1, Integer.MAX_VALUE), Arg.toggle("state").opt()).run(this::holdState),
                Node.literal("clear").help("remove every hold").run(this::holdClear));
        Node sprint = Node.literal("sprint").help("run the slow system ahead (coarse unless exact); stops at the first eruption unless through").perm("typhon.volcano.sprint")
                .args(Arg.number("years", 0.001, 1e9), Arg.choice("through", "through").opt(), Arg.choice("exact", "exact").opt()).run(this::sprint).then(
                        Node.literal("status").help("how far the sprint is").run(this::sprintStatus),
                        Node.literal("cancel").help("stop the sprint").run(this::sprintCancel));
        Node campaign = Node.literal("campaign").help("a goal and a plan of eruptions and reposes at a vent; alone: its progress")
                .perm("typhon.volcano.campaign").run(this::campaignStatus).then(
                        Node.literal("start").help("start a campaign: a goal, and phases (default: one until the goal)")
                                .args(Arg.vent("vent").opt(), Arg.word("goal").as(GOAL_SHAPE), Arg.text("phases").as(PLAN_SHAPE).opt()).run(this::campaignStart),
                        Node.literal("status").help("the goal, the phase it is in, and how far it got").run(this::campaignStatus),
                        Node.literal("preview").help("what a plan (or the running campaign's) would erupt, without changing the volcano")
                                .args(Arg.vent("vent").opt(), Arg.word("goal").as(GOAL_SHAPE).opt(), Arg.text("phases").as(PLAN_SHAPE).opt()).run(this::campaignPreview),
                        Node.literal("retarget").help("a new goal, and new phases from now if any are given")
                                .args(Arg.word("goal").as(GOAL_SHAPE), Arg.text("phases").as(PLAN_SHAPE).opt()).run(this::campaignRetarget),
                        Node.literal("cancel").help("stop the campaign; a running eruption goes on").run(this::campaignCancel));
        Node forecast = Node.literal("forecast").help("what the volcano is expected to do: an estimate of the reduced model, every figure a range")
                .perm("typhon.volcano.forecast").args(Arg.vent("vent").opt()).run(this::forecast);
        Node intrude = Node.literal("intrude").help("place one magma pulse by hand").perm("typhon.volcano.intrude").then(
                Node.literal("dike").help("a dike under the main vent").args(Arg.number("volumeM3", 1, 1e13).as("m3").opt()).run(this::intrudeDike),
                Node.literal("sill").help("a sill at a depth under the main vent").args(Arg.number("depthM", 1, 1e6).as("depth m"), Arg.number("volumeM3", 1, 1e13).as("m3").opt())
                        .run(this::intrudeSill));
        Node one = Node.param(Arg.volcano("volcano")).help("a volcano: mode, alert, vents, reservoirs, holds, sprint").perm(Permission.everyone("typhon.volcano.info")).run(lockedV(this::volcanoInfo)).then(
                Node.literal("help").help("what can be done with this volcano").run((s, a) -> Reply.of().lines(helpOf(s, "volcano", a)).build()),
                Node.literal("start").help("open a conduit: held until stop (manual), the reservoir, or a style (guided)").perm("typhon.volcano.start")
                        .args(Arg.vent("vent").opt(), Arg.choice("how", TyphonCommands::startChoices).as("manual|reservoir|<style>").opt(),
                                Arg.number("intensity", 1e-3, 1e12).as("kg/s").opt(),
                                Arg.target("target").opt()).run(this::start),
                Node.literal("stop").help("plug the conduit (every vent's without one given)").perm("typhon.volcano.stop")
                        .args(Arg.vent("vent").opt()).run(this::stop),
                Node.literal("pause").help("halt this volcano's physics").perm("typhon.volcano.pause").run((s, a) -> pause(a, false)),
                Node.literal("resume").help("continue this volcano's physics").perm("typhon.volcano.pause").run((s, a) -> pause(a, true)),
                Node.literal("mode").help("dynamics, guided or manual").perm("typhon.volcano.mode")
                        .args(Arg.choice("mode", "dynamics", "guided", "manual").opt()).run(this::mode),
                Node.literal("set").help("volcano settings and nodes, with what each inherits").perm("typhon.volcano.set")
                        .args(Arg.key("key", ConfigNode.Kind.VOLCANO).opt(), Arg.value("value").opt())
                        .run((s, a) -> Setter.volcano(host, a.get("volcano"), a.word("key"), a.word("value"), s)),
                vents,
                plumbing,
                sprint,
                campaign,
                forecast,
                hold,
                intrude,
                Node.literal("recover").help("recovery status, or one run at a position").perm("typhon.volcano.recover").needs(Verb.RECOVER)
                        .args(Arg.choice("here", "here").opt(), Arg.position()).run(hostVerb(Verb.RECOVER, "status")),
                Node.literal("goto").help("teleport to the main vent or the summit").perm("typhon.volcano.goto").needs(Verb.TELEPORT)
                        .args(Arg.choice("summit", "summit").opt(), Arg.player("player").opt()).run(hostVerb(Verb.TELEPORT, "goto")),
                Node.literal("cool").help("freeze all lava of the volcano").perm("typhon.volcano.cool").needs(Verb.COOL).run(hostVerb(Verb.COOL, "volcano")),
                Node.literal("rename").help("give the volcano another name").perm("typhon.volcano.rename").args(Arg.word("name")).run(this::rename),
                Node.literal("delete").help("freeze its magma and lava and delete it").perm("typhon.volcano.delete").run(this::delete));
        return Node.literal("volcano").perm(Permission.everyone("typhon.list")).help("volcanoes; same as /typhon list").run(this::list).then(one);
    }

    private static List<String> startChoices(Arg.Ctx ctx) {
        List<String> list = new ArrayList<>(List.of("manual", "reservoir"));
        list.addAll(ConfigNodes.STYLES);
        return list;
    }

    private List<String> helpOf(Sender s, String root, Args a) {
        // the node the help literal hangs under: the volcano, or the vent
        List<String> path = new ArrayList<>();
        path.add(root);
        WorldVolcano v = a.get("volcano");
        path.add(v.name());
        if (a.has("vent")) {
            path.add("vent");
            path.add(a.word("vent"));
        }
        return tree.help(s, path.toArray(new String[0]));
    }

    private interface VolcanoReport {
        Reply of(WorldVolcano v) throws CommandException;
    }

    private static Node.Executor lockedV(VolcanoReport report) {
        return (s, a) -> {
            WorldVolcano v = a.get("volcano");
            synchronized (v.world) {
                return report.of(v);
            }
        };
    }

    private Reply volcanoInfo(WorldVolcano v) {
        return Reports.volcanoInfo(v, null);
    }

    private static String ventOf(Args a) {
        WorldVolcano v = a.get("volcano");
        return a.has("vent") ? a.word("vent") : v.record.ventName;
    }

    // ---- start, stop, pause, mode ----

    private Reply start(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = ventOf(a);
        String how = a.word("how");
        Reply.Builder b;
        synchronized (v.world) {
            ControlMode mode = v.mode();
            EruptionClassifier.Style style = null;
            if (how != null && !how.equals("manual") && !how.equals("reservoir")) style = EruptionClassifier.Style.valueOf(how.toUpperCase(Locale.ROOT));
            if (how == null) {
                switch (mode) {
                    case DYNAMICS -> how = "reservoir";
                    case MANUAL -> how = "manual";
                    case GUIDED -> {
                        style = v.ventStyle(vent);
                        if (style == null) throw new CommandException(v.name() + " is guided: name a style, /volcano " + v.name() + " start ["
                                + vent + "] <" + String.join("|", ConfigNodes.STYLES) + "> [kg/s] [for <duration>|indefinite], or set eruption.style");
                    }
                }
            }
            if ((a.has("intensity") || a.has("target")) && style == null)
                throw new CommandException("an intensity and a duration go with a style, in guided mode");
            if (style != null) {
                if (mode != ControlMode.GUIDED)
                    throw new CommandException("a start with a style belongs to guided mode (/volcano " + v.name() + " mode guided); in " + low(mode)
                            + " mode use /volcano " + v.name() + " vent " + vent + " style " + low(style));
                return guided(s, v, vent, style, a);
            }
            if (how.equals("manual")) {
                if (mode != ControlMode.MANUAL)
                    throw new CommandException("a manual start belongs to manual mode (/volcano " + v.name() + " mode manual); in " + low(mode) + " mode "
                            + (mode == ControlMode.GUIDED ? "start with a style" : "start on the reservoir, or let physics start it"));
                ConduitState c = v.openManual(vent);
                if (c == null) {
                    String why = v.whyNotOpen(vent, Plumbing.FeedChoice.MANUAL);
                    throw new CommandException("no conduit opened at " + vent + (why != null ? ": " + why : ""));
                }
                var hold = c.manual;
                String body = c.feedId == ConduitState.SOURCE ? "the deep source (no reservoir under the vent)" : "reservoir #" + c.feedId;
                if (hold.holdsSupply()) {
                    b = Reply.of().line("Opened vent %s on %s at %.1f MPa: %.3g m3/s of the site's supply comes in from below (booked as manual) until you stop it.",
                            vent, body, c.feed().overpressurePa() / 1e6, hold.supplyM3PerS());
                    b.line("The body is not held (manual.hold supply): its pressure follows what comes in and what erupts. It erupts its own magma (%s)"
                            + " and settles at %.1f MPa, where the conduit carries the supply; stop ends it and the body keeps its state.",
                            Reports.magmaText(c.feed().magma()), hold.overpressurePa() / 1e6);
                    if (!hold.matched()) b.line("Warning: no pressure makes this conduit carry lava.supply; the body fills until its wall's limit stops the supply.");
                } else {
                    b = Reply.of().line("Opened vent %s on %s, held at %.1f MPa: it erupts the body's own magma (%s) at %s until you stop it.", vent, body,
                            hold.overpressurePa() / 1e6, Reports.magmaText(c.feed().magma()), hold.fluxNowM3PerS() > 0 ? f("%.3g m3/s", hold.fluxNowM3PerS()) : "no flux");
                    b.line("As much of the site's supply comes in from below as erupts (booked as manual); stop ends it and the body keeps its state.");
                    if (!hold.matched()) b.line("Warning: no pressure makes this conduit carry lava.supply; it erupts what it can carry.");
                }
                if (hold.matched() && !hold.selfSustaining())
                    b.line("Note: at this flux a natural conduit would freeze %s; it is held open until you stop it.", hold.freezesInS() > 0
                            ? "once its magma has cooled, in about " + Durations.text(hold.freezesInS()) : "now");
            } else {
                ConduitState c = v.openReservoir(vent);
                String why = c == null ? v.whyNotOpen(vent, Plumbing.FeedChoice.RESERVOIR) : null;
                if (why != null && !why.startsWith("no reservoir")) throw new CommandException("no conduit opened at " + vent + ": " + why); // held
                if (c == null) throw new CommandException("no eruptible magma lies under vent " + vent + ": no reservoir. "
                        + (mode == ControlMode.MANUAL ? "A manual start draws on the deep source: /volcano " + v.name() + " start " + vent + " manual"
                        : "Let it grow one (/volcano " + v.name() + " sprint <years>) or intrude sills."));
                b = Reply.of().line("Opened vent %s on reservoir #%d at %.1f MPa. Physics decides how it erupts and when it ends; "
                        + "\"/volcano %s stop\" plugs it.", vent, c.feedId, c.feed().overpressurePa() / 1e6, v.name());
            }
            b.put("conduit", Reports.conduitJson(v.plumbing.conduit(vent)));
        }
        host.changed(v);
        return b.build();
    }

    /**
     * A guided start: what it solves for is taken now, under the world's lock; the style solver and
     * the decline run on a worker; the conduit opens in the world's next tick (as a job of the world),
     * and the sender is told then. A volcano that changed under the solve is solved again.
     */
    private Reply guided(Sender s, WorldVolcano v, String vent, EruptionClassifier.Style style, Args a) throws CommandException {
        Arg.Target target = a.get("target");
        double intensity = a.number("intensity", Double.NaN);
        double duration = target == null ? Double.NaN : target.seconds();
        Plumbing.GuidedPlan plan = v.planGuided(vent, style, intensity, duration);
        if (plan.refused != null) return guidedReply(v, vent, style, target, plan.refused);
        var job = guidedJob(v, vent, style, intensity, duration, plan, 3).named("guided start");
        report(s, v.world.jobs.submit(job), start -> {
            if (start == null) return "Typhon: " + v.name() + " changed while its " + low(style) + " start at vent " + vent + " was solved; nothing started.";
            host.changed(v);
            return String.join("\n", guidedReply(v, vent, style, target, start).lines());
        });
        return Reply.of().line("Solving how %s erupts at vent %s as %s; you are told when it starts.", v.name(), vent, low(style)).build();
    }

    /** Solve on a worker, then open on the world's thread; plans again (at most {@code tries} times) where the volcano changed meanwhile. */
    private static me.alex4386.typhon.core.job.ResumableJob<Plumbing.GuidedStart> guidedJob(WorldVolcano v, String vent, EruptionClassifier.Style style,
            double intensity, double duration, Plumbing.GuidedPlan plan, int tries) {
        return me.alex4386.typhon.core.job.Jobs.offThread(me.alex4386.typhon.core.job.WorkerPool.shared(), () -> Plumbing.solveGuided(plan))
                .then(solved -> {
                    // deleted, or no longer guided: nothing to open
                    if (v.world.volcano(v.name()) != v || v.mode() != ControlMode.GUIDED || v.vent(vent) == null)
                        return me.alex4386.typhon.core.job.Jobs.done(null);
                    Plumbing.GuidedStart start = v.applyGuided(vent, plan, solved);
                    if (start != null || tries <= 0) return me.alex4386.typhon.core.job.Jobs.done(start);
                    Plumbing.GuidedPlan again = v.planGuided(vent, style, intensity, duration);
                    return again.refused != null ? me.alex4386.typhon.core.job.Jobs.done(again.refused)
                            : guidedJob(v, vent, style, intensity, duration, again, tries - 1);
                });
    }

    private static Reply guidedReply(WorldVolcano v, String vent, EruptionClassifier.Style style, Arg.Target target, Plumbing.GuidedStart start) {
        double tick = v.settings.get(Settings.SCALE_TIME);
        if (start.solution() instanceof StyleSolver.Infeasible no)
            return Reply.refused().line("%s cannot erupt as %s at vent %s: %s.", v.name(), low(style), vent, no.reason())
                    .line("It would need " + no.needed() + ".").put("reason", no.reason()).put("needed", no.needed()).build();
        StyleSolver.StyleSolution sol = (StyleSolver.StyleSolution) start.solution();
        Reply.Builder b = Reply.of().line("%s erupts at vent %s as %s: %s.", v.name(), vent, low(style), sol.notes());
        b.line(start.reservoirId() > 0 ? f("On reservoir #%d (its magma as it is; its pressure set to %.1f MPa).", start.reservoirId(),
                sol.overpressurePa() / 1e6) : "On a solved feed (no reservoir under the vent): created magma, booked as held.");
        b.line("Flux %.3g m3/s (%.3g kg/s), margin %.2f inside the style.", sol.fluxM3PerS(), sol.predicted().massRateKgPerS, sol.margin());
        if (start.repeats()) {
            b.line("%s has no steady state: it repeats, an eruption of about %s every %s, until you stop it.", low(style),
                    Durations.describe(start.durationS(), tick), Durations.text(start.intervalS()));
        } else if (Double.isInfinite(start.durationS())) {
            b.line("Held steady: a recharge of %.3g m3/s keeps it erupting until you stop it.", start.rechargeM3PerS());
        } else {
            b.line("It shows %s for about %s%s; then it wanes until physics ends it.", low(style), Durations.describe(start.durationS(), tick),
                    target == null ? " (the typical duration of " + low(style) + ")" : "");
            if (start.rechargeM3PerS() > 0) b.line("For that it holds a recharge of %.3g m3/s.", start.rechargeM3PerS());
        }
        if (start.note() != null) b.line("Note: " + start.note() + ".");
        b.put("conduit", Reports.conduitJson(start.conduit())).put("durationS", Reports.finite(start.durationS()))
                .put("rechargeM3PerS", start.rechargeM3PerS()).put("repeats", start.repeats()).put("margin", sol.margin());
        return b.build();
    }

    private Reply extend(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = a.word("vent");
        double d = a.number("duration", Double.NaN);
        Plumbing.Extension e;
        synchronized (v.world) {
            if (v.mode() == ControlMode.MANUAL && v.plumbing.conduit(vent) != null && v.plumbing.conduit(vent).guidedStyle == null)
                throw new CommandException("a manual eruption runs until you stop it; extend is for guided eruptions");
            e = v.plumbing.extend(vent, d);
        }
        if (!e.ok()) throw new CommandException(e.note());
        double tick = v.settings.get(Settings.SCALE_TIME);
        Reply.Builder b = Double.isInfinite(e.remainingS())
                ? Reply.of().line("The eruption at %s now runs until you stop it%s.", vent,
                        e.rechargeM3PerS() > 0 ? f(" (recharge %.3g m3/s)", e.rechargeM3PerS()) : "")
                : Reply.of().line("The eruption at %s now shows %s for about %s more; then it wanes until physics ends it.", vent,
                        low(e.style()), Durations.describe(e.remainingS(), tick));
        if (e.note() != null) b.line("Note: " + e.note() + ".");
        host.changed(v);
        return b.put("remainingS", Reports.finite(e.remainingS())).put("rechargeM3PerS", e.rechargeM3PerS()).build();
    }

    private Reply stop(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        List<String> closed = new ArrayList<>();
        synchronized (v.world) {
            if (a.has("vent")) {
                if (v.plumbing.conduit(a.word("vent")) != null) closed.add(a.word("vent"));
                v.plumbing.close(a.word("vent"));
            } else {
                for (ConduitState c : new ArrayList<>(v.plumbing.conduits())) {
                    closed.add(c.vent);
                    v.plumbing.close(c.vent);
                }
            }
        }
        host.changed(v);
        if (closed.isEmpty()) return Reply.of().line("No conduit was open%s.", a.has("vent") ? " at " + a.word("vent") : "").build();
        return Reply.of().line("Plugged %s.", String.join(", ", closed)).put("closed", String.join(",", closed)).build();
    }

    private Reply pause(Args a, boolean run) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            v.enabled(run);
        }
        host.changed(v);
        return Reply.of().line(run ? "%s runs again." : "%s is paused: its plumbing and sources stop; heat already in the ground keeps relaxing.",
                v.name()).put("paused", !run).build();
    }

    private Reply mode(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        if (!a.has("mode")) {
            ControlMode m = v.mode();
            return Reply.of().line("%s is in %s mode: %s", v.name(), low(m), switch (m) {
                case DYNAMICS -> "physics supplies it and decides its eruptions.";
                case GUIDED -> "it is supplied, but erupts only when you start it with a style; physics runs and ends it.";
                case MANUAL -> "nothing supplies it; a start holds the body under the vent erupting until you stop it.";
            }).put("mode", low(m)).build();
        }
        ControlMode to = ControlMode.of(a.word("mode"));
        List<String> closed;
        synchronized (v.world) {
            closed = v.mode(to);
        }
        host.changed(v);
        Reply.Builder b = Reply.of().line("%s is now in %s mode.", v.name(), low(to)).put("mode", low(to));
        if (!closed.isEmpty()) b.line(to == ControlMode.DYNAMICS ? "Closed %s: in dynamics mode physics runs every eruption."
                : "Closed %s: a manual eruption runs only in manual mode.", String.join(", ", closed));
        return b.build();
    }

    // ---- vents ----

    private Reply ventList(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        Reply.Builder b = Reply.of();
        JsonArray list = new JsonArray();
        synchronized (v.world) {
            for (WorldVolcano.Vent vent : v.vents()) {
                ConduitState c = v.plumbing.conduit(vent.name());
                b.line("- %s%s: %s at %d %d %d (%s)%s", vent.name(), vent.main() ? " (main)" : "", vent.shape(), vent.x(), vent.y(), vent.z(),
                        vent.origin(), c == null ? "" : c.system.erupting ? ", erupting" : ", open");
                list.add(Reports.ventJson(v, vent));
            }
        }
        return b.put("vents", list).build();
    }

    private Reply ventInfo(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            return Reports.ventInfo(v, v.vent(a.word("vent")), s);
        }
    }

    private Reply addVent(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        Position p = Arg.where(s, a);
        if (!p.world().equals(v.world.name())) throw new CommandException("a vent of " + v.name() + " is in " + v.world.name());
        String shape = a.get("shape", "crater");
        String angle = a.word("angle");
        double radians = 0;
        if (angle != null) {
            if (angle.equalsIgnoreCase("auto")) {
                if (s.player() == null) throw new CommandException("auto is the direction you look in; from the console or the web give degrees");
                radians = Math.toRadians(-s.yaw());
            } else {
                try {
                    radians = Math.toRadians(Double.parseDouble(angle));
                } catch (NumberFormatException e) {
                    throw new CommandException("the angle is degrees or auto, not " + angle);
                }
            }
        }
        WorldVolcano.Vent vent;
        synchronized (v.world) {
            int y = v.world.reads.cached(p.x(), p.z()) ? v.world.reads.floorY(p.x(), p.z(), p.y()) : p.y();
            if (y == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN) y = p.y(); // a column that is not open has no floor in the reads
            try {
                vent = v.addVent(a.word("name"), p.x(), y, p.z(), shape, radians, shape.equals("fissure") ? 10 : 0);
            } catch (IllegalArgumentException e) {
                throw new CommandException(e.getMessage());
            }
        }
        host.ventAdded(v, vent.name());
        host.changed(v);
        return Reply.of().line("Vent %s (%s) added to %s at %d %d %d.", vent.name(), shape, v.name(), vent.x(), vent.y(), vent.z())
                .put("vent", Reports.ventJson(v, vent)).build();
    }

    private Reply removeVent(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = a.word("vent");
        synchronized (v.world) {
            if (v.vent(vent).main()) throw new CommandException("the main vent goes only with the volcano: /volcano " + v.name() + " delete");
            var field = v.lava(vent);
            if (field != null) {
                field.freezeAll(v.world.world);
                if (!v.dropLava(vent)) throw new CommandException("vent " + vent + " is stopped and its lava frozen; its rock is written a budget's "
                        + "worth each tick, and only in loaded chunks. The vent is kept until then: run the command again in a moment.");
            }
            v.removeVent(vent);
        }
        host.ventRemoved(v, vent);
        host.changed(v);
        return Reply.of().line("Vent %s of %s is removed.", vent, v.name()).build();
    }

    private Reply makeMain(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = a.word("vent");
        synchronized (v.world) {
            if (v.vent(vent).main()) throw new CommandException(vent + " is the main vent already");
            v.makeMain(vent);
        }
        host.mainVentChanged(v, vent);
        host.changed(v);
        return Reply.of().line("%s is now the main vent of %s.", vent, v.name()).build();
    }

    /**
     * A style on the reservoir under a vent: what it solves for is taken under the world's lock, the
     * style solver runs on a worker, and the answer (and the holds, with "apply") comes in the world's
     * next tick as a job of the world; the sender is told then.
     */
    private Reply ventStyle(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = a.word("vent");
        EruptionClassifier.Style style = a.get("style");
        boolean apply = a.has("apply");
        Plumbing.StylePlan plan;
        synchronized (v.world) {
            WorldVolcano.Vent w = v.vent(vent);
            plan = v.plumbing.planStyle(vent, w.x(), v.ventFloor(w), w.z(), style, Double.NaN, apply);
        }
        if (plan.refused != null) return styleReply(v, vent, style, plan.refused);
        var job = styleJob(v, vent, style, apply, plan, 3).named("vent style");
        report(s, v.world.jobs.submit(job), r -> {
            if (r == null) return "Typhon: " + v.name() + " changed while " + low(style) + " at vent " + vent + " was solved; nothing changed.";
            if (r.applied()) host.changed(v);
            return String.join("\n", styleReply(v, vent, style, r).lines());
        });
        return Reply.of().line("Solving what %s at vent %s of %s takes; you are told when it is known.", low(style), vent, v.name()).build();
    }

    /** Solve on a worker, then apply on the world's thread; plans again (at most {@code tries} times) where the volcano changed meanwhile. */
    private static me.alex4386.typhon.core.job.ResumableJob<Plumbing.ReservoirStyle> styleJob(WorldVolcano v, String vent, EruptionClassifier.Style style,
            boolean apply, Plumbing.StylePlan plan, int tries) {
        return me.alex4386.typhon.core.job.Jobs.offThread(me.alex4386.typhon.core.job.WorkerPool.shared(), () -> Plumbing.solveStyle(plan))
                .then(solved -> {
                    // deleted, or the vent is gone: nothing to apply
                    if (v.world.volcano(v.name()) != v || v.vent(vent) == null) return me.alex4386.typhon.core.job.Jobs.done(null);
                    Plumbing.ReservoirStyle r = v.plumbing.applyStyle(plan, solved);
                    if (r != null || tries <= 0) return me.alex4386.typhon.core.job.Jobs.done(r);
                    WorldVolcano.Vent w = v.vent(vent);
                    Plumbing.StylePlan again = v.plumbing.planStyle(vent, w.x(), v.ventFloor(w), w.z(), style, Double.NaN, apply);
                    return again.refused != null ? me.alex4386.typhon.core.job.Jobs.done(again.refused) : styleJob(v, vent, style, apply, again, tries - 1);
                });
    }

    private Reply styleReply(WorldVolcano v, String vent, EruptionClassifier.Style style, Plumbing.ReservoirStyle r) {
        boolean manual = v.plumbing.conduit(vent) != null && v.plumbing.conduit(vent).manual != null;
        if (r.result() instanceof StyleSolver.Infeasible no)
            return Reply.refused().line("%s cannot come out of vent %s: %s.", low(style), vent, no.reason()).line("It would take " + no.needed() + ".")
                    .put("reason", no.reason()).put("needed", no.needed()).build();
        StyleSolver.StyleSolution sol = (StyleSolver.StyleSolution) r.result();
        Reply.Builder b = Reply.of().line("Reservoir #%d gives %s at %.1f MPa over lithostatic and a conduit radius of %.1f m (margin %.2f).",
                r.reservoirId(), low(style), sol.overpressurePa() / 1e6, sol.radiusM(), sol.margin());
        b.line(r.applied() && manual ? "Applied: the manual eruption at " + vent + " now holds the reservoir and its conduit there until \"/volcano "
                + v.name() + " stop " + vent + "\"."
                : r.applied() ? "Applied: the reservoir is held at that pressure and the conduit held open (\"/volcano " + v.name() + " hold clear\" lets go)."
                : "Nothing changed; add \"apply\" to hold the reservoir at that pressure and the conduit open.");
        return b.put("overpressurePa", sol.overpressurePa()).put("radiusM", sol.radiusM()).put("applied", r.applied()).build();
    }

    // ---- plumbing, sprint, holds, intrude ----

    /** What a coarse sprint is held to against the exact model (its acceptance test). */
    static final String COARSE_NOTE = String.format(java.util.Locale.ROOT,
            "Coarse: the reduced model. Against the exact model it keeps reservoir volume and depth within a factor of %.0f, "
                    + "mean temperature within %.0f K, and the number of eruptions within one or %.0f %%. Add \"exact\" for the full model.",
            Plumbing.COARSE_VOLUME_FACTOR, Plumbing.COARSE_TEMPERATURE_K, Plumbing.COARSE_ERUPTION_SHARE * 100);

    private Reply freeze(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            v.plumbing.freeze();
        }
        host.changed(v);
        return Reply.of().line("All magma of %s is freezing: its conduits are closed; its sheets and bodies freeze at their solidus over the next ticks.", v.name()).build();
    }

    private Reply sprint(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        double years = a.number("years", 0);
        boolean through = a.has("through"), exact = a.has("exact");
        synchronized (v.world) {
            if (!v.record.enabled) throw new CommandException(v.name() + " is paused: /volcano " + v.name() + " resume");
            v.plumbing.sprint(years, through, exact);
        }
        Reply.Builder b = Reply.of().line("Sprinting %s by %s years (%s)%s.", v.name(), ConfigNode.fmt(years), exact ? "exact" : "coarse", through
                ? ", through eruptions (they are recorded; no blocks are placed)" : "; it stops when a dike reaches the surface, and that eruption runs live");
        if (!exact) b.line(COARSE_NOTE);
        return b.put("coarse", !exact).build();
    }

    // ---- campaigns ----

    private static final String GOAL_SHAPE = "goal";
    private static final String PLAN_SHAPE = "phases...";

    /** The goal and the phases of a command; without phases, one eruption of the mode's kind until the goal. */
    private static Campaign.Goal campaignGoal(WorldVolcano v, String text) throws CommandException {
        Campaign.Goal goal;
        try {
            goal = Campaign.Goal.parse(text, v.settings.get(Settings.SCALE_TIME));
        } catch (IllegalArgumentException e) {
            throw new CommandException(e.getMessage());
        }
        // the summit is the Y of a block: one at the world's top limit or above it is never there
        int maxY = v.world.world.maxY();
        if (goal.kind() == Campaign.GoalKind.HEIGHT && maxY != me.alex4386.typhon.core.platform.HostWorld.UNKNOWN && goal.value() >= maxY)
            throw new CommandException("The highest block of this world is at Y " + (maxY - 1) + ": height:" + (int) goal.value() + " is never reached.");
        return goal;
    }

    private static List<Campaign.Phase> campaignPlan(WorldVolcano v, String vent, String text) throws CommandException {
        List<Campaign.Phase> phases = new ArrayList<>();
        double tick = v.settings.get(Settings.SCALE_TIME);
        try {
            if (text != null) for (String t : text.trim().split("\\s+")) if (!t.isEmpty()) phases.add(Campaign.Phase.parse(t, tick));
        } catch (IllegalArgumentException e) {
            throw new CommandException(e.getMessage());
        }
        ControlMode mode = v.mode();
        if (mode == ControlMode.DYNAMICS)
            throw new CommandException(v.name() + " is in dynamics mode: physics decides its eruptions. A campaign plans them in guided or manual mode (/volcano "
                    + v.name() + " mode guided|manual)");
        if (phases.isEmpty()) {
            if (mode == ControlMode.MANUAL) phases.add(new Campaign.Phase(Campaign.PhaseKind.MANUAL, null, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY));
            else {
                EruptionClassifier.Style style = v.ventStyle(vent);
                if (style == null) throw new CommandException("name the phases, or set the vent's eruption.style for one guided eruption until the goal");
                phases.add(new Campaign.Phase(Campaign.PhaseKind.GUIDED, style, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY));
            }
        }
        for (Campaign.Phase ph : phases) {
            if (ph.kind() == Campaign.PhaseKind.GUIDED && mode != ControlMode.GUIDED)
                throw new CommandException("a phase with a style belongs to guided mode; " + v.name() + " is in " + low(mode) + " mode");
            if (ph.kind() == Campaign.PhaseKind.MANUAL && mode != ControlMode.MANUAL)
                throw new CommandException("a manual phase belongs to manual mode; " + v.name() + " is in " + low(mode) + " mode");
        }
        return phases;
    }

    private Reply campaignStart(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = ventOf(a);
        Campaign c;
        synchronized (v.world) {
            Campaign.Goal goal = campaignGoal(v, a.word("goal"));
            List<Campaign.Phase> phases = campaignPlan(v, vent, a.word("phases"));
            boolean open = false;
            for (Campaign.Phase ph : phases) open |= ph.durationS() != ph.durationS() && ph.kind() == Campaign.PhaseKind.MANUAL || Double.isInfinite(ph.durationS());
            if (open && goal.kind() == Campaign.GoalKind.NONE) throw new CommandException("a phase that runs until the goal needs a goal");
            c = new Campaign(vent, goal, phases);
            v.plumbing.campaign(c);
        }
        host.changed(v);
        Reply.Builder b = Reply.of().line("Campaign at vent %s of %s: %s.", vent, v.name(), c.goal().text());
        b.line("Plan: " + planText(c.phases()) + ". The first phase opens in the next tick; physics runs each one.");
        return b.put("campaign", campaignJson(v, c)).build();
    }

    private static String planText(List<Campaign.Phase> phases) {
        List<String> out = new ArrayList<>();
        for (Campaign.Phase ph : phases) out.add(ph.text());
        return String.join(", ", out);
    }

    private Reply campaignStatus(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            Campaign c = v.plumbing.campaign();
            if (c == null) return Reply.of().line("%s has no campaign.", v.name()).put("campaign", (String) null).build();
            Reply.Builder b = Reply.of().line("Campaign at vent %s: %s, %s%s.", c.vent, c.goal().text(), low(c.status()), c.note().isEmpty() ? "" : " (" + c.note() + ")");
            Campaign.Phase ph = c.phases().get(c.index());
            String state = c.status() != Campaign.Status.RUNNING ? "last phase" : c.solving() ? "being solved" : c.opened() ? "running" : "waiting to open";
            b.line("Phase %d of %d: %s, %s.", c.index() + 1, c.phases().size(), ph.text(), state);
            ConduitState running = v.plumbing.conduit(c.vent);
            b.line("So far: %.3g m3 erupted, %s of eruption%s%s%s.", c.eruptedM3(v.plumbing), Durations.text(c.eruptionS(running)),
                    c.vei() >= 0 ? ", VEI " + c.vei() : "", c.summitY() == c.summitY() ? f(", summit Y %.0f", c.summitY()) : "",
                    c.lavaM() > 0 ? f(", lava %.0f m out", c.lavaM()) : "");
            return b.put("campaign", campaignJson(v, c)).build();
        }
    }

    private static JsonObject campaignJson(WorldVolcano v, Campaign c) {
        JsonObject o = new JsonObject();
        o.addProperty("vent", c.vent);
        o.addProperty("goal", c.goal().text());
        o.addProperty("status", low(c.status()));
        o.addProperty("phase", c.index());
        o.addProperty("phases", planText(c.phases()));
        o.addProperty("eruptedM3", c.eruptedM3(v.plumbing));
        o.addProperty("note", c.note());
        return o;
    }

    private Reply campaignPreview(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        CampaignPreview job;
        synchronized (v.world) {
            Campaign running = v.plumbing.campaign();
            String vent;
            Campaign.Goal goal;
            List<Campaign.Phase> phases;
            if (a.has("goal")) {
                vent = ventOf(a);
                goal = campaignGoal(v, a.word("goal"));
                phases = campaignPlan(v, vent, a.word("phases"));
            } else {
                if (running == null || running.status() != Campaign.Status.RUNNING)
                    throw new CommandException(v.name() + " runs no campaign: give a goal and a plan to preview");
                vent = running.vent;
                goal = running.goal();
                phases = running.phases().subList(running.index(), running.phases().size());
            }
            job = new CampaignPreview(v.plumbing, v, vent, goal, phases);
        }
        report(s, v.world.jobs.submit(job), r -> "Typhon: preview of the campaign at " + v.name() + ":\n" + String.join("\n", r.lines()));
        return Reply.of().line("Working out what the plan erupts (solved on a worker, reposes on the coarse model); you are told when it is done.")
                .line(COARSE_NOTE).build();
    }

    private Reply campaignRetarget(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        Campaign c;
        synchronized (v.world) {
            c = v.plumbing.campaign();
            if (c == null || c.status() != Campaign.Status.RUNNING) throw new CommandException(v.name() + " runs no campaign: /volcano " + v.name() + " campaign start");
            Campaign.Goal goal = campaignGoal(v, a.word("goal"));
            List<Campaign.Phase> phases = a.has("phases") ? campaignPlan(v, c.vent, a.word("phases")) : null;
            c.retarget(v.plumbing, goal, phases);
        }
        host.changed(v);
        return Reply.of().line("The campaign at %s now aims at %s; plan: %s.", c.vent, c.goal().text(), planText(c.phases()))
                .put("campaign", campaignJson(v, c)).build();
    }

    private Reply campaignCancel(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            Campaign c = v.plumbing.campaign();
            if (c == null || c.status() != Campaign.Status.RUNNING) throw new CommandException(v.name() + " runs no campaign");
            c.cancel(v.plumbing);
        }
        host.changed(v);
        return Reply.of().line("The campaign of %s is cancelled; an eruption running at its vent goes on until it ends or you stop it.", v.name()).build();
    }

    private Reply forecast(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String vent = a.has("vent") ? a.word("vent") : null;
        synchronized (v.world) {
            if (vent != null && v.vent(vent) == null) throw new CommandException("No vent " + vent + " on " + v.name());
            return Reports.forecast(v, vent);
        }
    }

    private Reply sprintStatus(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        Plumbing.SprintStatus st;
        synchronized (v.world) {
            st = v.plumbing.sprintStatus();
        }
        if (st == null) return Reply.of().line("%s is not sprinting.", v.name()).put("sprinting", false).build();
        return Reply.of().line("%s: %.1f of %.1f years done, %s%s.", v.name(), st.doneYears(), st.targetYears(),
                st.exact() ? String.format(java.util.Locale.ROOT, "exact at x%.0f", st.pace()) : "coarse", st.through() ? ", through eruptions" : "")
                .put("sprinting", true).put("doneYears", st.doneYears()).put("targetYears", st.targetYears()).put("coarse", !st.exact()).build();
    }

    private Reply sprintCancel(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            v.plumbing.cancelSprint();
        }
        return Reply.of().line("The sprint of %s is cancelled.", v.name()).build();
    }

    private Reply holds(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        List<String> holds;
        synchronized (v.world) {
            holds = v.plumbing.holds();
        }
        Reply.Builder b = Reply.of();
        if (holds.isEmpty()) b.line("Nothing is held on %s.", v.name());
        for (String h : holds) b.line("hold " + h);
        if (v.mode() != ControlMode.DYNAMICS) b.line("(%s mode: no body erupts by itself)", low(v.mode()));
        JsonArray list = new JsonArray();
        holds.forEach(list::add);
        return b.put("holds", list).build();
    }

    private Reply holdDikes(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        boolean on = a.get("state", true);
        synchronized (v.world) {
            v.plumbing.holdDikes = on;
        }
        host.changed(v);
        return Reply.of().line(on ? "No new dike leaves %s's bodies; their pressure stays in them." : "Dikes leave %s's bodies again.", v.name()).build();
    }

    private Reply holdConduit(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        boolean on = a.get("state", true);
        String vent = a.word("vent");
        synchronized (v.world) {
            if (!v.plumbing.holdConduit(vent, on)) throw new CommandException("vent " + vent + " has no conduit");
        }
        host.changed(v);
        return Reply.of().line(on ? "The conduit at %s cannot close now." : "The conduit at %s may close again.", vent).build();
    }

    private Reply holdPressure(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        int id = a.get("reservoir");
        String mpa = a.word("mpa");
        double pa;
        if (mpa.equalsIgnoreCase("off")) pa = Double.NaN;
        else {
            try {
                pa = Double.parseDouble(mpa) * 1e6;
            } catch (NumberFormatException e) {
                throw new CommandException("the pressure is MPa or off, not " + mpa);
            }
        }
        synchronized (v.world) {
            ConduitState manual = v.plumbing.manualOn(id);
            if (manual != null) throw new CommandException("reservoir #" + id + " is held by the manual eruption at vent " + manual.vent
                    + "; /volcano " + v.name() + " stop " + manual.vent + " lets it go");
            if (!v.plumbing.holdPressure(id, pa)) throw new CommandException(v.name() + " has no reservoir #" + id);
        }
        host.changed(v);
        return Reply.of().line(pa == pa ? "Reservoir #%d is held at %.1f MPa; what that takes is booked as held." : "Reservoir #%d is let go.", id,
                pa / 1e6).build();
    }

    private Reply holdState(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        int id = a.get("reservoir");
        boolean on = a.get("state", true);
        synchronized (v.world) {
            if (!v.plumbing.holdState(id, on)) throw new CommandException(v.name() + " has no reservoir #" + id);
        }
        host.changed(v);
        return Reply.of().line(on ? "Reservoir #%d keeps its temperature, crystals and composition." : "Reservoir #%d evolves again.", id).build();
    }

    private Reply holdClear(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        synchronized (v.world) {
            v.plumbing.clearHolds();
        }
        host.changed(v);
        boolean manual = v.plumbing.conduits().stream().anyMatch(c -> c.manual != null);
        return Reply.of().line("Every hold on %s is cleared%s.", v.name(), manual ? "; a manual eruption keeps its own until you stop it" : "").build();
    }

    private static final double DEFAULT_PULSE_M3 = 1e7;

    private Reply intrudeDike(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        double volume = a.number("volumeM3", DEFAULT_PULSE_M3);
        synchronized (v.world) {
            double surface = v.scale().elevationM(v.record.ventY + 1);
            double top = Reservoirs.shallowestTop(v);
            v.plumbing.intrude(Plumbing.Intrusion.DIKE, volume, top == top ? Math.max(1, surface - top) : surface - v.plumbing.source().elevationM - 1);
        }
        host.changed(v);
        return Reply.of().line("A dike of %.3g m3 of %s rises under %s.", volume, Reports.magmaText(v.ventMagma(v.record.ventName)), v.name()).build();
    }

    private Reply intrudeSill(Sender s, Args a) {
        WorldVolcano v = a.get("volcano");
        double volume = a.number("volumeM3", DEFAULT_PULSE_M3), depth = a.number("depthM", 1000);
        synchronized (v.world) {
            v.plumbing.intrude(Plumbing.Intrusion.SILL, volume, depth);
        }
        host.changed(v);
        return Reply.of().line("A sill of %.3g m3 spreads %.0f m under %s.", volume, depth, v.name()).build();
    }

    /** Helpers about a volcano's reservoirs. */
    static final class Reservoirs {
        /** Elevation of the top of the shallowest reservoir (m), NaN without one. */
        static double shallowestTop(WorldVolcano v) {
            double top = Double.NaN;
            for (Reservoir r : v.plumbing.reservoirs()) if (!(r.topM <= top)) top = r.topM;
            return top;
        }
    }

    // ---- rename, delete ----

    private Reply rename(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String old = v.name(), name = a.word("name");
        WorldVolcano other = host.volcano(name);
        if (other != null && other != v) throw new CommandException("a volcano named " + name + " exists already");
        try {
            host.renameVolcano(v, name);
        } catch (Exception e) {
            throw new CommandException("not renamed: " + e.getMessage());
        }
        return Reply.of().line("%s is now %s.", old, name).build();
    }

    private Reply delete(Sender s, Args a) throws CommandException {
        WorldVolcano v = a.get("volcano");
        String why;
        try {
            synchronized (v.world) {
                v.plumbing.freeze();
            }
            why = host.deleteVolcano(v);
        } catch (Exception e) {
            throw new CommandException("not deleted: " + e.getMessage());
        }
        if (why != null) return Reply.refused().line("%s is not deleted yet: %s", v.name(), why).build();
        return Reply.of().line("Deleted %s; its magma is rock and its lava frozen.", v.name()).build();
    }
}
