package me.alex4386.typhon.remote.connect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * One Connect call on one data channel, as Connect over WebSocket maps it ("WebSocket Streaming
 * RPCs" of the Connect protocol): each data channel message is one Connect message, its first byte a
 * marker.
 *
 * <ul>
 * <li>{@code M} + JSON array of {@code [key, value...]}: leading metadata (text);</li>
 * <li>{@code B} + one protobuf message (binary);</li>
 * <li>{@code C}: the end of the client's messages (text);</li>
 * <li>{@code S} + end-stream JSON, {@code {}} or {@code {"error": {"code", "message"}}} (text).</li>
 * </ul>
 *
 * The client sends M, B, C; this side M, then B zero or more times (one for unary), then one S. The
 * channel's label is the method's path with an optional {@code ?connect-timeout-ms=}, its protocol
 * {@link Dispatcher#PROTOCOL}. Unary and server-streaming calls use this mapping too, since there is
 * no HTTP on a data channel. The client closes the channel after S, or to cancel.
 */
public final class Call {
    /** The largest message either way; also the data channels' max-message-size. */
    public static final int MAX_MESSAGE = 262144;
    /** How long the channel may stay open after S before this side closes it. */
    static final long LINGER_MS = 5000;
    private static final Pattern KEY = Pattern.compile("[a-z0-9_!#$%&'*+.^`|~-]+");
    private static final Pattern VALUE = Pattern.compile("[\\t\\x20-\\x7e]*");
    private static final Pattern RESERVED = Pattern.compile("accept-charset|accept-encoding|access-control-request-headers|"
            + "access-control-request-method|connection|content-length|cookie|cookie2|date|dnt|expect|host|keep-alive|origin|"
            + "referer|set-cookie|te|trailer|transfer-encoding|upgrade|via|x-http-method|x-http-method-override|"
            + "x-method-override|proxy-.*|sec-.*|connect-.*|content-type|content-encoding");

    private enum State { METADATA, BODY, END, RUNNING, DONE }

    private final Dispatcher dispatcher;
    private final Wire wire;
    private final ScheduledExecutorService timer;
    private Dispatcher.Route route;
    private State state = State.METADATA;
    private Metadata metadata;
    private Message request;
    private boolean headerSent;
    private int sent;
    private ScheduledFuture<?> deadline;

    /**
     * @param label    the channel's label
     * @param protocol the channel's protocol
     */
    public Call(Dispatcher dispatcher, Wire wire, String label, String protocol, ScheduledExecutorService timer) {
        this.dispatcher = dispatcher;
        this.wire = wire;
        this.timer = timer;
        String path = label;
        long timeoutMs = -1;
        int q = label.indexOf('?');
        if (q >= 0) {
            path = label.substring(0, q);
            for (String pair : label.substring(q + 1).split("&")) {
                if (!pair.startsWith("connect-timeout-ms=")) continue;
                String v = pair.substring(19);
                if (!v.matches("[0-9]{1,10}")) {
                    fail(Code.INVALID_ARGUMENT, "connect-timeout-ms must be a number of at most 10 digits");
                    return;
                }
                timeoutMs = Long.parseLong(v);
            }
        }
        if (!Dispatcher.PROTOCOL.equals(protocol)) {
            fail(Code.UNIMPLEMENTED, "the protocol must be " + Dispatcher.PROTOCOL + ", not \"" + protocol + "\"");
            return;
        }
        route = dispatcher.route(path);
        if (route == null) {
            fail(Code.UNIMPLEMENTED, "no method " + path);
            return;
        }
        if (timeoutMs >= 0) deadline = timer.schedule(() -> fail(Code.DEADLINE_EXCEEDED, "the call took longer than its timeout"),
                timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** A text message from the client: M or C. */
    public synchronized void receive(String text) {
        if (state == State.DONE) return;
        if (text.isEmpty()) {
            fail(Code.INVALID_ARGUMENT, "an empty message carries no marker");
            return;
        }
        char marker = text.charAt(0);
        String payload = text.substring(1);
        switch (marker) {
            case 'M' -> {
                if (state != State.METADATA) {
                    fail(Code.INVALID_ARGUMENT, "M after the first message");
                    return;
                }
                try {
                    metadata = metadata(payload);
                } catch (IllegalArgumentException e) {
                    fail(Code.INVALID_ARGUMENT, "invalid metadata: " + e.getMessage());
                    return;
                }
                state = State.BODY;
            }
            case 'C' -> {
                if (!payload.isEmpty()) fail(Code.INVALID_ARGUMENT, "C message has a payload");
                else if (state != State.END) fail(Code.INVALID_ARGUMENT, state == State.BODY ? "no request message" : "C before M");
                else run();
            }
            case 'B' -> fail(Code.INVALID_ARGUMENT, "B message must be sent in a binary message: only " + Dispatcher.PROTOCOL + " is served");
            default -> fail(Code.INVALID_ARGUMENT, "unknown marker \"" + marker + "\"");
        }
    }

    /** A binary message from the client: B. */
    public synchronized void receive(byte[] data) {
        if (state == State.DONE) return;
        if (data.length == 0 || data[0] != 'B') {
            fail(Code.INVALID_ARGUMENT, data.length == 0 ? "an empty message carries no marker" : "only B may be a binary message");
            return;
        }
        if (state == State.METADATA) {
            fail(Code.INVALID_ARGUMENT, "B before M");
            return;
        }
        if (state != State.BODY) {
            fail(Code.UNIMPLEMENTED, "received extra messages for a method that takes one");
            return;
        }
        if (data.length - 1 > MAX_MESSAGE) {
            fail(Code.RESOURCE_EXHAUSTED, "the request is larger than " + MAX_MESSAGE + " bytes");
            return;
        }
        try {
            request = route.prototype().getParserForType().parseFrom(data, 1, data.length - 1);
        } catch (InvalidProtocolBufferException e) {
            fail(Code.INVALID_ARGUMENT, "B message has an invalid payload");
            return;
        }
        state = State.END;
    }

    /** The channel closed: the client cancelled, or it read S. Nothing more is sent. */
    public synchronized void closed() {
        state = State.DONE;
        if (deadline != null) deadline.cancel(false);
    }

    private void run() {
        state = State.RUNNING;
        try {
            dispatcher.guard.check(metadata);
            route.handler().call(request, metadata, this::send).whenComplete((v, e) -> {
                if (e != null) fail(e);
                else if (!route.method().isServerStreaming() && sentCount() != 1) fail(Code.INTERNAL, "the method gave no result");
                else end(null, null);
            });
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private synchronized int sentCount() {
        return sent;
    }

    private synchronized void send(Message m) {
        if (state != State.RUNNING) return;
        if (!route.method().isServerStreaming() && sent > 0) {
            fail(Code.INTERNAL, "the method gave more than one result");
            return;
        }
        byte[] body = m.toByteArray();
        int max = wire.maxMessageSize() > 0 ? Math.min(wire.maxMessageSize(), MAX_MESSAGE + 1) : MAX_MESSAGE + 1;
        if (body.length + 1 > max) {
            fail(Code.RESOURCE_EXHAUSTED, "the result is larger than a data channel message (" + max + " bytes)");
            return;
        }
        header();
        byte[] data = new byte[body.length + 1];
        data[0] = 'B';
        System.arraycopy(body, 0, data, 1, body.length);
        wire.binary(data);
        sent++;
    }

    private void fail(Throwable t) {
        Throwable cause = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        if (cause instanceof ConnectException e) fail(e.code(), e.getMessage());
        else fail(Code.INTERNAL, "internal error: " + cause.getClass().getSimpleName());
    }

    private void fail(Code code, String message) {
        end(code, message);
    }

    /** Sends S, with an error or without, once. */
    private synchronized void end(Code code, String message) {
        if (state == State.DONE) return;
        state = State.DONE;
        if (deadline != null) deadline.cancel(false);
        header();
        JsonObject end = new JsonObject();
        if (code != null) {
            JsonObject error = new JsonObject();
            error.addProperty("code", code.wire());
            if (message != null) error.addProperty("message", message);
            end.add("error", error);
        }
        try {
            wire.text("S" + end);
        } finally {
            // the client closes the channel when it read S; if it does not, this side does
            timer.schedule(wire::close, LINGER_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void header() {
        if (headerSent) return;
        headerSent = true;
        wire.text("M[]");
    }

    /** The payload of an M message: {@code [[key, value...], ...]}. */
    static Metadata metadata(String payload) {
        JsonElement json;
        try {
            json = JsonParser.parseString(payload);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not JSON");
        }
        if (!json.isJsonArray()) throw new IllegalArgumentException("must be an array");
        Map<String, List<String>> map = new HashMap<>();
        for (JsonElement entry : json.getAsJsonArray()) {
            if (!entry.isJsonArray() || entry.getAsJsonArray().isEmpty()) throw new IllegalArgumentException("an entry must be an array of strings");
            JsonArray a = entry.getAsJsonArray();
            String key = string(a.get(0));
            if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("key \"" + key + "\" must be a lowercase HTTP header name");
            if (RESERVED.matcher(key).matches()) throw new IllegalArgumentException("key \"" + key + "\" is reserved");
            if (map.containsKey(key)) throw new IllegalArgumentException("key \"" + key + "\" is repeated");
            if (a.size() < 2) throw new IllegalArgumentException("key \"" + key + "\" has no value");
            List<String> values = new ArrayList<>();
            for (int i = 1; i < a.size(); i++) {
                String v = string(a.get(i));
                if (!VALUE.matcher(v).matches()) throw new IllegalArgumentException("key \"" + key + "\" value must be ASCII");
                values.add(v);
            }
            map.put(key, values);
        }
        return new Metadata(map);
    }

    private static String string(JsonElement e) {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("an entry must be an array of strings");
        return e.getAsString();
    }
}
