# Dashwheel Companion release keep rules. Compose, coroutines, zxing and
# kotlinx.serialization ship their own consumer rules.
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.**
# Road watch's detector (LiteRT): its Java side is called from native code.
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
# LocationListener: the empty provider/status overrides must survive R8, or
# Android 10 phones crash with AbstractMethodError (default methods only from
# Android 11; issue #156).
-keepclassmembers class * implements android.location.LocationListener { public <methods>; }

# MapLibre (Road watch's 3D map, RoadMap3D): its native bridge, and the GeoJSON, Turf and Gson classes
# left out of the build (as on the head unit) that only map features this app does not use refer to.
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**
-dontwarn com.google.gson.**
