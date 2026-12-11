package me.alex4386.typhon.remote.connect;

/** What a handler throws to end a call with a Connect error. Anything else ends it as {@code internal}. */
public final class ConnectException extends RuntimeException {
    private final Code code;

    public ConnectException(Code code, String message) {
        super(message, null, false, false);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
