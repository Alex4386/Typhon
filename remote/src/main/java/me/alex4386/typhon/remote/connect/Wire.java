package me.alex4386.typhon.remote.connect;

/** The data channel of one call, as {@link Call} sees it. */
public interface Wire {
    /** Sends a text message (M and S). */
    void text(String message);

    /** Sends a binary message (B). */
    void binary(byte[] message);

    /** The largest message the other side takes, in bytes. */
    int maxMessageSize();

    /** Closes the channel. */
    void close();
}
