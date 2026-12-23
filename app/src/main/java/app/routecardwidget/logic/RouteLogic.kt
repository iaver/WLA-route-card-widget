package app.routecardwidget.logic

import app.routecardwidget.R
import app.routecardwidget.data.AccessStep
import app.routecardwidget.data.ActiveWindow
import app.routecardwidget.data.LineColor
import app.routecardwidget.data.Outage
import app.routecardwidget.data.RouteAttrs
import app.routecardwidget.data.RouteLeg
import app.routecardwidget.data.RouteStop
import app.routecardwidget.data.RouteTransfer
import app.routecardwidget.data.RouteTrip
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/*
 * Pure helpers, ported from the integration's route card (src/utils/route.ts,
 * src/utils/config.ts, src/utils/mot.ts, src/utils/map-url.ts). Same rules,
 * same thresholds, so the widget says what the card says.
 */

val VIENNA: ZoneId = ZoneId.of("Europe/Vienna")

const val ATTRIBUTION_FALLBACK = "Datenquelle: Wiener Linien (data.wien.gv.at), CC BY 4.0"

/** A connection counts as still ahead until this long after it leaves. */
const val DEPARTED_GRACE_MS = 30_000L

/** At most this many disruption notices per trip (lift outages come on top). */
const val MAX_NOTICES = 2

/** Up to this headway a line counts as frequent: "alle 3 min". */
private const val FREQUENT_HEADWAY_MINUTES = 5

const val NIGHTLINE_BG = 0xFF1B1464.toInt()
const val NIGHTLINE_FG = 0xFFFEF200.toInt()

/** HA's default `--primary-color`, the card's fallback line colour. */
const val FALLBACK_LINE_BG = 0xFF03A9F4.toInt()

/** Epoch ms of an ISO timestamp. Timetable stamps carry their Vienna offset;
 *  one without an offset is read as Vienna wall-clock time. */
fun parseIso(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    return runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(iso).toEpochMilli() }
        .recoverCatching { LocalDateTime.parse(iso).atZone(VIENNA).toInstant().toEpochMilli() }
        .getOrNull()
}

/** Whole minutes until `iso`, never negative; floors, so "1 min" never shows
 *  after the vehicle has gone. */
fun minutesUntil(iso: String?, nowMs: Long): Int? {
    val ts = parseIso(iso) ?: return null
    return maxOf(0, floor((ts - nowMs) / 60_000.0).toInt())
}

/** HH:MM as written in the stamp: the timetable's Vienna wall clock, whatever
 *  zone the phone is in (station signage shows Vienna time). */
fun clockOf(iso: String?): String {
    if (iso == null) return ""
    return Regex("T(\\d{2}:\\d{2})").find(iso)?.groupValues?.get(1) ?: ""
}

/** HH:MM in Vienna for any instant (e.g. the UTC `fetched_at`). */
fun viennaClock(ms: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(ms).atZone(VIENNA))

fun viennaClock(iso: String?): String = parseIso(iso)?.let(::viennaClock) ?: ""

/** HH:MM in Vienna, rounded to the nearest minute (live estimates carry seconds). */
fun roundedClock(iso: String?): String {
    val ts = parseIso(iso) ?: return ""
    return viennaClock((ts / 60_000.0).roundToLong() * 60_000)
}

/**
 * A route sensor that has planned nothing yet: the integration (2.7.0 and later) shows it
 * while its first refresh after a restart is still running. Every answer has a `fetched_at`.
 */
fun awaitsFirstPlan(attrs: RouteAttrs?): Boolean =
    attrs != null && attrs.active == true && attrs.fetched_at.isNullOrEmpty()

/** The connections still ahead, best first. A plan for a chosen time keeps them all. */
fun upcomingTrips(attrs: RouteAttrs?, nowMs: Long): List<RouteTrip> {
    val trips = attrs?.trips ?: return emptyList()
    val planned = !attrs.planned_for.isNullOrEmpty()
    return trips.filter { trip ->
        if (trip.cancelled) return@filter false
        if (planned) return@filter true
        val ts = parseIso(trip.departure)
        ts == null || ts >= nowMs - DEPARTED_GRACE_MS
    }
}

fun transitLegs(trip: RouteTrip): List<RouteLeg> = trip.legs.filter { !it.walk && !it.line.isNullOrEmpty() }

/** Planned and expected clock of a stop running late, or null. */
data class Delayed(val planned: String, val expected: String)

fun delayedClock(stop: RouteStop): Delayed? {
    val planned = parseIso(stop.planned) ?: return null
    val estimated = parseIso(stop.estimated) ?: return null
    if (estimated <= planned) return null
    val expected = roundedClock(stop.estimated)
    val plannedClock = clockOf(stop.planned)
    return if (expected.isNotEmpty() && expected != plannedClock) Delayed(plannedClock, expected) else null
}

