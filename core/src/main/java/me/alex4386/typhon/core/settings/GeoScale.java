package me.alex4386.typhon.core.settings;

/**
 * The pinned geometry of one volcano: where real metres meet blocks. Immutable. Time is not here,
 * it is LIVE (see {@link Clock}).
 *
 * <p>Surface engines (lava, later ash and flows) use the horizontal length in every direction, so a
 * flow sees the slopes the blocks show. The underground length applies only to depth below the
 * datum and is used by subsurface engines.
 *
 * @param horizontalMetresPerBlock real metres one block edge stands for, horizontally and vertically
 *     at and above the datum
 * @param undergroundMetresPerBlock real metres one block of depth stands for below the datum
 * @param datumY the Y where the vertical scale changes (sea level by default)
 * @param volumeScale real m³ per m³ of block space (1 = physical)
 */
public record GeoScale(double horizontalMetresPerBlock, double undergroundMetresPerBlock, int datumY,
                       double volumeScale) {
    public GeoScale {
        if (!(horizontalMetresPerBlock > 0 && undergroundMetresPerBlock > 0 && volumeScale > 0)
                || Double.isInfinite(horizontalMetresPerBlock) || Double.isInfinite(undergroundMetresPerBlock)
                || Double.isInfinite(volumeScale))
            throw new IllegalArgumentException("scale factors must be positive and finite");
    }

    /**
     * The geometry of a volcano layer: its pins, or what it inherits where nothing is pinned yet.
     *
     * @throws UnresolvedSettingException when a length or the datum has no value in this world
     */
    public static GeoScale resolve(SettingsLayer volcano) {
        return new GeoScale(volcano.get(Settings.SCALE_HORIZONTAL), volcano.get(Settings.SCALE_UNDERGROUND),
                (int) volcano.get(Settings.SCALE_DATUM_Y), volcano.get(Settings.SCALE_VOLUME));
    }

    /** The surface length: horizontal, and vertical at and above the datum. */
    public double metresPerBlock() {
        return horizontalMetresPerBlock;
    }

    /** Real volume one placed block stands for. */
    public double cubicMetresPerBlock() {
        return horizontalMetresPerBlock * horizontalMetresPerBlock * horizontalMetresPerBlock * volumeScale;
    }

    /** Erupted m³ per metre of lava standing in one column. */
    public double columnAreaM2() {
        return horizontalMetresPerBlock * horizontalMetresPerBlock * volumeScale;
    }

    /** Real elevation of block height {@code y} over the datum; negative (a depth) below it. */
    public double elevationM(double y) {
        double d = y - datumY;
        return d * (d >= 0 ? horizontalMetresPerBlock : undergroundMetresPerBlock);
    }

    /** Inverse of {@link #elevationM}. */
    public double yAtElevation(double metres) {
        return datumY + metres / (metres >= 0 ? horizontalMetresPerBlock : undergroundMetresPerBlock);
    }

    /** Real depth of {@code y} under a surface at {@code surfaceY}; negative if y is above it. */
    public double depthM(int surfaceY, int y) {
        return elevationM(surfaceY) - elevationM(y);
    }

    public double metresToBlocks(double metres) { return metres / horizontalMetresPerBlock; }
    public double blocksToMetres(double blocks) { return blocks * horizontalMetresPerBlock; }
    public double cubicMetresToBlocks(double cubicMetres) { return cubicMetres / cubicMetresPerBlock(); }
    public double blocksToCubicMetres(double blocks) { return blocks * cubicMetresPerBlock(); }
}
