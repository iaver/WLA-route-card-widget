package dev.hawl.routewidget.logic

import dev.hawl.routewidget.R
import dev.hawl.routewidget.data.AdhocState
import dev.hawl.routewidget.data.PageStep
import dev.hawl.routewidget.data.RouteAttrs
import dev.hawl.routewidget.data.RouteTrip
import kotlin.math.ceil
import kotlin.random.Random

/*
 * Ad-hoc planning ("Verbindung suchen"), ported from the route card: the same
 * refresh cadence, the same paging rules for "Früher" / "Später", the same
 * error table. The fair-use numbers are the integration's measured ones and
 * must not be loosened here.
 */

/** Refresh cadence while the widget is on screen. */
const val ADHOC_REFRESH_MS = 120_000L

/** Never refresh sooner than this after the best connection leaves. */
const val ADHOC_ROLLOVER_FLOOR_MS = 60_000L

/** No interaction for this long pauses refreshing. */
const val ADHOC_IDLE_MS = 30 * 60_000L

/** Wait after an upstream failure that didn't say how long. */
const val ADHOC_RETRY_MS = 60_000L

/** A plan for a chosen time refreshes this often. */
const val ADHOC_PLANNED_REFRESH_MS = 10 * 60_000L

/** The pager speaks up once this few fresh plans are left. */
const val ADHOC_REQUESTS_NOTE_AT = 2

/** How long a step back to an answered question can go out with the budget spent. */
const val ADHOC_HELD_MS = 270_000L

const val ADHOC_NOT_LOADED_RETRY_MS = 60_000L
const val ADHOC_NO_TIMETABLE_RETRY_MS = 10 * 60_000L

private val ROLLOVER_SPREAD_MS = 2_000L..30_000L

fun rolloverJitter(random: Random = Random.Default): Long =
    random.nextLong(ROLLOVER_SPREAD_MS.first, ROLLOVER_SPREAD_MS.last + 1)

/** When to refresh next: after the best connection departs, within [floor, cadence]. */
fun adhocRefreshDelay(trips: List<RouteTrip>, nowMs: Long, jitterMs: Long = rolloverJitter()): Long {
    val next = trips.asSequence()
        .filter { !it.cancelled && it.departure != null }
        .mapNotNull { parseIso(it.departure) }
        .firstOrNull { it + DEPARTED_GRACE_MS > nowMs }
        ?: return ADHOC_REFRESH_MS
    val untilRollover = next + DEPARTED_GRACE_MS + jitterMs - nowMs
    return minOf(ADHOC_REFRESH_MS, maxOf(ADHOC_ROLLOVER_FLOOR_MS, untilRollover))
}

/** When to refresh after a plan arrived; a stale plan waits for `retry_after`. */
fun adhocPlanRefreshDelay(plan: RouteAttrs, nowMs: Long, jitterMs: Long = rolloverJitter()): Long {
    val base = if (!plan.planned_for.isNullOrEmpty()) {
        ADHOC_PLANNED_REFRESH_MS
    } else {
        adhocRefreshDelay(plan.trips ?: emptyList(), nowMs, jitterMs)
    }
    val retryAfter = if (plan.stale == true) plan.retry_after else null
    return if (retryAfter != null && retryAfter > 0) maxOf(base, (retryAfter * 1000).toLong()) else base
}

/** How the widget presents one backend error and whether it retries. */
data class ErrorSpec(
    val icon: Int,
    val title: String,
    val detail: String? = null,
    /** COUNTDOWN: after `retry_after` (or ADHOC_RETRY_MS); a number: quietly after that; null: wait for the user. */
    val retry: Retry,
)

sealed interface Retry {
    data object Countdown : Retry
    data class After(val ms: Long) : Retry
    data object Never : Retry
}

