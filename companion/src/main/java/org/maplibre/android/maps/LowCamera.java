package org.maplibre.android.maps;

import org.maplibre.android.geometry.LatLng;

import java.lang.reflect.Field;

/**
 * MapLibre's camera tilted further than its Java side lets it (60°): its native map takes more since 13.x, so Road
 * watch's 3D map can look from just behind and above the car, as the drawn 3D road does. Here, in MapLibre's package,
 * for its package-private native map; found by its type, as a shrunk build renames the field.
 */
public final class LowCamera {
    private static Field field;

    private LowCamera() {
    }

    private static NativeMap nativeOf(MapLibreMap map) throws IllegalAccessException {
        if (field == null) {
            for (Field f : MapLibreMap.class.getDeclaredFields()) {
                if (NativeMap.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    field = f;
                    break;
                }
            }
        }
        return field == null ? null : (NativeMap) field.get(map);
    }

    /** Lets [map] tilt as far as [maxDeg]; false where it cannot (an older MapLibre, or its insides changed). */
    public static boolean allow(MapLibreMap map, double maxDeg) {
        try {
            NativeMap n = nativeOf(map);
            if (n == null) return false;
            n.setMaxPitch(maxDeg);
            return n.getMaxPitch() >= maxDeg - 0.01;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The camera at once, as [MapLibreMap.moveCamera] would put it but for its clamped tilt; [padding]: left, top, right, bottom. */
    public static void jump(MapLibreMap map, LatLng target, double zoom, double tiltDeg, double bearing, double[] padding) {
        try {
            NativeMap n = nativeOf(map);
            if (n != null) n.jumpTo(target, zoom, tiltDeg, bearing, padding);
        } catch (Throwable ignored) {
        }
    }
}
