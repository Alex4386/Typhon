package me.alex4386.typhon.remote;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

/**
 * The temporary links of {@code /typhon web} and the sessions opened with them. One per host.
 *
 * <p>A link is the whole bootstrap: it names a mailbox slot and carries a secret in the URL fragment.
 * The browser posts its WebRTC offer, MACed with the secret, to the slot; this side checks the MAC,
 * answers (MACed as well), and the link is used up. The session that opens acts for whoever made the
 * link. Nothing is listening: the server only makes outbound HTTPS requests to the mailbox while a
 * link waits, and the peer connection is the browser's and the server's.
 */
public final class Remote implements AutoCloseable {
    /** 404s in a row after which a link stops looking for its mailbox. */
    static final int MISSING_TRIES = 3;
    /** Offers with a wrong MAC after which a link is given up. */
    static final int BAD_OFFERS = 3;

    final RemoteHost host;
    final RemoteConfig config;
    final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "typhon-remote-timer");
        t.setDaemon(true);
        return t;
    });
    /** Where RPC results are encoded and sent: never the simulation thread. */
    final ExecutorService io = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("typhon-remote-io-", 0).factory());
    /** The first wait between two tries at the mailbox; it doubles up to 30 times this. Tests shorten it. */
    volatile long retryMs = 1000;
    private final Mailbox mailbox;
    private final Map<String, Pending> links = new ConcurrentHashMap<>();
    private final Map<String, RemoteSession> sessions = new ConcurrentHashMap<>();
    private CompletableFuture<String> nativeLib;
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
     * The native library, loaded once on a thread of its own (never the server's), on first use.
     * Completes with null when it loaded, else why not.
     */
    private synchronized CompletableFuture<String> nativeLib() {
        if (nativeLib == null) nativeLib = CompletableFuture.supplyAsync(RtcPeer::load, r -> {
            Thread t = new Thread(r, "typhon-remote-load");
            t.setDaemon(true);
            t.start();
        });
        return nativeLib;
    }

    /**
     * Makes a link for an invoker and starts waiting for its browser.
     *
     * @throws IllegalStateException when WebRTC does not run on this platform
     */
    public Link issue(Invoker invoker) {
        if (closed) throw new IllegalStateException("remote access is shut down");
        // does not wait: the first link loads the library in the background, and its waiter checks it
        CompletableFuture<String> lib = nativeLib();
        if (lib.isDone() && lib.join() != null) throw new IllegalStateException(lib.join());
        Pending p = new Pending(invoker, Instant.now().plus(config.linkTtl()));
        links.put(p.id, p);
        p.waiter = Thread.ofVirtual().name("typhon-remote-link-" + p.id).start(() -> await(p));
        StringBuilder url = new StringBuilder(config.app()).append("#/connect?s=").append(p.slot).append("&k=").append(p.secret);
        if (config.customSignal()) url.append("&r=").append(URLEncoder.encode(config.signal(), StandardCharsets.UTF_8));
        return new Link(p.id, url.toString(), p.until);
    }

    /** How long to wait after the n-th failure in a row (n from 1): doubling, at most 30 times the first wait. */
    long backoff(int n) {
        return Math.min(retryMs << Math.clamp(n - 1, 0, 5), retryMs * 30);
    }

    /** Waits at the mailbox for the browser's offer, then answers it; the link is spent with the first good offer. */
    private void await(Pending p) {
        int failures = 0, missing = 0, bad = 0;
        try {
            while (!p.revoked && !closed && Instant.now().isBefore(p.until)) {
                long started = System.nanoTime();
                Mailbox.Message offer;
                try {
                    offer = mailbox.await(p.slot, "offer");
                    failures = 0;
                    missing = 0;
                } catch (Mailbox.MissingException e) {
                    if (++missing >= MISSING_TRIES) {
                        host.log(WARNING, "web link " + p.id + ": there is no mailbox at " + mailbox.base
                                + " (404); the link is given up. Set web.signal to a running mailbox.", null);
                        return;
                    }
                    Thread.sleep(backoff(missing));
                    continue;
                } catch (IOException e) {
                    host.log(DEBUG, "web link " + p.id + ": the mailbox: " + e.getMessage(), null);
                    Thread.sleep(backoff(++failures));
                    continue;
                }
                if (offer == null) {
                    // a mailbox that answers at once must not make this spin
                    long left = retryMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    if (left > 0) Thread.sleep(left);
                    continue;
                }
                if (!Secrets.verify(p.secret, "offer", p.slot, offer.sdp(), offer.mac())) {
                    bad++;
                    try {
                        // free the slot, so that the real browser's offer is not refused as taken
                        mailbox.delete(p.slot, "offer");
                    } catch (IOException e) {
                        host.log(DEBUG, "web link " + p.id + ": could not drop the offer: " + e.getMessage(), null);
                    }
                    if (bad >= BAD_OFFERS) {
                        host.log(WARNING, "web link " + p.id + ": " + bad + " offers with a wrong MAC; the link is given up", null);
                        return;
                    }
                    host.log(WARNING, "web link " + p.id + ": an offer with a wrong MAC (" + bad + " of " + BAD_OFFERS + "), dropped; still waiting", null);
                    Thread.sleep(backoff(bad));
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
        String why = nativeLib().join();
        if (why != null) {
            host.log(WARNING, "web link " + p.id + ": " + why, null);
            return;
        }
        Instant cap = Instant.now().plus(config.sessionCap());
        RemoteSession s = new RemoteSession(this, p.id, p.invoker, p.slot, p.secret, cap);
        sessions.put(s.id, s);
        // in the map first: a player who leaves from here on ends it (left); one who left before is caught here
        if (!online(p.invoker)) {
            host.log(INFO, "web link " + p.id + ": " + p.invoker.name() + " is not online; no session", null);
            s.close();
            return;
        }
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

    /** Asks the host on its own thread whether the invoker is online. */
    private boolean online(Invoker invoker) throws InterruptedException {
        if (invoker.console()) return true;
        try {
            return CompletableFuture.supplyAsync(() -> host.online(invoker), host.simThread()).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            return false;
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
        return end(invoker -> invoker.ownedBy(by), id);
    }

    /**
     * A player left the game: their links are revoked and their sessions end. A host calls this
     * when a player disconnects.
     *
     * @return how many went
     */
    public int left(UUID player) {
        if (player == null) return 0;
        int n = end(invoker -> player.equals(invoker.player()), "all");
        if (n > 0) host.log(INFO, "web: " + n + " link(s) or session(s) ended, their player left the game", null);
        return n;
    }

    private int end(Predicate<Invoker> whose, String id) {
        int n = 0;
        for (Pending p : links.values()) {
            if (!whose.test(p.invoker) || !(id.equals("all") || id.equals(p.id))) continue;
            p.revoked = true;
            links.remove(p.id);
            if (p.waiter != null) p.waiter.interrupt();
            n++;
        }
        for (RemoteSession s : sessions.values()) {
            if (!whose.test(s.invoker) || !(id.equals("all") || id.equals(s.id))) continue;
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
        io.shutdown();
    }
}
