package me.alex4386.typhon.remote;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * The signalling mailbox (server-bukkit/web/signal): a slot per link where the browser leaves its
 * offer and the server its answer. Both are MACed with the link's secret, which the mailbox never
 * sees, so the mailbox can neither read the secret nor swap in an answer of its own.
 *
 * <pre>
 * PUT    {signal}/{id}/{offer|answer}          {"sdp": "...", "mac": "..."}  -> 204, 409 when taken
 * GET    {signal}/{id}/{offer|answer}?wait=25  -> 200 {"sdp", "mac"}, or 204 when nothing came in time
 * DELETE {signal}/{id}/offer                   -> 204: drops an offer whose MAC is wrong
 * </pre>
 *
 * A 404 means there is no mailbox at that address.
 */
final class Mailbox {
    /** How long one GET waits at the mailbox. */
    static final int WAIT_S = 25;

    /** One message in a slot. */
    record Message(String sdp, String mac) {}

    /** The mailbox answered 404: nothing is there. */
    static final class MissingException extends IOException {
        MissingException(String message) {
            super(message);
        }
    }

    private static final Gson GSON = new Gson();
    // HTTP/1.1: over plain http the client's default (an h2c upgrade) hangs on some servers (Node's)
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10)).build();
    final String base;

    Mailbox(String base) {
        this.base = base;
    }

    private URI uri(String id, String kind, String query) {
        return URI.create(base + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/" + kind + query);
    }

    /** Waits up to {@link #WAIT_S} for a message; null when none came. */
    Message await(String id, String kind) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(id, kind, "?wait=" + WAIT_S))
                .timeout(Duration.ofSeconds(WAIT_S + 15)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 204) return null;
        check(response);
        try {
            Message m = GSON.fromJson(response.body(), Message.class);
            return m == null || m.sdp() == null ? null : m;
        } catch (JsonParseException e) {
            throw new IOException("the mailbox sent something that is not a message", e);
        }
    }

    void put(String id, String kind, Message message) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(id, kind, ""))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(GSON.toJson(message))).build();
        check(http.send(request, HttpResponse.BodyHandlers.ofString()));
    }

    /** Drops the message of a slot, so that the slot takes the next one. */
    void delete(String id, String kind) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(id, kind, "")).timeout(Duration.ofSeconds(15)).DELETE().build();
        check(http.send(request, HttpResponse.BodyHandlers.ofString()));
    }

    private void check(HttpResponse<String> response) throws IOException {
        int status = response.statusCode();
        if (status == 404) throw new MissingException("no mailbox at " + base + " (404)");
        if (status / 100 != 2) throw new IOException("the mailbox answered " + status);
    }
}
