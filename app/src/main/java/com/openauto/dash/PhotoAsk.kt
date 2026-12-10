package com.openauto.dash

import android.content.Context
import com.openauto.dash.link.PropLook
import com.openauto.dash.link.BuildingLook
import com.openauto.dash.roadwatch.Props
import com.openauto.dash.roadwatch.BuildingStyle
import com.openauto.dash.link.LinkMessage
import com.openauto.dash.link.PhotoAnswer
import com.openauto.dash.link.PhotoQuestion
import com.openauto.dash.link.ServiceEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

/*
 * The phone's photo questions ([PhotoQuestion]), answered by the car with
 * its Gemini key: a warning light lit on the dashboard, said in plain words
 * with what to do, or a page of the service booklet read into the servicing
 * planner's items. Only the photo and the car's model go to Google; the
 * booklet's lines come back to the phone to check before any is kept.
 */

/** The questions for Gemini and its answers read back. Pure, so it's unit-tested. */
internal object PhotoPrompt {

    fun lightSchema(): JSONObject {
        fun str() = JSONObject().put("type", "STRING")
        return JSONObject().put("type", "OBJECT").put(
            "properties",
            JSONObject()
                .put("title", str())
                .put("severity", str().put("enum", JSONArray(listOf(PhotoAnswer.SEVERITY_OK, PhotoAnswer.SEVERITY_SOON, PhotoAnswer.SEVERITY_STOP))))
                .put("meaning", str())
                .put("steps", JSONObject().put("type", "ARRAY").put("items", str()))
        ).put("required", JSONArray(listOf("title", "severity", "meaning", "steps")))
    }

    fun light(car: String, language: AiLanguage): String = buildString {
        appendLine(MechanicPersona.of(car))
        appendLine("The driver photographed the instrument cluster or a warning light that is lit, and asks what it is.")
        appendLine("Answer in ${language.promptName}, with correct spelling and all accents:")
        appendLine("- title: what the light is, at most 6 words.")
        appendLine("- severity: \"ok\" = information only, keep driving; \"soon\" = drive gently and get it checked within days; \"stop\" = stop as soon as it is safe, risk of damage or danger.")
        appendLine("- meaning: 2 or 3 sentences: what it means on this car and the likely causes.")
        appendLine("- steps: 2 to 4 things to do, in order, cheapest and simplest first.")
        appendLine("Judge the light's colour: red usually means stop, amber means soon. Several lights lit: say what they mean together.")
        append("If no warning light can be made out in the photo, say so in title and meaning, with severity \"ok\" and no steps. Never guess a light you cannot see.")
    }

    fun bookletSchema(): JSONObject {
        fun int() = JSONObject().put("type", "INTEGER")
        val entry = JSONObject().put("type", "OBJECT").put(
            "properties",
            JSONObject()
                .put("kind", JSONObject().put("type", "STRING").put("enum", JSONArray(UpkeepKind.entries.map { it.name })))
                .put("every_km", int()).put("every_months", int())
                .put("done_date", JSONObject().put("type", "STRING"))
                .put("done_km", int())
        ).put("required", JSONArray(listOf("kind")))
        return JSONObject().put("type", "OBJECT")
            .put("properties", JSONObject().put("services", JSONObject().put("type", "ARRAY").put("items", entry)))
            .put("required", JSONArray(listOf("services")))
    }

    fun booklet(car: String): String = buildString {
        appendLine("This is a photo of a page of the service booklet (or a garage invoice) of this car: $car.")
        appendLine("Read from it the servicing items you can see, as kinds: " + UpkeepKind.entries.joinToString(", ") { it.name } +
            " (OIL = engine oil and its filter, ADDITIVE = the particulate filter's additive, INSPECTION = the roadworthiness test).")
        appendLine("For each item: every_km and every_months when the page says how often it is due; done_date (yyyy-MM-dd) and done_km when the page records it being done (a stamp, a dated line).")
        appendLine("An item done several times on the page: only the latest. Leave out what the page doesn't say; never invent a figure.")
        append("No servicing information on the page: an empty services list.")
    }

    /** The light's answer; null when unusable. */
    fun parseLight(text: String, id: Long): PhotoAnswer? {
        val json = jsonIn(text) ?: return null
        val title = json.optString("title").trim()
        if (title.isEmpty()) return null
        val severity = json.optString("severity").trim().lowercase().takeIf {
            it in setOf(PhotoAnswer.SEVERITY_OK, PhotoAnswer.SEVERITY_SOON, PhotoAnswer.SEVERITY_STOP)
        } ?: PhotoAnswer.SEVERITY_SOON
        val steps = json.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty()
        return PhotoAnswer(id, PhotoQuestion.LIGHT, ok = true, title = title, severity = severity, text = json.optString("meaning").trim(), steps = steps)
    }

