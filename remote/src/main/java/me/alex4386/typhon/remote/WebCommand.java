package me.alex4386.typhon.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;

import java.time.Duration;
import java.time.Instant;

/**
 * {@code /typhon web [list|revoke <id|all>]} on every host: the host only says who the invoker is.
 */
public final class WebCommand {
    private WebCommand() {}

    /**
     * Runs the command.
     *
     * @param remote  the host's remote access, or null when it is off
     * @param sender  who runs it; a remote session may list and revoke, but not hand out links
     * @param invoker the sender as an invoker (with the snapshot of a player's permissions), or null
     *                for a sender that may not have links (a command block)
     * @param action  "link", "list" or "revoke"
     * @param id      what to revoke
     */
    public static Reply run(Remote remote, Sender sender, Invoker invoker, String action, String id) {
        if (remote == null) return Reply.error("remote access is not running on this server: see the server log");
        Invoker who = sender instanceof RemoteSender r ? r.invoker() : invoker;
        if (who == null) return Reply.error("only a player or the console can use web links");
        return switch (action == null ? "link" : action) {
            case "list" -> list(remote, who);
            case "revoke" -> {
                if (id == null) yield Reply.error("give the id to revoke (from /typhon web list), or all");
                int n = remote.revoke(who, id);
                yield n == 0 ? Reply.error("nothing to revoke named " + id)
                        : Reply.of().line("Revoked %d link(s) or session(s).", n).put("revoked", n).build();
            }
            default -> {
                if (sender instanceof RemoteSender) yield Reply.error("a web session cannot hand out links: run /typhon web in the game or the console");
                try {
                    Remote.Link link = remote.issue(who);
                    long minutes = Math.max(1, Duration.between(Instant.now(), link.until()).toMinutes());
                    yield Reply.of()
                            .line("Open this link within %d minutes. It works once, and the session it opens has your permissions:", minutes)
                            .line(link.url())
                            .line("Revoke it with /typhon web revoke %s.", link.id())
                            .put("url", link.url()).put("id", link.id()).put("expiresAt", link.until().toEpochMilli()).build();
                } catch (IllegalStateException e) {
                    yield Reply.error(e.getMessage());
                }
            }
        };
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
        if (data.isEmpty()) b.line("No web links or sessions.");
        return b.put("sessions", data).build();
    }
}
