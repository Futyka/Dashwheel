package com.openauto.dash.roadwatch

/**
 * How the 3D road dresses a building (issue 179): a handful of walls drawn
 * from scratch, and the one that looks most like what the camera saw where
 * the map puts the building. A photograph of the wall itself is out of reach:
 * the GPS is metres off, so the camera's pixels cannot be laid on the map's
 * walls; a colour taken a few times over can.
 */
object Facades {
    /** A wall: its colour, its windows' glass, a storey's height and a window bay's width in metres. */
    class Sample(val wall: Int, val glass: Int, val floorM: Float, val bayM: Float)

    /** A building's look is its place in this list plus one; 0 is a building not looked at yet, drawn plain. */
    val SAMPLES = listOf(
        // Pale stone, cream render, white render.
        Sample(0xFFD9CFBE.toInt(), 0xFF56606E.toInt(), 3.2f, 2.6f),
        Sample(0xFFE8DCC0.toInt(), 0xFF5A6370.toInt(), 3f, 3f),
        Sample(0xFFF1F0EC.toInt(), 0xFF5D6877.toInt(), 3f, 3.2f),
        // Red brick, brown brick.
        Sample(0xFF9C5A45.toInt(), 0xFF2E3640.toInt(), 3f, 2.4f),
        Sample(0xFF7A5C48.toInt(), 0xFF2B323B.toInt(), 3f, 2.6f),
        // Grey concrete, dark glass, ochre.
        Sample(0xFF8E9399.toInt(), 0xFF39434F.toInt(), 3.4f, 2.2f),
        Sample(0xFF4C5B6B.toInt(), 0xFF8FA6BC.toInt(), 3.6f, 1.8f),
        Sample(0xFFD2A85A.toInt(), 0xFF4A4F58.toInt(), 3f, 3f)
    )

    fun of(look: Int): Sample? = SAMPLES.getOrNull(look - 1)

    /** The look whose wall is nearest the colour [rgb] the camera saw. */
    fun nearest(rgb: Int): Int = SAMPLES.indices.minBy { i ->
        val w = SAMPLES[i].wall
        val r = (w shr 16 and 255) - (rgb shr 16 and 255)
        val g = (w shr 8 and 255) - (rgb shr 8 and 255)
        val b = (w and 255) - (rgb and 255)
        r * r + g * g + b * b
    } + 1

    /**
     * What the camera saw of each building, until it has seen enough to choose:
     * [saw] takes one colour and gives the look once [NEEDED] were taken (their
     * mean decides: one frame may have caught a tree, a lorry, the sky).
     */
    class Chooser {
        private val sums = HashMap<Long, IntArray>()

        fun saw(id: Long, rgb: Int): Int? {
            val s = sums.getOrPut(id) { IntArray(4) }
            s[0] += rgb shr 16 and 255; s[1] += rgb shr 8 and 255; s[2] += rgb and 255; s[3]++
            if (s[3] < NEEDED) return null
            sums.remove(id)
            return nearest((s[0] / s[3] shl 16) or (s[1] / s[3] shl 8) or (s[2] / s[3]))
        }

        private companion object {
            const val NEEDED = 6
        }
    }
}
