package com.openauto.dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The driver's own photo behind the dashboard (Settings, Look). The picked
 * picture is copied into the app's folder, just big enough to fill the screen
 * uncropped ([fitScale]): a gallery link can stop working after a restart, and
 * a camera photo at full size is tens of megabytes of memory.
 */
internal object Wallpaper {
    private const val FILE = "wallpaper.jpg"

    private val _image = MutableStateFlow<ImageBitmap?>(null)
    val image: StateFlow<ImageBitmap?> = _image

    private fun file(context: Context) = File(context.filesDir, FILE)

    /** Read at start; off the main thread, a 1920 px photo takes a while to decode. */
    fun load(context: Context) {
        val f = file(context)
        if (f.exists()) _image.value = BitmapFactory.decodeFile(f.path)?.asImageBitmap()
    }

    /** Decoded (turned upright, made small enough) and kept. Call off the main thread. */
    fun set(context: Context, uri: Uri): Result<Unit> = runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val screen = context.resources.displayMetrics
            val scale = fitScale(info.size.width, info.size.height, max(screen.widthPixels, screen.heightPixels), min(screen.widthPixels, screen.heightPixels))
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).roundToInt(), (info.size.height * scale).roundToInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // Written beside, then renamed: a failed write leaves the old wallpaper whole.
        val next = File(context.filesDir, "$FILE.new")
        next.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "could not write it" } }
        check(next.renameTo(file(context))) { "could not keep it" }
        _image.value = bitmap.asImageBitmap()
    }

    fun clear(context: Context) {
        file(context).delete()
        _image.value = null
    }
}

/** Looks that draw their own picture under everything (the live map, Liquid's glass) keep it. */
internal fun wallpaperShown(skin: DashSkin) = skin != DashSkin.CANVAS && skin != DashSkin.LIQUID

/**
 * The page background when a wallpaper is set: the photo filling the screen
 * (cropped, never stretched), under a veil of the look's own page colour so
 * the gauges and text keep their contrast, day and night. Null without one.
 */
@Composable
internal fun wallpaperBackground(): Modifier? {
    val image by Wallpaper.image.collectAsState()
    val photo = image?.takeIf { wallpaperShown(DashColors.Skin) } ?: return null
    // Light: a heavier veil left the photo dull and grey (testers, 2026-12-05); the cards keep their own backgrounds.
    val veil = DashColors.BackgroundStops.first().copy(alpha = 0.3f)
    return remember(photo, veil) {
        Modifier.drawWithCache {
            val (srcOffset, srcSize) = coverCrop(photo.width, photo.height, size.width, size.height)
            val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
            onDrawBehind {
                drawImage(photo, srcOffset, srcSize, dstSize = dst)
                drawRect(veil)
            }
        }
    }
}

/**
 * How much a [w] x [h] photo is shrunk to still cover a landscape [screenW] x [screenH] screen at one photo pixel a
 * screen pixel, whichever way the photo was taken: never more than 1, a small photo is kept as it is.
 */
internal fun fitScale(w: Int, h: Int, screenW: Int, screenH: Int): Float =
    max(screenW.toFloat() / w, screenH.toFloat() / h).coerceAtMost(1f)

/** The part of a [w] x [h] picture that fills a [boxW] x [boxH] box, cut equally from both sides. */
internal fun coverCrop(w: Int, h: Int, boxW: Float, boxH: Float): Pair<IntOffset, IntSize> {
    if (boxW <= 0f || boxH <= 0f) return IntOffset.Zero to IntSize(w, h)
    val scale = max(boxW / w, boxH / h)
    val cw = (boxW / scale).roundToInt().coerceIn(1, w)
    val ch = (boxH / scale).roundToInt().coerceIn(1, h)
    return IntOffset((w - cw) / 2, (h - ch) / 2) to IntSize(cw, ch)
}

/** Settings, Look: choose a photo for the wallpaper, or take it away. */
@Composable
internal fun WallpaperSetting() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val image by Wallpaper.image.collectAsState()
    val failed = stringResource(R.string.wallpaper_failed)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) { Wallpaper.set(context, uri) }
            if (result.isFailure) Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
        }
    }
    SettingsSection(stringResource(R.string.wallpaper_title))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PillButton(stringResource(R.string.wallpaper_choose), Icons.Filled.Image) {
            try {
                open.launch(arrayOf("image/*"))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(context, R.string.wallpaper_no_picker, Toast.LENGTH_LONG).show()
            }
        }
        if (image != null) PillButton(stringResource(R.string.wallpaper_remove), Icons.Filled.Delete) { Wallpaper.clear(context) }
    }
    SwitchHint(stringResource(R.string.wallpaper_detail))
}
