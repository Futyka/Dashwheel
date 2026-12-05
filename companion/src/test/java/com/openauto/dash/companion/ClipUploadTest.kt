package com.openauto.dash.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipUploadTest {
    @Test
    fun passwordsGoOverHttpsOrTailscaleOnly() {
        assertTrue(ClipUpload.allowed("https://cloud.example.org/remote.php/dav/files/me/Dashcam/"))
        assertTrue(ClipUpload.allowed(" http://home.tail1234.ts.net:8080/clips "))
        assertFalse(ClipUpload.allowed("http://cloud.example.org/dav/"))
        // Looks like Tailscale, isn't: the host must end in .ts.net.
        assertFalse(ClipUpload.allowed("http://ts.net.evil.example/"))
        assertFalse(ClipUpload.allowed("http://100.101.102.103/"))
        assertFalse(ClipUpload.allowed("ftp://nas.example/"))
        assertFalse(ClipUpload.allowed("cloud.example.org"))
        assertFalse(ClipUpload.allowed(""))
    }

    @Test
    fun eachFileNamedAfterItsClip() {
        assertEquals("https://nas/dav/20261205-143012-impact-clip.mp4", ClipUpload.target("https://nas/dav/", "20261205-143012-impact", "clip.mp4"))
        assertEquals("https://nas/dav/20261205-143012-impact-clip.json", ClipUpload.target(" https://nas/dav ", "20261205-143012-impact", "clip.json"))
    }
}
