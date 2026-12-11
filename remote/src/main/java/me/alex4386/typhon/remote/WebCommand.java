package me.alex4386.typhon.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;

import java.util.concurrent.RejectedExecutionException;

/**
 * {@code /typhon web [<offer> | list | revoke <id|all>]} on every host: the host only says who the
 * invoker is.
 */
public final class WebCommand {
    private WebCommand() {}

    /**
     * Runs the command.
     *
     * @param remote  the host's remote access, or null when it is not running
     * @param sender  who runs it; a web session may list and revoke, but not answer offers
     * @param invoker the player or console that is the command's real source, or null for any other
     *                source (a command block, a function, or a command run "as" a player by one), which
     *                gets no session
     * @param action  "offer", "list" or "revoke"
     * @param offer   the offer the page showed, for "offer"
     * @param id      what to revoke
     */
    public static Reply run(Remote remote, Sender sender, Invoker invoker, String action, String offer, String id) {
        if (remote == null) return Reply.error("remote access is not running on this server: see the server log");
        Invoker who = sender instanceof RemoteSender r ? r.invoker() : invoker;
        if (who == null) return Reply.error("only a player or the console can use the web app");
        return switch (action == null ? "offer" : action) {
            case "list" -> list(remote, who);
            case "revoke" -> {
                if (id == null) yield Reply.error("give the id to revoke (from /typhon web list), or all");
                int n = remote.revoke(who, id);
                yield n == 0 ? Reply.error("no session named " + id)
                        : Reply.of().line("Ended %d session(s).", n).put("revoked", n).build();
            }
            default -> {
                if (offer == null) {
                    yield Reply.of().line("Open the web app, and run here the command it shows:")
                            .line(remote.config().app()).put("url", remote.config().app()).build();
                }
                if (sender instanceof RemoteSender) yield Reply.error("a web session cannot open another: run the command in the game or the console");
                try {
                    remote.answer(who, offer, answer -> tell(remote, who, answered(who, answer)),
                            why -> tell(remote, who, Reply.error("No answer: " + why.getMessage())));
                    yield Reply.of().line("Answering; the reply follows in a few seconds.").build();
                } catch (IllegalArgumentException | IllegalStateException e) {
                    yield Reply.error(e.getMessage());
                }
            }
        };
    }

    static Reply answered(Invoker who, Remote.Answer answer) {
        String as = who.console() ? "the console, with every permission" : "you, with your permissions while you are online";
        return Reply.of()
                .line("Paste this reply into the page that showed you the command, within 3 minutes (click it to copy):")
                .line(answer.text())
                .line("Paste it nowhere else: whoever has it and that page acts as %s.", as)
                .line("End the session with /typhon web revoke %s.", answer.id())
                .put("answer", answer.text()).put("id", answer.id()).put("expiresAt", answer.until().toEpochMilli()).build();
    }

    private static void tell(Remote remote, Invoker who, Reply reply) {
        try {
            remote.host.simThread().execute(() -> remote.host.tell(who, reply));
        } catch (RejectedExecutionException e) {
            // the server is stopping
        }
    }

    /** Whether a reply line is a bare link (the web app's address), which a host shows clickable. */
    public static boolean isLink(String line) {
        return (line.startsWith("https://") || line.startsWith("http://")) && !line.contains(" ");
    }

    /** Whether a reply line is the answer of {@code /typhon web <offer>}, which a host shows click-to-copy. */
    public static boolean isAnswer(Reply reply, String line) {
        JsonObject data = reply.data();
        return data != null && data.has("answer") && data.get("answer").getAsString().equals(line);
    }

    private static Reply list(Remote remote, Invoker who) {
        Reply.Builder b = Reply.of();
        JsonArray data = new JsonArray();
        for (Remote.Entry e : remote.list(who)) {
            b.line("- %s: %s, %s, until %s", e.id(), e.open() ? "open" : "waiting for the browser", e.invoker(), e.until());
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id());
            o.addProperty("open", e.open());
            o.addProperty("invoker", e.invoker());
            o.addProperty("until", e.until().toEpochMilli());
            data.add(o);
        }
        if (data.isEmpty()) b.line("No web sessions.");
        return b.put("sessions", data).build();
    }
}
