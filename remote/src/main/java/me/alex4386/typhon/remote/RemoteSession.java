package me.alex4386.typhon.remote;

import me.alex4386.typhon.remote.connect.Call;
import me.alex4386.typhon.remote.connect.Dispatcher;
import me.alex4386.typhon.remote.connect.Wire;
import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.DataChannelCallback;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static java.lang.System.Logger.Level.DEBUG;

/**
 * One answered offer: the peer connection, a Connect call per data channel the browser opens, and
 * the session key every call must carry. It waits for the browser until it connects, and ends when
 * the browser goes, when it is revoked, or at its cap.
 */
final class RemoteSession {
    private static final SecureRandom RANDOM = new SecureRandom();

    final String id;
    final Invoker invoker;
    final Instant created = Instant.now();
    final Instant until;
    /** Calls of this session queued or running on the simulation thread ({@link Services#guarded}). */
    final java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
    private final byte[] key = new byte[Offer.KEY_BYTES];
    private final Remote remote;
    private final RemoteSender sender;
    private final Dispatcher dispatcher;
    private volatile RtcPeer peer;
    private volatile Instant connected;
    private volatile boolean closed;

    RemoteSession(Remote remote, String id, Invoker invoker, Instant until) {
        this.remote = remote;
        this.id = id;
        this.invoker = invoker;
        this.until = until;
        RANDOM.nextBytes(key);
        this.sender = new RemoteSender(invoker, remote.host);
        this.dispatcher = Services.of(this);
    }

    /** Takes the browser's offer; completes with the answer to hand back. */
    CompletableFuture<Offer> open(Offer offer) {
        RtcPeer p = new RtcPeer(offer.toSdp(), remote.config, this::attach, () -> connected = Instant.now(), remote.timer, this::close);
        synchronized (this) {
            // closed while the peer was made (the player left, a revoke): close() did not see it
            if (!closed) peer = p;
        }
        if (peer != p) {
            shut(p);
            return CompletableFuture.failedFuture(new IllegalStateException("the session ended before it was answered"));
        }
        return p.answer().thenApply(sdp -> Offer.fromSdp(sdp, key).forAnswer());
    }

    /** Whether the session has a peer connection now (tests). */
    boolean hasPeer() {
        return peer != null;
    }

    /**
     * A data channel the browser opened: one call, or the page's own channel that only keeps the
     * connection. On libdatachannel's thread: the listeners copy each message and hand it to
     * {@link RtcPeer#CALLBACKS}, where the call runs, in order.
     */
    private void attach(DataChannel ch) {
        String label = ch.label();
        if (closed || label == null || !label.startsWith("/")) return;
        String protocol = ch.protocol();
        Wire wire = wire(ch);
        Call[] call = new Call[1];
        RtcPeer.CALLBACKS.execute(() -> call[0] = new Call(dispatcher, wire, label, protocol, remote.timer));
        ch.onMessage.register(new DataChannelCallback.Message() {
            @Override
            public void onText(DataChannel c, String text) {
                RtcPeer.CALLBACKS.execute(() -> call[0].receive(text));
            }

            @Override
            public void onBinary(DataChannel c, ByteBuffer buffer) {
                // the buffer is only valid until this returns
                byte[] data = new byte[buffer.remaining()];
                buffer.get(data);
                RtcPeer.CALLBACKS.execute(() -> call[0].receive(data));
            }
        });
        ch.onClosed.register(c -> RtcPeer.CALLBACKS.execute(() -> call[0].closed()));
    }

    private Wire wire(DataChannel ch) {
        return new Wire() {
            @Override
            public void text(String message) {
                try {
                    ch.sendMessage(message);
                } catch (RuntimeException e) {
                    remote.host.log(DEBUG, "web session " + id + ": could not send: " + e.getMessage(), null);
                }
            }

            @Override
            public void binary(byte[] message) {
                try {
                    ch.sendMessage(ByteBuffer.allocateDirect(message.length).put(message).flip());
                } catch (RuntimeException e) {
                    remote.host.log(DEBUG, "web session " + id + ": could not send: " + e.getMessage(), null);
                }
            }

            @Override
            public int maxMessageSize() {
                try {
                    return ch.maxMessageSize();
                } catch (RuntimeException e) {
                    return Call.MAX_MESSAGE + 1;
                }
            }

            @Override
            public void close() {
                try {
                    if (!ch.isClosed()) ch.close();
                } catch (RuntimeException e) {
                    // already gone with the peer
                }
            }
        };
    }

    /** The key as the browser sends it: base64url of the 16 bytes in the answer. */
    String keyText() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
    }

    RemoteHost host() {
        return remote.host;
    }

    /** Where results are completed: not the simulation thread. */
    Executor io() {
        return remote.io;
    }

    RemoteSender sender() {
        return sender;
    }

    /** When the browser connected, or null while the session waits for it. */
    Instant connected() {
        return connected;
    }

    void close() {
        RtcPeer p;
        synchronized (this) {
            if (closed) return;
            closed = true;
            p = peer;
        }
        remote.ended(this);
        if (p != null) shut(p);
    }

    private void shut(RtcPeer p) {
        Runnable shut = () -> {
            try {
                p.close();
            } catch (RuntimeException e) {
                remote.host.log(DEBUG, "web session " + id + ": closing the peer: " + e.getMessage(), null);
            }
        };
        // closing waits for the peer's callbacks, so a callback (on the callback thread) must not close it itself
        if (Thread.currentThread().getName().equals(RtcPeer.CALLBACK_THREAD)) Thread.ofVirtual().start(shut);
        else shut.run();
    }
}
