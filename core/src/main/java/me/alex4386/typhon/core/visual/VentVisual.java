package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.physics.EruptionClassifier;

import java.util.List;

/**
 * One vent. Lengths are blocks, temperatures °C; a temperature of NaN means the server does not know it.
 * Everything in the lists is positioned relative to ({@link #x}, {@link #y}, {@link #z}).
 *
 * @param x,y,z top of the vent in world coordinates: where plume and fountain start
 * @param craterRadius radius of the vent opening
 * @param style what the eruption looks like so far, or null if unknown or nothing has erupted
 * @param plume the eruption column, or null if there is none
 * @param fountain the lava fountain or jet, or null if there is none
 */
public record VentVisual(String name, double x, double y, double z, float craterRadius, boolean erupting,
        EruptionClassifier.Style style, UnrestVisual unrest, Plume plume, Fountain fountain,
        List<PdcFront> pdcs, List<LavaCell> lava) {

    public VentVisual {
        pdcs = List.copyOf(pdcs);
        lava = List.copyOf(lava);
    }

    /** What an observatory would show: {@code alertLevel} 0 (background) to 3 (eruption imminent). */
    public record UnrestVisual(int alertLevel, float quakesPerDay, float upliftM, float gasFluxKgPerS) {}

    /**
     * The eruption column as the column model solved it ({@code physics.Column}): a client draws its own
     * cloud from it. Lengths are blocks from the vent's top.
     *
     * @param height top H_t (where it all collapses: the fountain's top)
     * @param neutralHeight H_b, where the umbrella spreads; 0 where nothing stays buoyant
     * @param baseRadius the jet's radius at the vent
     * @param massRateKgPerS ash the buoyant column carries
     * @param collapseShare of what goes up, the share that collapses into density currents
     * @param temperatureC of the mixture at the vent
     * @param umbrellaRadius,umbrellaThickness the umbrella cloud now
     * @param windX,windZ the wind at H_b that carries the umbrella (blocks per physical second)
     * @param steamShare of the column's gas, the share that is external water (steam-white versus ash-grey)
     * @param extinctionM2PerKg visible-light extinction per kg of the ash (m²/kg; {@code Column.Result.extinctionM2PerKg})
     * @param metresPerBlock the volcano's horizontal scale, to turn the extinction per metre into one per block
     * @param centreline the axis from the vent to the top, bent by the wind
     */
    public record Plume(float height, float neutralHeight, float baseRadius, float massRateKgPerS, float collapseShare, float temperatureC,
                        float umbrellaRadius, float umbrellaThickness, float windX, float windZ, float steamShare,
                        float extinctionM2PerKg, float metresPerBlock, List<PlumePoint> centreline) {
        public Plume {
            centreline = List.copyOf(centreline);
            if (centreline.size() > 255) throw new IllegalArgumentException("more than 255 centreline points");
        }
    }

    /**
     * A point of a column's axis and its radius there, in blocks from the vent's top, and the ash
     * concentration of the top-hat plume there (kg/m³, physical).
     */
    public record PlumePoint(float dx, float dy, float dz, float radius, float ashKgPerM3) {}

    /**
     * The lava fountain or jet. A pipe's rises from the vent; a fissure's is a curtain of fire, one piece
     * per segment of the fissure that carries flow, each as high as the fountain.
     *
     * @param height in blocks from the vent's top
     * @param segments a fissure's segments, none for a pipe; at most 255
     */
    public record Fountain(float height, float massRateKgPerS, float temperatureC, List<CurtainSegment> segments) {
        public Fountain {
            segments = List.copyOf(segments);
            if (segments.size() > 255) throw new IllegalArgumentException("more than 255 fountain segments");
        }

        /** A pipe's fountain. */
        public Fountain(float height, float massRateKgPerS, float temperatureC) {
            this(height, massRateKgPerS, temperatureC, List.of());
        }
    }

    /**
     * One segment of a fissure's curtain of fire.
     *
     * @param dx,dz its middle, in blocks from the vent
     * @param share of the fissure's flow it carries
     * @param halfLength half its length along the strike (blocks)
     * @param strike direction of the strike: along (cos, sin) in (x, z) (radians)
     */
    public record CurtainSegment(float dx, float dz, float share, float halfLength, float strike) {}

    /** The head of a pyroclastic density current. */
    public record PdcFront(float dx, float dy, float dz, float radius, float temperatureC) {}

    /**
     * One column of the lava field. The values are snapped to what the wire carries (9 bytes a cell).
     *
     * @param dx,dy,dz block offset of the cell's floor from the vent, each within ±32767
     * @param thickness lava standing in the cell, 0..15.9375 in sixteenths
     * @param temperatureC of the flow interior, 0..2040 in steps of 8
     * @param crust share of the surface that has crusted over, 0..1 in 255ths
     */
    public record LavaCell(int dx, int dy, int dz, float thickness, float temperatureC, float crust) {
        public LavaCell {
            if ((short) dx != dx || (short) dy != dy || (short) dz != dz)
                throw new IllegalArgumentException("lava cell too far from its vent");
            thickness = Math.clamp(Math.round(thickness * 16), 0, 255) / 16f;
            temperatureC = Math.clamp(Math.round(temperatureC / 8), 0, 255) * 8f;
            crust = Math.clamp(Math.round(crust * 255), 0, 255) / 255f;
        }
    }
}
