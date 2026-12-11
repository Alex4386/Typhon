package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.plumbing.TectonicClassifier;
import org.bukkit.World;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads the world generator's climate noise on Paper, for the tectonic setting of a site. The Paper
 * API has no access to the noise router, so this is a small reflective adapter over the server's own
 * classes: Minecraft 26.x runs unobfuscated, so the names are the same as on Fabric
 * ({@code FabricWorld.terrain}). It reads whatever router the world really uses. A world whose
 * generator has none gives what the biome source's biome tags say. Null where neither can be read
 * (another server, a changed method): the site then has no inferred setting.
 */
final class TyphonTerrain {
    private TyphonTerrain() {}

    private static volatile boolean warned;

    static TectonicClassifier.Sample sample(World world, int x, int z) {
        try {
            Object level = call(world, "getHandle");
            Object chunks = call(level, "getChunkSource");
            Object random = call(chunks, "randomState");
            Object generator = call(chunks, "getGenerator");
            int y = world.getSeaLevel();
            if (has(generator, "generatorSettings")) {
                Object router = call(call(call(generator, "generatorSettings"), "value"), "noiseRouter");
                return new TectonicClassifier.Sample(density(random, call(router, "continents"), x, y, z),
                        density(random, call(router, "erosion"), x, y, z), density(random, call(router, "ridges"), x, y, z));
            }
            Object resolver = call(call(generator, "getBiomeSource"), "createUncachedResolver", random);
            Object biome = call(resolver, "getNoiseBiome", x >> 2, y >> 2, z >> 2);
            Set<String> tags = new HashSet<>();
            ((Stream<?>) call(biome, "tags")).forEach(t -> {
                try {
                    tags.add(call(t, "location").toString());
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            return TectonicClassifier.Sample.ofBiomeTags(tags);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!warned) {
                warned = true;
                TyphonHost.INSTANCE.log(System.Logger.Level.WARNING,
                        "the world generator's terrain could not be read (" + e + "); new volcanoes get no inferred tectonic setting");
            }
            return null;
        }
    }

    private static double density(Object random, Object function, int x, int y, int z) throws ReflectiveOperationException {
        return ((Number) call(random, "sampleBlockValueUncached", function, x, y, z)).doubleValue();
    }

    private static boolean has(Object target, String name) {
        return find(target.getClass(), name, 0) != null;
    }

    /** Calls a public method by name and argument count, through a public type that declares it (the object's class may not be public). */
    private static Object call(Object target, String name, Object... args) throws ReflectiveOperationException {
        Method m = find(target.getClass(), name, args.length);
        if (m == null) throw new NoSuchMethodException(target.getClass().getName() + "." + name);
        return m.invoke(target, args);
    }

    private static Method find(Class<?> type, String name, int params) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            Method m = declared(c, name, params);
            if (m != null) return m;
            for (Class<?> i : c.getInterfaces()) {
                m = find(i, name, params);
                if (m != null) return m;
            }
        }
        return null;
    }

    private static Method declared(Class<?> c, String name, int params) {
        if (!Modifier.isPublic(c.getModifiers())) return null;
        for (Method m : c.getDeclaredMethods())
            if (m.getName().equals(name) && m.getParameterCount() == params && Modifier.isPublic(m.getModifiers())) return m;
        return null;
    }
}
