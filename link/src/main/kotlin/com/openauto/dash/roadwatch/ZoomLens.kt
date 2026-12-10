package com.openauto.dash.roadwatch

/**
 * The phone's zoom lens beside its main one, for Road watch's far look: its picture is the middle of the main
 * camera's, [share] of its width and height (0.45 on a Galaxy S25 with the main lens zoomed 1.3, the two on one centre), so a far
 * vehicle is that much bigger in it. Places in either picture are fractions of it.
 */
object ZoomLens {
    /** Where the main picture's [horizonY] lies in the zoom lens's; null when too near its edge for a look around it. */
    fun horizon(horizonY: Float, share: Float): Float? = (0.5f + (horizonY - 0.5f) / share).takeIf { share > 0f && it in 0.15f..0.85f }

    /** A box found in the zoom lens's picture, in the main one. */
    fun toMain(box: Box, share: Float): Box =
        Box(0.5f + (box.left - 0.5f) * share, 0.5f + (box.top - 0.5f) * share, 0.5f + (box.right - 0.5f) * share, 0.5f + (box.bottom - 0.5f) * share)
}
