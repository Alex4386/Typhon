package me.alex4386.plugin.typhon;

import io.papermc.paper.datapack.Datapack;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

/**
 * Adds the plugin's built-in datapack ({@code typhon_datapack/} in the jar) when the server discovers its packs,
 * before it loads its registries: the ash-fog biomes, their tags and the respirator recipes (products plan P9).
 * The biomes are never placed in the world; they are sent to players by packet only.
 */
public final class TyphonBootstrap implements PluginBootstrap {
    @Override
    public void bootstrap(BootstrapContext context) {
        context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY.newHandler(event -> {
            URL pack = TyphonBootstrap.class.getResource("/typhon_datapack");
            if (pack == null) {
                context.getLogger().error("The built-in datapack is missing from the jar: no ash-fog biomes or respirator recipes");
                return;
            }
            try {
                URI uri = pack.toURI();
                event.registrar().discoverPack(uri, "builtin", c -> c.autoEnableOnServerStart(true).position(false, Datapack.Position.TOP));
            } catch (URISyntaxException | IOException e) {
                context.getLogger().error("Could not add the built-in datapack", e);
            }
        }));
    }
}
