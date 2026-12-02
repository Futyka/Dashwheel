package com.openauto.dash.companion

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.openauto.dash.roadwatch.Facades
import com.openauto.dash.roadwatch.WallPhoto
import java.io.File
import java.util.concurrent.Executors

/**
 * The look the 3D road gave each building it has driven past ([Facades]),
 * kept on the phone: chosen once from what the camera saw, the same on every
 * drive after.
 */
internal object BuildingLooks {
    private var prefs: SharedPreferences? = null
    private val known = HashMap<Long, Int>()
    private val chooser = Facades.Chooser()

    @Synchronized
    fun load(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("road_looks", Context.MODE_PRIVATE)
        for ((k, v) in p.all) known[k.toLongOrNull() ?: continue] = v as? Int ?: continue
        prefs = p
    }

    @Synchronized
    fun of(id: Long): Int = known[id] ?: 0

    /** The camera saw the colour [rgb] where building [id] stands. */
    @Synchronized
    fun saw(id: Long, rgb: Int) {
        val look = chooser.saw(id, rgb) ?: return
        known[id] = look
        prefs?.edit()?.putInt(id.toString(), look)?.apply()
    }
}

/**
 * The photos the camera took of buildings' walls ([WallPhoto]), kept on the
 * phone as small JPEGs: one wall a building, the widest it was ever seen;
 * a wider sight of it, on this drive or a later one, replaces it.
 */
internal object BuildingWalls {
    private var dir: File? = null
    /** By building: the wall it has a photo of, and how wide that wall was in the picture. */
    private var widths: SharedPreferences? = null
    private val wall = HashMap<Long, Int>()
    private val width = HashMap<Long, Float>()
    private val cache = LruCache<Long, Bitmap>(300)
    private val loading = HashSet<Long>()
    private val io = Executors.newSingleThreadExecutor()

    @Synchronized
    fun load(context: Context) {
        if (dir != null) return
        val d = File(context.applicationContext.filesDir, "road_walls").apply { mkdirs() }
        val p = context.applicationContext.getSharedPreferences("road_walls", Context.MODE_PRIVATE)
        widths = p
        for (name in d.list().orEmpty()) {
            val parts = name.removeSuffix(".jpg").split('_')
            val id = parts.getOrNull(0)?.toLongOrNull() ?: continue
            wall[id] = parts.getOrNull(1)?.toIntOrNull() ?: continue
            // One from before widths were kept: any new sight of it is taken as better.
            width[id] = p.getFloat(id.toString(), 0f)
        }
        dir = d
        io.execute { prune(d, p) }
    }

    /** Keeps the [MAX_PHOTOS] photos taken last: every wall ever passed was kept for ever, a few kB each. */
    private fun prune(d: File, p: SharedPreferences) {
        runCatching {
            val files = d.listFiles().orEmpty()
            if (files.size <= MAX_PHOTOS) return
            val edit = p.edit()
            for (f in files.sortedBy { it.lastModified() }.take(files.size - MAX_PHOTOS)) {
                val parts = f.name.removeSuffix(".jpg").split('_')
                val id = parts.getOrNull(0)?.toLongOrNull()
                synchronized(this) {
                    // Not one photographed again since the listing.
                    if (id != null && wall[id] == parts.getOrNull(1)?.toIntOrNull()) {
                        wall.remove(id); width.remove(id); cache.remove(id)
                        edit.remove(id.toString())
                    }
                }
                f.delete()
            }
            edit.apply()
        }
    }

    private const val MAX_PHOTOS = 3000

    @Synchronized
    fun wallOf(id: Long): Int = wall[id] ?: -1

    /** Whether a photo of building [id] this wide in the picture is worth taking: none yet, or one a fifth wider than the one held. */
    @Synchronized
    fun wanted(id: Long, wide: Float): Boolean = dir != null && wide > (width[id] ?: 0f) * 1.2f

    @Synchronized
    fun save(id: Long, of: Int, wide: Float, pixels: IntArray) {
        val d = dir ?: return
        val before = wall[id]
        val photo = Bitmap.createBitmap(pixels, WallPhoto.SIZE, WallPhoto.SIZE, Bitmap.Config.ARGB_8888)
        wall[id] = of
        width[id] = wide
        widths?.edit()?.putFloat(id.toString(), wide)?.apply()
        cache.put(id, photo)
        io.execute {
            runCatching {
                if (before != null && before != of) File(d, "${id}_$before.jpg").delete()
                File(d, "${id}_$of.jpg").outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            }
        }
    }

    /** The photo of building [id]'s wall, or null while it is read from the phone's storage (asked on the screen's thread: never waits). */
    @Synchronized
    fun bitmap(id: Long): Bitmap? {
        cache.get(id)?.let { return it }
        val d = dir ?: return null
        val of = wall[id] ?: return null
        if (loading.add(id)) io.execute {
            val read = runCatching { BitmapFactory.decodeFile(File(d, "${id}_$of.jpg").path) }.getOrNull()
            synchronized(this) {
                if (read != null) cache.put(id, read)
                loading.remove(id)
            }
        }
        return null
    }
}

/**
 * The lanes the 3D road learned each stretch of road to have ([com.openauto.dash.roadwatch.LaneLearner]), kept on the
 * phone: the next drive there starts with them. A stretch is a square of the map some 100 m across, by which of eight
 * ways the car heads through it (the other way has the same lanes on the other side).
 */
// shortcut: every stretch ever learned is kept (a few bytes each), upgrade to dropping the oldest when a tester's phone holds tens of thousands.
internal object RoadLanes {
    private var prefs: SharedPreferences? = null
    private val known = HashMap<String, Int>()

    @Synchronized
    fun load(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("road_lanes", Context.MODE_PRIVATE)
        for ((k, v) in p.all) known[k] = v as? Int ?: continue
        prefs = p
    }

    fun sector(bearingDeg: Float): Int = (((bearingDeg % 360 + 360) % 360 + 22.5f) / 45f).toInt() % 8

    fun key(lat: Double, lon: Double, bearingDeg: Float): String = "${Math.round(lat * 1000)}_${Math.round(lon * 1000)}_${sector(bearingDeg)}"

    /** The lanes left and right of the car's own on this stretch, when it was driven before. */
    @Synchronized
    fun of(key: String): Pair<Int, Int>? = known[key]?.let { it / 4 to it % 4 }

    @Synchronized
    fun learned(key: String, left: Int, right: Int) {
        val v = left * 4 + right
        // More lanes than known: kept at once. Fewer: only what the learner still holds after its long fade.
        // Nothing learned of a stretch not known is nothing to keep: a line was written for every 100 m driven.
        if ((known[key] ?: 0) == v) return
        known[key] = v
        prefs?.edit()?.putInt(key, v)?.apply()
    }
}
