package me.alex4386.typhon.remote.connect;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.remote.test.v1.CountRequest;
import me.alex4386.typhon.remote.test.v1.CountResponse;
import me.alex4386.typhon.remote.test.v1.EchoProto;
import me.alex4386.typhon.remote.test.v1.SayRequest;
import me.alex4386.typhon.remote.test.v1.SayResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;

/** Connect over a data channel, without WebRTC: a recording wire in place of the channel. */
class CallTest {
    static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor();
    static final String SAY = "/typhon.test.v1.EchoService/Say", COUNT = "/typhon.test.v1.EchoService/Count";

    @AfterAll
    static void stop() {
        TIMER.shutdownNow();
    }

    /** What this side sent: text as it is, binary as "B" + the bytes in a list of its own. */
    static final class Recorder implements Wire {
        final List<Object> sent = new ArrayList<>();
        int max = Call.MAX_MESSAGE + 1;
        boolean closed;

        @Override
        public synchronized void text(String message) {
            sent.add(message);
        }

        @Override
        public synchronized void binary(byte[] message) {
            sent.add(message);
        }

        @Override
        public int maxMessageSize() {
            return max;
        }

        @Override
        public void close() {
            closed = true;
        }

        synchronized List<Object> sent() {
            return List.copyOf(sent);
        }

        /** The error of the S message, or null for a success. */
        synchronized JsonObject error() {
            Object last = sent.getLast();
            assertInstanceOf(String.class, last);
            assertTrue(((String) last).startsWith("S"), "ends with S: " + last);
            JsonObject end = JsonParser.parseString(((String) last).substring(1)).getAsJsonObject();
            return end.has("error") ? end.getAsJsonObject("error") : null;
        }
    }

    static Dispatcher echo() {
        var service = EchoProto.getDescriptor().findServiceByName("EchoService");
        return Dispatcher.builder()
                .guard(md -> {
                    if (!"k".equals(md.first("typhon-key"))) throw new ConnectException(Code.UNAUTHENTICATED, "no key");
                })
                .unary(service.findMethodByName("Say"), SayRequest.getDefaultInstance(), (SayRequest r, Metadata md) -> {
                    if (r.getText().equals("forbidden")) throw new ConnectException(Code.PERMISSION_DENIED, "you may not");
                    if (r.getText().equals("crash")) throw new IllegalStateException("secret detail");
                    if (r.getText().equals("big")) return CompletableFuture.completedFuture(SayResponse.newBuilder().setText("x".repeat(300_000)).build());
                    if (r.getText().equals("never")) return new CompletableFuture<>();
                    return CompletableFuture.completedFuture(SayResponse.newBuilder().setText(r.getText()).build());
                })
                .serverStream(service.findMethodByName("Count"), CountRequest.getDefaultInstance(), (CountRequest r, Metadata md, java.util.function.Consumer<CountResponse> out) -> {
                    for (int i = 1; i <= r.getTo(); i++) out.accept(CountResponse.newBuilder().setN(i).build());
                    return CompletableFuture.completedFuture(null);
                })
                .build(service);
    }

    static byte[] body(com.google.protobuf.Message m) {
        byte[] b = m.toByteArray(), out = new byte[b.length + 1];
        out[0] = 'B';
        System.arraycopy(b, 0, out, 1, b.length);
        return out;
    }

    static Recorder call(String label, String protocol, String metadata, com.google.protobuf.Message request) {
        Recorder w = new Recorder();
        Call c = new Call(echo(), w, label, protocol, TIMER);
        c.receive("M" + metadata);
        c.receive(body(request));
        c.receive("C");
        return w;
    }

    @Test
    void aUnaryCallIsMThenOneBThenS() throws Exception {
        Recorder w = call(SAY, Dispatcher.PROTOCOL, "[[\"typhon-key\",\"k\"]]", SayRequest.newBuilder().setText("hi").build());
        List<Object> sent = w.sent();
        assertEquals(3, sent.size(), sent.toString());
        assertEquals("M[]", sent.get(0));
        byte[] b = (byte[]) sent.get(1);
        assertEquals('B', b[0]);
        assertEquals("hi", SayResponse.parseFrom(Arrays.copyOfRange(b, 1, b.length)).getText());
        assertEquals("S{}", sent.get(2));
    }

    @Test
    void aStreamSendsEveryMessageThenS() throws Exception {
        Recorder w = call(COUNT, Dispatcher.PROTOCOL, "[[\"typhon-key\",\"k\"]]", CountRequest.newBuilder().setTo(3).build());
        List<Object> sent = w.sent();
        assertEquals(5, sent.size());
        for (int i = 1; i <= 3; i++) {
            byte[] b = (byte[]) sent.get(i);
            assertEquals(i, CountResponse.parseFrom(Arrays.copyOfRange(b, 1, b.length)).getN());
        }
        assertNull(w.error());

        Recorder none = call(COUNT, Dispatcher.PROTOCOL, "[[\"typhon-key\",\"k\"]]", CountRequest.newBuilder().setTo(0).build());
        assertEquals(List.of("M[]", "S{}"), none.sent(), "a stream may send no message");
    }

