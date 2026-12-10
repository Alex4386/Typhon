package me.alex4386.typhon.core.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One node of the command tree: a literal word ({@code start}) or a parameter in the path
 * ({@code <v>}, {@code <vent>}), with its help, its permission, the trailing arguments it takes and
 * what runs it. A node without an executor is a group: run alone it prints the usage of its children.
 */
public final class Node {
    /** What a command does. */
    public interface Executor {
        Reply run(Sender sender, Args args) throws CommandException;
    }

    /** The literal word, or the parameter's name for a parameter node. */
    public final String name;
    /** Non-null for a parameter node: what reads the path token. */
    public final Arg<?> param;
    String help = "";
    Permission permission;
    final List<Arg<?>> args = new ArrayList<>();
    final List<Node> children = new ArrayList<>();
    Executor run;
    Node parent;
    /** A host verb this node needs; hidden where the host does not run it. */
    HostActions.Verb verb;

    private Node(String name, Arg<?> param) {
        this.name = name;
        this.param = param;
    }

    public static Node literal(String name) {
        return new Node(name, null);
    }

    public static Node param(Arg<?> param) {
        return new Node(param.name, param);
    }

    public Node help(String help) {
        this.help = help;
        return this;
    }

    public Node perm(Permission permission) {
        this.permission = permission;
        return this;
    }

    /** An operator-only permission node. */
    public Node perm(String node) {
        return perm(Permission.op(node));
    }

    public Node args(Arg<?>... args) {
        Collections.addAll(this.args, args);
        return this;
    }

    public Node run(Executor run) {
        this.run = run;
        return this;
    }

    /** Marks the node as one that needs a host verb. */
    public Node needs(HostActions.Verb verb) {
        this.verb = verb;
        return this;
    }

    public Node then(Node... children) {
        for (Node c : children) {
            c.parent = this;
            this.children.add(c);
        }
        return this;
    }

    public boolean isParam() {
        return param != null;
    }

    public boolean executable() {
        return run != null;
    }

    public String help() {
        return help;
    }

    public List<Arg<?>> args() {
        return Collections.unmodifiableList(args);
    }

    public List<Node> children() {
        return Collections.unmodifiableList(children);
    }

    public Node parent() {
        return parent;
    }

    public HostActions.Verb verb() {
        return verb;
    }

    /** The permission in force: this node's, else the nearest parent's. */
    public Permission permission() {
        for (Node n = this; n != null; n = n.parent) if (n.permission != null) return n.permission;
        return Permission.op("typhon");
    }

    /** Whether the node sets a permission of its own. */
    public boolean ownPermission() {
        return permission != null;
    }

    /** {@code start} or {@code <v>}. */
    public String word() {
        return isParam() ? "<" + name + ">" : name;
    }

    /** The path from the root: {@code /volcano <v> vent <vent> set}. */
    public String path() {
        List<String> words = new ArrayList<>();
        for (Node n = this; n != null; n = n.parent) words.add(0, n.word());
        return "/" + String.join(" ", words);
    }

    /** The path with the trailing arguments. */
    public String usage() {
        StringBuilder b = new StringBuilder(path());
        for (Arg<?> a : args) b.append(' ').append(a.usage());
        return b.toString();
    }

    /** The literal child of that word (any case), or null. */
    Node literalChild(String word) {
        for (Node c : children) if (!c.isParam() && c.name.equalsIgnoreCase(word)) return c;
        return null;
    }

    Node paramChild() {
        for (Node c : children) if (c.isParam()) return c;
        return null;
    }
}