private val ERRORS: Map<String, ErrorSpec> = mapOf(
    "same_stop" to ErrorSpec(
        R.drawable.ic_map_marker_alert_outline, "adhoc_error_same_stop", "adhoc_error_same_stop_detail", Retry.Never,
    ),
    "rate_limited" to ErrorSpec(R.drawable.ic_timer_sand, "adhoc_error_rate_limited", null, Retry.Countdown),
    "not_loaded" to ErrorSpec(
        R.drawable.ic_power_plug_off_outline,
        "adhoc_error_not_loaded",
        "adhoc_error_not_loaded_detail",
        Retry.After(ADHOC_NOT_LOADED_RETRY_MS),
    ),
    "invalid_stop" to ErrorSpec(
        R.drawable.ic_map_marker_question_outline,
        "adhoc_error_invalid_stop",
        "adhoc_error_invalid_stop_detail",
        Retry.Never,
    ),
    "catalogue_unavailable" to ErrorSpec(R.drawable.ic_cloud_off_outline, "adhoc_error_catalogue", null, Retry.Countdown),
    "upstream" to ErrorSpec(R.drawable.ic_cloud_off_outline, "adhoc_error_upstream", null, Retry.Countdown),
)

private val QUERY_ERRORS: Map<String, ErrorSpec> = mapOf(
    "route_too_close" to ErrorSpec(
        R.drawable.ic_map_marker_distance, "adhoc_error_too_close", "adhoc_error_too_close_detail", Retry.Never,
    ),
    "route_stop_invalid" to ErrorSpec(
        R.drawable.ic_map_marker_question_outline,
        "adhoc_error_stop_unknown",
        "adhoc_error_stop_unknown_detail",
        Retry.Never,
    ),
    "route_outside_timetable" to ErrorSpec(
        R.drawable.ic_calendar_remove_outline,
        "adhoc_error_no_timetable",
        "adhoc_error_no_timetable_detail",
        Retry.After(ADHOC_NO_TIMETABLE_RETRY_MS),
    ),
)

private val QUERY_FALLBACK = ErrorSpec(
    R.drawable.ic_map_marker_alert_outline, "adhoc_error_refused", "adhoc_error_refused_detail", Retry.Never,
)
private val UNKNOWN = ErrorSpec(R.drawable.ic_alert_circle_outline, "adhoc_error_unknown", null, Retry.Countdown)

fun adhocErrorSpec(code: String, translationKey: String?): ErrorSpec {
    if (code == "invalid_query") return translationKey?.let { QUERY_ERRORS[it] } ?: QUERY_FALLBACK
    return ERRORS[code] ?: UNKNOWN
}

/** After how long to retry on its own, or null to wait for the user. */
fun adhocRetryDelay(spec: ErrorSpec, retryAfterSeconds: Double?): Long? = when (val r = spec.retry) {
    Retry.Countdown -> (maxOf(1.0, retryAfterSeconds ?: (ADHOC_RETRY_MS / 1000.0)) * 1000).toLong()
    is Retry.After -> r.ms
    Retry.Never -> null
}

/** Identifies what is being asked (route card `_queryKey`). */
fun queryKey(from: String?, to: String?, step: PageStep, stepFree: Boolean): String {
    val whenPart = if (step.timeMode == AdhocState.TIME_NOW) "now" else "${step.timeMode}@${step.whenText}"
    return "${from ?: ""}>${to ?: ""}|$whenPart|${if (stepFree) "step-free" else ""}"
}

fun AdhocState.currentStep(): PageStep = PageStep(timeMode, whenText)

fun AdhocState.queryKey(stepFree: Boolean, step: PageStep = currentStep()): String =
    queryKey(from?.value, to?.value, step, stepFree)

/** Whether the plan on screen answers the question asked. */
fun answered(adhoc: AdhocState, plan: RouteAttrs?, stepFree: Boolean): Boolean =
    plan != null && adhoc.planKey == adhoc.queryKey(stepFree)

/** The connection "Früher" / "Später" step from. */
fun pageBase(adhoc: AdhocState, plan: RouteAttrs?, stepFree: Boolean, nowMs: Long): RouteTrip? =
    if (answered(adhoc, plan, stepFree)) upcomingTrips(plan, nowMs).firstOrNull() else null

