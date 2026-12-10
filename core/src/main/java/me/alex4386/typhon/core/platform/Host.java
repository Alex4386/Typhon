package me.alex4386.typhon.core.platform;

import java.nio.file.Path;

/**
 * What the simulation needs from whatever runs it: a Paper server, or a Fabric integrated/dedicated server.
 * Expected to grow: sending visual state to players, chunk loading around an active vent.
 */
public interface Host {
    /** The world of that name, or null if it is not loaded. */
    HostWorld world(String name);

    /** Runs {@code task} every {@code periodTicks} server ticks on the host's world thread. Run the result to cancel. */
    Runnable repeat(Runnable task, long periodTicks);

    /**
     * The file the server-wide setting overrides are kept in (the global layer of
     * {@code core.settings}); everything else is kept with each world, in its {@code typhon} folder.
     */
    Path globalSettingsFile();

    void log(System.Logger.Level level, String message);
}
