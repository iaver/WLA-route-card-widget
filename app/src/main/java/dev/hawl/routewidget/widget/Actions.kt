package dev.hawl.routewidget.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import dev.hawl.routewidget.data.AdhocState
import dev.hawl.routewidget.data.PageStep
import dev.hawl.routewidget.data.ReplanOrigin
import dev.hawl.routewidget.data.StopOption
import dev.hawl.routewidget.data.WidgetState
import dev.hawl.routewidget.logic.earlierStep
import dev.hawl.routewidget.logic.laterStep
import dev.hawl.routewidget.logic.mustWait
import dev.hawl.routewidget.logic.upcomingTrips
import dev.hawl.routewidget.sync.Refresher
import dev.hawl.routewidget.sync.WidgetRepo
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Taps on the widget. Each one changes the widget's state the way the route
 * card changes its own, then (where the question changed) plans right away:
 * a tap is someone waiting for the answer.
 */

object ActionKeys {
    val KEY = ActionParameters.Key<String>("key")
    val MODE = ActionParameters.Key<String>("mode")
    val STOP_ID = ActionParameters.Key<String>("stopId")
    val STOP_NAME = ActionParameters.Key<String>("stopName")
    val WHEN = ActionParameters.Key<String>("when")
}

/** Fetch with a ceiling, so a broadcast receiver never outlives its budget. */
private suspend fun fetchNow(context: Context, id: GlanceId) {
    withTimeoutOrNull(40_000) { Refresher.refresh(context, id, userInitiated = true) }
}

/** Every tap counts as activity for the ad-hoc idle pause. */
private fun WidgetState.touched(): WidgetState =
    copy(adhoc = adhoc.copy(lastInteractionMs = System.currentTimeMillis()), nowMs = System.currentTimeMillis())

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRepo.edit(context, glanceId) { it.touched().copy(error = null, loading = true, lastAttemptMs = 0) }
        fetchNow(context, glanceId)
    }
}

class ToggleRideAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[ActionKeys.KEY] ?: return
        WidgetRepo.edit(context, glanceId) {
            val open = if (key in it.openRides) it.openRides - key else it.openRides + key
            it.touched().copy(openRides = open)
        }
    }
}

class ToggleAlternativesAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRepo.edit(context, glanceId) { it.touched().copy(alternativesOpen = !it.alternativesOpen) }
    }
}

class ToggleAlternativeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[ActionKeys.KEY] ?: return
        WidgetRepo.edit(context, glanceId) {
            val open = if (key in it.openAlternatives) it.openAlternatives - key else it.openAlternatives + key
            it.touched().copy(openAlternatives = open)
        }
    }
}

/** "Start und Ziel tauschen". */
class SwapAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRepo.edit(context, glanceId) {
            val a = it.adhoc
            it.touched().copy(
                adhoc = a.copy(from = a.to, to = a.from, replanFrom = null, pageHistory = emptyList(), revealAlternatives = false),
                config = it.config?.copy(from = a.to, to = a.from),
                loading = true,
            )
        }
        fetchNow(context, glanceId)
    }
}

/** "Jetzt" (the other two modes open the time picker). */
class TimeNowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val state = WidgetRepo.read(context, glanceId)
        if (state.adhoc.timeMode == AdhocState.TIME_NOW) return
        WidgetRepo.edit(context, glanceId) {
            it.touched().copy(adhoc = it.adhoc.copy(timeMode = AdhocState.TIME_NOW, pageHistory = emptyList()), loading = true)
        }
        fetchNow(context, glanceId)
    }
}

/** "Früher" / "Später" (`mode` = "earlier" | "later"). */
class PageAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val later = parameters[ActionKeys.MODE] == "later"
        val now = System.currentTimeMillis()
        val state = WidgetRepo.read(context, glanceId)
        val cfg = state.config ?: return
        val a = state.adhoc
        val step = if (later) {
            laterStep(a, state.attrs, cfg.stepFree, now)
        } else {
            earlierStep(a, state.attrs, cfg.stepFree, now)
        } ?: return
        if (mustWait(a, step, cfg.stepFree, now)) {
            // The budget can't answer this yet; the pager note already says for how long.
            WidgetRepo.edit(context, glanceId) { it.touched() }
            return
        }
        WidgetRepo.edit(context, glanceId) { s ->
            val history = when {
                later -> s.adhoc.pageHistory + PageStep(s.adhoc.timeMode, s.adhoc.whenText)
                step == s.adhoc.pageHistory.lastOrNull() -> s.adhoc.pageHistory.dropLast(1)
                else -> s.adhoc.pageHistory
            }
            s.touched().copy(
                adhoc = s.adhoc.copy(timeMode = step.timeMode, whenText = step.whenText, pageHistory = history),
                loading = true,
            )
        }
        fetchNow(context, glanceId)
    }
}

/** "Ab hier suchen": plan onward from a change, for when you would be there. */
class ReplanAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val stopId = parameters[ActionKeys.STOP_ID] ?: return
        val name = parameters[ActionKeys.STOP_NAME] ?: stopId
        val whenText = parameters[ActionKeys.WHEN] ?: return
        WidgetRepo.edit(context, glanceId) { s ->
            val a = s.adhoc
            val from = a.from ?: return@edit s
            // As the card: the first leg's stop (a walk can start elsewhere than the first
            // ride), but the stop that was searched for when that leg has no name.
            val originName = upcomingTrips(s.attrs, System.currentTimeMillis()).firstOrNull()
                ?.legs?.firstOrNull()?.origin?.name?.takeIf { it.isNotBlank() } ?: from.name
            s.touched().copy(
                adhoc = a.copy(
                    // Only the first jump records the way back.
                    replanFrom = a.replanFrom ?: ReplanOrigin(from, a.timeMode, a.whenText, originName),
                    from = StopOption(stopId, name),
                    timeMode = AdhocState.TIME_DEPART,
                    whenText = whenText,
                    pageHistory = emptyList(),
                    revealAlternatives = true,
                ),
                loading = true,
            )
        }
        fetchNow(context, glanceId)
    }
}

/** "Zurück zu …" after a search from a change. */
class BackToOriginAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRepo.edit(context, glanceId) { s ->
            val origin = s.adhoc.replanFrom ?: return@edit s
            s.touched().copy(
                adhoc = s.adhoc.copy(
                    replanFrom = null,
                    revealAlternatives = false,
                    from = origin.from,
                    timeMode = origin.timeMode,
                    whenText = origin.whenText,
                    pageHistory = emptyList(),
                ),
                loading = true,
            )
        }
        fetchNow(context, glanceId)
    }
}

/** "Wieder aktualisieren" after the idle pause. */
class ResumeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetRepo.edit(context, glanceId) { it.touched().copy(loading = true) }
        fetchNow(context, glanceId)
    }
}
