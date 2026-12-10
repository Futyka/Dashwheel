package com.openauto.dash.replay

import com.openauto.dash.link.LinkCodec
import com.openauto.dash.link.RoadSketch
import com.openauto.dash.roadwatch.RoadLook
import com.openauto.dash.roadwatch.RoadPainter
import com.openauto.dash.roadwatch.RoadPicture
import com.openauto.dash.roadwatch.RoadShape
import com.openauto.dash.roadwatch.Surroundings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO

/*
 * The 3D road beside the film (--sheets): every nth frame with the vehicles'
 * boxes on it, and next to it the road the phone would have drawn from it,
 * a few to a sheet, to look a whole clip over at a glance. And what the phone
 * recorded beside its clip (--rec road.jsonl): where it had its horizon, and
 * the map it had about the car, which a PC has no way to fetch.
 */

/** One line of the phone's road.jsonl: what it drew [offsetMs] into the clip, with the horizon, the car's place and the view it had. */
class Recorded(val offsetMs: Long, val horizonY: Float, val carX: Float, val hfov: Float, val picture: RoadPicture)

fun readRecorded(file: File): List<Recorded> = file.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
    val o = Json.parseToJsonElement(line).jsonObject
    val sketch = LinkCodec.decode(o["sketch"].toString().toByteArray()) as? RoadSketch ?: return@mapNotNull null
    Recorded(o["offsetMs"]!!.jsonPrimitive.long, o["horizonY"]!!.jsonPrimitive.float, o["carX"]!!.jsonPrimitive.float, o["hfov"]!!.jsonPrimitive.float, sketch.picture)
}

/** The map the phone had nearest [timeMs], if within a second; its road's corners rounded as the phone now rounds them. */
fun List<Recorded>.mapAt(timeMs: Long): Surroundings? =
    minByOrNull { Math.abs(it.offsetMs - timeMs) }?.takeIf { Math.abs(it.offsetMs - timeMs) < 1_000 }?.picture?.around
        ?.let { it.copy(path = com.openauto.dash.roadwatch.RoadMap.curve(it.path)) }

class Sheets(private val dir: File, private val rows: Int = 4, private val look: RoadLook = RoadLook.DAY, private val solid: Boolean = false, private val hud: Boolean = false) {
    /** How long the depth painter took over the frames it painted, ms. */
    var solidMs = 0L
    var solidFrames = 0
    /** The bonnet's row, for the HUD view. */
    var bonnetY = 0.92f
    /** The lane model's masks of the frame being added, when the replay has them (--lanes). */
    var seen: com.openauto.dash.roadwatch.SeenRoad? = null
    /** The outline model's outlines of the frame being added, when the replay has them (--outlines). */
    var outlines: List<com.openauto.dash.roadwatch.Outline> = emptyList()
    private val pw = 640
    private val ph = 360
    private var sheet = BufferedImage(pw * 2, ph * rows, BufferedImage.TYPE_INT_RGB)
    private var row = 0
    private var count = 0

    init { dir.mkdirs() }

