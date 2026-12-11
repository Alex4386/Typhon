package me.alex4386.typhon.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.protobuf.ListValue;
import com.google.protobuf.NullValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.world.WorldVolcano;
import me.alex4386.typhon.remote.api.v1.Block;
import me.alex4386.typhon.remote.api.v1.CommandProto;
import me.alex4386.typhon.remote.api.v1.InfoRequest;
import me.alex4386.typhon.remote.api.v1.InfoResponse;
import me.alex4386.typhon.remote.api.v1.ListRequest;
import me.alex4386.typhon.remote.api.v1.ListResponse;
import me.alex4386.typhon.remote.api.v1.Metres;
import me.alex4386.typhon.remote.api.v1.RunRequest;
import me.alex4386.typhon.remote.api.v1.RunResponse;
import me.alex4386.typhon.remote.api.v1.SessionProto;
import me.alex4386.typhon.remote.api.v1.Volcano;
import me.alex4386.typhon.remote.api.v1.VolcanoProto;
import me.alex4386.typhon.remote.connect.Code;
import me.alex4386.typhon.remote.connect.ConnectException;
import me.alex4386.typhon.remote.connect.Dispatcher;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The services of one session (proto/typhon/remote/v1). A method reads the core on the simulation
 * thread and answers from another; every change to the simulation goes through
 * {@code CommandService/Run}, so the command tree keeps the permissions.
 */
final class Services {
    /** Viewing the scene: the volcano list now, the 3D view later. Commands keep their own permissions. */
    static final Permission VIEW = Permission.op("typhon.web.view");
    /** The metadata key that carries the session key on every call. */
    static final String KEY = "typhon-key";

    private Services() {}

    /** The dispatcher of a session: every call must carry the session's key. */
    static Dispatcher of(RemoteSession session) {
        String key = session.keyText();
        return Dispatcher.builder()
                .guard(md -> {
                    String given = md.first(KEY);
                    if (given == null || !MessageDigest.isEqual(key.getBytes(), given.getBytes()))
                        throw new ConnectException(Code.UNAUTHENTICATED, "this call does not carry the session's key");
                })
                .unary(SessionProto.getDescriptor().findServiceByName("SessionService").findMethodByName("Info"),
                        InfoRequest.getDefaultInstance(), (InfoRequest req, me.alex4386.typhon.remote.connect.Metadata md) ->
                                guarded(session, null, () -> info(session)))
                .unary(VolcanoProto.getDescriptor().findServiceByName("VolcanoService").findMethodByName("List"),
                        ListRequest.getDefaultInstance(), (ListRequest req, me.alex4386.typhon.remote.connect.Metadata md) ->
                                guarded(session, VIEW, () -> volcanoes(session.host())))
                .unary(CommandProto.getDescriptor().findServiceByName("CommandService").findMethodByName("Run"),
                        RunRequest.getDefaultInstance(), (RunRequest req, me.alex4386.typhon.remote.connect.Metadata md) -> run(session, req))
                .build(SessionProto.getDescriptor().findServiceByName("SessionService"),
                        VolcanoProto.getDescriptor().findServiceByName("VolcanoService"),
                        CommandProto.getDescriptor().findServiceByName("CommandService"));
    }

    static InfoResponse info(RemoteSession s) {
        var tree = s.host().commands().host();
        return InfoResponse.newBuilder().setSession(s.id).setInvoker(s.invoker.name()).setConsole(s.invoker.console())
                .setHost(tree.hostName()).setVersion(tree.version()).setExpiresAtMs(s.until.toEpochMilli()).build();
    }

    static ListResponse volcanoes(RemoteHost host) {
        ListResponse.Builder b = ListResponse.newBuilder();
        for (WorldVolcano v : host.commands().host().volcanoes()) {
            synchronized (v.world) {
                b.addVolcanoes(volcano(v));
            }
        }
        return b.build();
    }

