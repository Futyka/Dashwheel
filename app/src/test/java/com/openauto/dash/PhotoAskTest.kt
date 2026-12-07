package com.openauto.dash

import com.openauto.dash.link.PhotoAnswer
import com.openauto.dash.link.PhotoQuestion
import com.openauto.dash.link.ServiceEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** A warning light or a booklet page read by Gemini, and what reaches the servicing planner (PhotoAsk.kt). */
class PhotoAskTest {

    private val today = LocalDate.of(2026, 10, 20)

    @Test
    fun aStreetsBuildingsKeepOnlyWhatMakesSense() {
        val looks = PhotoPrompt.parseBuildings(
            """{"buildings":[
                {"side":"left","left":0.02,"right":0.3,"facade":"#e8dcc4","roof":"brown","floors":4},
                {"side":"right","left":0.7,"right":0.95,"facade":"#AABBCC","roof":"#112233","floors":0},
                {"side":"middle","left":0.4,"right":0.5,"facade":"#AABBCC","roof":"#112233","floors":2},
                {"side":"right","left":0.9,"right":0.6,"facade":"#D8CBB0","roof":"#5A6470","floors":6,"roof_shape":"Mansard","material":"stone","window_spacing":"narrow","shops":true,"balconies":true}
            ]}"""
        )!!
        // No floors, no side: left out. A roof that is no colour takes the walls'; what isn't said, the plainest.
        assertEquals(com.openauto.dash.link.BuildingLook("left", "#E8DCC4", "#E8DCC4", 4, x0 = 0.02f, x1 = 0.3f), looks[0])
        // Its edges the wrong way round: no place across the photo, the side's look as a whole.
        assertEquals(com.openauto.dash.link.BuildingLook("right", "#D8CBB0", "#5A6470", 6, "mansard", "stone", 2.2f, shop = true, balconies = true), looks[1])
        assertEquals(2, looks.size)
        assertEquals(emptyList<Any>(), PhotoPrompt.parseBuildings("""{"buildings":[]}"""))
        assertNull(PhotoPrompt.parseBuildings("no json"))
    }

    @Test
    fun aStreetsPropsKeepOnlyKnownKindsInThePhoto() {
        val props = PhotoPrompt.parseProps(
            """{"buildings":[],"props":[
                {"kind":"Tree","left":0.6,"right":0.95,"count":5},
                {"kind":"car","left":0.1,"right":0.2,"count":1},
                {"kind":"lamp","left":0.4,"right":1.3,"count":2},
                {"kind":"bench","left":0.1,"right":0.15,"count":99},
                {"kind":"wall","left":0.7,"right":1.0,"count":3,"colour":"#c9b99a","side":"Right"}
            ]}"""
        )
        assertEquals(listOf(com.openauto.dash.link.PropLook("tree", 0.6f, 0.95f, 5), com.openauto.dash.link.PropLook("bench", 0.1f, 0.15f, 12), com.openauto.dash.link.PropLook("wall", 0.7f, 1f, 1, "#C9B99A", "right")), props)
        assertEquals(emptyList<Any>(), PhotoPrompt.parseProps("""{"buildings":[]}"""))
    }

    @Test
    fun aLightIsReadWithItsSeverityAndSteps() {
        val text = """```json
            {"title":"Glow plug light flashing","severity":"SOON","meaning":"The engine computer found a fault.","steps":["Check the code"," ",""]}
        ```"""
        val a = PhotoPrompt.parseLight(text, 7)!!
        assertEquals(7, a.id)
        assertEquals(PhotoQuestion.LIGHT, a.kind)
        assertEquals(PhotoAnswer.SEVERITY_SOON, a.severity)
        assertEquals(listOf("Check the code"), a.steps)
        // An unknown severity is taken as "soon", never as "ok".
        assertEquals(PhotoAnswer.SEVERITY_SOON, PhotoPrompt.parseLight("""{"title":"X","severity":"fine","meaning":"","steps":[]}""", 1)!!.severity)
        assertNull(PhotoPrompt.parseLight("""{"title":"","severity":"ok"}""", 1))
    }

    @Test
    fun aBookletKeepsOnlyWhatMakesSense() {
        val text = """{"services":[
            {"kind":"oil","every_km":20000,"every_months":24,"done_date":"2025-03-14","done_km":182000},
            {"kind":"TIMING_BELT","every_km":5},
            {"kind":"WIPERS","every_km":20000},
            {"kind":"BRAKE_FLUID","done_date":"2031-01-01"},
            {"kind":"COOLANT"}
        ]}"""
        val lines = PhotoPrompt.parseBooklet(text, today)!!
        assertEquals(listOf("OIL"), lines.map { it.kind })
        assertEquals(ServiceEntry("OIL", everyKm = 20000, everyMonths = 24, doneDate = "2025-03-14", doneKm = 182000), lines[0])
        assertEquals(emptyList<ServiceEntry>(), PhotoPrompt.parseBooklet("""{"services":[]}""", today))
        assertNull(PhotoPrompt.parseBooklet("nothing", today))
    }

    @Test
    fun theBookletsFiguresReplaceThePlannersAndKeepTheRest() {
        val current = UpkeepInterval(UpkeepKind.OIL, everyKm = 30000, everyMonths = 12)
        val only = BookletRules.interval(ServiceEntry("OIL", everyKm = 20000), UpkeepKind.OIL, current)!!
        assertEquals(20000, only.everyKm)
        assertEquals(12, only.everyMonths)
        assertTrue(only.own)
        assertNull(BookletRules.interval(ServiceEntry("OIL", doneKm = 1000), UpkeepKind.OIL, current))
    }

    @Test
    fun anOlderServiceNeverPutsThePlannerBack() {
        val zone = ZoneOffset.UTC
        val march = LocalDate.of(2025, 3, 14).atStartOfDay(zone).toInstant().toEpochMilli()
        val logged = UpkeepDone(km = 182000, at = march)
        assertNull(BookletRules.done(ServiceEntry("OIL", doneDate = "2024-03-01", doneKm = 160000), logged, zone))
        val newer = BookletRules.done(ServiceEntry("OIL", doneDate = "2026-01-10", doneKm = 201000), logged, zone)!!
        assertEquals(201000, newer.km)
        // Nothing logged yet: taken as it is.
        assertEquals(UpkeepDone(km = 90000, at = null), BookletRules.done(ServiceEntry("OIL", doneKm = 90000), null, zone))
        // By mileage when only that can be compared.
        assertNull(BookletRules.done(ServiceEntry("OIL", doneKm = 150000), UpkeepDone(km = 182000), zone))
        assertNull(BookletRules.done(ServiceEntry("OIL", everyKm = 20000), logged, zone))
    }

    @Test
    fun theQuestionsAskForTheRightThings() {
        assertTrue(PhotoPrompt.light("Citroën C4 Picasso", AiLanguage.GERMAN).contains("German"))
        val booklet = PhotoPrompt.booklet("Citroën C4 Picasso")
        UpkeepKind.entries.forEach { assertTrue(booklet.contains(it.name)) }
    }
}
