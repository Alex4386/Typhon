package me.alex4386.typhon.remote;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

/**
 * The temporary links of {@code /typhon web} and the sessions opened with them. One per host.
 *
 * <p>A link is the whole bootstrap: it names a mailbox slot and carries a secret in the URL fragment.
 * The browser posts its WebRTC offer, MACed with the secret, to the slot; this side checks the MAC,
 * answers (MACed as well), and the link is used up. The session that opens has the permissions of
 * whoever made the link. Nothing is listening: the server only makes outbound HTTPS requests to the
 * mailbox while a link waits, and the peer connection is the browser's and the server's.
 */
public final class Remote implements AutoCloseable {
    final RemoteHost host;
    final RemoteConfig config;
    final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "typhon-remote-timer");
        t.setDaemon(true);
        return t;
    });
    private final Mailbox mailbox;
    private final Map<String, Pending> links = new ConcurrentHashMap<>();
    private final Map<String, RemoteSession> sessions = new ConcurrentHashMap<>();
    private volatile boolean closed;

    /** A link that waits for its browser. */
    private static final class Pending {
        final String id = Secrets.random(4), slot = Secrets.random(16), secret = Secrets.random(32);
        final Invoker invoker;
        final Instant until;
        volatile boolean revoked;
        Thread waiter;

        Pending(Invoker invoker, Instant until) {
            this.invoker = invoker;
            this.until = until;
        }
    }

    /** What {@code /typhon web} hands out. */
    public record Link(String id, String url, Instant until) {}

    /** A line of {@code /typhon web list}. */
    public record Entry(String id, boolean open, String invoker, Instant since, Instant until) {}

    public Remote(RemoteHost host, RemoteConfig config) {
        this.host = host;
        this.config = config;
        this.mailbox = new Mailbox(config.signal());
    }

    public RemoteConfig config() {
        return config;
    }

    /**
     * Makes a link for an invoker and starts waiting for its browser.
     *
     * @throws IllegalStateException when WebRTC does not run on this platform
     */
    public Link issue(Invoker invoker) {
        if (closed) throw new IllegalStateException("remote access is shut down");
        String why = RtcPeer.load();
        if (why != null) throw new IllegalStateException(why);
        Pending p = new Pending(invoker, Instant.now().plus(config.linkTtl()));
        links.put(p.id, p);
        p.waiter = Thread.ofVirtual().name("typhon-remote-link-" + p.id).start(() -> await(p));
        StringBuilder url = new StringBuilder(config.app()).append("#/connect?s=").append(p.slot).append("&k=").append(p.secret);
        if (config.customSignal()) url.append("&r=").append(URLEncoder.encode(config.signal(), StandardCharsets.UTF_8));
        return new Link(p.id, url.toString(), p.until);
    }

    /** Waits at the mailbox for the browser's offer, then answers it; the link is spent with the first good offer. */
    private void await(Pending p) {
        try {
            while (!p.revoked && !closed && Instant.now().isBefore(p.until)) {
                Mailbox.Message offer;
                try {
                    offer = mailbox.await(p.slot, "offer");
                } catch (IOException e) {
                    host.log(DEBUG, "web link " + p.id + ": the mailbox: " + e.getMessage(), null);
                    Thread.sleep(3000);
                    continue;
                }
                if (offer == null) continue;
                if (!Secrets.verify(p.secret, "offer", p.slot, offer.sdp(), offer.mac())) {
                    host.log(WARNING, "web link " + p.id + ": an offer with a wrong MAC; still waiting", null);
                    continue;
                }
                links.remove(p.id);
                if (p.revoked || closed) return;
                connect(p, offer.sdp());
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            links.remove(p.id);
        }
    }

    private void connect(Pending p, String offer) throws InterruptedException {
        Instant cap = Instant.now().plus(config.sessionCap());
        RemoteSession s = new RemoteSession(this, p.id, p.invoker, p.slot, p.secret, cap);
        sessions.put(s.id, s);
        try {
            String answer = s.open(offer);
            mailbox.put(p.slot, "answer", new Mailbox.Message(answer, Secrets.mac(p.secret, "answer", p.slot, answer)));
            host.log(INFO, "web session " + s.id + " of " + p.invoker.name() + " is connecting", null);
            timer.schedule(s::close, config.sessionCap().toMillis(), TimeUnit.MILLISECONDS);
        } catch (IOException | RuntimeException e) {
            host.log(WARNING, "web link " + p.id + ": could not answer the browser: " + e.getMessage(), null);
            s.close();
        }
    }

    void ended(RemoteSession s) {
        if (sessions.remove(s.id) != null) host.log(INFO, "web session " + s.id + " of " + s.invoker.name() + " ended", null);
    }

    /** The links and sessions an invoker may see: their own, or every one for the console. */
    public List<Entry> list(Invoker by) {
        List<Entry> list = new ArrayList<>();
        for (Pending p : links.values())
            if (p.invoker.ownedBy(by)) list.add(new Entry(p.id, false, p.invoker.name(), null, p.until));
        for (RemoteSession s : sessions.values())
            if (s.invoker.ownedBy(by)) list.add(new Entry(s.id, true, s.invoker.name(), s.opened, s.until));
        list.sort(Comparator.comparing(Entry::id));
        return list;
    }

    /**
     * Revokes a link or closes a session.
     *
     * @param id an id from {@link #list}, or "all" for every one the invoker may see
     * @return how many went
     */
    public int revoke(Invoker by, String id) {
        int n = 0;
        for (Pending p : links.values()) {
            if (!p.invoker.ownedBy(by) || !(id.equals("all") || id.equals(p.id))) continue;
            p.revoked = true;
            links.remove(p.id);
            if (p.waiter != null) p.waiter.interrupt();
            n++;
        }
        for (RemoteSession s : sessions.values()) {
            if (!s.invoker.ownedBy(by) || !(id.equals("all") || id.equals(s.id))) continue;
            s.close();
            n++;
        }
        return n;
    }

    /** Revokes every link and closes every session: the host is stopping. */
    @Override
    public void close() {
        closed = true;
        revoke(Invoker.console("shutdown"), "all");
        timer.shutdownNow();
    }
}
