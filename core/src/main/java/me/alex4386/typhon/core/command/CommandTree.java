package me.alex4386.typhon.core.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The command tree, defined once in core ({@link TyphonCommands}). Hosts register its roots with
 * their own command system and hand every line to {@link #dispatch}; completion, help and the schema
 * for remote clients come from here too, so all of them show the same tree.
 */
public final class CommandTree {
    private final CommandHost host;
    private final Map<String, Node> roots = new LinkedHashMap<>();
    private final Map<String, String> aliases = new LinkedHashMap<>();

    public CommandTree(CommandHost host) {
        this.host = host;
    }

    public CommandTree root(Node root) {
        roots.put(root.name, root);
        return this;
    }

    public CommandTree alias(String alias, String root) {
        aliases.put(alias, root);
        return this;
    }

    public List<Node> roots() {
        return List.copyOf(roots.values());
    }

    /** Alias to root name ({@code vol} → {@code volcano}). */
    public Map<String, String> aliases() {
        return Map.copyOf(aliases);
    }

    public CommandHost host() {
        return host;
    }

    /** The root of a command name or alias, or null. */
    public Node rootOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        Node r = roots.get(n);
        return r != null ? r : roots.get(aliases.get(n));
    }

    /**
     * The words of this tree's command in a line as a host's dispatcher has it: the line may be a
     * command that runs ours ({@code execute ... run typhon ...}), and the root may carry a namespace
     * ({@code typhon:typhon}). The first word that names a root, at the start or after {@code run},
     * begins the command; its namespace is dropped. Empty if no root is named.
     */
    public String[] commandTokens(String line, boolean keepTrailing) {
        if (line.startsWith("/")) line = line.substring(1);
        String[] tokens = tokens(line, keepTrailing);
        for (int i = 0; i < tokens.length; i++) {
            if (i > 0 && !tokens[i - 1].equals("run")) continue;
            String name = tokens[i].substring(tokens[i].indexOf(':') + 1);
            // the word being typed is no root yet
            if (keepTrailing && i == tokens.length - 1) break;
            if (rootOf(name) == null) continue;
            String[] own = java.util.Arrays.copyOfRange(tokens, i, tokens.length);
            own[0] = name;
            return own;
        }
        return new String[0];
    }

    /** Whether a node is shown on this host: it needs no host verb, or the host runs it. */
    public boolean visible(Node node) {
        return node.verb == null || host.supports(node.verb);
    }

    /** Where a walk along the path stopped. */
    private record Walk(Node node, int next, Args args, String error) {}

    private Walk walk(Sender sender, Node root, String[] tokens, int end) {
        Node node = root;
        Args args = new Args();
        int i = 0;
        while (i < end) {
            Node lit = node.literalChild(tokens[i]);
            if (lit != null && visible(lit)) {
                node = lit;
                i++;
                continue;
            }
            Node p = node.paramChild();
            if (p != null) {
                Cursor c = new Cursor(tokens, i);
                try {
                    Object v = p.param.parse(new Arg.Ctx(sender, host, args), c);
                    args.put(p.name, v);
                    node = p;
                    i = c.position();
                    continue;
                } catch (CommandException e) {
                    if (!node.executable() || node.args.isEmpty()) return new Walk(node, i, args, e.getMessage());
                }
            }
            break;
        }
        return new Walk(node, i, args, null);
    }

    /** Runs a command line ({@code tokens} after the command name). */
    public Reply dispatch(Sender sender, String root, String[] tokens) {
        Node r = rootOf(root);
        if (r == null) return Reply.error("unknown command " + root);
        Walk w = walk(sender, r, tokens, tokens.length);
        Node node = w.node;
        if (w.error != null) return Reply.error(w.error + ". Usage: " + usageLines(sender, node).get(0));
        if (!node.executable()) {
            if (w.next < tokens.length) {
                Reply.Builder b = Reply.refused().line("There is no " + node.path().substring(1) + " " + tokens[w.next] + ". These are:");
                return b.lines(usageLines(sender, node)).build();
            }
            return Reply.of().lines(usageLines(sender, node)).build();
        }
        if (!sender.has(node.permission())) return Reply.error("You may not run " + node.path() + " (" + node.permission().node() + ").");
        if (node.verb != null && !host.supports(node.verb)) return Reply.error(node.path() + " is not simulated on this host.");
        Cursor cursor = new Cursor(tokens, w.next);
        Arg.Ctx ctx = new Arg.Ctx(sender, host, w.args);
        try {
            parseArgs(node, ctx, cursor);
            return node.run.run(sender, w.args);
        } catch (CommandException e) {
            return Reply.error(e.getMessage() + (e.getMessage().startsWith("missing") || e.getMessage().startsWith("unexpected")
                    ? ". Usage: " + node.usage() : ""));
        }
    }

    private static void parseArgs(Node node, Arg.Ctx ctx, Cursor cursor) throws CommandException {
        String lastError = null;
        for (Arg<?> arg : node.args) {
            if (!cursor.more()) {
                if (!arg.optional) throw new CommandException("missing " + arg.usage());
                continue;
            }
            int mark = cursor.position();
            try {
                ctx.args().put(arg.name, arg.parse(ctx, cursor));
            } catch (CommandException e) {
                cursor.position(mark);
                if (!arg.optional) throw e;
                lastError = e.getMessage();
            }
        }
        if (cursor.more()) throw new CommandException(lastError != null ? lastError : "unexpected " + cursor.peek());
    }

    /** Completions for the last token of a line ({@code tokens} after the command name; the last may be empty). */
    public List<String> complete(Sender sender, String root, String[] tokens) {
        Node r = rootOf(root);
        if (r == null || tokens.length == 0) return List.of();
        String prefix = tokens[tokens.length - 1];
        Walk w = walk(sender, r, tokens, tokens.length - 1);
        if (w.error != null) return List.of();
        Node node = w.node;
        Arg.Ctx ctx = new Arg.Ctx(sender, host, w.args);
        Set<String> out = new LinkedHashSet<>();
        if (w.next == tokens.length - 1) {
            for (Node c : node.children) {
                if (!visible(c) || !mayUse(sender, c)) continue;
                if (c.isParam()) out.addAll(c.param.suggest(ctx, prefix));
                else if (c.name.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) out.add(c.name);
            }
        }
        if (node.executable() && sender.has(node.permission())) {
            // the arguments the token being typed can be: the next one, and the optional ones after it up to a required one
            Cursor cursor = new Cursor(tokens, w.next);
            int k = 0;
            for (; k < node.args.size(); k++) {
                Arg<?> arg = node.args.get(k);
                if (cursor.position() >= tokens.length - 1) break;
                int mark = cursor.position();
                try {
                    Cursor probe = new Cursor(java.util.Arrays.copyOf(tokens, tokens.length - 1), mark);
                    ctx.args().put(arg.name, arg.parse(ctx, probe));
                    cursor.position(probe.position());
                } catch (CommandException e) {
                    cursor.position(mark);
                    if (!arg.optional) return List.copyOf(out); // a multi-token argument being typed, or a bad token
                }
            }
            if (cursor.position() == tokens.length - 1) {
                for (; k < node.args.size(); k++) {
                    Arg<?> arg = node.args.get(k);
                    out.addAll(arg.suggest(ctx, prefix));
                    if (!arg.optional) break;
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** Whether the sender may run the node or anything under it. */
    public boolean mayUse(Sender sender, Node node) {
        if (node.executable() && sender.has(node.permission())) return true;
        for (Node c : node.children) if (visible(c) && mayUse(sender, c)) return true;
        return false;
    }

    /** One line per child of a node the sender may use (the node itself first, when it runs). */
    public List<String> usageLines(Sender sender, Node node) {
        List<String> lines = new ArrayList<>();
        if (node.executable() && sender.has(node.permission())) lines.add(node.usage() + (node.help.isEmpty() ? "" : "  - " + node.help));
        for (Node c : node.children) {
            if (!visible(c) || !mayUse(sender, c)) continue;
            String usage = c.executable() ? c.usage() : c.path() + " ...";
            lines.add(usage + (c.help.isEmpty() ? "" : "  - " + c.help));
        }
        if (lines.isEmpty()) lines.add(node.usage());
        return lines;
    }

    /** {@code /typhon help [path…]}: the usage of the node a path names. */
    public List<String> help(Sender sender, String[] path) {
        if (path.length == 0) {
            List<String> lines = new ArrayList<>();
            for (Node r : roots.values()) lines.addAll(usageLines(sender, r));
            return lines;
        }
        String root = path[0].startsWith("/") ? path[0].substring(1) : path[0];
        Node r = rootOf(root);
        if (r == null) return List.of("There is no command " + root + ".");
        Walk w = walk(sender, r, java.util.Arrays.copyOfRange(path, 1, path.length), path.length - 1);
        return usageLines(sender, w.node);
    }

    /** Every node, depth first. */
    public List<Node> all() {
        List<Node> list = new ArrayList<>();
        for (Node r : roots.values()) collect(r, list);
        return list;
    }

    private static void collect(Node n, List<Node> list) {
        list.add(n);
        for (Node c : n.children) collect(c, list);
    }

    /** Every permission node with who has it by default and the help of the first command that sets it. */
    public Map<String, Permission> permissions() {
        Map<String, Permission> perms = new LinkedHashMap<>();
        for (Node n : all()) if (n.permission != null) perms.putIfAbsent(n.permission.node(), n.permission);
        return perms;
    }

    /** The whole tree: names, arguments, permissions and help, for remote clients. */
    public JsonObject schema() {
        JsonObject o = new JsonObject();
        JsonArray list = new JsonArray();
        for (Node r : roots.values()) list.add(schema(r));
        o.add("roots", list);
        JsonObject al = new JsonObject();
        aliases.forEach(al::addProperty);
        o.add("aliases", al);
        return o;
    }

    private JsonObject schema(Node n) {
        JsonObject o = new JsonObject();
        o.addProperty("name", n.name);
        o.addProperty("param", n.isParam());
        o.addProperty("path", n.path());
        o.addProperty("usage", n.usage());
        o.addProperty("help", n.help);
        o.addProperty("permission", n.permission().node());
        o.addProperty("everyone", n.permission().grant() == Permission.Grant.EVERYONE);
        o.addProperty("runs", n.executable());
        o.addProperty("simulated", visible(n));
        JsonArray args = new JsonArray();
        for (Arg<?> a : n.args) {
            JsonObject arg = new JsonObject();
            arg.addProperty("name", a.name);
            arg.addProperty("usage", a.usage());
            arg.addProperty("optional", a.optional);
            args.add(arg);
        }
        o.add("args", args);
        JsonArray children = new JsonArray();
        for (Node c : n.children) children.add(schema(c));
        o.add("children", children);
        return o;
    }

    /** A command line split into tokens the way the hosts do: on spaces, empty tokens dropped except a trailing one. */
    public static String[] tokens(String line, boolean keepTrailing) {
        String[] parts = line.trim().isEmpty() ? new String[0] : line.stripLeading().split(" +", -1);
        List<String> list = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) if (!parts[i].isEmpty() || keepTrailing && i == parts.length - 1) list.add(parts[i]);
        if (keepTrailing && line.endsWith(" ") && (list.isEmpty() || !list.get(list.size() - 1).isEmpty())) list.add("");
        return list.toArray(new String[0]);
    }
}