    /** A volcano in true metres, through the volcano's own block-to-metre mapping. */
    static Volcano volcano(WorldVolcano v) {
        var p = v.plumbing;
        boolean erupting = false;
        for (var c : p.conduits()) erupting |= c.system.erupting;
        GeoScale scale = v.scale();
        int x = v.record.ventX, y = v.record.ventY, z = v.record.ventZ;
        return Volcano.newBuilder().setName(v.name()).setWorld(v.world.name())
                .setMode(p.mode().name().toLowerCase(java.util.Locale.ROOT)).setPaused(!v.record.enabled)
                .setAlert(p.alert().name()).setErupting(erupting).setMainVent(v.record.ventName)
                .setSummit(Metres.newBuilder().setX(scale.blocksToMetres(x)).setY(scale.elevationM(y)).setZ(scale.blocksToMetres(z)))
                .setSummitBlock(Block.newBuilder().setX(x).setY(y).setZ(z))
                .setMetresPerBlock(scale.metresPerBlock()).build();
    }

    private static CompletableFuture<RunResponse> run(RemoteSession s, RunRequest req) {
        String line = req.getLine().strip();
        if (line.startsWith("/")) line = line.substring(1);
        String[] tokens = CommandTree.tokens(line, false);
        return guarded(s, null, () -> {
            // the tree checks the permission of the command itself
            Reply reply = tokens.length == 0 ? Reply.error("empty command")
                    : s.host().commands().dispatch(s.sender(), tokens[0], Arrays.copyOfRange(tokens, 1, tokens.length));
            return RunResponse.newBuilder().setOk(reply.ok()).addAllLines(reply.lines()).setData(struct(reply.data())).build();
        });
    }

    /**
     * Runs {@code work} on the simulation thread once the invoker is online and holds
     * {@code permission} (both checked there, live). Every method goes through here. Only {@code work}
     * runs there: the result is completed on another thread.
     */
    static <T> CompletableFuture<T> guarded(RemoteSession s, Permission permission, Supplier<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Executor io = s.io();
        s.host().simThread().execute(() -> {
            Runnable complete;
            try {
                if (!s.host().online(s.invoker)) {
                    ConnectException gone = new ConnectException(Code.PERMISSION_DENIED, "the player who opened this session is not online");
                    complete = () -> future.completeExceptionally(gone);
                } else if (permission != null && !s.sender().has(permission)) {
                    ConnectException refused = new ConnectException(Code.PERMISSION_DENIED, "you may not (" + permission.node() + ")");
                    complete = () -> future.completeExceptionally(refused);
                } else {
                    T result = work.get();
                    complete = () -> future.complete(result);
                }
            } catch (Throwable e) {
                s.host().log(System.Logger.Level.WARNING, "web session " + s.id + ": a method failed", e);
                complete = () -> future.completeExceptionally(e);
            }
            try {
                io.execute(complete);
            } catch (RejectedExecutionException e) {
                // remote access is shutting down; the session goes with it
            }
        });
        return future.orTimeout(10, TimeUnit.SECONDS).exceptionallyCompose(e -> {
            Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
            return CompletableFuture.failedFuture(cause instanceof java.util.concurrent.TimeoutException
                    ? new ConnectException(Code.DEADLINE_EXCEEDED, "the server did not answer in 10 s") : cause);
        });
    }

    // ---- JSON to google.protobuf.Struct (protobuf-java-util is not shipped) ----

    static Struct struct(JsonObject o) {
        Struct.Builder b = Struct.newBuilder();
        if (o != null) for (Map.Entry<String, JsonElement> e : o.entrySet()) b.putFields(e.getKey(), value(e.getValue()));
        return b.build();
    }

    static Value value(JsonElement e) {
        if (e == null || e.isJsonNull()) return Value.newBuilder().setNullValue(NullValue.NULL_VALUE).build();
        if (e.isJsonObject()) return Value.newBuilder().setStructValue(struct(e.getAsJsonObject())).build();
        if (e.isJsonArray()) {
            ListValue.Builder l = ListValue.newBuilder();
            for (JsonElement x : (JsonArray) e) l.addValues(value(x));
            return Value.newBuilder().setListValue(l).build();
        }
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return Value.newBuilder().setBoolValue(p.getAsBoolean()).build();
        if (p.isNumber()) return Value.newBuilder().setNumberValue(p.getAsDouble()).build();
        return Value.newBuilder().setStringValue(p.getAsString()).build();
    }
}