sealed interface RideFrequency {
    data class Every(val minutes: Int) : RideFrequency
    data class Upcoming(val times: List<String>) : RideFrequency
}

fun rideFrequency(leg: RouteLeg): RideFrequency? {
    val headway = leg.headway_minutes
    val next = (leg.next_departures ?: emptyList()).map(::clockOf).filter { it.isNotEmpty() }
    if (headway != null && headway <= FREQUENT_HEADWAY_MINUTES) return RideFrequency.Every(headway)
    if (next.isNotEmpty()) return RideFrequency.Upcoming(next)
    if (headway != null) return RideFrequency.Every(headway)
    return null
}

/** A ride's identity across refreshes. */
fun rideKey(leg: RouteLeg): String =
    listOf(leg.line ?: "", leg.direction ?: "", leg.origin.stop_id ?: "", leg.origin.planned ?: "").joinToString("|")

/** A connection's identity across refreshes. */
fun tripKey(trip: RouteTrip): String {
    val rides = transitLegs(trip).map(::rideKey)
    return if (rides.isNotEmpty()) rides.joinToString(">") else "walk|${trip.departure}"
}

/** First later departure of the next ride that can still be reached when a
 *  change no longer fits. */
fun catchableDeparture(arriving: RouteLeg, transfer: RouteTransfer, departing: RouteLeg): String? {
    if (transfer.risk != "at_risk") return null
    val arrival = parseIso(arriving.destination.estimated ?: arriving.destination.planned) ?: return null
    val ready = arrival + transfer.walk_minutes * 60_000L
    return departing.next_departures?.firstOrNull { (parseIso(it) ?: Long.MIN_VALUE) >= ready }
}

/** Same stop by DIVA or by coordinates; names don't count. */
fun sameStop(a: RouteStop, b: RouteStop): Boolean {
    if (!a.stop_id.isNullOrEmpty() && a.stop_id == b.stop_id) return true
    return a.latitude != null && a.longitude != null && a.latitude == b.latitude && a.longitude == b.longitude
}

/** Lifts and stairs on the walk before the first ride ("start") or after the last ("end"). */
fun walkAccess(trip: RouteTrip, start: Boolean): List<AccessStep> {
    val legs = if (start) trip.legs else trip.legs.reversed()
    val steps = mutableListOf<AccessStep>()
    for (leg in legs) {
        if (!leg.walk) break
        steps += leg.access ?: emptyList()
    }
    return if (start) steps else steps.reversed()
}

fun tripAccessSteps(trip: RouteTrip): List<AccessStep> =
    trip.legs.flatMap { it.access ?: emptyList() } + trip.transfers.flatMap { it.access ?: emptyList() }

fun accessIcon(step: AccessStep): Int = when (step.kind) {
    "elevator" -> R.drawable.ic_elevator_passenger
    "stairs" -> R.drawable.ic_stairs
    "escalator" -> R.drawable.ic_escalator
    "ramp" -> if (step.level == "down") R.drawable.ic_slope_downhill else R.drawable.ic_slope_uphill
    else -> R.drawable.ic_walk
}

/** The string key for a step ("access_elevator_down"), or null for a kind without words. */
fun accessKey(step: AccessStep): String? {
    if (step.kind !in setOf("elevator", "stairs", "escalator", "ramp")) return null
    return when (step.level) {
        "up" -> "access_${step.kind}_up"
        "down" -> "access_${step.kind}_down"
        else -> "access_${step.kind}"
    }
}

fun riskIcon(risk: String): Int = when (risk) {
    "at_risk" -> R.drawable.ic_alert_circle_outline
    "tight" -> R.drawable.ic_clock_alert_outline
    else -> R.drawable.ic_check_circle_outline
}

/** Lift outages at a station this trip takes a lift at. */
fun liftOutages(trip: RouteTrip, attrs: RouteAttrs): List<Outage> {
    val stations = tripAccessSteps(trip)
        .filter { it.kind == "elevator" && !it.stop_id.isNullOrEmpty() }
        .mapNotNull { it.stop_id }
        .toSet()
    return (attrs.elevator_info ?: emptyList()).filter { o -> (o.stop_ids ?: emptyList()).any { it in stations } }
}

/** Whether an escalator step has an outage to answer for (station + direction). */
fun escalatorOut(step: AccessStep, outages: List<Outage>): Boolean {
    if (step.kind != "escalator" || step.stop_id.isNullOrEmpty()) return false
    return outages.any { o ->
        if (step.stop_id !in (o.stop_ids ?: emptyList())) return@any false
        val runs = o.direction
        runs.isNullOrEmpty() || runs == "both" || step.level.isNullOrEmpty() || runs == step.level
    }
}

