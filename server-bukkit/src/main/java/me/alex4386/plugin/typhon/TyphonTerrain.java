package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.platform.HostWorld;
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

    /** How a world's generator is asked for a column's base height; {@link #NO_HEIGHT} where it cannot be. */
    private record Height(Object generator, Method base, Object type, Object level, Object random) {}

    private static final Height NO_HEIGHT = new Height(null, null, null, null, null);
    private static final java.util.Map<java.util.UUID, Height> HEIGHTS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The generator's ocean floor at a column, from the seed ({@code ChunkGenerator.getBaseHeight} with
     * {@code OCEAN_FLOOR_WG}, as on Fabric): nothing is loaded or generated. {@link HostWorld#UNKNOWN}
     * where it gives the bottom of the world or cannot be read.
     */
    static int height(World world, int x, int z) {
        Height h = HEIGHTS.computeIfAbsent(world.getUID(), id -> resolveHeight(world));
        if (h == NO_HEIGHT) return HostWorld.UNKNOWN;
        try {
            int y = ((Number) h.base.invoke(h.generator, x, z, h.type, h.level, h.random)).intValue();
            return y <= world.getMinHeight() ? HostWorld.UNKNOWN : y - 1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            HEIGHTS.put(world.getUID(), NO_HEIGHT);
            warnHeight(e);
            return HostWorld.UNKNOWN;
        }
    }

    /** Drops what was kept of a world's generator: the world unloaded, or the plugin stops. Null: every world. */
    static void forget(java.util.UUID world) {
        if (world == null) HEIGHTS.clear();
        else HEIGHTS.remove(world);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Height resolveHeight(World world) {
        try {
            Object level = call(world, "getHandle");
            Object chunks = call(level, "getChunkSource");
            Object generator = call(chunks, "getGenerator");
            Method base = find(generator.getClass(), "getBaseHeight", 5);
            if (base == null) throw new NoSuchMethodException(generator.getClass().getName() + ".getBaseHeight");
            Class types = Class.forName("net.minecraft.world.level.levelgen.Heightmap$Types", false, generator.getClass().getClassLoader());
            return new Height(generator, base, Enum.valueOf(types, "OCEAN_FLOOR_WG"), level, call(chunks, "randomState"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            warnHeight(e);
            return NO_HEIGHT;
        }
    }

    private static volatile boolean heightWarned;

    private static void warnHeight(Exception e) {
        if (heightWarned) return;
        heightWarned = true;
        TyphonHost.INSTANCE.log(System.Logger.Level.WARNING,
                "the world generator's heights could not be read (" + e + "); the terrain model uses the surface model's estimate where nobody looked");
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
