package com.openauto.dash

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.openauto.dash.roadwatch.RoadLook
import com.openauto.dash.roadwatch.RoadPainter
import com.openauto.dash.roadwatch.RoadShape
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The Drawn road tile (issue 179, experimental, offered while Experimental
 * features are on): the road ahead as the phone's Road watch draws its 3D road, from what its camera sees and the map under it, sent
 * over the link ([RoadWatch.sketch]) and painted here with the same
 * [RoadPainter]. The day look on a light theme, the night look on a dark one.
 * The painting itself is the Companion's DrawnScene.kt over again: the two
 * apps share no Compose code.
 */
/** The tile is drawn again this often while the phone's drawing comes, milliseconds. */
private const val FRAME_MS = 33L

@Composable
internal fun DrawnRoadTile(modifier: Modifier = Modifier) {
    val sketch by RoadWatch.sketch.collectAsState()
    // The car's own warning, decided with its own speed and indicators, over the phone's.
    val warning by RoadWatch.warning.collectAsState()
    val look = if (DashColors.Light) RoadLook.DAY else RoadLook.NIGHT
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    Card(modifier = modifier) {
        val picture = sketch
        if (picture == null) {
            Column(
                Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Filled.Traffic, contentDescription = null, tint = DashColors.Muted, modifier = Modifier.size(32.dp))
                Text(stringResource(R.string.widgets_drawn_idle), color = DashColors.TextSecondary, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
            return@Card
        }
        // Drawn at the screen's pace, about 30 a second, each vehicle moved on between the phone's drawings: as they came,
        // the road moved in steps.
        var tick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                tick = withFrameMillis { it }
                delay(FRAME_MS)
            }
        }
        Box(Modifier.fillMaxSize().clipToBounds()) {
            val path = remember { Path() }
            Canvas(Modifier.fillMaxSize()) {
                // (The frame's time is the monotonic clock's, as SystemClock.uptimeMillis, which the drawings are timed by.)
                val moved = synchronized(RoadWatch.motion) { RoadWatch.motion.at(tick) } ?: picture
                val lead = moved.things.firstOrNull { it.lead }
                val shown = moved.copy(warning = warning, leadLabel = lead?.let { "${it.z.roundToInt()} m" })
                for (s in RoadPainter.paint(shown, size.width, size.height, look)) when (s) {
                    is RoadShape.Poly -> {
                        // One path for every polygon of every repaint, its top and bottom found on the way.
                        val p = s.points
                        var top = p[1]
                        var bottom = p[1]
                        path.rewind()
                        path.moveTo(p[0], p[1])
                        for (i in 2 until p.size step 2) {
                            path.lineTo(p[i], p[i + 1])
                            if (p[i + 1] < top) top = p[i + 1]
                            if (p[i + 1] > bottom) bottom = p[i + 1]
                        }
                        path.close()
                        if (s.argb == s.argbBelow) drawPath(path, Color(s.argb))
                        else drawPath(path, Brush.verticalGradient(listOf(Color(s.argb), Color(s.argbBelow)), top, bottom))
                    }
                    is RoadShape.Disc -> {
                        if (s.argb != 0) drawCircle(Color(s.argb), s.r, Offset(s.x, s.y))
                        if (s.ringWidth > 0f) drawCircle(Color(s.ringArgb), s.r, Offset(s.x, s.y), style = Stroke(s.ringWidth))
                    }
                    // The walls' photos are the phone's: none comes here.
                    is RoadShape.Photo -> Unit
                    // The tile draws the car: it asks for no picture of it.
                    is RoadShape.Car -> Unit
                    is RoadShape.Label -> {
                        val text = measurer.measure(s.text, style)
                        val padX = 12.dp.toPx()
                        val padY = 5.dp.toPx()
                        val plate = Size(text.size.width + 2 * padX, text.size.height + 2 * padY)
                        val at = Offset(s.x - plate.width / 2, s.y - plate.height)
                        drawRoundRect(Color(s.argb), at, plate, CornerRadius(plate.height / 2))
                        drawText(text, Color(s.textArgb), Offset(at.x + padX, at.y + padY))
                    }
                }
            }
        }
    }
}
