package com.openauto.unitproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitDetectorTest {

    /** The ROCO K706 as Dashwheel found it (QF001, UIS7862): the fixture everything else is measured against. */
    private val k706 = MapProbe(
        props = mapOf(
            "sys.qf.is.acc.on" to "true", "persist.sys.qf.launcher" to "com.openauto.dash",
            "ro.qf.platform" to "7862", "ro.board.platform" to "ums512", "ro.build.version.release" to "12"
        ),
        packages = setOf("com.qf.framework", "com.qf.vehicle", "com.qf.bluetooth", "com.qf.backcar", "com.zjinnova.zlink"),
        services = setOf("mcu_service", "util_service"),
        sdkInt = 29, brand = "ROCO", device = "K706", model = "K706", display = "QF001.V1.2.3"
    )

    @Test
    fun ainaviH6WithChoicewayEventCenter_isChoiceway() {
        val p = MapProbe(packages = setOf(
            "com.szchoiceway.eventcenter",
            "com.szchoiceway.canbus2",
            "com.szchoiceway.customerui"
        ))
        val detected = UnitDetector.detect(p)
        assertEquals(UnitFamily.CHOICEWAY, detected.family)
        assertTrue(detected.evidence.any { it.name == "com.szchoiceway.eventcenter" && it.strong })
        assertEquals(UnitFamily.CHOICEWAY, UnitDetector.detect(MapProbe(packages = setOf("com.szchoiceway.eventcenter"))).family)
        assertEquals(UnitFamily.CHOICEWAY, UnitDetector.detect(MapProbe(packages = setOf("com.choiceway.eventcenter"))).family)
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(MapProbe(packages = setOf("com.szchoiceway.customerui"))).family)
        assertEquals(UnitFamily.CHOICEWAY, UnitFamily.parse(" choiceway "))
    }

    @Test
    fun theK706_isQf_withItsStrongestEvidenceFirst() {
        val d = UnitDetector.detect(k706)
        assertEquals(UnitFamily.QF, d.family)
        assertTrue(d.score >= 4)
        assertTrue(d.evidence.first().strong)
        assertEquals("sys.qf.is.acc.on", d.evidence.first().name)
        assertFalse(d.overridden)
        // zlink alone is Topway's weak clue only: never enough on its own.
        assertEquals(1, d.runnersUp[UnitFamily.TOPWAY])
    }

    @Test
    fun aJoyingFyt_isFyt() {
        val p = MapProbe(
            props = mapOf("ro.fyt.platform" to "uis7862", "ro.build.fytmanufacturer" to "31", "sys.carlink.type" to "0"),
            packages = setOf("com.syu.ms", "com.syu.canbus", "com.syu.carlink"),
            files = setOf("/oem/app"), model = "ums512_1h10_Natv"
        )
        val d = UnitDetector.detect(p)
        assertEquals(UnitFamily.FYT, d.family)
        // The Topway model string is weak: FYT's strong clues win.
        assertTrue(d.score > d.runnersUp.getValue(UnitFamily.TOPWAY))
    }

    @Test
    fun anFytUnitWithOnlyItsServerApp_isFyt() {
        assertEquals(UnitFamily.FYT, UnitDetector.detect(MapProbe(packages = setOf("com.syu.ms"))).family)
    }

    @Test
    fun aPx6_isMtc_byItsManagerOrByCarManager() {
        val byManager = MapProbe(files = setOf("/system/priv-app/HCTManagerService"), props = mapOf("ro.board.platform" to "rk3399"))
        assertEquals(UnitFamily.MTC, UnitDetector.detect(byManager).family)
        val byClass = MapProbe(classes = setOf("android.microntek.CarManager"), services = setOf("carservice"))
        assertEquals(UnitFamily.MTC, UnitDetector.detect(byClass).family)
        // The class alone, with no service behind it, is a weak clue: one more is needed.
        val classOnly = MapProbe(classes = setOf("android.microntek.CarManager"))
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(classOnly).family)
        assertEquals(UnitFamily.MTC, UnitDetector.detect(classOnly.copy(props = mapOf("ro.board.platform" to "px30"))).family)
        // Its class on some other board is still one weak clue; a Rockchip board alone names nothing.
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(classOnly.copy(props = mapOf("ro.board.platform" to "ums512"))).family)
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(MapProbe(props = mapOf("ro.board.platform" to "px30"))).family)
    }

    @Test
    fun weakCluesAlone_nameNoFamily() {
        // A plain MediaTek tablet with DuraSpeed: two of Reglink's weak clues, nothing of its own.
        val mediatek = MapProbe(props = mapOf("ro.board.platform" to "mt6765", "persist.duraspeed.support" to "1"))
        val d = UnitDetector.detect(mediatek)
        assertEquals(UnitFamily.GENERIC, d.family)
        assertEquals(2, d.runnersUp[UnitFamily.REGLINK])
        // FYT's two weak clues without any of its properties or its server app.
        val carlink = MapProbe(props = mapOf("sys.carlink.type" to "0"), files = setOf("/oem/app"))
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(carlink).family)
    }

    @Test
    fun anNwdUnitWithFytsWeakClues_isNwd_notFytByListOrder() {
        // Two weak FYT clues tied NWD's one strong property, and FYT is listed first.
        val p = MapProbe(props = mapOf("persist.nwd.launcher.default" to "com.nwd.launcher", "sys.carlink.type" to "0"), files = setOf("/oem/app"))
        val d = UnitDetector.detect(p)
        assertEquals(UnitFamily.NWD, d.family)
        assertEquals(2, d.runnersUp[UnitFamily.FYT])
    }

    @Test
    fun aTopwayTs10_isTopway() {
        val p = MapProbe(
            packages = setOf("com.tw.car", "com.tw.carchoose", "com.zjinnova.zlink"),
            model = "ums512_1h10_Natv", display = "TS10.2.2_20250716.124754_WINDOW-THEME1"
        )
        assertEquals(UnitFamily.TOPWAY, UnitDetector.detect(p).family)
        // Without its packages, the model and the TS build string together still name it.
        assertEquals(UnitFamily.TOPWAY, UnitDetector.detect(p.copy(packages = emptySet())).family)
    }

    @Test
    fun aReglinkUnit_isReglink() {
        val p = MapProbe(packages = setOf("com.reglink.services", "com.reglink.launcher4"), props = mapOf("ro.board.platform" to "mt6580"))
        assertEquals(UnitFamily.REGLINK, UnitDetector.detect(p).family)
        // Its packages hidden (package visibility), its whitelist file still names it.
        val hidden = MapProbe(files = setOf("/system/etc/reglink_autorun_whitelist.txt"), props = mapOf("ro.board.platform" to "mt6765"))
        assertEquals(UnitFamily.REGLINK, UnitDetector.detect(hidden).family)
    }

    @Test
    fun theNwdK4811_isNwd_notQf() {
        // sprd uis8581, claims Android 14, has zlink: none of QF's properties.
        val p = MapProbe(
            props = mapOf("persist.nwd.launcher.default" to "com.nwd.launcher", "ro.build.version.release" to "14"),
            packages = setOf("com.zjinnova.zlink"), sdkInt = 29, brand = "alps", model = "K4811"
        )
        val d = UnitDetector.detect(p)
        assertEquals(UnitFamily.NWD, d.family)
        assertFalse(d.runnersUp.containsKey(UnitFamily.QF))
    }

    @Test
    fun anAllwinnerT8_isAllwinner_byItsBoard() {
        val p = MapProbe(props = mapOf("ro.board.platform" to "sun50iw1p1", "ro.hardware" to "sun50iw1p1"))
        assertEquals(UnitFamily.ALLWINNER, UnitDetector.detect(p).family)
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(MapProbe(props = mapOf("ro.hardware" to "sun8iw11p1"))).family)
    }

    @Test
    fun theEmulatorAndAPhone_areGeneric() {
        val emulator = MapProbe(props = mapOf("ro.board.platform" to "", "ro.hardware" to "ranchu"), brand = "google", device = "generic_x86")
        val d = UnitDetector.detect(emulator)
        assertEquals(UnitFamily.GENERIC, d.family)
        assertEquals(0, d.score)
        assertTrue(d.runnersUp.isEmpty())
    }

    @Test
    fun theFakeAndroidVersion_countsForNothing() {
        // A unit saying Android 14 with API 29 and nothing else is still plain Android.
        val p = MapProbe(props = mapOf("ro.build.version.release" to "14"), sdkInt = 29)
        assertEquals(UnitFamily.GENERIC, UnitDetector.detect(p).family)
    }

    @Test
    fun theDebugOverride_namesTheFamily_whateverTheUnit() {
        val d = UnitDetector.detect(k706, debugOverride = "fyt")
        assertEquals(UnitFamily.FYT, d.family)
        assertTrue(d.overridden)
        assertEquals(UnitDetector.OVERRIDE_PROP, d.evidence.single().name)
        // Nonsense, or "unknown", is no override.
        assertEquals(UnitFamily.QF, UnitDetector.detect(k706, debugOverride = "banana").family)
        assertEquals(UnitFamily.QF, UnitDetector.detect(k706, debugOverride = "UNKNOWN").family)
        assertEquals(UnitFamily.QF, UnitDetector.detect(k706, debugOverride = "").family)
    }

    @Test
    fun evidenceFor_listsWhatPointsAtAFamily() {
        val ev = UnitDetector.evidenceFor(UnitFamily.QF, k706)
        assertTrue(ev.any { it.kind == "pkg" && it.name == "com.qf.framework" })
        assertTrue(ev.any { it.kind == "build" && it.value == "ROCO K706" })
        assertTrue(UnitDetector.evidenceFor(UnitFamily.REGLINK, k706).isEmpty())
    }

    @Test
    fun familyNames_parseInAnyCase() {
        assertEquals(UnitFamily.TOPWAY, UnitFamily.parse(" topway "))
        assertEquals(null, UnitFamily.parse(null))
        assertEquals(null, UnitFamily.parse("tesla"))
    }

    @Test
    fun aJunsunWithTheCarInfoApp_isHcn() {
        // The unit of issue #96: its CarInfo app and zlink, which alone had made it plain Android.
        val p = MapProbe(packages = setOf("com.hcn.autocan", "com.zjinnova.zlink"), props = mapOf("persist.sys.hcnport" to "1"))
        val d = UnitDetector.detect(p)
        assertEquals(UnitFamily.HCN, d.family)
        assertEquals(1, d.runnersUp[UnitFamily.TOPWAY])
    }
}
