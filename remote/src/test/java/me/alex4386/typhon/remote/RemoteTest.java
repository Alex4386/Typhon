package me.alex4386.typhon.remote;

import com.google.gson.JsonParser;
import com.google.protobuf.Message;
import me.alex4386.typhon.core.command.CommandHost;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.TyphonCommands;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.remote.api.v1.InfoRequest;
import me.alex4386.typhon.remote.api.v1.InfoResponse;
import me.alex4386.typhon.remote.api.v1.ListRequest;
import me.alex4386.typhon.remote.api.v1.ListResponse;
import me.alex4386.typhon.remote.api.v1.RunRequest;
import me.alex4386.typhon.remote.api.v1.RunResponse;
import me.alex4386.typhon.remote.connect.Dispatcher;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.DataChannelCallback;
import tel.schich.libdatachannel.DataChannelInitSettings;
import tel.schich.libdatachannel.GatheringState;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.SessionDescriptionType;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The copy-paste handshake end to end on this machine: a "browser" that is a second libdatachannel
 * peer, its offer as the compact text a player pastes, the answer the server tells them, and Connect
 * calls over data channels, as the web app makes them.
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

    /** Live permissions and who is online, as a host would see them, and what it told whom. */
    static final class TestHost implements RemoteHost {
        final Map<UUID, Set<String>> online = new ConcurrentHashMap<>();
        final BlockingQueue<Reply> told = new LinkedBlockingQueue<>();
        final CommandTree tree = TyphonCommands.build(new EmptyHost());
        final Path natives;

        TestHost() throws Exception {
            natives = Files.createTempDirectory("typhon-natives");
        }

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
            Set<String> nodes = online.get(invoker.player());
            return nodes != null && nodes.contains(permission.node());
        }

        @Override
        public boolean online(Invoker invoker) {
            return invoker.console() || online.containsKey(invoker.player());
        }

        @Override
        public void tell(Invoker invoker, Reply reply) {
            told.add(reply);
        }

        @Override
        public Path nativesDir() {
            return natives;
        }

        @Override
        public void log(System.Logger.Level level, String message, Throwable error) {
            System.out.println(level + " " + message);
        }
    }

    /** The simulation thread of the test host. */
    static final java.util.concurrent.ExecutorService SIM = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sim");
        t.setDaemon(true);
        return t;
    });

    /** The native jars as Gradle resolved them, in place of Maven Central. */
    static Natives.Source local() {
        return name -> {
            for (String p : System.getProperty("typhon.test.natives", "").split(File.pathSeparator)) {
                if (!p.isEmpty() && Path.of(p).getFileName().toString().equals(name)) return Files.newInputStream(Path.of(p));
            }
            throw new java.io.FileNotFoundException(name);
        };
    }

    static Remote remote(TestHost host, boolean enabled) {
        RemoteConfig config = new RemoteConfig(enabled, "https://app.test/web/", List.of(), 0, null);
        return new Remote(host, config, new Natives(host.natives, Natives.pinned(), local()));
    }

    @Test
    void offUntilEnabled() throws Exception {
        try (Remote remote = remote(new TestHost(), false)) {
            Reply r = WebCommand.run(remote, null, Invoker.console("console"), "offer", "AAAA", null);
            assertFalse(r.ok());
            assertTrue(r.lines().getFirst().contains("web.enabled"), r.lines().toString());
            assertEquals("web access is off", remote.prepare().join());
        }
    }

    @Test
    void onlyAPlayerOrTheConsoleMayAnswer() throws Exception {
        try (Remote remote = remote(new TestHost(), true)) {
            // a command block, or one that runs the command as a player: the host gives no invoker
            assertFalse(WebCommand.run(remote, null, null, "offer", "AAAA", null).ok());
            // a web session may not open another
            RemoteSender web = new RemoteSender(Invoker.console("console"), remote.host);
            assertFalse(WebCommand.run(remote, web, null, "offer", "AAAA", null).ok());
            assertTrue(WebCommand.run(remote, web, null, "list", null, null).ok(), "but it may list");
            // no offer: where to go
            Reply where = WebCommand.run(remote, null, Invoker.console("console"), "offer", null, null);
            assertTrue(where.ok() && where.lines().stream().anyMatch(WebCommand::isLink));
            // not an offer
            assertFalse(WebCommand.run(remote, null, Invoker.console("console"), "offer", "hello", null).ok());
        }
    }

    @Test
    void theNativesAreCheckedBeforeTheyAreKept() throws Exception {
        assertEquals("x86_64", Natives.classifier("Linux", "amd64"));
        assertEquals("aarch64", Natives.classifier("Linux", "aarch64"));
        assertEquals("windows-x86_64", Natives.classifier("Windows 11", "amd64"));
        assertEquals("macos-arm64", Natives.classifier("Mac OS X", "aarch64"));
        assertEquals("macos-x86_64", Natives.classifier("Mac OS X", "x86_64"));
        assertNull(Natives.classifier("FreeBSD", "amd64"));
        assertNull(Natives.classifier("Linux", "riscv64"));

        Path dir = Files.createTempDirectory("typhon-natives");
        var sums = Natives.pinned();
        Natives bad = new Natives(dir, sums, name -> new java.io.ByteArrayInputStream("not the library".getBytes()));
        var e = assertThrows(java.io.IOException.class, () -> bad.jar("x86_64", sums.getProperty("x86_64")));
        assertTrue(e.getMessage().contains("SHA-256"), e.getMessage());
        try (var files = Files.walk(dir)) {
            assertTrue(files.noneMatch(Files::isRegularFile), "nothing is kept of a jar with a wrong sum");
        }

        Natives good = new Natives(dir, sums, local());
        Path jar = good.jar("x86_64", sums.getProperty("x86_64"));
        assertEquals(sums.getProperty("x86_64"), Natives.sha256(jar));
        // kept: the next time it is not fetched again
        Natives offline = new Natives(dir, sums, name -> {
            throw new java.io.IOException("offline");
        });
        assertEquals(jar, offline.jar("x86_64", sums.getProperty("x86_64")));
    }

    @Test
    void aPastedOfferOpensASessionWithTheInvokersLivePermissions() throws Exception {
        TestHost host = new TestHost();
        Remote remote = remote(host, true);
        String why = remote.prepare().get(60, TimeUnit.SECONDS);
        Assumptions.assumeTrue(why == null, "libdatachannel does not load here: " + why);
        UUID alex = UUID.randomUUID();
        // a player who may use the web app, but not view the scene yet, nor sprint
        host.online.put(alex, Set.of("typhon.web", "typhon.list"));
        PeerConnection browser = null;
        try {
            // the browser: an offer with its own channel, every candidate gathered, as the page makes it
            browser = PeerConnection.createPeer(PeerConnectionConfiguration.DEFAULT.withMaxMessageSize(Offer.MAX_MESSAGE_SIZE), RtcPeer.INLINE);
            CompletableFuture<String> gathered = new CompletableFuture<>();
            browser.onGatheringStateChange.register((p, s) -> {
                if (s == GatheringState.RTC_GATHERING_COMPLETE) gathered.complete(p.localDescription());
            });
            DataChannel page = browser.createDataChannel("typhon");
            CompletableFuture<Void> open = new CompletableFuture<>();
            page.onOpen.register(c -> open.complete(null));
            String offer = Offer.fromSdp(gathered.get(10, TimeUnit.SECONDS), null).fit().encode();
            assertTrue(Offer.COMMAND.length() + offer.length() <= Offer.MAX_COMMAND, "the command fits the chat: " + offer.length());

            // the player runs /typhon web <offer>; the answer comes a moment later
            Reply now = WebCommand.run(remote, null, Invoker.player("alex", alex), "offer", offer, null);
            assertTrue(now.ok(), now.lines().toString());
            Reply told = host.told.poll(15, TimeUnit.SECONDS);
            assertNotNull(told, "the answer was told");
            assertTrue(told.ok(), told.lines().toString());
            String answer = told.data().get("answer").getAsString();
            assertTrue(told.lines().stream().anyMatch(l -> WebCommand.isAnswer(told, l)), "the answer is a line of its own, to copy");

            // the same offer again is refused: it was answered already
            assertFalse(WebCommand.run(remote, null, Invoker.player("alex", alex), "offer", offer, null).ok());
            assertEquals(1, remote.list(Invoker.console("console")).size());
            assertFalse(remote.list(Invoker.console("console")).getFirst().open(), "waiting for the browser");

            // the page rebuilds the answer's SDP and connects
            Offer a = Offer.decode(answer);
            assertTrue(a.answer());
            browser.setRemoteDescription(a.toSdp(), SessionDescriptionType.ANSWER);
            open.get(20, TimeUnit.SECONDS);
            String key = Base64.getUrlEncoder().withoutPadding().encodeToString(a.key());

            InfoResponse info = InfoResponse.parseFrom(ok(call(browser, "/typhon.remote.v1.SessionService/Info", key, InfoRequest.getDefaultInstance())));
            assertEquals("alex", info.getInvoker());
            assertEquals("test", info.getHost());
            assertTrue(remote.list(Invoker.console("console")).getFirst().open());

            // without the key nothing answers
            assertEquals("unauthenticated", code(call(browser, "/typhon.remote.v1.SessionService/Info", null, InfoRequest.getDefaultInstance())));
            assertEquals("unauthenticated", code(call(browser, "/typhon.remote.v1.SessionService/Info", key + "x", InfoRequest.getDefaultInstance())));

            // viewing needs typhon.web.view, checked live
            assertEquals("permission_denied", code(call(browser, "/typhon.remote.v1.VolcanoService/List", key, ListRequest.getDefaultInstance())));
            host.online.put(alex, Set.of("typhon.web", "typhon.list", "typhon.web.view"));
            assertEquals(0, ListResponse.parseFrom(ok(call(browser, "/typhon.remote.v1.VolcanoService/List", key, ListRequest.getDefaultInstance()))).getVolcanoesCount());

            // commands keep their own permissions
            RunResponse list = RunResponse.parseFrom(ok(call(browser, "/typhon.remote.v1.CommandService/Run", key, RunRequest.newBuilder().setLine("/typhon list").build())));
            assertTrue(list.getOk(), list.getLinesList().toString());
            RunResponse sprint = RunResponse.parseFrom(ok(call(browser, "/typhon.remote.v1.CommandService/Run", key, RunRequest.newBuilder().setLine("typhon sprint 1").build())));
            assertFalse(sprint.getOk(), "the invoker may not sprint");
            // nor may a session open another one
            RunResponse web = RunResponse.parseFrom(ok(call(browser, "/typhon.remote.v1.CommandService/Run", key, RunRequest.newBuilder().setLine("typhon web " + offer).build())));
            assertFalse(web.getOk());

            // another player sees nothing of it
            assertEquals(0, remote.list(Invoker.player("other", UUID.randomUUID())).size());
            assertEquals(0, remote.revoke(Invoker.player("other", UUID.randomUUID()), "all"));

            // the player leaves: the session ends with them
            host.online.remove(alex);
            assertEquals(1, remote.left(alex));
            assertTrue(remote.list(Invoker.console("console")).isEmpty());
        } finally {
            if (browser != null) browser.close();
            remote.close();
        }
    }

    /** One Connect call as the web app makes it: a channel per call, M, B and C sent as soon as it opens. */
    static List<Object> call(PeerConnection browser, String path, String key, Message request) throws Exception {
        DataChannel ch = browser.createDataChannel(path, DataChannelInitSettings.DEFAULT.withProtocol(Dispatcher.PROTOCOL));
        BlockingQueue<Object> inbox = new LinkedBlockingQueue<>();
        ch.onMessage.register(new DataChannelCallback.Message() {
            @Override
            public void onText(DataChannel c, String text) {
                inbox.add(text);
            }

            @Override
            public void onBinary(DataChannel c, ByteBuffer buffer) {
                byte[] b = new byte[buffer.remaining()];
                buffer.get(b);
                inbox.add(b);
            }
        });
        ch.onOpen.register(c -> {
            c.sendMessage("M" + (key == null ? "[]" : "[[\"typhon-key\",\"" + key + "\"]]"));
            byte[] body = request.toByteArray();
            c.sendMessage(ByteBuffer.allocateDirect(body.length + 1).put((byte) 'B').put(body).flip());
            c.sendMessage("C");
        });
        List<Object> got = new ArrayList<>();
        while (true) {
            Object m = inbox.poll(15, TimeUnit.SECONDS);
            assertNotNull(m, "an answer to " + path + " after " + got);
            got.add(m);
            if (m instanceof String s && s.startsWith("S")) break;
        }
        ch.close();
        assertEquals("M[]", got.getFirst());
        return got;
    }

    /** The one result of a successful unary call. */
    static byte[] ok(List<Object> messages) {
        assertEquals("S{}", messages.getLast(), messages.toString());
        assertEquals(3, messages.size());
        byte[] b = (byte[]) messages.get(1);
        assertEquals('B', b[0]);
        return Arrays.copyOfRange(b, 1, b.length);
    }

    static String code(List<Object> messages) {
        String s = (String) messages.getLast();
        return JsonParser.parseString(s.substring(1)).getAsJsonObject().getAsJsonObject("error").get("code").getAsString();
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
}
