package app.routecardwidget.sync

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.glance.GlanceId
import app.routecardwidget.data.HaException
import app.routecardwidget.data.RouteAttrs
import app.routecardwidget.data.ServerSettings
import app.routecardwidget.data.WidgetError
import app.routecardwidget.data.WidgetState
import app.routecardwidget.logic.ADHOC_IDLE_MS
import app.routecardwidget.data.AdhocState
import app.routecardwidget.logic.Retry
import app.routecardwidget.logic.adhocErrorSpec
import app.routecardwidget.logic.adhocPlanRefreshDelay
import app.routecardwidget.logic.adhocRetryDelay
import app.routecardwidget.logic.awaitsFirstPlan
import app.routecardwidget.logic.isInputDateTime
import app.routecardwidget.logic.parseIso
import app.routecardwidget.logic.queryKey
import app.routecardwidget.logic.rememberAnswer
import app.routecardwidget.logic.upcomingTrips
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Fetches what a widget shows and decides when it is due again.
 *
 * Route mode reads the route sensor from HA (a local request; the integration
 * itself decides how often Wiener Linien is asked). Ad-hoc mode asks the
 * integration's `wiener_linien_austria/plan` command, which spends the HA
 * user's trip-planner budget, so it follows the route card's cadence exactly
 * and only while the screen is on.
 */
object Refresher {
    private const val TAG = "RouteRefresher"

    /** Route mode: re-read the sensor this often while the screen is on. */
    const val ENTITY_REFRESH_MS = 120_000L

    /** Route mode: the integration refreshes 32–60 s after the best connection
     *  leaves; read the sensor again once that has had time to land. */
    const val ENTITY_ROLLOVER_MS = 90_000L

    /** While the sensor has no first plan yet. */
    const val FIRST_PLAN_RETRY_MS = 30_000L

    /** After HA could not be reached. */
    const val NETWORK_RETRY_MS = 60_000L

    /** A fetch still marked as running after this long was lost (process death). */
    private const val LOADING_STUCK_MS = 60_000L

    /** Debounce for pushes from HA. */
    private const val PUSH_DEBOUNCE_MS = 10_000L

    private val locks = ConcurrentHashMap<GlanceId, Mutex>()

    fun now(): Long = System.currentTimeMillis()

    /** Whether the widget wants new data now. */
    fun isDue(state: WidgetState, nowMs: Long): Boolean {
        val cfg = state.config ?: return false
        if (state.loading && nowMs - state.lastAttemptMs < LOADING_STUCK_MS) return false
        when (state.error?.code) {
            // Waiting for the person to fix the connection in the app.
            "auth", "not_configured" -> return false
            "network", "http" -> return nowMs - state.lastAttemptMs >= NETWORK_RETRY_MS
        }
        if (cfg.isAdhoc) {
            val a = state.adhoc
            if (a.from == null || a.to == null) return false
            if (isPaused(state, nowMs)) return false
            return nowMs >= state.nextRefreshAtMs
        }
        if (state.error?.code == "entity_missing") return nowMs - state.lastAttemptMs >= ENTITY_REFRESH_MS
        // Home Assistant just restarted and is still planning: look again at the next minute tick.
        if (awaitsFirstPlan(state.attrs)) return nowMs - state.lastFetchMs >= FIRST_PLAN_RETRY_MS
        if (nowMs - state.lastFetchMs >= ENTITY_REFRESH_MS) return true
        // The best connection left since the last read: the sensor rolls over shortly after.
        val best = upcomingTrips(state.attrs, state.lastFetchMs).firstOrNull()
        val leaves = parseIso(best?.departure) ?: return false
        val rollover = leaves + ENTITY_ROLLOVER_MS
        return rollover in (state.lastFetchMs + 1)..nowMs
    }

    /** Ad-hoc: no interaction for half an hour pauses refreshing (route card rule). */
    fun isPaused(state: WidgetState, nowMs: Long): Boolean =
        state.config?.isAdhoc == true && state.adhoc.lastInteractionMs > 0 &&
            nowMs - state.adhoc.lastInteractionMs >= ADHOC_IDLE_MS

    /** Fetch now. `userInitiated` marks a tap (it may run while paused). */
    suspend fun refresh(context: Context, id: GlanceId, userInitiated: Boolean) {
        val lock = locks.getOrPut(id) { Mutex() }
        if (!userInitiated && lock.isLocked) return
        lock.withLock { doRefresh(context, id, userInitiated) }
    }

