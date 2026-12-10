package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** What the command tree needs of a host: its worlds, its global settings and its {@link HostActions}. */
public interface CommandHost extends HostActions {
    /** "paper" or "fabric": shown by {@code /typhon}. */
    String hostName();

    String version();

    /** The runtimes of the loaded worlds. */
    Collection<WorldRuntime> runtimes();

    /** The runtime of a loaded world by its name, or null. */
    default WorldRuntime runtime(String world) {
        if (world == null) return null;
        for (WorldRuntime r : runtimes()) if (r.name().equals(world)) return r;
        return null;
    }

    /** The server-wide settings layer. */
    SettingsLayer globalSettings();

    /** Sets a server-wide setting and keeps it (the host's config file). */
    SetResult setGlobal(Setting setting, double value);

    /** Every volcano of every loaded world. */
    default List<WorldVolcano> volcanoes() {
        List<WorldVolcano> all = new ArrayList<>();
        for (WorldRuntime r : runtimes()) all.addAll(r.volcanoes());
        return all;
    }

    /** The volcano of that name in any loaded world, or null. */
    default WorldVolcano volcano(String name) {
        for (WorldRuntime r : runtimes()) {
            WorldVolcano v = r.volcano(name);
            if (v != null) return v;
        }
        return null;
    }
}
