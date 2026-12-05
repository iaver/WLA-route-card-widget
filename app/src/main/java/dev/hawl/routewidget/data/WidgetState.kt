package dev.hawl.routewidget.data

import kotlinx.serialization.Serializable

/** How a widget is set up. Mirrors the route card's options. */
@Serializable
data class WidgetConfig(
    /** A route's next-connection sensor. Empty: pick stops (ad-hoc mode). */
    val entity: String = "",
    /** Ad-hoc mode: the stops to plan between. */
    val from: StopOption? = null,
    val to: StopOption? = null,
    /** Heading text; empty → "Origin → Destination" / "Verbindung suchen". */
    val title: String = "",
    /** Later connections to offer, 0–3. */
    val alternatives: Int = 2,
    val showMapPins: Boolean = true,
    val hideAttribution: Boolean = false,
    /** Ad-hoc only: plan step-free connections. */
    val stepFree: Boolean = false,
    /** Ad-hoc only: "Ab hier suchen" at each change. */
    val replanFromChange: Boolean = false,
    /** "auto" (device language), "de" or "en". */
    val language: String = "auto",
    /** "auto" (follow the system), "light" or "dark". */
    val theme: String = "auto",
    /** Lovelace path the header opens in the HA companion app, e.g. "lovelace/0". */
    val openPath: String = "",
) {
    val isAdhoc: Boolean get() = entity.isBlank()
}

/** Something that went wrong on the last fetch. `code` is either one of the
 *  integration's WebSocket codes (`rate_limited`, `upstream`, …) or one of
 *  ours (`network`, `auth`, `not_configured`, `entity_missing`). */
@Serializable
data class WidgetError(
    val code: String,
    val translationKey: String? = null,
    val retryAtMs: Long? = null,
    val message: String? = null,
)

/** A question "Früher" / "Später" can step to (route card `PageStep`). */
@Serializable
data class PageStep(val timeMode: String, val whenText: String)

/** Where a "Search from here" started, so "Zurück zu …" can restore it. */
@Serializable
data class ReplanOrigin(
    val from: StopOption,
    val timeMode: String,
    val whenText: String,
    val name: String,
)

@Serializable
data class AdhocState(
    val from: StopOption? = null,
    val to: StopOption? = null,
    /** "now", "depart" or "arrive". */
    val timeMode: String = TIME_NOW,
    /** Vienna wall clock, "YYYY-MM-DDTHH:MM"; meaningful unless timeMode is now. */
    val whenText: String = "",
    val pageHistory: List<PageStep> = emptyList(),
    /** The query the plan on screen answers. */
    val planKey: String = "",
    /** Query key → when it was answered (ms), for steps the backend still holds. */
    val answeredAt: Map<String, Long> = emptyMap(),
    val requestsLeft: Int? = null,
    val requestsNextAtMs: Long? = null,
    val requestsMax: Int? = null,
    val requestsRefillS: Double? = null,
    val lastInteractionMs: Long = 0,
    val replanFrom: ReplanOrigin? = null,
    /** Open the alternatives once the next plan arrives (after "Ab hier suchen"). */
    val revealAlternatives: Boolean = false,
) {
    companion object {
        const val TIME_NOW = "now"
        const val TIME_DEPART = "depart"
        const val TIME_ARRIVE = "arrive"
    }
}

/** Everything one widget instance keeps between renders. */
@Serializable
data class WidgetState(
    val config: WidgetConfig? = null,
    /** Raw attributes JSON: the route sensor's or the plan command's answer. */
    val plan: String? = null,
    /** Route mode: the sensor's state ("unavailable", a timestamp, …). */
    val entityState: String? = null,
    /** When this widget last got an answer from HA (ms). */
    val lastFetchMs: Long = 0,
    val lastAttemptMs: Long = 0,
    /** Ad-hoc: when the plan is due again (ms), the card's refresh cadence. */
    val nextRefreshAtMs: Long = 0,
    val loading: Boolean = false,
    val error: WidgetError? = null,
    /** The clock the widget was last drawn for (ms). */
    val nowMs: Long = 0,
    val openRides: Set<String> = emptySet(),
    val alternativesOpen: Boolean = false,
    val openAlternatives: Set<String> = emptySet(),
    val adhoc: AdhocState = AdhocState(),
) {
    val attrs: RouteAttrs? get() = RouteAttrs.parse(plan)
}