    private suspend fun doRefresh(context: Context, id: GlanceId, userInitiated: Boolean) {
        val start = WidgetRepo.read(context, id)
        val cfg = start.config ?: return
        val settings = ServerSettings(context)
        val server = settings.server()
        if (server == null) {
            WidgetRepo.edit(context, id) {
                it.copy(error = WidgetError("not_configured"), loading = false, nowMs = now())
            }
            return
        }
        if (cfg.isAdhoc) refreshAdhoc(context, id, start, settings) else refreshEntity(context, id, cfg.entity, settings)
        scheduleWake(context, WidgetRepo.read(context, id))
    }

    /** Redraw when the budget refills or a retry comes due, if that is before the next minute. */
    private fun scheduleWake(context: Context, state: WidgetState) {
        listOfNotNull(
            state.adhoc.requestsNextAtMs?.takeIf { state.adhoc.requestsLeft == 0 },
            state.error?.retryAtMs,
            state.nextRefreshAtMs.takeIf { state.config?.isAdhoc == true && it in 1 until Long.MAX_VALUE },
        ).filter { it > now() }.minOrNull()?.let { Ticker.wakeAt(context, it) }
    }

    private suspend fun refreshEntity(context: Context, id: GlanceId, entity: String, settings: ServerSettings) {
        val t0 = now()
        WidgetRepo.edit(context, id) { it.copy(loading = true, lastAttemptMs = t0, nowMs = t0) }
        try {
            val es = settings.client().entityState(entity)
            WidgetRepo.edit(context, id) {
                it.copy(
                    plan = es.attributesJson,
                    entityState = es.state,
                    error = null,
                    loading = false,
                    lastFetchMs = now(),
                    nowMs = now(),
                )
            }
        } catch (e: HaException.NotFound) {
            WidgetRepo.edit(context, id) {
                it.copy(plan = null, entityState = null, error = WidgetError("entity_missing"), loading = false, nowMs = now())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Route refresh failed: ${e.message}")
            val err = transportError(e)
            WidgetRepo.edit(context, id) { it.copy(error = err, loading = false, nowMs = now()) }
        }
    }

    private suspend fun refreshAdhoc(context: Context, id: GlanceId, start: WidgetState, settings: ServerSettings) {
        val cfg = start.config ?: return
        val a = start.adhoc
        val from = a.from
        val to = a.to
        if (from == null || to == null) return
        val key = a.queryKey(cfg.stepFree)
        val t0 = now()
        if (from.value == to.value) {
            // Same rule as the card: answer locally, no request.
            WidgetRepo.edit(context, id) {
                it.copy(
                    plan = null,
                    error = WidgetError("same_stop"),
                    loading = false,
                    nextRefreshAtMs = Long.MAX_VALUE,
                    adhoc = it.adhoc.copy(planKey = "", revealAlternatives = false),
                    nowMs = t0,
                )
            }
            return
        }
        WidgetRepo.edit(context, id) { it.copy(loading = true, lastAttemptMs = t0, nowMs = t0) }
        val planned = a.timeMode != AdhocState.TIME_NOW && isInputDateTime(a.whenText)
        try {
            val json = settings.client().plan(
                origin = from.value,
                destination = to.value,
                datetime = if (planned) a.whenText else null,
                arriveBy = a.timeMode == AdhocState.TIME_ARRIVE,
                stepFree = cfg.stepFree,
            )
            val plan = RouteAttrs.parse(json) ?: RouteAttrs()
            val t1 = now()
            val fetched = parseIso(plan.fetched_at)?.let { minOf(it, t1) } ?: t1
            WidgetRepo.edit(context, id) { cur ->
                // The question may have changed while this one was on its way.
                if (cur.adhoc.queryKey(cfg.stepFree) != key) return@edit cur.copy(loading = false)
                val adhoc = cur.adhoc.copy(
                    planKey = key,
                    answeredAt = rememberAnswer(cur.adhoc.answeredAt, key, fetched, t1),
                    requestsLeft = plan.requests_left,
                    requestsNextAtMs = plan.requests_next_in
                        ?.takeIf { plan.requests_left != null && it > 0 }
                        ?.let { t1 + (it * 1000).toLong() },
                    requestsMax = plan.requests_max ?: cur.adhoc.requestsMax,
                    requestsRefillS = plan.requests_refill_s ?: cur.adhoc.requestsRefillS,
                    revealAlternatives = false,
                )
                cur.copy(
                    plan = json,
                    error = null,
                    loading = false,
                    lastFetchMs = t1,
                    nextRefreshAtMs = t1 + adhocPlanRefreshDelay(plan, t1),
                    alternativesOpen = cur.alternativesOpen || cur.adhoc.revealAlternatives,
                    adhoc = adhoc,
                    nowMs = t1,
                )
            }
        } catch (e: HaException.Command) {
            val spec = adhocErrorSpec(e.code, e.translationKey)
            val delay = adhocRetryDelay(spec, e.retryAfterSeconds)
            val t1 = now()
            WidgetRepo.edit(context, id) { cur ->
                if (cur.adhoc.queryKey(cfg.stepFree) != key) return@edit cur.copy(loading = false)
                cur.copy(
                    // A stale plan through an outage reads as "these still run".
                    plan = null,
                    error = WidgetError(
                        code = e.code,
                        translationKey = e.translationKey,
                        retryAtMs = if (spec.retry == Retry.Countdown && delay != null) t1 + delay else null,
                        message = e.message,
                    ),
                    loading = false,
                    nextRefreshAtMs = delay?.let { t1 + it } ?: Long.MAX_VALUE,
                    adhoc = cur.adhoc.copy(
                        planKey = "",
                        revealAlternatives = false,
                        requestsLeft = if (e.code == "rate_limited") 0 else cur.adhoc.requestsLeft,
                        requestsNextAtMs = if (e.code == "rate_limited") t1 + (delay ?: 60_000L) else cur.adhoc.requestsNextAtMs,
                    ),
                    nowMs = t1,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Plan failed: ${e.message}")
            val err = transportError(e)
            WidgetRepo.edit(context, id) {
                it.copy(error = err, loading = false, nextRefreshAtMs = now() + NETWORK_RETRY_MS, nowMs = now())
            }
        }
    }

    private fun transportError(e: Exception): WidgetError = when (e) {
        is HaException.Auth -> WidgetError("auth", message = e.message)
        is HaException.NotConfigured -> WidgetError("not_configured")
        is HaException.Http -> WidgetError("http", message = e.message)
        else -> WidgetError("network", message = e.message)
    }

    // ------------------------------------------------------------------
    // Batch entry points
    // ------------------------------------------------------------------

    /**
     * The minute tick: redraw every widget for the new minute (countdowns), and
     * queue a fetch for those that are due. `woke` marks the first tick after
     * the screen was off: looking at the home screen again counts as a visit,
     * so a paused ad-hoc widget picks up again (the card's idle pause is meant
     * for wall tablets, which never sleep).
     */
    suspend fun onTick(context: Context, woke: Boolean) {
        val t = now()
        val interactive = isInteractive(context)
        for (id in WidgetRepo.ids(context)) {
            val state = WidgetRepo.edit(context, id) { s ->
                if (woke && s.config?.isAdhoc == true && isPaused(s, t)) {
                    s.copy(nowMs = t, adhoc = s.adhoc.copy(lastInteractionMs = t))
                } else {
                    s.copy(nowMs = t)
                }
            }
            if (!isDue(state, t)) continue
            // Never spend the trip-planner budget for a screen nobody looks at.
            if (state.config?.isAdhoc == true && !interactive) continue
            RefreshWorker.enqueue(context, WidgetRepo.appWidgetId(context, id), userInitiated = false)
        }
    }

    /** A push from HA (via the companion app): re-read route sensors now. */
    suspend fun onPush(context: Context) {
        val t = now()
        for (id in WidgetRepo.ids(context)) {
            val s = WidgetRepo.read(context, id)
            val cfg = s.config ?: continue
            if (cfg.isAdhoc) continue
            if (t - s.lastFetchMs < PUSH_DEBOUNCE_MS) continue
            RefreshWorker.enqueue(context, WidgetRepo.appWidgetId(context, id), userInitiated = false)
        }
    }

    /** After the connection settings changed: fetch everything again. */
    suspend fun refreshAll(context: Context) {
        for (id in WidgetRepo.ids(context)) {
            WidgetRepo.edit(context, id, redraw = false) { it.copy(error = null, nextRefreshAtMs = 0) }
            RefreshWorker.enqueue(context, WidgetRepo.appWidgetId(context, id), userInitiated = true)
        }
    }

    fun isInteractive(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
}