    /** The booklet's lines, kinds the planner knows only, figures that make sense only; null when unusable. */
    fun parseBooklet(text: String, today: LocalDate): List<ServiceEntry>? {
        val json = jsonIn(text) ?: return null
        val list = json.optJSONArray("services") ?: return null
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val kind = UpkeepKind.entries.firstOrNull { it.name == o.optString("kind").trim().uppercase() } ?: return@mapNotNull null
            fun int(key: String, range: IntRange) = if (o.isNull(key)) null else o.optInt(key, -1).takeIf { it in range }
            val date = o.optString("done_date").trim().takeIf { it.isNotEmpty() }
                ?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
                ?.takeIf { !it.isAfter(today) && it.year >= 1970 }
            val entry = ServiceEntry(
                kind = kind.name,
                everyKm = int("every_km", 1_000..400_000),
                everyMonths = int("every_months", 1..240),
                doneDate = date?.toString(),
                doneKm = int("done_km", 0..2_000_000)
            )
            entry.takeIf { it.everyKm != null || it.everyMonths != null || it.doneDate != null || it.doneKm != null }
        }
    }

    fun buildingsSchema(): JSONObject {
        val building = JSONObject().put("type", "OBJECT").put(
            "properties",
            JSONObject()
                .put("side", JSONObject().put("type", "STRING").put("enum", JSONArray(listOf(BuildingLook.SIDE_LEFT, BuildingLook.SIDE_RIGHT))))
                .put("left", JSONObject().put("type", "NUMBER"))
                .put("right", JSONObject().put("type", "NUMBER"))
                .put("facade", JSONObject().put("type", "STRING"))
                .put("roof", JSONObject().put("type", "STRING"))
                .put("floors", JSONObject().put("type", "INTEGER"))
                .put("roof_shape", JSONObject().put("type", "STRING").put("enum", JSONArray(BuildingStyle.ROOFS)))
                .put("material", JSONObject().put("type", "STRING").put("enum", JSONArray(BuildingStyle.MATERIALS)))
                .put("window_spacing", JSONObject().put("type", "STRING").put("enum", JSONArray(SPACING.keys.toList())))
                .put("shops", JSONObject().put("type", "BOOLEAN"))
                .put("balconies", JSONObject().put("type", "BOOLEAN"))
        ).put("required", JSONArray(listOf("side", "left", "right", "facade", "roof", "floors", "roof_shape", "material", "window_spacing", "shops", "balconies")))
        val prop = JSONObject().put("type", "OBJECT").put(
            "properties",
            JSONObject()
                .put("kind", JSONObject().put("type", "STRING").put("enum", JSONArray(Props.ASKED)))
                .put("left", JSONObject().put("type", "NUMBER"))
                .put("right", JSONObject().put("type", "NUMBER"))
                .put("count", JSONObject().put("type", "INTEGER"))
                .put("colour", JSONObject().put("type", "STRING"))
                .put("side", JSONObject().put("type", "STRING").put("enum", JSONArray(listOf("left", "right"))))
        ).put("required", JSONArray(listOf("kind", "side", "left", "right", "count")))
        return JSONObject().put("type", "OBJECT")
            .put(
                "properties", JSONObject()
                    .put("buildings", JSONObject().put("type", "ARRAY").put("items", building))
                    .put("props", JSONObject().put("type", "ARRAY").put("items", prop))
            )
            .put("required", JSONArray(listOf("buildings", "props")))
    }

    fun buildings(): String = buildString {
        appendLine("This photo was taken through a car's windscreen, looking ahead along the street.")
        appendLine("List the buildings along the street that you can clearly see, each on its own, nearest first, at most $MAX_BUILDINGS. For each:")
        appendLine("- side: which side of the street it stands on, left or right.")
        appendLine("- left, right: where its front begins and ends across the photo, as fractions of the photo's width (0 = the photo's left edge, 1 = its right edge).")
        appendLine("- facade: the main colour of its walls, as #RRGGBB, as it would look in daylight (not the shadow's).")
        appendLine("- roof: the colour of its roof as #RRGGBB; a flat roof you cannot see: a slightly darker shade of the walls.")
        appendLine("- floors: its number of floors, ground floor included.")
        appendLine("- roof_shape: flat; gabled (two slopes, a triangle at each end); hipped (slopes on all four sides); mansard (steep lower slopes, often with dormer windows, as in Paris).")
        appendLine("- material: what its walls are made of or covered with: render (smooth plaster or paint), brick, stone, concrete, glass (curtain walls).")
        appendLine("- window_spacing: narrow (windows close together), normal, wide (few, far apart).")
        appendLine("- shops: true when its ground floor is mostly shop fronts.")
        appendLine("- balconies: true when most of its windows above the ground floor have balconies.")
        appendLine("Leave out what is not a building (trees, walls, fences, cars) and buildings too far or too hidden to make out. None: an empty list.")
        appendLine("Then list in props the street lamps, benches, trees, shrubs and flowers (beds, pots, planters) beside the street, and the walls, fences and hedges along the pavement (often in front of the houses), at most $MAX_PROPS entries:")
        appendLine("- kind: lamp, bench, tree, shrub, flowers, wall, fence or hedge.")
        appendLine("- side: which side of the street it stands on, left or right (on a bend, of the street, not of the photo).")
        appendLine("- left, right: where it spans across the photo, as fractions of the photo's width, as for buildings; for a wall, fence or hedge, where it begins and ends along the street.")
        appendLine("- count: how many: a row of 5 trees, or 3 lamps along the pavement, is one entry with count 5 or 3; 1 for a wall, fence or hedge.")
        append("- colour: for a wall or a fence, its main colour as #RRGGBB in daylight; otherwise empty. None: an empty list.")
    }

    /** The street's buildings one by one, colours, floors and places that make sense only; null when unusable. */
    fun parseBuildings(text: String): List<BuildingLook>? {
        val json = jsonIn(text) ?: return null
        val list = json.optJSONArray("buildings") ?: return null
        val colour = Regex("#[0-9A-Fa-f]{6}")
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val side = o.optString("side").trim().lowercase().takeIf { it == BuildingLook.SIDE_LEFT || it == BuildingLook.SIDE_RIGHT } ?: return@mapNotNull null
            val facade = o.optString("facade").trim().takeIf { colour.matches(it) } ?: return@mapNotNull null
            val roof = o.optString("roof").trim().takeIf { colour.matches(it) } ?: facade
            val floors = o.optInt("floors", 0).takeIf { it in 1..60 } ?: return@mapNotNull null
            fun oneOf(key: String, names: List<String>) = o.optString(key).trim().lowercase().takeIf { it in names } ?: names.first()
            // Its place across the photo, when it makes sense; else the side's as a whole.
            val x0 = o.optDouble("left", -1.0).toFloat()
            val x1 = o.optDouble("right", -1.0).toFloat()
            val placed = x0 in 0f..1f && x1 in 0f..1f && x1 > x0
            BuildingLook(
                side, facade.uppercase(), roof.uppercase(), floors,
                roofShape = oneOf("roof_shape", BuildingStyle.ROOFS),
                material = oneOf("material", BuildingStyle.MATERIALS),
                bayM = SPACING[o.optString("window_spacing").trim().lowercase()] ?: SPACING.getValue("normal"),
                shop = o.optBoolean("shops", false),
                balconies = o.optBoolean("balconies", false),
                x0 = if (placed) x0 else -1f,
                x1 = if (placed) x1 else -1f
            )
        }.take(MAX_BUILDINGS)
    }

    /** Street furniture and plants, rows counted as one: [PropLook]s that make sense only; none when unusable. */
    fun parseProps(text: String): List<PropLook> {
        val list = jsonIn(text)?.optJSONArray("props") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val kind = o.optString("kind").trim().lowercase().takeIf { it in Props.ASKED } ?: return@mapNotNull null
            val x0 = o.optDouble("left", -1.0).toFloat()
            val x1 = o.optDouble("right", -1.0).toFloat()
            if (x0 !in 0f..1f || x1 !in 0f..1f || x1 < x0) return@mapNotNull null
            val colour = o.optString("colour").trim().takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }?.uppercase().orEmpty()
            val side = o.optString("side").trim().lowercase().takeIf { it == "left" || it == "right" }.orEmpty()
            PropLook(kind, x0, x1, if (kind in Props.LINES) 1 else o.optInt("count", 1).coerceIn(1, MAX_COUNT), colour, side)
        }.take(MAX_PROPS)
    }

    private const val MAX_BUILDINGS = 10
    private const val MAX_PROPS = 15
    private const val MAX_COUNT = 12

    /** How far apart windows are, metres, by Gemini's word for it. */
    private val SPACING = linkedMapOf("normal" to 3f, "narrow" to 2.2f, "wide" to 4.2f)

    private fun jsonIn(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull()
    }
}

