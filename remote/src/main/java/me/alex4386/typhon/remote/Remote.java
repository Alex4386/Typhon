package me.alex4386.typhon.remote;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

/**
 * The copy-paste handshake of {@code /typhon web} and the sessions it opens. One per host.
 *
 * <p>The page shows a command with the browser's offer; whoever runs it gets the server's answer,
 * which they paste back into the page. The session acts for them. Nothing is listening and nothing
 * else is involved: the peer connection is the browser's and the server's.
 */
public final class Remote implements AutoCloseable {
    /** How long an answered offer waits for its browser. */
    static final Duration WAIT = Duration.ofMinutes(3);
    /** Sessions of players waiting for their browser at a time, over all players. The console's do not count. */
    static final int MAX_WAITING = 8;
    /** Sessions of one invoker (a player, or the console) waiting for their browser at a time. */
    static final int MAX_WAITING_EACH = 2;
    private static final SecureRandom RANDOM = new SecureRandom();

    final RemoteHost host;
    final RemoteConfig config;
    final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "typhon-remote-timer");
        t.setDaemon(true);
        return t;
    });
    /** Where results are completed and sent: never the simulation thread. */
    final ExecutorService io = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("typhon-remote-io-", 0).factory());
    /** Fetches and loads the WebRTC library: null when it is loaded, else why not. */
    private final Supplier<String> loader;
    private final Map<String, RemoteSession> sessions = new ConcurrentHashMap<>();
    /** Hashes of the offers answered in the last {@link #WAIT}: the same offer is not answered twice. */
    private final Map<String, Instant> used = new ConcurrentHashMap<>();
    private CompletableFuture<String> nativeLib;
    private volatile boolean closed;

    /** What {@code /typhon web <offer>} hands back. */
    public record Answer(String id, String text, Instant until) {}

    /** A line of {@code /typhon web list}. */
    public record Entry(String id, boolean open, String invoker, Instant since, Instant until) {}

    public Remote(RemoteHost host, RemoteConfig config) {
        this(host, config, Natives.central(host.nativesDir()));
    }

    Remote(RemoteHost host, RemoteConfig config, Natives natives) {
        this(host, config, natives::load);
    }

    Remote(RemoteHost host, RemoteConfig config, Supplier<String> loader) {
        this.host = host;
        this.config = config;
        this.loader = loader;
    }

    public RemoteConfig config() {
        return config;
    }

    /**
     * Fetches and loads the WebRTC library on a thread of its own (never the server's), once. A host
     * calls it at start when web access is enabled, so that the first {@code /typhon web} need not wait.
     * Completes with null when it loaded, else why not.
     */
    public synchronized CompletableFuture<String> prepare() {
        if (!config.enabled()) return CompletableFuture.completedFuture("web access is off");
        if (nativeLib == null || (nativeLib.isDone() && nativeLib.join() != null)) {
            nativeLib = CompletableFuture.supplyAsync(loader, r -> {
                Thread t = new Thread(r, "typhon-remote-load");
                t.setDaemon(true);
                t.start();
            });
            nativeLib.thenAccept(why -> {
                if (why != null) host.log(WARNING, "web: " + why, null);
            });
        }
        return nativeLib;
    }

    /**
     * Answers a browser's offer for an invoker, in the background: gathering the server's candidates
     * takes up to a few seconds.
     *
     * @param done gets the answer, or the exception that says why there is none
     * @throws IllegalArgumentException when the offer is not valid, or was answered already
     * @throws IllegalStateException    when web access is off or does not run here
     */
    public void answer(Invoker invoker, String offerText, Consumer<Answer> done, Consumer<Throwable> failed) {
        if (closed) throw new IllegalStateException("remote access is shut down");
        if (!config.enabled()) throw new IllegalStateException("web access is off on this server: set web.enabled to true in its config (it then"
                + " downloads the WebRTC library, 1 to 4 MB) and restart");
        Offer given = Offer.decode(offerText);
        if (given.answer()) throw new IllegalArgumentException("that is an answer; run the command the page shows, which holds its offer");
        // the server sends ICE checks only to addresses a browser can have; an offer may hold none
        // (no STUN answered the browser), and on a shared network the server still learns its address
        Offer offer = given.reachable();
        CompletableFuture<String> lib = prepare();
        if (lib.isDone() && lib.join() != null) throw new IllegalStateException(lib.join());
        Instant now = Instant.now();
        String hash = hash(given.bytes());
        RemoteSession s;
        synchronized (this) {
            long waiting = 0, mine = 0;
            for (RemoteSession x : sessions.values()) {
                if (x.connected() != null) continue;
                if (!x.invoker.console()) waiting++;
                if (same(x.invoker, invoker)) mine++;
            }
            if (mine >= MAX_WAITING_EACH) throw new IllegalStateException("you have " + mine + " web sessions waiting for their browser already:"
                    + " paste a reply, or end them with /typhon web revoke all");
            if (!invoker.console() && waiting >= MAX_WAITING)
                throw new IllegalStateException("too many sessions are waiting for their browser; try again in a few minutes");
            used.values().removeIf(t -> t.isBefore(now));
            if (used.putIfAbsent(hash, now.plus(WAIT)) != null)
                throw new IllegalArgumentException("this offer was answered already: reload the page for a new one");
            s = new RemoteSession(this, newId(), invoker, now.plus(config.sessionCap()));
            sessions.put(s.id, s);
        }
        lib.thenCompose(why -> {
            if (why != null) throw new IllegalStateException(why);
            if (closed || !sessions.containsKey(s.id)) throw new IllegalStateException("the session ended before it was answered");
            return s.open(offer);
        }).whenComplete((answer, e) -> {
            if (e != null) {
                Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
                host.log(WARNING, "web session " + s.id + ": no answer: " + cause.getMessage(), null);
                s.close();
                // nothing was answered: the same offer may be run again
                used.remove(hash);
                failed.accept(cause);
                return;
            }
            host.log(INFO, "web session " + s.id + " of " + invoker.name() + " is waiting for its browser", null);
            timer.schedule(() -> {
                if (s.connected() == null) s.close();
            }, WAIT.toMillis(), TimeUnit.MILLISECONDS);
            timer.schedule(s::close, config.sessionCap().toMillis(), TimeUnit.MILLISECONDS);
            done.accept(new Answer(s.id, answer.encode(), now.plus(WAIT)));
        });
    }

    /** The same player, or both the console. */
    private static boolean same(Invoker a, Invoker b) {
        return a.ownedBy(b) && b.ownedBy(a);
    }

    private static String newId() {
        byte[] b = new byte[4];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String hash(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    void ended(RemoteSession s) {
        if (sessions.remove(s.id) != null) host.log(INFO, "web session " + s.id + " of " + s.invoker.name() + " ended", null);
    }

    /** The sessions an invoker may see: their own, or every one for the console. */
    public List<Entry> list(Invoker by) {
        List<Entry> list = new ArrayList<>();
        for (RemoteSession s : sessions.values()) {
            Instant c = s.connected();
            if (s.invoker.ownedBy(by)) list.add(new Entry(s.id, c != null, s.invoker.name(), c != null ? c : s.created, s.until));
        }
        list.sort(Comparator.comparing(Entry::id));
        return list;
    }

    /**
     * Ends a session.
     *
     * @param id an id from {@link #list}, or "all" for every one the invoker may see
     * @return how many went
     */
    public int revoke(Invoker by, String id) {
        return end(invoker -> invoker.ownedBy(by), id);
    }

    /**
     * A player left the game: their sessions end. A host calls this when a player disconnects.
     *
     * @return how many went
     */
    public int left(UUID player) {
        if (player == null) return 0;
        int n = end(invoker -> player.equals(invoker.player()), "all");
        if (n > 0) host.log(INFO, "web: " + n + " session(s) ended, their player left the game", null);
        return n;
    }

    private int end(Predicate<Invoker> whose, String id) {
        int n = 0;
        for (RemoteSession s : sessions.values()) {
            if (!whose.test(s.invoker) || !(id.equals("all") || id.equals(s.id))) continue;
            s.close();
            n++;
        }
        return n;
    }

    /** Closes every session: the host is stopping. */
    @Override
    public void close() {
        closed = true;
        revoke(Invoker.console("shutdown"), "all");
        timer.shutdownNow();
        io.shutdown();
    }
}
