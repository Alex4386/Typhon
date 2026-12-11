package me.alex4386.typhon.remote;

import com.google.gson.JsonParseException;
import org.eclipse.lsp4j.jsonrpc.MessageIssueException;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;
import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.DataChannelCallback;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.WARNING;

/**
 * One open link: the peer connection, its {@code rpc} data channel (one JSON-RPC message per
 * data channel message, as LSP4J's WebSocket module does) and the methods. It ends when the browser
 * goes, when it is revoked, or at its cap.
 */
final class RemoteSession {
    /** The label of the data channel the web app opens for JSON-RPC. */
    static final String RPC_CHANNEL = "rpc";

    final String id;
    final Invoker invoker;
    final Instant opened = Instant.now();
    final Instant until;
    private final Remote remote;
    private final String linkId, secret;
    private final RpcMethods methods;
    private final MessageJsonHandler json;
    private final RemoteEndpoint endpoint;
    private final RemoteSender sender;
    private RtcPeer peer;
    private volatile DataChannel channel;
    private volatile boolean closed;

    RemoteSession(Remote remote, String id, Invoker invoker, String linkId, String secret, Instant until) {
        this.remote = remote;
        this.id = id;
        this.invoker = invoker;
        this.linkId = linkId;
        this.secret = secret;
        this.until = until;
        this.sender = new RemoteSender(invoker, remote.host);
        methods = new RpcMethods(this);
        json = new MessageJsonHandler(ServiceEndpoints.getSupportedMethods(RpcMethods.class));
        endpoint = new RemoteEndpoint(this::send, ServiceEndpoints.toEndpoint(methods), this::error);
        json.setMethodProvider(endpoint);
    }

    /** Takes the browser's offer and returns the answer to post. */
    String open(String offer) throws InterruptedException {
        peer = new RtcPeer(offer, remote.config.iceServers(), this::attach, remote.timer, this::close);
        // the browser has to say hello soon, or the connection goes
        remote.timer.schedule(() -> {
            if (!methods.helloDone()) close();
        }, 60, TimeUnit.SECONDS);
        return peer.answer(10);
    }

    private void attach(DataChannel ch) {
        if (!RPC_CHANNEL.equals(ch.label()) || channel != null) {
            ch.close();
            return;
        }
        channel = ch;
        ch.onMessage.register(DataChannelCallback.Message.handleText((c, text) -> receive(text)));
        ch.onClosed.register(c -> close());
    }

    private void receive(String text) {
        try {
            endpoint.consume(json.parseMessage(text));
        } catch (MessageIssueException e) {
            endpoint.handle(e.getRpcMessage(), e.getIssues());
        } catch (JsonParseException e) {
            remote.host.log(DEBUG, "web session " + id + " sent something that is not JSON-RPC: " + e.getMessage(), null);
        }
    }

    private synchronized void send(Message message) {
        DataChannel ch = channel;
        if (closed || ch == null) return;
        String text = json.serialize(message);
        int max = ch.maxMessageSize();
        if (max > 0 && text.getBytes(StandardCharsets.UTF_8).length > max && message instanceof ResponseMessage r) {
            ResponseMessage tooBig = new ResponseMessage();
            tooBig.setId(r.getId());
            tooBig.setError(new ResponseError(ResponseErrorCode.InternalError, "the result is larger than a data channel message (" + max + " bytes)", null));
            text = json.serialize(tooBig);
        }
        try {
            ch.sendMessage(text);
        } catch (RuntimeException e) {
            remote.host.log(DEBUG, "web session " + id + ": could not send: " + e.getMessage(), null);
        }
    }

    /** An exception of a method as a JSON-RPC error: ours as they are, anything else without its stack trace. */
    private ResponseError error(Throwable t) {
        Throwable cause = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        if (cause instanceof ResponseErrorException e) return e.getResponseError();
        remote.host.log(WARNING, "web session " + id + ": a method failed", cause);
        return new ResponseError(ResponseErrorCode.InternalError, "internal error: " + cause, null);
    }

    boolean proofOk(String proof) {
        return Secrets.verify(secret, "hello", linkId, "", proof);
    }

    RemoteHost host() {
        return remote.host;
    }

    /** Where results are sent from: not the simulation thread. */
    java.util.concurrent.Executor io() {
        return remote.io;
    }

    RemoteSender sender() {
        return sender;
    }

    RpcMethods.SessionInfo info() {
        var tree = remote.host.commands().host();
        return new RpcMethods.SessionInfo(id, invoker.name(), invoker.console(), tree.hostName(), tree.version(), until.toEpochMilli());
    }

    boolean open() {
        return !closed;
    }

    /** Closes from another thread: a callback of the peer must not wait for the peer to close. */
    void closeSoon() {
        remote.timer.schedule(this::close, 200, TimeUnit.MILLISECONDS);
    }

    void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        remote.ended(this);
        RtcPeer p = peer;
        if (p == null) return;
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
