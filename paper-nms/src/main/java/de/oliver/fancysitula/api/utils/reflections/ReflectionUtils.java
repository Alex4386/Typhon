package de.oliver.fancysitula.api.utils.reflections;

// Vendored from FancySitula (MIT, see paper-nms/FANCYSITULA-LICENSE). Typhon: only the static field
// read is kept (the entity data accessors); the Unsafe helpers, unused here, are cut.

import java.lang.reflect.Field;

public class ReflectionUtils {

    @SuppressWarnings("unchecked")
    public static <T> T getStaticField(Class<?> clazz, String fieldName) throws NoSuchFieldException, IllegalAccessException {
        Field field = clazz.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (T) field.get(null);
    }
}
