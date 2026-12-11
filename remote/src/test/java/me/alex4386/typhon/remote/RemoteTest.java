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

    /** Live permissions and who is online, as a host would see them. */
    static final class Players {
        final Map<java.util.UUID, Set<String>> online = new ConcurrentHashMap<>();
    }

    static RemoteHost host(CommandTree tree, Players players) {
        return new RemoteHost() {
            @Override
            public CommandTree commands() {
                return tree;
            }

            @Override
            public java.util.concurrent.Executor simThread() {
                return SIM;
            }

            @Override
            public boolean has(Invoker invoker, Permission permission) {
                if (invoker.console()) return true;
                Set<String> nodes = players.online.get(invoker.player());
                return nodes != null && nodes.contains(permission.node());
            }

            @Override
            public boolean online(Invoker invoker) {
                return invoker.console() || players.online.containsKey(invoker.player());
            }

            @Override
            public void log(System.Logger.Level level, String message, Throwable error) {
                System.out.println(level + " " + message);
            }
        };
    }

    /** The simulation thread of the test host. */
    static final java.util.concurrent.ExecutorService SIM = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sim");
        t.setDaemon(true);
        return t;
    });

    /** The mailbox: PUT stores, GET waits a little for the slot, DELETE drops; counts the requests. */
    static final class TestMailbox implements AutoCloseable {
        final Map<String, String> slots = new ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        final HttpServer server;
        final String signal;

        /** @param status null for a working mailbox, else the status every request gets */
        TestMailbox(Integer status) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.createContext("/signal/", exchange -> {
                requests.incrementAndGet();
                String key = exchange.getRequestURI().getPath().substring("/signal/".length());
                if (status != null) exchange.sendResponseHeaders(status, -1);
                else if (exchange.getRequestMethod().equals("PUT")) {
                    if (slots.putIfAbsent(key, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)) != null) {
                        exchange.sendResponseHeaders(409, -1);
                    } else exchange.sendResponseHeaders(204, -1);
                } else if (exchange.getRequestMethod().equals("DELETE")) {
                    slots.remove(key);
                    exchange.sendResponseHeaders(204, -1);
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
            signal = "http://127.0.0.1:" + server.getAddress().getPort() + "/signal";
        }

        int put(String slot, String kind, String sdp, String mac) throws Exception {
            JsonObject put = new JsonObject();
            put.addProperty("sdp", sdp);
            put.addProperty("mac", mac);
            return java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(URI.create(signal + "/" + slot + "/" + kind))
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(put.toString())).build(), java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    static Remote remote(String signal, Players players) {
        Remote remote = new Remote(host(TyphonCommands.build(new EmptyHost()), players), new RemoteConfig("https://app.test/web/", signal, List.of(), null, null));
        remote.retryMs = 50;
        return remote;
    }

    static void waitUntil(java.util.function.BooleanSupplier done, long ms, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + ms;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > until) fail("timed out: " + what);
            Thread.sleep(20);
        }
    }

    @Test
    void linkNamesTheMailboxUnlessItIsTheAppsOwn() {
        assertFalse(RemoteConfig.defaults().customSignal());
        // the app moved, the mailbox did not: the link has to say where it is
        assertTrue(new RemoteConfig("https://my.example/web/", null, null, null, null).customSignal());
        assertFalse(new RemoteConfig("http://127.0.0.1:5173/web/", "http://127.0.0.1:5173/signal/", null, null, null).customSignal());
        assertTrue(new RemoteConfig("http://127.0.0.1:5173/web/", "http://127.0.0.1:8787/signal", null, null, null).customSignal());
        assertFalse(new RemoteConfig("https://my.example:443/web/", "https://my.example/signal", null, null, null).customSignal());
    }

    @Test
    void aMissingMailboxEndsTheLinkAfterAFewTries() throws Exception {
        try (TestMailbox box = new TestMailbox(404)) {
            Remote remote = remote(box.signal, new Players());
            try {
                remote.issue(Invoker.console("console"));
                waitUntil(() -> remote.list(Invoker.console("console")).isEmpty(), 5000, "the link was given up");
                assertEquals(Remote.MISSING_TRIES, box.requests.get(), "one request per try, no busy loop");
            } finally {
                remote.close();
            }
        }
    }

    @Test
    void aMailboxThatAnswersAtOnceIsNotPolledInALoop() throws Exception {
        try (TestMailbox box = new TestMailbox(204)) {
            Remote remote = remote(box.signal, new Players());
            remote.retryMs = 100;
            try {
                remote.issue(Invoker.console("console"));
                Thread.sleep(1000);
                assertTrue(box.requests.get() <= 12, "at most one request per 100 ms: " + box.requests.get());
                assertEquals(1, remote.list(Invoker.console("console")).size(), "the link still waits");
            } finally {
                remote.close();
            }
        }
    }

    @Test
    void aBadOfferIsDroppedAndTooManyEndTheLink() throws Exception {
        try (TestMailbox box = new TestMailbox(null)) {
            Remote remote = remote(box.signal, new Players());
            try {
                Remote.Link link = remote.issue(Invoker.console("console"));
                String slot = query(link.url().substring(link.url().indexOf('?') + 1)).get("s");
                for (int i = 1; i <= Remote.BAD_OFFERS; i++) {
                    // the slot is free again for the next offer: the real browser would not get a 409
                    waitUntil(() -> !box.slots.containsKey(slot + "/offer"), 5000, "the bad offer was dropped");
                    assertEquals(204, box.put(slot, "offer", "v=0", Secrets.mac(Secrets.random(32), "offer", slot, "v=0")));
                    if (i < Remote.BAD_OFFERS) {
                        waitUntil(() -> !box.slots.containsKey(slot + "/offer"), 5000, "the bad offer was dropped");
                        assertEquals(1, remote.list(Invoker.console("console")).size(), "one bad offer does not end the link");
                    }
                }
                waitUntil(() -> remote.list(Invoker.console("console")).isEmpty(), 5000, "the link was given up");
            } finally {
                remote.close();
            }
        }
    }

    @Test
    void aPlayerWhoLeavesLosesTheirLinks() throws Exception {
        try (TestMailbox box = new TestMailbox(null)) {
            Players players = new Players();
            java.util.UUID alex = java.util.UUID.randomUUID();
            players.online.put(alex, Set.of("typhon.web"));
            Remote remote = remote(box.signal, players);
            try {
                remote.issue(Invoker.player("alex", alex));
                remote.issue(Invoker.console("console"));
                assertEquals(2, remote.list(Invoker.console("console")).size());
                assertEquals(1, remote.left(alex));
                assertEquals(1, remote.list(Invoker.console("console")).size(), "the console's link stays");
                assertEquals(0, remote.left(alex));
            } finally {
                remote.close();
            }
        }
    }

    @Test
    void onlyAPlayerOrTheConsoleGetsALinkAndTheConsoleSecretStaysOutOfTheReply() throws Exception {
        try (TestMailbox box = new TestMailbox(null)) {
            Remote remote = remote(box.signal, new Players());
            try {
                // a command block, or one that runs the command as a player: the host gives no invoker
                assertFalse(WebCommand.run(remote, null, null, null, null, null, false).ok());

                List<String> terminal = new java.util.ArrayList<>();
                var reply = WebCommand.run(remote, null, Invoker.console("console"), null, null, terminal::add, false);
                assertTrue(reply.ok());
                assertEquals(1, terminal.size());
                String secret = query(terminal.get(0).substring(terminal.get(0).indexOf('?') + 1)).get("k");
                for (String line : reply.lines()) assertFalse(line.contains(secret), "the reply goes to the log: " + line);
                assertFalse(reply.data().toString().contains(secret));

                var logged = WebCommand.run(remote, null, Invoker.console("console"), null, null, null, true);
                assertTrue(logged.lines().stream().anyMatch(WebCommand::isLink));
                assertTrue(logged.lines().stream().anyMatch(l -> l.contains("server log")), "a note says the link is in the log");
            } finally {
                remote.close();
            }
        }
    }

    @Test
    void linksAreClickableOverHttpAndHttps() {
        assertTrue(WebCommand.isLink("https://typhon-web.alex4386.me/web/#/connect?s=a&k=b"));
        assertTrue(WebCommand.isLink("http://127.0.0.1:5173/web/#/connect?s=a&k=b"));
        assertFalse(WebCommand.isLink("Open this link within 5 minutes."));
    }

    @Test
    void aDisconnectedPeerGetsTimeToComeBack() throws Exception {
        java.util.concurrent.ScheduledExecutorService timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        try {
            java.util.concurrent.atomic.AtomicInteger gone = new java.util.concurrent.atomic.AtomicInteger();
            RtcPeer.Watch watch = new RtcPeer.Watch(timer, 200, gone::incrementAndGet);
            watch.changed(tel.schich.libdatachannel.PeerState.RTC_CONNECTED);
            watch.changed(tel.schich.libdatachannel.PeerState.RTC_DISCONNECTED);
            Thread.sleep(50);
            watch.changed(tel.schich.libdatachannel.PeerState.RTC_CONNECTED);
            Thread.sleep(400);
            assertEquals(0, gone.get(), "it came back in time");
            watch.changed(tel.schich.libdatachannel.PeerState.RTC_DISCONNECTED);
            Thread.sleep(400);
            assertEquals(1, gone.get(), "it stayed away");
            watch.changed(tel.schich.libdatachannel.PeerState.RTC_CLOSED);
            assertEquals(1, gone.get(), "ends once");

            RtcPeer.Watch failed = new RtcPeer.Watch(timer, 60_000, gone::incrementAndGet);
            failed.changed(tel.schich.libdatachannel.PeerState.RTC_FAILED);
            assertEquals(2, gone.get(), "a failed peer ends at once");
        } finally {
            timer.shutdownNow();
        }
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
        TestMailbox box = new TestMailbox(null);
        String signal = box.signal;
        Players players = new Players();
        java.util.UUID alex = java.util.UUID.randomUUID();
        // a player who may list, but not sprint
        players.online.put(alex, Set.of("typhon.list", "typhon.web"));
        Remote remote = remote(signal, players);
        PeerConnection browser = null;
        try {
            Remote.Link link = remote.issue(Invoker.player("alex", alex));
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
            assertEquals(204, box.put(slot, "offer", sdp, Secrets.mac(k, "offer", slot, sdp)));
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

            // permissions are live: taken away, the next call is refused
            players.online.put(alex, Set.of("typhon.web"));
            JsonObject forbidden = call(rpc, inbox, 6, "volcano.list", null);
            assertEquals(RpcMethods.FORBIDDEN, forbidden.getAsJsonObject("error").get("code").getAsInt(), forbidden.toString());

            // the link is spent; another player sees nothing of it
            assertEquals(1, remote.list(Invoker.console("console")).size());
            assertTrue(remote.list(Invoker.console("console")).get(0).open());
            assertEquals(0, remote.list(Invoker.player("other", java.util.UUID.randomUUID())).size());
            assertEquals(0, remote.revoke(Invoker.player("other", java.util.UUID.randomUUID()), "all"));

            // the player leaves: the session ends with them
            players.online.remove(alex);
            assertEquals(1, remote.left(alex));
            assertTrue(remote.list(Invoker.console("console")).isEmpty());
        } finally {
            if (browser != null) browser.close();
            remote.close();
            box.close();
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
