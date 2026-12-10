package me.alex4386.plugin.typhon.web.server.controller;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.TyphonScheduler;
import me.alex4386.plugin.typhon.command.PaperCommands;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.log.VolcanoVentEjectaTimeData;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.plugin.typhon.web.server.TyphonAPIRequest;
import me.alex4386.plugin.typhon.web.server.TyphonAPIResponse;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.core.command.Setter;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The web API on the command tree: every route runs the same executor a chat command runs, with a
 * {@link WebSender} that holds the token's permissions, and returns the reply's data. The typed routes
 * are thin wrappers that build the command line; {@code POST /v1/commands/run} takes any line.
 */
public final class ApiController {
    public static final ApiController INSTANCE = new ApiController();
    private static final Gson GSON = new GsonBuilder().serializeNulls().serializeSpecialFloatingPointValues().create();

    private ApiController() {}

    /** Runs a command line on the server's main thread and waits for its reply. */
    static Reply run(Sender sender, String line) {
        CompletableFuture<Reply> future = new CompletableFuture<>();
        TyphonScheduler.run(null, () -> {
            try {
                future.complete(PaperCommands.dispatch(sender, line));
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        });
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return Reply.error("the server did not answer: " + e.getMessage());
        }
    }

    /** The reply as a response: its data with its lines, 200 or 400. */
    static TyphonAPIResponse reply(Reply r) {
        JsonObject o = r.data().deepCopy();
        JsonArray lines = new JsonArray();
        r.lines().forEach(lines::add);
        o.add("lines", lines);
        o.addProperty("ok", r.ok());
        return new TyphonAPIResponse().status(r.ok() ? 200 : 400).jsonText(GSON.toJson(o));
    }

    private static TyphonAPIResponse json(JsonElement e) {
        return new TyphonAPIResponse().jsonText(GSON.toJson(e));
    }

