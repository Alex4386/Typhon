package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.platform.HostWorld;

import java.util.Set;

/**
 * Infers a volcano's {@link TectonicSetting} from the terrain the world generator made around it.
 *
 * <p>The inputs are the generator's own climate parameters (the vanilla noise router, or what a
 * terrain mod puts there): continentalness, erosion and weirdness. Where a host cannot read them it
 * gives approximate values from biome tags ({@link Sample#ofBiomeTags}). The bands are vanilla's own
 * (OverworldBiomeBuilder): ocean below continentalness −0.19, far inland from 0.3; mountain terrain
 * at erosion below −0.375 (erosion levels 0 and 1); flat terrain from 0.45 (levels 5 and 6); valleys
 * where peaks-and-valleys is below −0.85.
 *
 * <p>The rule, from what each setting looks like on Earth:
 * <ul>
 * <li>Ocean on one side and land on the other is a plate margin. A margin with mountains is an
 * active, convergent margin: an arc (Andes, Cascades, Japan). A low margin is a passive one, a
 * former rift, so its volcanism is a rift's.</li>
 * <li>Land at the vent with only ocean around it is an isolated ocean island: a hotspot (Hawaii).</li>
 * <li>Only ocean is ordinary sea floor, made at a ridge.</li>
 * <li>On land: a valley with mountains beside it is a graben with its shoulders, a rift (East
 * Africa). A flat interior far from the sea is an old shield, a craton. Mountains far from any
 * margin are a swell over a plume, a hotspot (Yellowstone, Hoggar). Anything else on land is taken
 * as a rift: continental volcanism away from margins and plumes needs a stretched lithosphere.</li>
 * </ul>
 * The rule is a classification of terrain, not a model of plates (flagged).
 */
public final class TectonicClassifier {
    private TectonicClassifier() {}

    /** Vanilla's climate bands (OverworldBiomeBuilder, Minecraft 26.3). */
    static final double SHORE = -0.19, FAR_INLAND = 0.3, MOUNTAIN_EROSION = -0.375, FLAT_EROSION = 0.45, VALLEY_PV = -0.85;
    /**
     * How far around the vent the terrain is read (blocks): a quarter of the 2048-block wavelength of
     * vanilla's continentalness noise (first octave −9), so a margin within about one coast transition
     * is seen. A calibration to the generator, not to plates (flagged).
     */
    public static final int PROBE_RADIUS_BLOCKS = 512;
    /** Points on the probe circle. */
    static final int PROBE_POINTS = 8;

    /**
     * The generator's climate parameters at a column, each NaN where unknown.
     *
     * @param continentalness low is ocean, high is far inland
     * @param erosion low is mountainous, high is flat
     * @param weirdness what peaks-and-valleys is folded from
     */
    public record Sample(double continentalness, double erosion, double weirdness) {
        /** Vanilla's peaks-and-valleys: 1 − |3|w| − 2|, −1 in valleys and 1 on peaks; NaN if weirdness is unknown. */
        public double peaksAndValleys() {
            return 1 - Math.abs(3 * Math.abs(weirdness) - 2);
        }

        boolean ocean() {
            return continentalness < SHORE;
        }

        boolean land() {
            return continentalness >= SHORE;
        }

        boolean mountainous() {
            return erosion < MOUNTAIN_EROSION;
        }

        boolean flat() {
            return erosion >= FLAT_EROSION;
        }

        boolean valley() {
            return peaksAndValleys() < VALLEY_PV;
        }

        /**
         * Values in the middle of vanilla's bands for what a biome's tags say, for a host that cannot
         * read the generator's noise: deep ocean, ocean, beach, river (a valley), mountain and hill.
         * Other overworld biomes are inland with relief unknown. Null for a biome with none of the tags
         * that is not in the overworld.
         */
        public static Sample ofBiomeTags(Set<String> tags) {
            if (tags.contains("minecraft:is_deep_ocean")) return new Sample(-0.75, Double.NaN, Double.NaN);
            if (tags.contains("minecraft:is_ocean")) return new Sample(-0.32, Double.NaN, Double.NaN);
            if (tags.contains("minecraft:is_beach")) return new Sample(-0.15, Double.NaN, Double.NaN);
            if (tags.contains("minecraft:is_river")) return new Sample(0.15, Double.NaN, 0);
            if (tags.contains("minecraft:is_mountain")) return new Sample(0.15, -0.9, 0.66);
            if (tags.contains("minecraft:is_hill")) return new Sample(0.15, -0.3, Double.NaN);
            if (tags.contains("minecraft:is_overworld")) return new Sample(0.15, Double.NaN, Double.NaN);
            return null;
        }
    }

    /** Reads the generator at a column: what a host gives ({@link HostWorld#terrain}). */
    public interface Reader {
        Sample at(int x, int z);
    }

    /** The setting at a column of a world, or null if its host tells nothing of its terrain there. */
    public static TectonicSetting infer(HostWorld world, int x, int z) {
        return infer(world::terrain, x, z);
    }

    public static TectonicSetting infer(Reader reader, int x, int z) {
        Sample[] ring = new Sample[PROBE_POINTS];
        for (int i = 0; i < PROBE_POINTS; i++) {
            double a = 2 * Math.PI * i / PROBE_POINTS;
            ring[i] = reader.at(x + (int) Math.round(PROBE_RADIUS_BLOCKS * Math.cos(a)), z + (int) Math.round(PROBE_RADIUS_BLOCKS * Math.sin(a)));
        }
        return classify(reader.at(x, z), ring);
    }

    /** The rule above, on the sample at the vent and those around it; null where the vent's continentalness is unknown, or nothing but it is. */
    public static TectonicSetting classify(Sample vent, Sample[] ring) {
        if (vent == null || Double.isNaN(vent.continentalness)) return null;
        int ocean = 0, land = 0;
        boolean mountains = vent.mountainous(), relief = !Double.isNaN(vent.erosion) || !Double.isNaN(vent.weirdness), allFlat = vent.flat();
        for (Sample s : ring) {
            if (s == null) continue;
            if (s.ocean()) ocean++;
            if (s.land()) {
                land++;
                mountains |= s.mountainous();
                allFlat &= s.flat();
            }
            relief |= !Double.isNaN(s.erosion) || !Double.isNaN(s.weirdness);
        }
        if (vent.land() && land == 0 && ocean > 0) return TectonicSetting.HOTSPOT;
        if (vent.ocean() && land == 0) return TectonicSetting.OCEAN;
        if (ocean > 0 || vent.ocean()) return mountains ? TectonicSetting.ARC : TectonicSetting.RIFT;
        // land all around
        if (!relief) return null; // a world that says only "land" (a flat world) tells nothing of plates
        boolean flanksHigh = false;
        for (Sample s : ring) flanksHigh |= s != null && s.mountainous();
        if (vent.valley() && flanksHigh) return TectonicSetting.RIFT;
        if (vent.continentalness >= FAR_INLAND && allFlat) return TectonicSetting.CRATON;
        if (vent.mountainous()) return TectonicSetting.HOTSPOT;
        return TectonicSetting.RIFT;
    }

    /**
     * The setting a volcano's source melts in, by precedence: {@code deep.province} where it names one
     * (the volcano's own value over its world's, as settings inherit), else what was inferred from the
     * world at its site, else {@link TectonicSetting#FALLBACK}.
     */
    public static TectonicSetting resolve(double province, TectonicSetting inferred) {
        TectonicSetting set = TectonicSetting.ofChoice(province);
        if (set != null) return set;
        return inferred != null ? inferred : TectonicSetting.FALLBACK;
    }
}
