package me.alex4386.typhon.core.atmos;

/**
 * Another mod's or plugin's atmosphere: a weather or climate mod drives Typhon's wind, rain and
 * pressure through it. {@link Atmosphere} fills a {@link Atmosphere.Sample} with its own profile and
 * then hands it here; the input overwrites the fields it knows and leaves the rest, which keep
 * Typhon's values.
 *
 * <p>Called on whatever thread samples the atmosphere, worker threads included, and often (once per
 * position a product looks at). An input must be thread-safe, cheap, and must not touch the world.
 */
@FunctionalInterface
public interface AtmosphereInput {
    /**
     * Overwrites the fields of {@code sample} this input has values for. The position fields
     * ({@link Atmosphere.Sample#x}, {@code z}, {@code heightM}, {@code timeS}) say where and when; the
     * others hold Typhon's own values on entry.
     */
    void apply(Atmosphere.Sample sample);

    /**
     * What a mod or plugin registers (Paper: a Bukkit service of this type; Fabric: the
     * {@code "typhon:atmosphere"} entrypoint): the input of each world.
     */
    @FunctionalInterface
    interface Provider {
        /** The input of the world of that name (as Typhon's settings call it), or null to leave it to Typhon. */
        AtmosphereInput input(String world);
    }
}
