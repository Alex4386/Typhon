package me.alex4386.typhon.remote.connect;

import java.util.Locale;

/** The error codes of the Connect protocol, by their names on the wire. */
public enum Code {
    CANCELED, UNKNOWN, INVALID_ARGUMENT, DEADLINE_EXCEEDED, NOT_FOUND, ALREADY_EXISTS, PERMISSION_DENIED,
    RESOURCE_EXHAUSTED, FAILED_PRECONDITION, ABORTED, OUT_OF_RANGE, UNIMPLEMENTED, INTERNAL, UNAVAILABLE,
    DATA_LOSS, UNAUTHENTICATED;

    /** {@code permission_denied}. */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }
}
