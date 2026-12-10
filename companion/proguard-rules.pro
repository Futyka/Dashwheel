# Dashwheel Companion release keep rules. Compose, coroutines, zxing and
# kotlinx.serialization ship their own consumer rules.
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.**
# Road watch's detector (LiteRT): its Java side is called from native code.
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
# Qualcomm's NPU delegate: its native code reads its options' fields and enums by name.
-keep class com.qualcomm.qti.** { *; }
-dontwarn com.qualcomm.qti.**
# LocationListener: the empty provider/status overrides must survive R8, or
# Android 10 phones crash with AbstractMethodError (default methods only from
# Android 11; issue #156).
-keepclassmembers class * implements android.location.LocationListener { public <methods>; }

# MapLibre (Road watch's 3D map, RoadMap3D): its native library finds its own, GeoJSON's and Gson's classes
# by name when it loads, so none of them may be renamed or removed.
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**
-keep class com.google.gson.** { *; }