fun canGoEarlier(adhoc: AdhocState, plan: RouteAttrs?, stepFree: Boolean, nowMs: Long): Boolean {
    if (!answered(adhoc, plan, stepFree)) return false
    return adhoc.pageHistory.isNotEmpty() ||
        (pageBase(adhoc, plan, stepFree, nowMs) != null && adhoc.timeMode != AdhocState.TIME_NOW)
}

/** "Später": departing the minute after the best one leaves, by the timetable. */
fun laterStep(adhoc: AdhocState, plan: RouteAttrs?, stepFree: Boolean, nowMs: Long): PageStep? {
    val best = pageBase(adhoc, plan, stepFree, nowMs) ?: return null
    val leaves = parseIso(best.legs.firstOrNull()?.origin?.planned ?: best.departure) ?: return null
    return PageStep(AdhocState.TIME_DEPART, viennaInputAt(leaves + 60_000))
}

/** "Früher": back through the "Später" steps first, then the one arriving before this one. */
fun earlierStep(adhoc: AdhocState, plan: RouteAttrs?, stepFree: Boolean, nowMs: Long): PageStep? {
    if (!canGoEarlier(adhoc, plan, stepFree, nowMs)) return null
    adhoc.pageHistory.lastOrNull()?.let { return it }
    val best = pageBase(adhoc, plan, stepFree, nowMs) ?: return null
    val arrives = listOf(best.legs.lastOrNull()?.destination?.planned, best.arrival)
        .mapNotNull(::parseIso)
        .minOrNull() ?: return null
    return PageStep(AdhocState.TIME_ARRIVE, viennaInputAt(arrives - 60_000))
}

/** Seconds from `now` to `at`, rounded up; 0 once passed. */
fun secondsUntil(at: Long?, nowMs: Long): Long = if (at == null || at <= nowMs) 0 else ceil((at - nowMs) / 1000.0).toLong()

/** Seconds until the pager may ask for a fresh plan again; 0 once it may. */
fun pagerWait(adhoc: AdhocState, nowMs: Long): Long =
    if (adhoc.requestsLeft == 0) secondsUntil(adhoc.requestsNextAtMs, nowMs) else 0

/** Whether `step` needs a fresh plan the budget can't give yet. */
fun mustWait(adhoc: AdhocState, step: PageStep, stepFree: Boolean, nowMs: Long): Boolean {
    if (pagerWait(adhoc, nowMs) == 0L) return false
    val answeredAt = adhoc.answeredAt[adhoc.queryKey(stepFree, step)] ?: return true
    return nowMs - answeredAt >= ADHOC_HELD_MS
}

/** "Noch 2 Abfragen, +1 in 30 s" / "Nächste Abfrage in 40 s", or "". */
fun budgetNote(adhoc: AdhocState, nowMs: Long, strings: Strings): String {
    val wait = pagerWait(adhoc, nowMs)
    if (wait > 0) return strings.t("page_wait", "s" to wait)
    val left = adhoc.requestsLeft
    if (left == null || left == 0 || left > ADHOC_REQUESTS_NOTE_AT) return ""
    val count = if (left == 1) strings.t("page_requests_left_one") else strings.t("page_requests_left", "n" to left)
    val next = secondsUntil(adhoc.requestsNextAtMs, nowMs)
    return if (next > 0) "$count, ${strings.t("page_refill_in", "s" to next)}" else count
}

/** Drop answers the backend no longer holds and record this one. */
fun rememberAnswer(answeredAt: Map<String, Long>, key: String, at: Long, nowMs: Long): Map<String, Long> =
    answeredAt.filterValues { nowMs - it < ADHOC_HELD_MS } + (key to at)

/** Whether a stop can stand in as origin for "Ab hier suchen". */
fun canReplanFrom(
    stopId: String?,
    toDiva: String?,
    replanEnabled: Boolean,
    alternatives: Int,
    catalogue: Set<String>?,
): Boolean {
    if (!replanEnabled || alternatives == 0 || toDiva.isNullOrEmpty()) return false
    if (stopId.isNullOrEmpty() || stopId == toDiva) return false
    return catalogue?.contains(stopId) == true
}
