package com.openauto.dash.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Properties

class DisplayConfigTest {

    private fun parse(text: String) = DisplayConfig.parse(Properties().apply { load(text.reader()) })

    @Test
    fun onAReadOnlyCardTheUsualTileFolderIsLeftForMemory() {
        val usual = DisplayConfig()
        assertEquals(java.io.File(DisplayConfig.DEFAULT_TILE_CACHE, "day"), Screen.tileFolder(usual, "day", readOnlyCard = false))
        // Read-only, that folder is the board's memory: nothing is written there.
        assertNull(Screen.tileFolder(usual, "day", readOnlyCard = true))
        // A folder the driver named (a USB stick) is used either way.
        val stick = DisplayConfig(tileCache = "/media/usb/tiles")
        assertEquals(java.io.File("/media/usb/tiles", "buildings"), Screen.tileFolder(stick, "buildings", readOnlyCard = true))
    }

    @Test
    fun theCommandLineIsReplacedWholeWithNothingLeftBeside() {
        val dir = java.nio.file.Files.createTempDirectory("dashwheel-rotation").toFile()
        try {
            val file = java.io.File(dir, "cmdline.txt").apply { writeText("console=tty1 root=/dev/mmcblk0p2\n") }
            Rotation.replace(file, "console=tty1 root=/dev/mmcblk0p2 video=HDMI-A-1:panel_orientation=upside_down\n")
            assertEquals("console=tty1 root=/dev/mmcblk0p2 video=HDMI-A-1:panel_orientation=upside_down\n", file.readText())
            assertEquals(listOf("cmdline.txt"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyFileGivesDefaults() {
        assertEquals(DisplayConfig(), parse(""))
    }

    @Test
    fun readsEveryKey() {
        val c = parse(
            """
            name=Rear screen
            overscan=5
            width=720
            height=576
            sink=auto
            port=48000
            video_pipeline=fdsrc ! h264parse ! fakesink
            read_only=manual
            """.trimIndent()
        )
        assertEquals("Rear screen", c.name)
        assertEquals(5, c.overscanPct)
        assertEquals(720, c.width)
        assertEquals(576, c.height)
        assertEquals(DisplayConfig.Sink.AUTO, c.sink)
        assertEquals(48000, c.port)
        assertEquals("fdsrc ! h264parse ! fakesink", c.videoPipeline)
        assertEquals(false, c.readOnlyAfterPairing)
        assertEquals(true, parse("read_only=after_pairing").readOnlyAfterPairing)
    }

    @Test
    fun nonsenseFallsBackToDefaults() {
        val c = parse("overscan=90\nwidth=12\nsink=hdmi\nport=80\nname=")
        assertEquals(15, c.overscanPct)
        assertNull(c.width)
        assertEquals(DisplayConfig.Sink.KMS, c.sink)
        assertEquals(DisplayConfig().port, c.port)
        assertEquals(DisplayConfig().name, c.name)
    }

    @Test
    fun pipelinesReadStdin() {
        val video = Pipelines.video(DisplayConfig())
        assertEquals(listOf("gst-launch-1.0", "-q", "fdsrc", "fd=0"), video.take(4))
        assert("v4l2h264dec" in video && "kmssink" in video)
        // Decoded pictures the screen has no time for are dropped, not queued up.
        val decoder = video.indexOf("v4l2h264dec")
        assertEquals(listOf("!", "queue", "max-size-buffers=1"), video.subList(decoder + 1, decoder + 4))
        assert("leaky=downstream" in video)
        val desktop = Pipelines.video(DisplayConfig(sink = DisplayConfig.Sink.AUTO))
        assert("avdec_h264" in desktop && "autovideosink" in desktop)
        val frames = Pipelines.frames(DisplayConfig(), 1024, 600)
        assert("blocksize=${1024 * 600 * 4}" in frames && "format=bgrx" in frames)
        // A monitor whose pixels kmssink takes for 16/15: the frames are given the same shape.
        assert("pixel-aspect-ratio=16/15" in Pipelines.frames(DisplayConfig(), 1024, 600, 16 to 15))
        assert(frames.none { it.startsWith("pixel-aspect-ratio") })
        assertEquals(
            listOf("gst-launch-1.0", "-q", "fdsrc", "!", "fakesink"),
            Pipelines.video(DisplayConfig(videoPipeline = " fdsrc  ! fakesink "))
        )
    }
}