/**
 * What a booklet line changes in the servicing planner. Pure, so it's
 * unit-tested. Its interval figures replace the planner's (the booklet is
 * the maker's word); a figure it doesn't give keeps the planner's. Its
 * "done" counts only when later than the one logged: an old page read
 * again never puts the planner back.
 */
internal object BookletRules {

    fun interval(entry: ServiceEntry, kind: UpkeepKind, current: UpkeepInterval?): UpkeepInterval? {
        if (entry.everyKm == null && entry.everyMonths == null) return null
        return UpkeepInterval(kind, entry.everyKm ?: current?.everyKm, entry.everyMonths ?: current?.everyMonths, own = true)
    }

    fun done(entry: ServiceEntry, current: UpkeepDone?, zone: ZoneId): UpkeepDone? {
        val at = entry.doneDate?.let { runCatching { LocalDate.parse(it).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull() }
        val km = entry.doneKm
        if (at == null && km == null) return null
        val newer = when {
            current == null -> true
            at != null && current.at != null -> at > current.at
            km != null && current.km != null -> km > current.km
            else -> current.at == null && current.km == null
        }
        return if (newer) UpkeepDone(km = km, at = at) else null
    }
}

/** The live side, on the unit: one question at a time from the phone link. */
internal object PhotoAsk {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val BUDGET_MS = 60_000L

