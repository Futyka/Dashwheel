package com.openauto.dash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text of the GitHub edition's root scripts: what they must never leave behind. */
class RootScriptsTest {

    @Test
    fun theWhitelistAppendStartsItsOwnLine_andSystemAlwaysGoesBackReadOnly() {
        val script = ReglinkWhitelist.script("com.openauto.dash", listOf("/system/etc/a.txt", "/system/etc/b.txt"))
        assertEquals(
            "mount -o rw,remount /system; " +
                "grep -qx 'com.openauto.dash' /system/etc/a.txt || { [ -n \"\$(tail -c1 /system/etc/a.txt)\" ] && echo; echo 'com.openauto.dash'; } >> /system/etc/a.txt; " +
                "grep -qx 'com.openauto.dash' /system/etc/b.txt || { [ -n \"\$(tail -c1 /system/etc/b.txt)\" ] && echo; echo 'com.openauto.dash'; } >> /system/etc/b.txt; " +
                "mount -o ro,remount /system",
            script
        )
        // No && between the steps: a refused append must not skip the remount.
        assertTrue(script.endsWith("; mount -o ro,remount /system"))
    }

    @Test
    fun theModuleApkIsWrittenBesideAndMovedOver() {
        val script = PrivApp.installScript("/data/app/x/base.apk")
        val lines = script.lines().map { it.trim() }
        assertTrue("cp '/data/app/x/base.apk' \"\$A.new\" || { rm -f \"\$A.new\"; exit 22; }" in lines)
        assertTrue("mv -f \"\$A.new\" \"\$A\" || { rm -f \"\$A.new\"; exit 22; }" in lines)
        // Never straight onto the module's APK, which a failed copy would leave cut off.
        assertFalse(lines.any { it.startsWith("cp ") && it.contains("modules/openautodash/system/priv-app/OpenAutoDash/OpenAutoDash.apk") })
    }

    @Test
    fun theModuleDescriptionEndsWhereTheShellReadsItsEnd() {
        // The here-document's body and its end mark sit at the start of their lines.
        val lines = PrivApp.installScript("/data/app/x/base.apk").lines()
        assertTrue("id=openautodash" in lines)
        assertTrue("P" in lines)
    }

    @Test
    fun everyWayOutOfTheSystemInstallRemountsReadOnly() {
        val lines = PrivApp.installScript("/data/app/x/base.apk").lines().map { it.trim() }
        assertTrue(lines.any { it.startsWith("bye() { sync; mount -o remount,ro /system") })
        assertTrue("mkdir -p /system/priv-app/OpenAutoDash || bye 31" in lines)
        assertTrue("rm -rf /system/priv-app/OpenAutoDash; bye 32" in lines)
        assertTrue(lines.any { it.contains("bye 33") })
    }
}
