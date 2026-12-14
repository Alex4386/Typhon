package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.products.Launcher;

import java.util.Arrays;
import java.util.List;

/**
 * Bombs thrown near a player (products plan P4): a launch record each, sent once. The mod flies each
 * one itself with the core's {@code BombFlight.path}, through the air of its vent, and draws it.
 *
 * @param airs     the air the launches fly through, one table per vent
 * @param launches the launches
 */
public record BombsState(List<Air> airs, List<Launch> launches) implements VisualMessage {
    public BombsState {
        airs = List.copyOf(airs);
        launches = List.copyOf(launches);
        if (airs.size() > 255) throw new IllegalArgumentException("more than 255 air tables");
        for (Launch l : launches) if (l.air() < 0 || l.air() >= airs.size()) throw new IllegalArgumentException("air " + l.air() + " of " + airs.size());
    }

    /** Height between two levels of an air table (m): the column model's own table spacing. */
    public static final double SPACING_M = me.alex4386.typhon.core.physics.Column.Air.SPACING_M;

    /**
     * The air over a vent: density and wind (x, z) at every {@link #SPACING_M} from the vent's top,
     * interleaved, and the vent's metres per block.
     */
    public record Air(float metresPerBlock, float[] levels) {
        public Air {
            if (levels.length < 3 || levels.length % 3 != 0 || levels.length / 3 > 255) throw new IllegalArgumentException("air levels");
        }

        public int count() {
            return levels.length / 3;
        }

        /** As the launcher reads it: linear between levels, held above the top one. */
        public Launcher.Air launcher() {
            int n = count();
            return (h, out) -> {
                double f = Math.clamp(h / SPACING_M, 0, n - 1);
                int i = Math.min(n - 2, (int) f);
                if (n == 1) i = 0;
                int j = Math.min(n - 1, i + 1);
                double w = f - i;
                out[0] = 288.15;
                out[1] = 101325;
                out[2] = levels[3 * i] + w * (levels[3 * j] - levels[3 * i]);
                out[3] = levels[3 * i + 1] + w * (levels[3 * j + 1] - levels[3 * i + 1]);
                out[4] = levels[3 * i + 2] + w * (levels[3 * j + 2] - levels[3 * i + 2]);
            };
        }

        /** A table of {@code n} levels taken from the launcher's air. */
        public static Air of(double metresPerBlock, Launcher.Air air, int n) {
            float[] levels = new float[3 * Math.clamp(n, 1, 255)];
            double[] a = new double[5];
            for (int i = 0; i < levels.length / 3; i++) {
                air.at(i * SPACING_M, a);
                levels[3 * i] = (float) a[2];
                levels[3 * i + 1] = (float) a[3];
                levels[3 * i + 2] = (float) a[4];
            }
            return new Air((float) metresPerBlock, levels);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Air a && Float.compare(metresPerBlock, a.metresPerBlock) == 0 && Arrays.equals(levels, a.levels);
        }

        @Override
        public int hashCode() {
            return 31 * Float.hashCode(metresPerBlock) + Arrays.hashCode(levels);
        }

        @Override
        public String toString() {
            return "Air[" + metresPerBlock + " m/block, " + count() + " levels]";
        }
    }

    /**
     * One bomb's launch.
     *
     * @param x,y,z          the block column it leaves from and the top of the vent there (it starts at the column's centre)
     * @param ageTicks       display ticks it has flown when the record was made
     * @param diameterM,densityKgPerM3,drag the clast; {@code speedMPerS}, {@code polarRad} (from the vertical), {@code azimuthRad} (towards (cos, sin) in x, z) its launch
     * @param reducedDragM   Eject!'s reduced-drag reach around the vent
     * @param landYM         height of where it lands over the launch point (m): the client's ground
     * @param temperatureC   at launch; {@code glowSeconds}: physical seconds it glows (surface over the Draper point)
     * @param sizeBlocks     how big it is drawn
     * @param secondsPerTick physical seconds one display tick stands for
     * @param silicaClass    ordinal of {@code Palette.SilicaClass}: which rock it shows cold
     * @param air            index into {@link #airs}
     */
    public record Launch(int x, int y, int z, int ageTicks, float diameterM, float densityKgPerM3, float drag, float speedMPerS,
                         float polarRad, float azimuthRad, float reducedDragM, float landYM, float temperatureC, float glowSeconds,
                         float sizeBlocks, float secondsPerTick, int silicaClass, int air) {
        public Launch {
            if (ageTicks < 0 || ageTicks > 0xFFFF) throw new IllegalArgumentException("age " + ageTicks);
            if (silicaClass < 0 || silicaClass > 255) throw new IllegalArgumentException("silica class " + silicaClass);
        }

        /** The same launch with another air table. */
        public Launch withAir(int air) {
            return new Launch(x, y, z, ageTicks, diameterM, densityKgPerM3, drag, speedMPerS, polarRad, azimuthRad, reducedDragM, landYM,
                    temperatureC, glowSeconds, sizeBlocks, secondsPerTick, silicaClass, air);
        }

        /** The ground the client flies it over: flat at the landing height. */
        public Launcher.Ground ground() {
            double y = landYM;
            return (gx, gz) -> y;
        }
    }
}