    /** Answers [q] through [reply] (the link's send), whatever happens. */
    fun answer(context: Context, q: PhotoQuestion, reply: (LinkMessage) -> Unit) {
        val app = context.applicationContext
        scope.launch {
            reply(ask(app, q))
        }
    }

    private suspend fun ask(app: Context, q: PhotoQuestion): PhotoAnswer {
        val res = AppLanguage.wrap(app).resources
        fun failed(why: String) = PhotoAnswer(q.id, q.kind, ok = false, error = why)
        val jpeg = runCatching { Base64.getDecoder().decode(q.jpeg) }.getOrNull()
            ?.takeIf { it.isNotEmpty() && it.size <= PhotoQuestion.MAX_BYTES }
            ?: return failed(res.getString(R.string.photo_error_picture))
        val config = AiSettings.load(app)
        if (!config.textReady) return failed(res.getString(R.string.ai_note_no_key))
        if (q.kind == PhotoQuestion.BUILDINGS) {
            val reply = AiClient.generate(config, PhotoPrompt.buildings(), PhotoPrompt.buildingsSchema(), budgetMs = BUDGET_MS, audio = jpeg, audioMime = "image/jpeg")
                .getOrElse { return failed(AiMechanic.describe(app, it)) }
            val looks = PhotoPrompt.parseBuildings(reply.text) ?: return failed(res.getString(R.string.ai_error_unreadable))
            return PhotoAnswer(q.id, q.kind, ok = true, buildings = looks, props = PhotoPrompt.parseProps(reply.text))
        }
        val car = CarProfileStore.current.promptDescription()
        val light = q.kind != PhotoQuestion.BOOKLET
        val prompt = if (light) PhotoPrompt.light(car, config.language) else PhotoPrompt.booklet(car)
        val schema = if (light) PhotoPrompt.lightSchema() else PhotoPrompt.bookletSchema()
        val reply = AiClient.generate(config, prompt, schema, budgetMs = BUDGET_MS, audio = jpeg, audioMime = "image/jpeg")
            .getOrElse { return failed(AiMechanic.describe(app, it)) }
        if (light) return PhotoPrompt.parseLight(reply.text, q.id) ?: failed(res.getString(R.string.ai_error_unreadable))
        val entries = PhotoPrompt.parseBooklet(reply.text, LocalDate.now()) ?: return failed(res.getString(R.string.ai_error_unreadable))
        if (entries.isEmpty()) return failed(res.getString(R.string.photo_booklet_nothing))
        // Named in the launcher's language, for the phone to show.
        val named = entries.map { e -> e.copy(label = UpkeepKind.valueOf(e.kind).let { res.getString(it.labelRes) }) }
        return PhotoAnswer(q.id, q.kind, ok = true, services = named)
    }

    /** The booklet lines the driver checked on the phone, into the servicing planner. */
    fun keep(entries: List<ServiceEntry>) {
        val zone = ZoneId.systemDefault()
        entries.forEach { e ->
            val kind = UpkeepKind.entries.firstOrNull { it.name == e.kind } ?: return@forEach
            val state = Maintenance.state.value
            BookletRules.interval(e, kind, state.plan.firstOrNull { it.kind == kind })?.let(Maintenance::setInterval)
            BookletRules.done(e, state.done[kind], zone)?.let { Maintenance.setDone(kind, it) }
        }
    }
}
