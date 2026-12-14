package de.oliver.fancysitula.api.utils;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE), unchanged unless noted.

public class AngelConverter {

    public static byte degreesToVanillaByte(float degrees) {
        return (byte) Math.floor(degrees * 256.0F / 360.0F);
    }

}