    @Test
    void errorsEndInSWithTheirCode() {
        String key = "[[\"typhon-key\",\"k\"]]";
        assertEquals("unauthenticated", call(SAY, Dispatcher.PROTOCOL, "[]", SayRequest.getDefaultInstance()).error().get("code").getAsString());
        assertEquals("unauthenticated", call(SAY, Dispatcher.PROTOCOL, "[[\"typhon-key\",\"wrong\"]]", SayRequest.getDefaultInstance()).error().get("code").getAsString());
        assertEquals("permission_denied", call(SAY, Dispatcher.PROTOCOL, key, SayRequest.newBuilder().setText("forbidden").build()).error().get("code").getAsString());
        assertEquals("unimplemented", call("/typhon.test.v1.EchoService/Nope", Dispatcher.PROTOCOL, key, SayRequest.getDefaultInstance()).error().get("code").getAsString());
        assertEquals("unimplemented", call(SAY, "connectrpc.1+json", key, SayRequest.getDefaultInstance()).error().get("code").getAsString());
        assertEquals("resource_exhausted", call(SAY, Dispatcher.PROTOCOL, key, SayRequest.newBuilder().setText("big").build()).error().get("code").getAsString());

        JsonObject crash = call(SAY, Dispatcher.PROTOCOL, key, SayRequest.newBuilder().setText("crash").build()).error();
        assertEquals("internal", crash.get("code").getAsString());
        assertFalse(crash.get("message").getAsString().contains("secret detail"), "an unexpected exception's message stays on the server");

        assertEquals("invalid_argument", call(SAY, Dispatcher.PROTOCOL, "[[\"Content-Type\",\"x\"]]", SayRequest.getDefaultInstance()).error().get("code").getAsString());
        assertEquals("invalid_argument", call(SAY, Dispatcher.PROTOCOL, "[[\"content-type\",\"x\"]]", SayRequest.getDefaultInstance()).error().get("code").getAsString(),
                "a reserved key");
    }

    @Test
    void messagesOutOfOrderAreRefused() {
        Recorder w = new Recorder();
        Call c = new Call(echo(), w, SAY, Dispatcher.PROTOCOL, TIMER);
        c.receive(body(SayRequest.getDefaultInstance()));
        assertEquals("invalid_argument", w.error().get("code").getAsString(), "B before M");
        assertEquals("M[]", w.sent().getFirst(), "M comes first, also before an error");

        Recorder twice = new Recorder();
        Call d = new Call(echo(), twice, SAY, Dispatcher.PROTOCOL, TIMER);
        d.receive("M[[\"typhon-key\",\"k\"]]");
        d.receive(body(SayRequest.getDefaultInstance()));
        d.receive(body(SayRequest.getDefaultInstance()));
        assertEquals("unimplemented", twice.error().get("code").getAsString(), "a second B on a unary call");
        d.receive("C");
        assertEquals(1, twice.sent().stream().filter(m -> m instanceof String s && s.startsWith("S")).count(), "one S only");

        Recorder text = new Recorder();
        Call e = new Call(echo(), text, SAY, Dispatcher.PROTOCOL, TIMER);
        e.receive("M[]");
        e.receive("B{}");
        assertEquals("invalid_argument", text.error().get("code").getAsString(), "a JSON body");
    }

    @Test
    void aTimeoutEndsTheCall() throws Exception {
        Recorder w = new Recorder();
        Call c = new Call(echo(), w, SAY + "?connect-timeout-ms=100", Dispatcher.PROTOCOL, TIMER);
        c.receive("M[[\"typhon-key\",\"k\"]]");
        c.receive(body(SayRequest.newBuilder().setText("never").build()));
        c.receive("C");
        Thread.sleep(400);
        assertEquals("deadline_exceeded", w.error().get("code").getAsString());
    }

    @Test
    void aClosedChannelGetsNothingMore() {
        Recorder w = new Recorder();
        Call c = new Call(echo(), w, SAY, Dispatcher.PROTOCOL, TIMER);
        c.receive("M[[\"typhon-key\",\"k\"]]");
        c.closed();
        c.receive(body(SayRequest.getDefaultInstance()));
        c.receive("C");
        assertTrue(w.sent().isEmpty(), w.sent().toString());
    }

    @Test
    void everyMethodNeedsAHandler() {
        var service = EchoProto.getDescriptor().findServiceByName("EchoService");
        var b = Dispatcher.builder().unary(service.findMethodByName("Say"), SayRequest.getDefaultInstance(),
                (SayRequest r, Metadata md) -> CompletableFuture.completedFuture(SayResponse.getDefaultInstance()));
        assertThrows(IllegalStateException.class, () -> b.build(service));
        assertThrows(IllegalArgumentException.class, () -> Dispatcher.builder().unary(service.findMethodByName("Count"),
                CountRequest.getDefaultInstance(), (CountRequest r, Metadata md) -> CompletableFuture.completedFuture(CountResponse.getDefaultInstance())),
                "a streaming method is not unary");
    }
}
