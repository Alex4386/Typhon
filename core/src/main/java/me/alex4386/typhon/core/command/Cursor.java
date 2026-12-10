package me.alex4386.typhon.core.command;

/** The tokens of a command line and how far an argument parser has read them. */
public final class Cursor {
    private final String[] tokens;
    private int at;

    public Cursor(String[] tokens, int at) {
        this.tokens = tokens;
        this.at = at;
    }

    public boolean more() {
        return at < tokens.length;
    }

    public String peek() {
        return at < tokens.length ? tokens[at] : null;
    }

    public String peek(int ahead) {
        return at + ahead < tokens.length ? tokens[at + ahead] : null;
    }

    public String next() {
        return tokens[at++];
    }

    public int position() {
        return at;
    }

    public void position(int at) {
        this.at = at;
    }

    public int length() {
        return tokens.length;
    }

    /** Every token from here to the end, joined by spaces; the cursor ends at the end. */
    public String rest() {
        StringBuilder b = new StringBuilder();
        while (more()) {
            if (b.length() > 0) b.append(' ');
            b.append(next());
        }
        return b.toString();
    }
}
