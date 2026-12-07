package com.openauto.dash

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.openauto.dash.roadwatch.RoadSign

private val SignRed = Color(0xFFD32F2F)
private val SignInk = Color(0xFF111111)

/**
 * The signs Road watch read besides the limit and the car still holds
 * ([SpeedLimit.signs]: no overtaking, no entry...), drawn as the signs
 * themselves, [d] across, beside a skin's limit sign. Nothing while none is held.
 * A road sign keeps its colours day and night, like the limit's.
 */
@Composable
internal fun RoadSignBadges(d: Dp, modifier: Modifier = Modifier) {
    val signs by SpeedLimit.signs.collectAsState()
    if (signs.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(d * 0.15f)) {
        for (sign in signs) {
            val said = stringResource(sign.said)
            Canvas(Modifier.size(d).semantics { contentDescription = said }) { drawSign(sign) }
        }
    }
}

private val RoadSign.said: Int
    get() = when (this) {
        RoadSign.NO_OVERTAKING -> R.string.road_sign_no_overtaking
        RoadSign.NO_OVERTAKING_TRUCKS -> R.string.road_sign_no_overtaking_trucks
        RoadSign.END_NO_OVERTAKING -> R.string.road_sign_end_no_overtaking
        RoadSign.NO_ENTRY -> R.string.road_sign_no_entry
        RoadSign.NO_VEHICLES -> R.string.road_sign_no_vehicles
        RoadSign.NO_TRUCKS -> R.string.road_sign_no_trucks
    }

private fun DrawScope.drawSign(sign: RoadSign) {
    val r = size.minDimension / 2f
    val c = center
    if (sign == RoadSign.NO_ENTRY) {
        drawCircle(SignRed, r)
        drawRect(Color.White, Offset(c.x - 0.62f * r, c.y - 0.15f * r), Size(1.24f * r, 0.3f * r))
        return
    }
    drawCircle(Color.White, r)
    val ring = 0.17f * r
    when (sign) {
        // The end of a ban is never held, so never drawn; grey ring and a bar, should it ever be.
        RoadSign.END_NO_OVERTAKING -> {
            drawCircle(Color.Gray, r - ring / 4, style = Stroke(ring / 2))
            drawLine(SignInk, Offset(c.x - 0.6f * r, c.y + 0.6f * r), Offset(c.x + 0.6f * r, c.y - 0.6f * r), 0.12f * r)
            return
        }
        RoadSign.NO_OVERTAKING -> { car(c.x - 0.3f * r, c.y, r, SignRed); car(c.x + 0.3f * r, c.y, r, SignInk) }
        RoadSign.NO_OVERTAKING_TRUCKS -> { truck(c.x - 0.3f * r, c.y, r, SignRed); car(c.x + 0.3f * r, c.y, r, SignInk) }
        RoadSign.NO_TRUCKS -> truck(c.x, c.y, r, SignInk)
        else -> Unit
    }
    drawCircle(SignRed, r - ring / 2, style = Stroke(ring))
}

/** A car seen from behind, as on the sign: its cabin over a wider body, the wheels under it. */
private fun DrawScope.car(x: Float, y: Float, r: Float, ink: Color) {
    val corner = CornerRadius(0.05f * r)
    drawRoundRect(ink, Offset(x - 0.15f * r, y - 0.2f * r), Size(0.3f * r, 0.18f * r), corner)
    drawRoundRect(ink, Offset(x - 0.22f * r, y - 0.04f * r), Size(0.44f * r, 0.2f * r), corner)
    drawRect(ink, Offset(x - 0.2f * r, y + 0.16f * r), Size(0.09f * r, 0.08f * r))
    drawRect(ink, Offset(x + 0.11f * r, y + 0.16f * r), Size(0.09f * r, 0.08f * r))
}

/** A lorry seen from behind: a tall box on its wheels. */
private fun DrawScope.truck(x: Float, y: Float, r: Float, ink: Color) {
    drawRoundRect(ink, Offset(x - 0.22f * r, y - 0.32f * r), Size(0.44f * r, 0.48f * r), CornerRadius(0.03f * r))
    drawRect(ink, Offset(x - 0.2f * r, y + 0.16f * r), Size(0.09f * r, 0.08f * r))
    drawRect(ink, Offset(x + 0.11f * r, y + 0.16f * r), Size(0.09f * r, 0.08f * r))
}
