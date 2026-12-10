package me.alex4386.typhon.core.command;

/** A command that cannot run as given: the message is shown to the sender as it is. */
public final class CommandException extends Exception {
    public CommandException(String message) {
        super(message, null, false, false);
    }
}
