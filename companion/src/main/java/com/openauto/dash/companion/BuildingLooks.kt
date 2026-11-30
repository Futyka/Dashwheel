package com.openauto.dash.companion

import android.content.Context
import android.content.SharedPreferences
import com.openauto.dash.roadwatch.Facades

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
