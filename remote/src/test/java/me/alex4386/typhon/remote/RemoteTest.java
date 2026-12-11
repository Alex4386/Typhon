package me.alex4386.typhon.remote;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import me.alex4386.typhon.core.command.CommandHost;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.TyphonCommands;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.world.WorldRuntime;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.DataChannelCallback;
import tel.schich.libdatachannel.GatheringState;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.SessionDescriptionType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The link end to end on this machine: a mailbox on loopback, a "browser" that is a second
 * libdatachannel peer, and JSON-RPC over the data channel, as the web app does it.
 */
class RemoteTest {
    /** A host with no worlds: the command tree and nothing else. */
    static final class EmptyHost implements CommandHost {
        final SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);

        @Override
        public String hostName() {
            return "test";
        }

        @Override
        public String version() {
            return "0";
        }

        @Override
        public Collection<WorldRuntime> runtimes() {
            return List.of();
        }

        @Override
        public SettingsLayer globalSettings() {
            return global;
        }

        @Override
        public SetResult setGlobal(Setting setting, double value) {
            return global.set(setting, value);
        }
    }

    static RemoteHost host(CommandTree tree) {
        return new RemoteHost() {
            @Override
            public CommandTree commands() {
                return tree;
            }

            @Override
            public java.util.concurrent.Executor simThread() {
                return Runnable::run;
            }

            @Override
            public boolean has(Invoker invoker, Permission permission) {
                return invoker.snapshotHas(permission);
            }

            @Override
            public void log(System.Logger.Level level, String message, Throwable error) {
                System.out.println(level + " " + message);
            }
        };
    }

    /** The mailbox: PUT stores, GET waits a little for the slot. */
    static HttpServer mailbox() throws IOException {
        Map<String, String> slots = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/signal/", exchange -> {
            String key = exchange.getRequestURI().getPath().substring("/signal/".length());
            if (exchange.getRequestMethod().equals("PUT")) {
                if (slots.putIfAbsent(key, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)) != null) {
                    exchange.sendResponseHeaders(409, -1);
                } else exchange.sendResponseHeaders(204, -1);
            } else {
                String body = null;
                for (int i = 0; i < 20 && (body = slots.get(key)) == null; i++) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                if (body == null) exchange.sendResponseHeaders(204, -1);
                else {
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, b.length);
                    exchange.getResponseBody().write(b);
                }
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void macsMatchAcrossKinds() {
        String k = Secrets.random(32);
        String mac = Secrets.mac(k, "offer", "slot", "v=0");
        assertTrue(Secrets.verify(k, "offer", "slot", "v=0", mac));
        assertFalse(Secrets.verify(k, "answer", "slot", "v=0", mac));
        assertFalse(Secrets.verify(Secrets.random(32), "offer", "slot", "v=0", mac));
        // the web app's link.ts has the same vector
        assertEquals("yWtr0U8QERP15HrUShIpGdLDIPlOHvxBAVd9YiPig_M",
                Secrets.mac("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", "hello", "slot", ""));
    }

    @Test
    void linkOpensASessionWithTheInvokersPermissions() throws Exception {
        Assumptions.assumeTrue(RtcPeer.load() == null, "libdatachannel does not load here");
        HttpServer server = mailbox();
        String signal = "http://127.0.0.1:" + server.getAddress().getPort() + "/signal";
        CommandTree tree = TyphonCommands.build(new EmptyHost());
        Remote remote = new Remote(host(tree), new RemoteConfig("https://app.test/web/", signal, List.of(), null, null));
        PeerConnection browser = null;
        try {
            // a player who may list, but not sprint
            Remote.Link link = remote.issue(Invoker.player("alex", java.util.UUID.randomUUID(), Set.of("typhon.list", "typhon.web")));
            Map<String, String> q = query(link.url().substring(link.url().indexOf('?') + 1));
            String slot = q.get("s"), k = q.get("k");
            assertEquals(signal, q.get("r"));
            assertEquals(1, remote.list(Invoker.console("console")).size());

            // the browser: offer with an "rpc" channel, all candidates in it
            browser = PeerConnection.createPeer(PeerConnectionConfiguration.DEFAULT, RtcPeer.CALLBACKS);
            CompletableFuture<String> offer = new CompletableFuture<>();
            browser.onGatheringStateChange.register((p, s) -> {
                if (s == GatheringState.RTC_GATHERING_COMPLETE) offer.complete(p.localDescription());
            });
            DataChannel rpc = browser.createDataChannel(RemoteSession.RPC_CHANNEL);
            BlockingQueue<String> inbox = new LinkedBlockingQueue<>();
            CompletableFuture<Void> open = new CompletableFuture<>();
            rpc.onOpen.register(c -> open.complete(null));
            rpc.onMessage.register(DataChannelCallback.Message.handleText((c, text) -> inbox.add(text)));
            String sdp = offer.get(10, TimeUnit.SECONDS);

            var http = java.net.http.HttpClient.newHttpClient();
            JsonObject put = new JsonObject();
            put.addProperty("sdp", sdp);
            put.addProperty("mac", Secrets.mac(k, "offer", slot, sdp));
            http.send(java.net.http.HttpRequest.newBuilder(URI.create(signal + "/" + slot + "/offer"))
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(put.toString())).build(), java.net.http.HttpResponse.BodyHandlers.discarding());
            JsonObject answer = null;
            for (int i = 0; i < 10 && answer == null; i++) {
                var r = http.send(java.net.http.HttpRequest.newBuilder(URI.create(signal + "/" + slot + "/answer?wait=2")).GET().build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) answer = JsonParser.parseString(r.body()).getAsJsonObject();
            }
            assertNotNull(answer, "the server answered");
            String answerSdp = answer.get("sdp").getAsString();
            assertTrue(Secrets.verify(k, "answer", slot, answerSdp, answer.get("mac").getAsString()), "the answer is MACed with the link's secret");
            browser.setRemoteDescription(answerSdp, SessionDescriptionType.ANSWER);
            open.get(15, TimeUnit.SECONDS);

            // before hello nothing else answers
            JsonObject early = call(rpc, inbox, 1, "volcano.list", null);
            assertEquals(RpcMethods.NOT_HELLO, early.getAsJsonObject("error").get("code").getAsInt());

            JsonObject hello = new JsonObject();
            hello.addProperty("proof", Secrets.mac(k, "hello", slot, ""));
            JsonObject info = call(rpc, inbox, 2, "session.hello", hello).getAsJsonObject("result");
            assertEquals("alex", info.get("invoker").getAsString());
            assertEquals("test", info.get("host").getAsString());

            JsonObject list = call(rpc, inbox, 3, "volcano.list", null).getAsJsonObject("result");
            assertEquals(0, list.getAsJsonArray("volcanoes").size());

            JsonObject run = new JsonObject();
            run.addProperty("line", "/typhon list");
            JsonObject ok = call(rpc, inbox, 4, "command.run", run).getAsJsonObject("result");
            assertTrue(ok.get("ok").getAsBoolean(), ok.toString());

            run.addProperty("line", "typhon sprint 1");
            JsonObject refused = call(rpc, inbox, 5, "command.run", run).getAsJsonObject("result");
            assertFalse(refused.get("ok").getAsBoolean(), "the invoker may not sprint: " + refused);

            // the link is spent; the console revokes the session
            assertEquals(1, remote.list(Invoker.console("console")).size());
            assertTrue(remote.list(Invoker.console("console")).get(0).open());
            assertEquals(0, remote.list(Invoker.player("other", java.util.UUID.randomUUID(), Set.of())).size());
            assertEquals(1, remote.revoke(Invoker.console("console"), "all"));
            assertTrue(remote.list(Invoker.console("console")).isEmpty());
        } finally {
            if (browser != null) browser.close();
            remote.close();
            server.stop(0);
        }
    }

    private static JsonObject call(DataChannel rpc, BlockingQueue<String> inbox, int id, String method, JsonObject params) throws InterruptedException {
        JsonObject m = new JsonObject();
        m.addProperty("jsonrpc", "2.0");
        m.addProperty("id", id);
        m.addProperty("method", method);
        if (params != null) m.add("params", params);
        rpc.sendMessage(m.toString());
        String text = inbox.poll(10, TimeUnit.SECONDS);
        assertNotNull(text, "an answer to " + method);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static Map<String, String> query(String q) {
        Map<String, String> map = new java.util.HashMap<>();
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            map.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return map;
    }
}