    private static JsonObject body(TyphonAPIRequest request) {
        try {
            String b = request.getBody();
            if (b == null || b.isBlank()) return new JsonObject();
            JsonElement e = JsonParser.parseString(b);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String word(String s) {
        return s.replace(' ', '_');
    }

    private static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    // ---- the tree ----

    public TyphonAPIResponse schema(TyphonAPIRequest request) {
        return json(PaperCommands.tree.schema());
    }

    /** {@code POST /v1/commands/run {root, args[]}}. */
    public TyphonAPIResponse runCommand(TyphonAPIRequest request) {
        JsonObject b = body(request);
        if (b == null || text(b, "root") == null) return ResponseHelper.badRequest("give {root, args[]}");
        StringBuilder line = new StringBuilder(text(b, "root"));
        if (b.has("args") && b.get("args").isJsonArray()) for (JsonElement a : b.getAsJsonArray("args")) line.append(' ').append(a.getAsString());
        return reply(run(WebSender.of(request), line.toString()));
    }

    // ---- volcanoes ----

    public TyphonAPIResponse listVolcanoes(TyphonAPIRequest request) {
        Reply r = run(WebSender.of(request), "typhon list");
        return r.ok() ? json(r.data().getAsJsonArray("volcanoes")) : reply(r);
    }

    /** {@code POST /v1/volcanoes {name, mode, world, x, y, z}}. */
    public TyphonAPIResponse createVolcano(TyphonAPIRequest request) {
        JsonObject b = body(request);
        if (b == null || text(b, "name") == null || text(b, "world") == null || !b.has("x") || !b.has("y") || !b.has("z"))
            return ResponseHelper.badRequest("give {name, mode, world, x, y, z}");
        String mode = text(b, "mode");
        String line = "typhon create " + word(text(b, "name")) + (mode == null ? "" : " " + word(mode)) + " at " + b.get("x").getAsInt() + " "
                + b.get("y").getAsInt() + " " + b.get("z").getAsInt() + " " + word(text(b, "world"));
        return reply(run(WebSender.of(request), line));
    }

    public TyphonAPIResponse getVolcano(TyphonAPIRequest request) {
        Reply r = run(WebSender.of(request), "volcano " + word(request.getPathParam("name")));
        return r.ok() ? json(r.data().getAsJsonObject("volcano")) : reply(r);
    }

    public TyphonAPIResponse listVents(TyphonAPIRequest request) {
        String name = request.getPathParam("name");
        Reply r = run(WebSender.of(request), "volcano " + word(name) + " vent");
        if (!r.ok()) return reply(r);
        JsonArray vents = r.data().getAsJsonArray("vents");
        for (JsonElement v : vents) withEngines(name, v.getAsJsonObject());
        return json(vents);
    }

    public TyphonAPIResponse getVent(TyphonAPIRequest request) {
        String name = request.getPathParam("name");
        Reply r = run(WebSender.of(request), "volcano " + word(name) + " vent " + word(request.getPathParam("vent")));
        if (!r.ok()) return reply(r);
        JsonObject vent = r.data().getAsJsonObject("vent");
        withEngines(name, vent);
        return json(vent);
    }

    /** {@code POST /v1/volcanoes/{v}/start {vent, how, intensity, for}}. */
    public TyphonAPIResponse start(TyphonAPIRequest request) {
        JsonObject b = body(request);
        if (b == null) return ResponseHelper.badRequest("the body is not JSON");
        StringBuilder line = new StringBuilder("volcano ").append(word(request.getPathParam("name"))).append(" start");
        for (String key : List.of("vent", "how", "intensity")) if (text(b, key) != null) line.append(' ').append(word(text(b, key)));
        String duration = text(b, "for");
        if (duration != null) line.append(duration.equalsIgnoreCase("indefinite") ? " indefinite" : " for " + word(duration));
        return reply(run(WebSender.of(request), line.toString()));
    }

    public TyphonAPIResponse stop(TyphonAPIRequest request) {
        JsonObject b = body(request);
        String vent = b == null ? null : text(b, "vent");
        return reply(run(WebSender.of(request), "volcano " + word(request.getPathParam("name")) + " stop" + (vent == null ? "" : " " + word(vent))));
    }

    public TyphonAPIResponse mode(TyphonAPIRequest request) {
        JsonObject b = body(request);
        String mode = b == null ? null : text(b, "mode");
        return reply(run(WebSender.of(request), "volcano " + word(request.getPathParam("name")) + " mode" + (mode == null ? "" : " " + word(mode))));
    }

    public TyphonAPIResponse plumbing(TyphonAPIRequest request) {
        Reply r = run(WebSender.of(request), "volcano " + word(request.getPathParam("name")) + " plumbing");
        return r.ok() ? json(r.data().getAsJsonObject("plumbing")) : reply(r);
    }

    // ---- config: settings and nodes ----

    private static WorldVolcano core(String name) {
        Volcano v = TyphonPlugin.listVolcanoes.get(name);
        return v == null ? null : v.core;
    }

    public TyphonAPIResponse getConfig(TyphonAPIRequest request) {
        WorldVolcano v = core(request.getPathParam("name"));
        if (v == null) return ResponseHelper.notFound("no volcano named " + request.getPathParam("name"));
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        TyphonScheduler.run(null, () -> future.complete(Setter.config(PaperCommands.tree.host(), v)));
        try {
            return json(future.get(10, TimeUnit.SECONDS));
        } catch (Exception e) {
            return ResponseHelper.serverError(e.getMessage());
        }
    }

    /** {@code PATCH config {key: value}} for the volcano, or with {@code vent} in the path for a vent; every key is set in turn. */
    public TyphonAPIResponse patchConfig(TyphonAPIRequest request) {
        JsonObject b = body(request);
        if (b == null) return ResponseHelper.badRequest("the body is not JSON");
        String name = request.getPathParam("name"), vent = request.getPathParam("vent");
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : b.entrySet()) {
            if (e.getValue().isJsonNull()) return ResponseHelper.badRequest("no value for " + e.getKey());
            lines.add("volcano " + word(name) + (vent == null ? "" : " vent " + word(vent)) + " set " + e.getKey() + " " + word(e.getValue().getAsString()));
        }
        Sender sender = WebSender.of(request);
        for (String line : lines) {
            Reply r = run(sender, line);
            if (!r.ok()) return reply(r);
        }
        return getConfig(request);
    }

    // ---- settings layers, inspect, engines ----

    public TyphonAPIResponse settings(TyphonAPIRequest request) {
        String layer = request.getPathParam("layer"), target = request.getPathParam("target");
        String line = "typhon settings " + layer + (target == null ? "" : " " + word(target));
        if (request.getMethod().equalsIgnoreCase("PATCH")) {
            JsonObject b = body(request);
            if (b == null) return ResponseHelper.badRequest("the body is not JSON");
            for (Map.Entry<String, JsonElement> e : b.entrySet()) {
                Reply r = run(WebSender.of(request), line + " " + e.getKey() + " " + word(e.getValue().getAsString()));
                if (!r.ok()) return reply(r);
            }
        }
        return reply(run(WebSender.of(request), line));
    }

    public TyphonAPIResponse inspect(TyphonAPIRequest request) {
        String world = request.getQueryParam("world"), x = request.getQueryParam("x"), y = request.getQueryParam("y"), z = request.getQueryParam("z");
        if (world == null || x == null || y == null || z == null) return ResponseHelper.badRequest("give world, x, y and z");
        return reply(run(WebSender.of(request), "typhon debug cell at " + x + " " + y + " " + z + " " + word(world)));
    }

    public TyphonAPIResponse engines(TyphonAPIRequest request) {
        String world = request.getQueryParam("world");
        if (world == null) world = org.bukkit.Bukkit.getWorlds().get(0).getName();
        return reply(run(WebSender.of(request), "typhon debug engines " + word(world)));
    }

    // ---- what only the plugin's engines know of a vent ----

    /** Adds the plugin's engines (bombs, ejecta record, builder, crater and caldera) to a vent object of the core. */
    static void withEngines(String volcanoName, JsonObject vent) {
        Volcano volcano = TyphonPlugin.listVolcanoes.get(volcanoName);
        if (volcano == null) return;
        String name = vent.get("name").getAsString();
        VolcanoVent v = name.equals(volcano.core.record.ventName) ? volcano.mainVent : volcano.subVents.get(name);
        if (v == null) return;
        CompletableFuture<Void> done = new CompletableFuture<>();
        TyphonScheduler.run(null, () -> {
            try {
                engines(v, vent);
            } finally {
                done.complete(null);
            }
        });
        try {
            done.get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // the core's object alone
        }
    }

    private static JsonObject location(Location loc) {
        JsonObject o = new JsonObject();
        if (loc == null) return o;
        o.addProperty("world", loc.getWorld() == null ? null : loc.getWorld().getName());
        o.addProperty("x", loc.getBlockX());
        o.addProperty("y", loc.getBlockY());
        o.addProperty("z", loc.getBlockZ());
        return o;
    }

    private static void engines(VolcanoVent v, JsonObject vent) {
        vent.addProperty("status", v.getStatus().toString());
        vent.addProperty("shape", v.getType() == null ? "crater" : v.getType().toString().toLowerCase(java.util.Locale.ROOT));
        vent.addProperty("fissureAngle", v.fissureAngle);
        JsonObject g = vent.getAsJsonObject("geometry");
        int baseY = v.location.getBlockY();
        g.addProperty("baseY", baseY);
        g.addProperty("craterRadius", v.craterRadius);
        g.addProperty("calderaRadius", v.calderaRadius);
        g.addProperty("caldera", v.isCaldera());
        if (v.isCacheInitialized()) {
            org.bukkit.block.Block summit = v.getSummitBlock();
            g.addProperty("summitY", summit.getY());
            g.add("summitBlock", location(summit.getLocation()));
            org.bukkit.block.Block core = v.getLowestCoreBlock();
            g.addProperty("lowestCoreY", core.getY());
            g.add("lowestCoreBlock", location(core.getLocation()));
            g.addProperty("averageVentHeight", v.averageVentHeight());
        }
        JsonObject lava = vent.getAsJsonObject("lava");
        lava.addProperty("flowing", v.isFlowingLava());
        lava.addProperty("currentFlowLength", v.currentFlowLength);
        lava.addProperty("longestFlowLength", v.longestFlowLength);
        lava.addProperty("currentNormalFlowLength", v.currentNormalLavaFlowLength);
        lava.addProperty("longestNormalFlowLength", v.longestNormalLavaFlowLength);
        lava.addProperty("flowsPerSecond", v.lavaFlow.getFlowedBlocksPerSecond());
        lava.addProperty("activeBlocks", v.lavaFlow.getActiveLavaCount());
        lava.addProperty("supplyM3PerS", v.lavaFlow.getSupplyM3PerS());
        var stats = v.lavaFlow.getStats();
        lava.addProperty("lagSeconds", stats == null ? 0 : stats.lagSeconds());
        JsonObject bombs = new JsonObject();
        bombs.addProperty("exploding", v.isExploding());
        bombs.addProperty("maxDistance", v.bombs.maxDistance);
        bombs.addProperty("perSecond", v.bombs.getLaunchRate());
        bombs.addProperty("active", v.bombs.bombMap.size());
        bombs.addProperty("maxActive", v.bombs.maximumFallingBlocks);
        vent.add("bombs", bombs);
        JsonObject ash = new JsonObject();
        ash.addProperty("currentFlowLength", v.currentAshNormalFlowLength);
        ash.addProperty("longestFlowLength", v.longestAshNormalFlowLength);
        vent.add("ash", ash);
        JsonObject ejecta = new JsonObject();
        ejecta.addProperty("current", v.record.currentEjectaVolume);
        ejecta.addProperty("total", v.record.getTotalEjecta());
        ejecta.addProperty("perSecond", v.lavaFlow.getProcessedBlocksPerSecond());
        vent.add("ejecta", ejecta);
        JsonObject builder = new JsonObject();
        builder.addProperty("enabled", v.builder.isRunning());
        builder.addProperty("type", v.builder.getType() == null ? null : v.builder.getType().getName());
        JsonObject args = new JsonObject();
        if (v.builder.getArgumentMap() != null) v.builder.getArgumentMap().forEach(args::addProperty);
        builder.add("args", args);
        vent.add("builder", builder);
        vent.add("record", record(v));
    }

    private static JsonObject record(VolcanoVent v) {
        JsonObject o = new JsonObject();
        o.addProperty("currentEjecta", v.record.currentEjectaVolume);
        o.addProperty("totalEjecta", v.record.getTotalEjecta());
        o.addProperty("startEjectaTracking", v.record.startEjectaTracking);
        o.addProperty("startEjectaTrackingTick", v.record.startTick);
        o.addProperty("currentLavaFlowEndTime", v.record.getCurrentLavaFlowEndTime());
        o.addProperty("currentLavaFlowEndTick", v.record.getCurrentLavaFlowEndTick());
        JsonArray list = new JsonArray();
        for (VolcanoVentEjectaTimeData e : v.record.ejectaVolumeList) {
            JsonObject r = new JsonObject();
            r.addProperty("startTime", e.startTime);
            r.addProperty("endTime", e.endTime);
            r.addProperty("endOfLavaFlowTime", e.endOfLavaFlowTime > 0 ? e.endOfLavaFlowTime : e.endTime);
            r.addProperty("ejectaVolume", e.ejectaVolume);
            if (e.startTick >= 0) r.addProperty("startTick", e.startTick);
            if (e.endTick >= 0) r.addProperty("endTick", e.endTick);
            long lavaTick = e.endOfLavaFlowTick >= 0 ? e.endOfLavaFlowTick : e.endTick;
            if (lavaTick >= 0) r.addProperty("endOfLavaFlowTick", lavaTick);
            if (e.hasMetadata()) {
                JsonObject m = new JsonObject();
                JsonObject summit = new JsonObject();
                summit.addProperty("x", e.summitX);
                summit.addProperty("y", e.summitY);
                summit.addProperty("z", e.summitZ);
                m.add("summit", summit);
                m.addProperty("baseY", e.baseY);
                m.addProperty("silicaWt", e.silicateLevel * 100);
                m.addProperty("eruptionStyle", e.eruptionStyle);
                m.addProperty("ventShape", e.ventType);
                m.addProperty("craterRadius", e.craterRadius);
                m.addProperty("longestFlowLength", e.longestFlowLength);
                m.addProperty("longestNormalLavaFlowLength", e.longestNormalLavaFlowLength);
                m.addProperty("currentFlowLength", e.currentFlowLength);
                m.addProperty("currentNormalLavaFlowLength", e.currentNormalLavaFlowLength);
                r.add("metadata", m);
            }
            list.add(r);
        }
        o.add("records", list);
        return o;
    }
}
