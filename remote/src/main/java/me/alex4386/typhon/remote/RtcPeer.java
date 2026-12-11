package me.alex4386.typhon.remote;

import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.GatheringState;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.PeerState;
import tel.schich.libdatachannel.SessionDescriptionType;

import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The server's end of one WebRTC connection (libdatachannel: data channels only). The browser makes
 * the offer, so this side only answers: it takes the offer, gathers its candidates, and hands back an
 * answer that holds them all (no trickle ICE: the user carries one message each way).
 */
final class RtcPeer implements AutoCloseable {
    /**
     * Where libdatachannel-java runs our listeners: at once, on libdatachannel's own thread. The
     * binding hands a binary message over as a buffer on native memory that is only valid during
     * that call (libdatachannel-java 0.24.1.1, jni/src/native_channel.cpp), so a listener must copy
     * it before it returns. Every listener here only copies and hands the work on to
     * {@link #CALLBACKS}; none waits or closes anything on the native thread.
     */
    static final Executor INLINE = Runnable::run;
    /** Our side of libdatachannel's callbacks, in order, off the native threads. */
    static final String CALLBACK_THREAD = "typhon-remote-rtc";
    static final ExecutorService CALLBACKS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, CALLBACK_THREAD);
        t.setDaemon(true);
        return t;
    });

    /** How long a disconnected peer may take to come back (ICE recovers from a short network change). */
    static final long RECOVER_MS = 30_000;
    /** How long the server gathers candidates at most. */
    static final long GATHER_MS = 5000;

    final PeerConnection pc;
    private final CompletableFuture<String> answer = new CompletableFuture<>();

    /** The settings of every peer: STUN servers, the message size of the SDP templates, the UDP port. */
    static PeerConnectionConfiguration configuration(RemoteConfig config) {
        PeerConnectionConfiguration c = PeerConnectionConfiguration.DEFAULT
                .withIceServers(config.iceServers().stream().map(URI::create).toList())
                .withMaxMessageSize(Offer.MAX_MESSAGE_SIZE);
        // one port for all peers (libjuice's UDP mux), so that an admin opens or forwards just that one;
        // the binding passes the port as a short, which the native side reads as unsigned
        if (config.udpPort() > 0) c = c.withEnableIceUdpMux(true)
                .withPortRangeBegin((short) config.udpPort()).withPortRangeEnd((short) config.udpPort());
        return c;
    }

    /**
     * Opens a connection from the browser's offer.
     *
     * @param onChannel   a data channel the browser opened; called on libdatachannel's thread (see {@link #INLINE})
     * @param onConnected the connection is up
     * @param timer       for the grace of a disconnected peer
     * @param onGone      the connection failed or closed, or stayed disconnected past {@link #RECOVER_MS}
     */
    RtcPeer(String offer, RemoteConfig config, Consumer<DataChannel> onChannel, Runnable onConnected, ScheduledExecutorService timer, Runnable onGone) {
        pc = PeerConnection.createPeer(configuration(config), INLINE);
        // inline, so that the channel's listeners are in place before its first message
        pc.onDataChannel.register((peer, channel) -> onChannel.accept(channel));
        Watch watch = new Watch(timer, RECOVER_MS, onGone);
        pc.onStateChange.register((peer, state) -> CALLBACKS.execute(() -> {
            if (state == PeerState.RTC_CONNECTED) onConnected.run();
            watch.changed(state);
        }));
        pc.onGatheringStateChange.register((peer, state) -> {
            if (state == GatheringState.RTC_GATHERING_COMPLETE) CALLBACKS.execute(() -> answer.complete(peer.localDescription()));
        });
        // with auto-negotiation on, setting the offer makes the answer and starts gathering
        pc.setRemoteDescription(offer, SessionDescriptionType.OFFER);
    }

    /** The answer with every candidate; after {@link #GATHER_MS} with whatever has been gathered. */
    CompletableFuture<String> answer() {
        return answer.completeOnTimeout(null, GATHER_MS, TimeUnit.MILLISECONDS)
                .thenApply(sdp -> sdp != null ? sdp : pc.localDescription());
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
