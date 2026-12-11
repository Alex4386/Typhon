package me.alex4386.typhon.remote;

import java.time.Duration;
import java.util.List;

/**
 * Where the web app and the signalling mailbox are, and how long links and sessions live. The
 * defaults need no setup: the hosted app, its mailbox, and public STUN servers.
 *
 * @param app        the web app; the link is {@code <app>#/connect?s=<id>&k=<secret>}
 * @param signal     the signalling mailbox, without a trailing slash
 * @param iceServers STUN or TURN URIs ({@code stun:host:port}, {@code turn:user:pass@host:port}); null for
 *                   the defaults, empty for none (only the host's own addresses)
 * @param linkTtl    how long a link waits for the browser
 * @param sessionCap how long a session may stay open at most
 */
public record RemoteConfig(String app, String signal, List<String> iceServers, Duration linkTtl, Duration sessionCap) {
    public static final String DEFAULT_APP = "https://typhon-web.alex4386.me/web/";
    public static final String DEFAULT_SIGNAL = "https://typhon-web.alex4386.me/signal";
    public static final List<String> DEFAULT_ICE = List.of("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478");

    public RemoteConfig {
        if (app == null || app.isBlank()) app = DEFAULT_APP;
        if (signal == null || signal.isBlank()) signal = DEFAULT_SIGNAL;
        while (signal.endsWith("/")) signal = signal.substring(0, signal.length() - 1);
        iceServers = iceServers == null ? DEFAULT_ICE : List.copyOf(iceServers);
        if (linkTtl == null) linkTtl = Duration.ofMinutes(5);
        if (sessionCap == null) sessionCap = Duration.ofHours(12);
    }

    public static RemoteConfig defaults() {
        return new RemoteConfig(null, null, null, null, null);
    }

    /** Whether the link has to name the mailbox: the web app looks for it at {@code /signal} of its own origin. */
    boolean customSignal() {
        return !signal.equals(DEFAULT_SIGNAL);
    }
}