    /** [frame]: the film's frame; [result]: what was made of it. */
    fun add(frame: BufferedImage, result: FrameResult) {
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val y0 = row * ph
        g.drawImage(frame, 0, y0, pw, ph, null)
        // Each vehicle's box, with the number it is drawn under.
        val drawn = result.picture.things.associateBy { it.id }
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
        for (d in result.found) {
            val t = drawn[d.id]
            g.color = when {
                t == null -> Color(160, 160, 160)
                t.oncoming -> Color(248, 113, 113)
                t.lead -> Color(45, 212, 191)
                else -> Color(250, 204, 21)
            }
            g.stroke = BasicStroke(1.5f)
            val x = (d.box.left * pw).toInt()
            val y = y0 + (d.box.top * ph).toInt()
            g.drawRect(x, y, (d.box.width * pw).toInt(), (d.box.height * ph).toInt())
            g.drawString("${d.id}" + (t?.let { " ${it.z.toInt()}m" } ?: " ${"%.2f".format(Locale.ROOT, d.score)}"), x, y - 2)
        }
        g.color = Color(0, 0, 0, 150)
        g.fillRect(0, y0, 250, 18)
        g.color = Color.WHITE
        g.drawString("%.1f s  f%d  %s km/h  hz %.2f".format(Locale.ROOT, result.timeMs / 1000.0, result.index, result.speedKmh?.toInt() ?: "-", result.horizonY ?: 0f), 4, y0 + 13)
        val road = g.create(pw, y0, pw, ph) as Graphics2D
        if (hud) {
            // The app's HUD view: the film with what is read in it lit up on it, and what the status line says.
            road.drawImage(frame, 0, 0, pw, ph, null)
            paint(road, com.openauto.dash.roadwatch.RoadHud.paint(com.openauto.dash.roadwatch.RoadBand(result.horizonY ?: 0.5f, bonnetY), result.lane, result.found, result.lead, result.warning, result.picture, result.carX ?: 0.5f, pw.toFloat(), ph.toFloat(), seen, outlines))
            val status = com.openauto.dash.roadwatch.RoadHud.status(result.warning)
            road.font = Font(Font.MONOSPACED, Font.BOLD, 15)
            val text = "STATUS: " + status.name.replace('_', ' ')
            val tw = road.fontMetrics.stringWidth(text)
            road.color = Color(0, 0, 0, 170)
            road.fillRect(pw - tw - 26, 10, tw + 16, 26)
            road.color = if (status == com.openauto.dash.roadwatch.RoadHud.Status.CLEAR) Color.WHITE else Color(255, 159, 10)
            road.drawString(text, pw - tw - 18, 29)
        } else if (solid) {
            val t = System.nanoTime()
            // Painted twice as large and shown at its size, as the app does: smooth edges.
            val px = com.openauto.dash.roadwatch.RoadRaster(pw * 2, ph * 2).render(RoadPainter.paint(result.picture, pw * 2f, ph * 2f, look, solid = true))
            solidMs += (System.nanoTime() - t) / 1_000_000; solidFrames++
            if (solidFrames % 4 == 0) System.err.println("solid: ${solidMs / solidFrames} ms a frame at ${pw * 2}x${ph * 2}")
            road.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            road.drawImage(java.awt.image.BufferedImage(pw * 2, ph * 2, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, pw * 2, ph * 2, px, 0, pw * 2) }, 0, 0, pw, ph, null)
        } else paint(road, RoadPainter.paint(result.picture, pw.toFloat(), ph.toFloat(), look))
        road.dispose()
        g.dispose()
        if (++row == rows) flush()
    }

    fun flush() {
        if (row == 0) return
        ImageIO.write(sheet, "jpg", File(dir, "sheet%02d.jpg".format(count++)))
        sheet = BufferedImage(pw * 2, ph * rows, BufferedImage.TYPE_INT_RGB)
        row = 0
    }

    companion object {
        /** The painter's shapes as the phone's screen paints them (no walls' photos, no car's picture: those are the phone's). */
        fun paint(g: Graphics2D, shapes: List<RoadShape>) {
            for (s in shapes) when (s) {
                is RoadShape.Poly -> {
                    val p = s.points
                    val path = Path2D.Float()
                    path.moveTo(p[0], p[1])
                    for (i in 2 until p.size step 2) path.lineTo(p[i], p[i + 1])
                    path.closePath()
                    if (s.argb == s.argbBelow) g.color = Color(s.argb, true) else {
                        val ys = p.filterIndexed { i, _ -> i % 2 == 1 }
                        g.paint = GradientPaint(0f, ys.min(), Color(s.argb, true), 0f, ys.max() + 0.01f, Color(s.argbBelow, true))
                    }
                    g.fill(path)
                }
                is RoadShape.Disc -> {
                    val r = s.r
                    if (s.argb != 0) {
                        g.color = Color(s.argb, true)
                        g.fillOval((s.x - r).toInt(), (s.y - r).toInt(), (2 * r).toInt(), (2 * r).toInt())
                    }
                    if (s.ringWidth > 0f) {
                        g.color = Color(s.ringArgb, true)
                        g.stroke = BasicStroke(s.ringWidth)
                        g.drawOval((s.x - r).toInt(), (s.y - r).toInt(), (2 * r).toInt(), (2 * r).toInt())
                    }
                }
                is RoadShape.Label -> {
                    g.font = Font(Font.SANS_SERIF, Font.BOLD, 13)
                    val fm = g.fontMetrics
                    val tw = fm.stringWidth(s.text)
                    g.color = Color(s.argb, true)
                    g.fillRoundRect((s.x - tw / 2 - 8).toInt(), (s.y - fm.height - 6).toInt(), tw + 16, fm.height + 6, fm.height, fm.height)
                    g.color = Color(s.textArgb, true)
                    g.drawString(s.text, s.x - tw / 2, s.y - fm.descent - 3)
                }
                is RoadShape.Photo, is RoadShape.Car -> Unit
            }
        }
    }
}

/** Every thing of every frame's 3D road, a row each, to count over: what came, what led, where it stood. */
fun thingsCsv(results: List<FrameResult>): String = buildString {
    appendLine("frame,time_s,speed_kmh,id,kind,x,z,lead,oncoming,turn,light,lanes_left,lanes_right,box_h,box_w,box_cx")
    for (r in results) for (t in r.picture.things) appendLine(
        r.found.firstOrNull { it.id == t.id && t.kind.vehicle }.let { b -> listOf(
            r.index, "%.2f".format(Locale.ROOT, r.timeMs / 1000.0), r.speedKmh ?: "", t.id, t.kind, "%.1f".format(Locale.ROOT, t.x), "%.1f".format(Locale.ROOT, t.z),
            if (t.lead) 1 else 0, if (t.oncoming) 1 else 0, "%.2f".format(Locale.ROOT, t.turn), t.light ?: "", r.picture.lanesLeft, r.picture.lanesRight,
            b?.box?.height ?: "", b?.box?.width ?: "", b?.box?.centerX ?: ""
        ).joinToString(",") }
    )
}
