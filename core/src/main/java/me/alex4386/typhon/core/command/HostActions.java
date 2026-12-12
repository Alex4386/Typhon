package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

/**
 * What only a host can do for a command: move players, give a tool, run the engines only one host
 * has (the Paper plugin's bombs, flows, caldera, landslide, builder and recovery), answer the web app
 * for remote access, and keep its own objects in step with a volcano's life. A verb a host does not
 * implement ({@link #supports} false) replies "not simulated on this host" and is left out of
 * completion. Everything else a command does is core code.
 */
public interface HostActions {
    /** Verbs that run on a host's own engines or objects. */
    enum Verb {
        /** {@code goto}: teleport a player to a vent or a summit. */
        TELEPORT,
        /** {@code cool}: freeze the lava of a vent (or of every vent with no vent given). */
        COOL,
        /** {@code erupt dome start|stop|explode}. */
        DOME,
        /** {@code erupt flow}: a pyroclastic flow. */
        FLOW,
        /** {@code erupt collapse start|status|cancel}: a caldera. */
        COLLAPSE,
        /** {@code erupt slide start|status|cancel}: a landslide or lateral blast. */
        SLIDE,
        /** {@code erupt quake}: a felt tremor at a vent. */
        QUAKE,
        /** {@code vent build}: the cone builder. */
        BUILD,
        /** {@code /typhon recover}: the recovery tool. */
        RECOVER_TOOL,
        /** {@code /volcano <v> recover}: recovery status, or one run at a position. */
        RECOVER,
        /** {@code /typhon web}: answer the web app's offer; list or revoke sessions. */
        WEB,
        /** {@code /typhon palette vanilla}: write the mod's own blocks of a world back as their vanilla stand-ins. */
        PALETTE,
        /** {@code /typhon debug map}: re-render a volcano on the web map. */
        MAP,
        /** {@code /typhon gaia ...}: the volcano placer. */
        GAIA,
        /** {@code /typhon inspect}: the inspect display. */
        INSPECT,
        /** Extra hazard lines for {@code /typhon near} from the host's own engines. */
        NEAR
    }

    /** Whether this host runs a verb. */
    default boolean supports(Verb verb) {
        return false;
    }

    /**
     * Runs a host verb. {@code args} holds what the command parsed ({@code volcano}, {@code vent},
     * {@code action}, positions, numbers) under the argument names of the tree.
     *
     * @return the reply; never called for a verb the host does not support
     */
    default Reply act(Verb verb, Sender sender, Args args) throws CommandException {
        return Reply.error("not simulated on this host");
    }

    /**
     * Creates a volcano. The default is the core's: a host with objects of its own around a volcano
     * makes them here.
     */
    default WorldVolcano createVolcano(WorldRuntime runtime, String name, int x, int y, int z) throws Exception {
        synchronized (runtime) {
            return runtime.create(name, x, y, z);
        }
    }

    /**
     * Deletes a volcano: its lava is frozen first, then it and its folder go.
     *
     * @return null when it is gone, else why it is kept for now (lava in chunks that are not loaded)
     */
    default String deleteVolcano(WorldVolcano volcano) throws Exception {
        WorldRuntime runtime = volcano.world;
        synchronized (runtime) {
            int waiting = 0;
            for (var field : volcano.lavaFields()) {
                field.freezeAll(runtime.world);
                var stats = field.stats();
                waiting += stats.cells() + stats.waitingCells();
            }
            if (waiting > 0) {
                volcano.enabled(false);
                return "Its lava is frozen; " + waiting + " columns of it are still to be written as rock (a budget's worth each tick,"
                        + " and only in loaded chunks). It is paused and kept until then: run the command again in a moment.";
            }
            // the next world save writes what the deletion changed; its folder goes at once (on the store's writer)
            runtime.delete(volcano);
        }
        return null;
    }

    /** Renames a volcano. */
    default void renameVolcano(WorldVolcano volcano, String name) throws Exception {
        synchronized (volcano.world) {
            volcano.world.rename(volcano, name);
        }
    }

    /** A vent was added to a volcano (by a user). */
    default void ventAdded(WorldVolcano volcano, String vent) {}

    /** A vent was removed from a volcano. */
    default void ventRemoved(WorldVolcano volcano, String vent) {}

    /** Another vent became the main one. */
    default void mainVentChanged(WorldVolcano volcano, String vent) {}

    /** A volcano's settings or nodes changed: a host with its own copy of something refreshes it, and saves. */
    default void changed(WorldVolcano volcano) {}

    /** The value of a node only this host keeps ({@link ConfigNode.Owner#HOST}), as text; null when this host has no such engine. */
    default String node(WorldVolcano volcano, String vent, ConfigNode node) {
        return null;
    }

    /**
     * Sets a node only this host keeps.
     *
     * @return null when set, else why not
     */
    default String setNode(WorldVolcano volcano, String vent, ConfigNode node, String value, Sender sender) {
        return "not simulated on this host";
    }

    /** Freezes a vent's lava before a re-scale (a host whose lava blocks are its own counts them as its rock). */
    default void beforeRescale(WorldVolcano volcano) {}

    /** What the host's own jobs (its block writes, its searches) have cost: {@code debug engines} shows it. */
    default java.util.List<me.alex4386.typhon.core.job.JobScheduler.Stats> hostJobs() {
        return java.util.List.of();
    }
}
