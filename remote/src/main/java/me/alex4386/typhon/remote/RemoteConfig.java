package me.alex4386.typhon.remote;

import java.time.Duration;
import java.util.List;

/**
 * The {@code web} settings of a host. The defaults are web access off, the hosted app and public STUN
 * servers.
 *
 * @param enabled    whether {@code /typhon web} answers; only then is the WebRTC library fetched
 * @param app        the web app, named in the replies of {@code /typhon web}
 * @param iceServers STUN URIs ({@code stun:host:port}) for the server's public address; null for the
 *                   defaults, empty for none (only the host's own addresses)
 * @param udpPort    one UDP port for every peer, to open or forward; 0 for any port
 * @param sessionCap how long a session may stay open at most
 */
public record RemoteConfig(boolean enabled, String app, List<String> iceServers, int udpPort, Duration sessionCap) {
    public static final String DEFAULT_APP = "https://typhon-web.alex4386.me/web/";
    public static final List<String> DEFAULT_ICE = List.of("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478");

    public RemoteConfig {
        if (app == null || app.isBlank()) app = DEFAULT_APP;
        iceServers = iceServers == null ? DEFAULT_ICE : List.copyOf(iceServers);
        if (udpPort < 0 || udpPort > 65535) throw new IllegalArgumentException("web.udpPort must be 0 to 65535, not " + udpPort);
        if (sessionCap == null) sessionCap = Duration.ofHours(12);
    }

    public static RemoteConfig defaults() {
        return new RemoteConfig(false, null, null, 0, null);
    }
}
