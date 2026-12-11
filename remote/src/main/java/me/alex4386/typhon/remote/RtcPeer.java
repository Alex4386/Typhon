package me.alex4386.typhon.remote;

import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.GatheringState;
import tel.schich.libdatachannel.LibDataChannelArchDetect;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.PeerState;
import tel.schich.libdatachannel.SessionDescriptionType;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The server's end of one WebRTC connection (libdatachannel: data channels only). The browser makes
 * the offer, so this side only answers: it takes the offer, gathers its candidates, and hands back an
 * answer that holds them all (no trickle ICE: the mailbox carries one message each way).
 */
final class RtcPeer implements AutoCloseable {
    /** libdatachannel's callbacks, in order, off the native threads. */
    static final String CALLBACK_THREAD = "typhon-remote-rtc";
    static final ExecutorService CALLBACKS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, CALLBACK_THREAD);
        t.setDaemon(true);
        return t;
    });

    /** How long a disconnected peer may take to come back (ICE recovers from a short network change). */
    static final long RECOVER_MS = 30_000;

    private static volatile String loadError;
    private static volatile boolean loaded;

    final PeerConnection pc;
    private final CompletableFuture<String> answer = new CompletableFuture<>();

    /**
     * Loads the native library for this platform once.
     *
     * @return null when it is loaded, else why not (an unsupported OS or CPU)
     */
    static synchronized String load() {
        if (loaded) return null;
        if (loadError != null) return loadError;
        try {
            LibDataChannelArchDetect.initialize();
            loaded = true;
            return null;
        } catch (Throwable e) {
            loadError = "WebRTC (libdatachannel) does not load on " + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ": " + e;
            return loadError;
        }
    }

    /**
     * Opens a connection from the browser's offer.
     *
     * @param onChannel a data channel the browser opened
     * @param timer     for the grace of a disconnected peer
     * @param onGone    the connection failed or closed, or stayed disconnected past {@link #RECOVER_MS}
     */
    RtcPeer(String offer, List<String> iceServers, Consumer<DataChannel> onChannel, ScheduledExecutorService timer, Runnable onGone) {
        PeerConnectionConfiguration config = PeerConnectionConfiguration.DEFAULT
                .withIceServers(iceServers.stream().map(URI::create).toList());
        pc = PeerConnection.createPeer(config, CALLBACKS);
        pc.onDataChannel.register((peer, channel) -> onChannel.accept(channel));
        Watch watch = new Watch(timer, RECOVER_MS, onGone);
        pc.onStateChange.register((peer, state) -> watch.changed(state));
        pc.onGatheringStateChange.register((peer, state) -> {
            if (state == GatheringState.RTC_GATHERING_COMPLETE) answer.complete(peer.localDescription());
        });
        // with auto-negotiation on, setting the offer makes the answer and starts gathering
        pc.setRemoteDescription(offer, SessionDescriptionType.OFFER);
    }

    /** The answer with every candidate; after {@code timeoutS} whatever has been gathered so far. */
    String answer(long timeoutS) throws InterruptedException {
        try {
            return answer.get(timeoutS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return pc.localDescription();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    @Override
    public void close() {
        pc.close();
    }

    /**
     * Ends a connection that failed or closed. A disconnected one gets a grace period to recover
     * (WebRTC's "disconnected" is often a short network change) and ends only if it is still
     * disconnected after it.
     */
    static final class Watch {
        private final ScheduledExecutorService timer;
        private final long graceMs;
        private final Runnable onGone;
        private final AtomicBoolean gone = new AtomicBoolean();
        private PeerState state;
        private int disconnects;

        Watch(ScheduledExecutorService timer, long graceMs, Runnable onGone) {
            this.timer = timer;
            this.graceMs = graceMs;
            this.onGone = onGone;
        }

        void changed(PeerState now) {
            boolean end;
            synchronized (this) {
                state = now;
                end = now == PeerState.RTC_FAILED || now == PeerState.RTC_CLOSED;
                if (now == PeerState.RTC_DISCONNECTED) {
                    int n = ++disconnects;
                    timer.schedule(() -> expire(n), graceMs, TimeUnit.MILLISECONDS);
                }
            }
            // outside the lock: closing the peer waits for its callbacks, which call back in here
            if (end) gone();
        }

        private void expire(int n) {
            boolean end;
            synchronized (this) {
                end = state == PeerState.RTC_DISCONNECTED && disconnects == n;
            }
            if (end) gone();
        }

        private void gone() {
            if (gone.compareAndSet(false, true)) onGone.run();
        }
    }
}