fun escalatorOutages(trip: RouteTrip, attrs: RouteAttrs): List<Outage> {
    val steps = tripAccessSteps(trip)
    return (attrs.escalator_info ?: emptyList()).filter { o -> steps.any { escalatorOut(it, listOf(o)) } }
}

/** Whether this access step is broken: a lift at a station with a lift outage,
 *  or an escalator matching an escalator outage. */
fun accessOut(step: AccessStep, attrs: RouteAttrs): Boolean {
    val brokenLiftStations = (attrs.elevator_info ?: emptyList()).flatMap { it.stop_ids ?: emptyList() }.toSet()
    return (step.kind == "elevator" && !step.stop_id.isNullOrEmpty() && step.stop_id in brokenLiftStations) ||
        escalatorOut(step, attrs.escalator_info ?: emptyList())
}

/** A notice above the strand: lift/escalator outages first, then disruptions on the trip's lines. */
data class Notice(val title: String, val detail: String)

fun notices(trip: RouteTrip, attrs: RouteAttrs, strings: Strings): List<Notice> {
    val lines = transitLegs(trip).map { it.line ?: "" }.toSet()
    fun detailOf(o: Outage) = listOf(o.description, o.reason)
        .map { (it ?: "").replace(Regex("\\s+"), " ").trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" · ")
    val outages = liftOutages(trip, attrs).map {
        Notice(strings.t("lift_out_notice", "station" to (it.station ?: "")), detailOf(it))
    } + escalatorOutages(trip, attrs).map {
        Notice(strings.t("escalator_out_notice", "station" to (it.station ?: "")), detailOf(it))
    }
    val disruptions = (attrs.traffic_info ?: emptyList())
        .filter { n -> (n.related_lines ?: emptyList()).any { it in lines } }
        .map { Notice(it.title ?: "", "") }
    return (outages + disruptions).take(MAX_NOTICES + outages.size)
}

/** A line chip's colours: NightLines navy/yellow, else the GTFS palette, else HA blue. */
data class ChipColors(val bg: Int, val fg: Int?)

fun chipPalette(line: String, lineColors: Map<String, LineColor>?): ChipColors {
    val upper = line.uppercase()
    if (Regex("^N\\d").containsMatchIn(upper)) return ChipColors(NIGHTLINE_BG, NIGHTLINE_FG)
    val gtfs = lineColors?.get(line) ?: lineColors?.get(upper)
    val bg = gtfs?.bg?.let(::hexColor)
    if (bg != null) return ChipColors(bg, gtfs.fg?.let(::hexColor))
    return ChipColors(FALLBACK_LINE_BG, null)
}

fun hexColor(hex: String): Int? {
    val clean = hex.trim().removePrefix("#")
    if (!Regex("^[0-9a-fA-F]{6}$").matches(clean)) return null
    return (0xFF000000 or clean.toLong(16)).toInt()
}

/** Vehicle icon for a leg: S + number is always the S-Bahn. */
fun legTypeIcon(type: String?, line: String?): Int? {
    if (line != null && Regex("^S\\d", RegexOption.IGNORE_CASE).containsMatchIn(line)) return R.drawable.ic_train
    return when (type) {
        "ptTrain", "ptTrainS" -> R.drawable.ic_train
        "ptBusRegion", "ptBusOnDemand", "ptBusCity", "ptBusNight" -> R.drawable.ic_bus
        "ptCableCar" -> R.drawable.ic_gondola
        "ptShip" -> R.drawable.ic_ferry
        "ptMetro" -> R.drawable.ic_subway_variant
        "ptTram" -> R.drawable.ic_tram
        "ptTramWLB" -> R.drawable.ic_tram_side
        else -> null
    }
}

/** "Gleis 2" for U-Bahn and trains, "Steig A" otherwise. */
fun platformText(leg: RouteLeg, strings: Strings): String {
    val platform = leg.origin.platform
    if (platform.isNullOrEmpty()) return ""
    val track = leg.type == "ptMetro" || leg.type?.startsWith("ptTrain") == true
    return strings.t(if (track) "platform_track" else "platform_stop", "p" to platform)
}

/** "06:30–09:00", or "" when no window is set. */
fun windowRange(window: ActiveWindow?): String {
    val from = window?.from ?: return ""
    val to = window.to ?: return ""
    return "${from.take(5)}–${to.take(5)}"
}

private val WEEKDAY_ORDER = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

