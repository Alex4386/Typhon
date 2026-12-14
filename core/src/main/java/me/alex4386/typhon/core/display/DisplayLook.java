package me.alex4386.typhon.core.display;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;

/**
 * What a virtual display looks like: everything a host puts into its entity data. A change of any of
 * it is a data update for every player who sees the display; its motion ({@link DisplayMotion}) is not.
 *
 * <p>The transform is the vanilla display's: the model is moved by {@code translation}, then turned
 * by {@code rotation} (a unit quaternion, the left rotation), with {@code scale} applied first:
 * {@code p' = translation + rotation · (scale · p)}. A block display's model spans 0 to 1 on each
 * axis; {@link #block} centres it on the display's position.
 *
 * @param shape       block or item display
 * @param id          the vanilla block id (with or without properties) or item id
 * @param itemModel   an item model of the optional resource pack, or null: the item's own
 * @param brightness  the light the display is drawn with, 0 to 15, or −1: the light where it is
 * @param rangeBlocks how far away a player is shown it (blocks)
 */
public record DisplayLook(Shape shape, String id, String itemModel,
                          float tx, float ty, float tz, float sx, float sy, float sz,
                          float qx, float qy, float qz, float qw,
                          int brightness, float rangeBlocks) {
    public enum Shape { BLOCK, ITEM }

    public DisplayLook {
        if (shape == null || id == null) throw new IllegalArgumentException("shape and id are needed");
        if (brightness < -1 || brightness > 15) throw new IllegalArgumentException("brightness " + brightness);
        if (!(rangeBlocks > 0)) throw new IllegalArgumentException("range " + rangeBlocks);
    }

    /**
     * A block display of a palette kind, centred on its position: scaled by (sx, sy, sz) blocks, then
     * turned by the quaternion (qx, qy, qz, qw), which is normalised here.
     */
    public static DisplayLook block(BlockKind kind, Palette.SilicaClass silica, float sx, float sy, float sz,
                                    float qx, float qy, float qz, float qw, int brightness, float rangeBlocks) {
        return block(Palette.entry(kind, silica).vanillaId(), sx, sy, sz, qx, qy, qz, qw, brightness, rangeBlocks);
    }

    /** A block display of a vanilla block id, centred on its position. */
    public static DisplayLook block(String blockId, float sx, float sy, float sz,
                                    float qx, float qy, float qz, float qw, int brightness, float rangeBlocks) {
        double n = Math.sqrt((double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw);
        if (!(n > 0)) throw new IllegalArgumentException("rotation of zero length");
        float x = (float) (qx / n), y = (float) (qy / n), z = (float) (qz / n), w = (float) (qw / n);
        // the centre of the unit cube, scaled and turned, is where the translation must take it back from
        double[] c = rotate(x, y, z, w, 0.5 * sx, 0.5 * sy, 0.5 * sz);
        return new DisplayLook(Shape.BLOCK, blockId, null, (float) -c[0], (float) -c[1], (float) -c[2],
                sx, sy, sz, x, y, z, w, brightness, rangeBlocks);
    }

    /** An item display (its model is centred by the client already). */
    public static DisplayLook item(String itemId, String itemModel, float scale, int brightness, float rangeBlocks) {
        return new DisplayLook(Shape.ITEM, itemId, itemModel, 0, 0, 0, scale, scale, scale, 0, 0, 0, 1, brightness, rangeBlocks);
    }

    /** {@code q · v · q⁻¹} for a unit quaternion. */
    static double[] rotate(double qx, double qy, double qz, double qw, double vx, double vy, double vz) {
        // t = 2 q×v; v' = v + w t + q×t
        double tx = 2 * (qy * vz - qz * vy), ty = 2 * (qz * vx - qx * vz), tz = 2 * (qx * vy - qy * vx);
        return new double[] {vx + qw * tx + (qy * tz - qz * ty), vy + qw * ty + (qz * tx - qx * tz), vz + qw * tz + (qx * ty - qy * tx)};
    }
}
