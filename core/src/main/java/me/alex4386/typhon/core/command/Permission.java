package me.alex4386.typhon.core.command;

/**
 * One permission node per command path: {@code typhon.<path joined by dots>}, with the volcano and
 * vent arguments left out. A parent node grants its children, and {@code typhon.*} grants all.
 *
 * @param grant who has it without being given it: operators, or everyone
 */
public record Permission(String node, Grant grant) {
    public enum Grant { OPERATOR, EVERYONE }

    public static Permission op(String node) {
        return new Permission(node, Grant.OPERATOR);
    }

    public static Permission everyone(String node) {
        return new Permission(node, Grant.EVERYONE);
    }

    /** The nodes that grant this one, most specific first: itself, each parent, then {@code typhon.*}. */
    public java.util.List<String> grantedBy() {
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        String n = node;
        list.add(n);
        for (int dot = n.lastIndexOf('.'); dot > 0; dot = n.lastIndexOf('.')) {
            n = n.substring(0, dot);
            list.add(n);
        }
        list.add("typhon.*");
        return list;
    }
}