/** Short weekday names for a window's days, runs of three or more collapsed ("Mo.–Fr."). */
fun windowDays(window: ActiveWindow?, lang: String): String {
    val days = (window?.days ?: emptyList()).filter { it in WEEKDAY_ORDER }
    if (days.isEmpty() || days.size == 7) return ""
    val locale = if (lang == "en") Locale.UK else Locale.forLanguageTag("de-AT")
    fun name(i: Int): String {
        val raw = java.time.DayOfWeek.of(i + 1).getDisplayName(TextStyle.SHORT, locale)
        // Intl prints "Mo." in de-AT; java.time may omit the dot.
        return if (lang == "en" || raw.endsWith(".")) raw else "$raw."
    }
    val indices = WEEKDAY_ORDER.indices.filter { WEEKDAY_ORDER[it] in days }
    val parts = mutableListOf<String>()
    var start = 0
    while (start < indices.size) {
        var end = start
        while (end + 1 < indices.size && indices[end + 1] == indices[end] + 1) end++
        val run = indices.subList(start, end + 1)
        if (run.size >= 3) parts += "${name(run.first())}–${name(run.last())}" else parts += run.map(::name)
        start = end + 1
    }
    return parts.joinToString(", ")
}

/** "2026-09-15T07:35" on the Vienna clock for one exact instant. */
fun viennaInputAt(ms: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").format(Instant.ofEpochMilli(ms).atZone(VIENNA))

/** Now on the Vienna clock rounded up to the next five minutes. */
fun viennaInputValue(nowMs: Long): String {
    val step = 5 * 60_000L
    return viennaInputAt(((nowMs + step - 1) / step) * step)
}

fun isInputDateTime(value: String): Boolean = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}$").matches(value)

/** Epoch ms of a "YYYY-MM-DDTHH:MM" Vienna wall-clock value. */
fun viennaInputToMs(value: String): Long? =
    runCatching { LocalDateTime.parse(value).atZone(VIENNA).toInstant().toEpochMilli() }.getOrNull()

/** When someone at a change could board again: arrival + walk, never in the past. */
fun replanDeparture(arrival: RouteStop, walkMinutes: Int, nowMs: Long): String? {
    val ts = parseIso(arrival.estimated ?: arrival.planned) ?: return null
    return viennaInputAt(maxOf(ts + maxOf(walkMinutes, 0) * 60_000L, nowMs))
}

/** Calendar days from today to the day of `iso` on the Vienna clock. */
fun viennaDayOffset(iso: String?, nowMs: Long): Long? {
    val ts = parseIso(iso) ?: return null
    fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(VIENNA).toLocalDate()
    return java.time.temporal.ChronoUnit.DAYS.between(day(nowMs), day(ts))
}

/** "Di., 15.09." / "Tue, 15/09". */
fun viennaShortDate(iso: String, lang: String): String {
    val ts = parseIso(iso) ?: return ""
    val date = Instant.ofEpochMilli(ts).atZone(VIENNA)
    return if (lang == "en") {
        DateTimeFormatter.ofPattern("EEE, dd/MM", Locale.UK).format(date)
    } else {
        val wd = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.forLanguageTag("de-AT"))
        "${if (wd.endsWith(".")) wd else "$wd."}, ${DateTimeFormatter.ofPattern("dd.MM.").format(date)}"
    }
}

/** A pin's target: Vienna's city map at the stop, or an OpenStreetMap search by name. */
fun stopMapUrl(name: String?, lat: Double?, lon: Double?): String? {
    if (lat != null && lon != null) return "https://stadtplan.wien.gv.at/#/@$lon,$lat,17.5,0,0,standard/themes"
    if (!name.isNullOrBlank()) {
        return "https://www.openstreetmap.org/search?query=" +
            URLEncoder.encode("$name, Wien", "UTF-8").replace("+", "%20")
    }
    return null
}

/** The transfer's grade in words. */
fun riskText(transfer: RouteTransfer, strings: Strings): String = when (transfer.risk) {
    "at_risk" -> strings.t("risk_at_risk", "n" to abs(transfer.slack_minutes))
    "tight" -> strings.t("risk_tight", "n" to transfer.slack_minutes)
    else -> strings.t("risk_ok", "n" to transfer.slack_minutes)
}

/** The change in a trip with the least slack. */
fun worstTransfer(trip: RouteTrip): RouteTransfer? = trip.transfers.minByOrNull { it.slack_minutes }

fun changesText(trip: RouteTrip, strings: Strings): String = when (trip.interchanges) {
    0 -> strings.t("direct")
    1 -> strings.t("changes_one")
    else -> strings.t("changes_many", "n" to trip.interchanges)
}

/** "24 min, 1 Umstieg". */
fun heroSub(trip: RouteTrip, strings: Strings): String = listOfNotNull(
    trip.duration_minutes?.let { strings.t("minutes", "n" to it) },
    changesText(trip, strings),
).filter { it.isNotEmpty() }.joinToString(", ")

fun dayText(iso: String?, nowMs: Long, strings: Strings): String = when (viennaDayOffset(iso, nowMs)) {
    0L -> strings.t("day_today")
    1L -> strings.t("day_tomorrow")
    else -> if (iso != null) viennaShortDate(iso, strings.lang) else ""
}
