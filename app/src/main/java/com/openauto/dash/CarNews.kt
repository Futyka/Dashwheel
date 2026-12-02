package com.openauto.dash

import android.content.Context
import android.content.res.Resources
import com.openauto.dash.link.CarNotice
import com.openauto.dash.link.CarNotices
import com.openauto.dash.link.LinkMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * What the phone should tell the driver once out of the car: servicing
 * coming up or overdue (the inspection included), the engine's fault codes,
 * a battery found weak at rest, the particulate filter needing a long drive.
 * On the car these are said at start-up or on the tiles; on the phone they
 * become notifications ([CarNotice]), so a reminder is still there on the
 * day the garage can be called. Written in the launcher's language.
 */
internal object CarNews {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var appContext: Context? = null

    private val _notices = MutableStateFlow<List<CarNotice>>(emptyList())
    val notices: StateFlow<List<CarNotice>> = _notices.asStateFlow()

    /** A weak battery at rest, kept for the day it was found: it is news until the phone has heard it. */
    private val battery = MutableStateFlow<CarNotice?>(null)

    /** Starts once for the process, after [Maintenance], [AiMechanic] and [CarCare] have their context; main thread. */
    fun start(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        scope.launch {
            // Only the filter's streak of the car-care state: the whole state changes at every reading
            // (ten a second with the adapter), and each change built every notice again on the main thread.
            val streak = CarCare.state.map { it.filter.shortStreak }.distinctUntilChanged()
            combine(Maintenance.state, AiMechanic.state, streak, battery, SensorWatch.findings) { upkeep, mechanic, shortStreak, weak, drifts ->
                val res = AppLanguage.wrap(context.applicationContext).resources
                val now = System.currentTimeMillis()
                buildList {
                    addAll(upkeepNotices(res, upkeep.statuses(now), now))
                    // Once the mechanic has answered, or can't: the notice is sent once per set of codes,
                    // and one made as the scan ended never carried the summary that came seconds later.
                    if (faultSettled(mechanic.diagnosis != null, mechanic.note != null)) {
                        faultNotice(res, mechanic.codes, mechanic.diagnosis?.summary, now)?.let(::add)
                    }
                    filterNotice(res, shortStreak, now)?.let(::add)
                    weak?.let(::add)
                    addAll(driftNotices(res, drifts))
                }
            }.distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }.collect { _notices.value = it }
        }
    }

    /** Whether the fault codes' explanation is in, or known not to come (no key, a refusal): the notice waits for it. */
    internal fun faultSettled(explained: Boolean, unavailable: Boolean): Boolean = explained || unavailable

    /** [AiMechanic]'s live watch found the battery weak with the engine off. */
    fun weakBattery(volts: Double) {
        val context = appContext ?: return
        val res = AppLanguage.wrap(context).resources
        val now = System.currentTimeMillis()
        battery.value = CarNotice(
            id = "battery-${now / DAY_MS}",
            kind = CarNotice.BATTERY,
            title = res.getString(R.string.news_battery_title),
            text = res.getString(R.string.news_battery_text, String.format(Locale.getDefault(), "%.1f", volts)),
            at = now
        )
    }

    /** Runs for as long as the link is up (cancel it when the link ends): every notice now, and again at each change. */
    suspend fun report(send: (LinkMessage) -> Unit) {
        notices.collect { send(CarNotices(it)) }
    }

    /** Servicing SOON or DUE, one notice per item and stage: a new stage is new news. */
    private fun upkeepNotices(res: Resources, dues: List<UpkeepDue>, now: Long): List<CarNotice> =
        dues.filter { it.stage == UpkeepStage.SOON || it.stage == UpkeepStage.DUE }.map { d ->
            CarNotice(
                id = "upkeep-${d.kind.name}-${d.stage.name}",
                kind = CarNotice.UPKEEP,
                title = res.getString(if (d.stage == UpkeepStage.DUE) R.string.news_upkeep_due else R.string.news_upkeep_soon, res.getString(d.kind.labelRes)),
                text = UpkeepRules.line(d, Units.current.value).text(res),
                at = now
            )
        }

    /** The codes of the last scan, with the mechanic's summary when there is one. */
    private fun faultNotice(res: Resources, codes: List<String>?, summary: String?, now: Long): CarNotice? {
        if (codes.isNullOrEmpty()) return null
        return CarNotice(
            id = "fault-" + codes.sorted().joinToString("-"),
            kind = CarNotice.FAULT,
            title = res.getString(R.string.news_fault_title, codes.joinToString(", ")),
            text = summary?.takeIf { it.isNotBlank() } ?: res.getString(R.string.news_fault_text),
            at = now
        )
    }

    /** A reading the sensor watch found drifting, one notice per reading and the day it was found. */
    private fun driftNotices(res: Resources, drifts: List<WatchFinding>): List<CarNotice> = drifts.map { f ->
        val units = Units.current.value
        val locale = Locale.getDefault()
        CarNotice(
            id = "drift-${f.signal.name}-${f.at / DAY_MS}",
            kind = CarNotice.SENSOR,
            title = res.getString(R.string.news_drift_title, res.getString(f.signal.labelRes)),
            text = res.getString(R.string.news_drift_text, WatchLines.value(f.signal, f.recent, locale, units), WatchLines.value(f.signal, f.usual, locale, units)),
            at = f.at
        )
    }

    /** Short drives piling up on a filter car: said once the streak is long enough to matter, again every few more. */
    private fun filterNotice(res: Resources, streak: Int, now: Long): CarNotice? {
        if (!CarProfileStore.current.particleFilter || streak < FILTER_STREAK) return null
        return CarNotice(
            id = "filter-${streak / FILTER_STEP}",
            kind = CarNotice.FILTER,
            title = res.getString(R.string.news_filter_title),
            text = res.getString(R.string.news_filter_text, streak),
            at = now
        )
    }

    private const val DAY_MS = 24 * 3_600_000L
    private const val FILTER_STREAK = 5
    private const val FILTER_STEP = 5
}
