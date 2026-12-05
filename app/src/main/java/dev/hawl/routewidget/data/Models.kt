package dev.hawl.routewidget.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The route sensor's attributes (`sensor.<route>_next_connection`) and the
 * `wiener_linien_austria/plan` WebSocket answer share one shape, so one set of
 * models and one renderer serve both, exactly as in the integration's route card
 * (src/types.ts → RouteAttrs). Every field is optional: older integration
 * versions leave some out, and a missing field must never break the widget.
 */

val RouteJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class RouteStop(
    val name: String = "",
    val stop_id: String? = null,
    val platform: String? = null,
    val planned: String? = null,
    val estimated: String? = null,
    val delay_minutes: Int? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Serializable
data class LegStop(
    val name: String = "",
    val stop_id: String? = null,
    val time: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Serializable
data class AccessStep(
    val kind: String = "",
    val level: String? = null,
    val stop_id: String? = null,
)

@Serializable
data class RouteLeg(
    val walk: Boolean = false,
    val line: String? = null,
    val type: String? = null,
    val product: String? = null,
    val towards: String? = null,
    val origin: RouteStop = RouteStop(),
    val destination: RouteStop = RouteStop(),
    val realtime: Boolean = false,
    val stop_count: Int = 0,
    val duration_minutes: Int? = null,
    val walk_after_minutes: Int = 0,
    val cancelled: Boolean = false,
    val direction: String? = null,
    val next_departures: List<String>? = null,
    val headway_minutes: Int? = null,
    val low_floor: Boolean = false,
    val access: List<AccessStep>? = null,
    val stops: List<LegStop>? = null,
)

@Serializable
data class RouteTransfer(
    val at: String = "",
    val walk_minutes: Int = 0,
    val slack_minutes: Int = 0,
    val risk: String = "ok",
    val access: List<AccessStep>? = null,
)

@Serializable
data class RouteTrip(
    val departure: String? = null,
    val arrival: String? = null,
    val duration_minutes: Int? = null,
    val interchanges: Int = 0,
    val risk: String = "ok",
    val cancelled: Boolean = false,
    val legs: List<RouteLeg> = emptyList(),
    val transfers: List<RouteTransfer> = emptyList(),
)

@Serializable
data class ActiveWindow(
    val from: String? = null,
    val to: String? = null,
    val days: List<String>? = null,
)

@Serializable
data class LineColor(val bg: String = "", val fg: String? = null)

@Serializable
data class TrafficInfo(
    val title: String? = null,
    val description: String? = null,
    val related_lines: List<String>? = null,
)

@Serializable
data class Outage(
    val station: String? = null,
    val description: String? = null,
    val reason: String? = null,
    val direction: String? = null,
    val stop_ids: List<String>? = null,
)

@Serializable
data class RouteAttrs(
    val origin: String? = null,
    val destination: String? = null,
    val active: Boolean? = null,
    val active_window: ActiveWindow? = null,
    val fetched_at: String? = null,
    val min_transfer_minutes: Int? = null,
    val trips: List<RouteTrip>? = null,
    val line_colors: Map<String, LineColor>? = null,
    val traffic_info: List<TrafficInfo>? = null,
    val elevator_info: List<Outage>? = null,
    val escalator_info: List<Outage>? = null,
    val step_free: Boolean? = null,
    val last_connection: RouteTrip? = null,
    val attribution: String? = null,
    val friendly_name: String? = null,
    // Ad-hoc plan only.
    val stale: Boolean? = null,
    val retry_after: Double? = null,
    val requests_left: Int? = null,
    val requests_next_in: Double? = null,
    val requests_max: Int? = null,
    val requests_refill_s: Double? = null,
    val planned_for: String? = null,
    val arrive_by: Boolean? = null,
) {
    companion object {
        fun parse(json: String?): RouteAttrs? =
            json?.let { runCatching { RouteJson.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/** One option of `wiener_linien_austria/stops`: DIVA and a label such as
 *  "Hauptbahnhof (Wien) — 450 m". */
@Serializable
data class StopOption(val value: String, val label: String) {
    /** The label without the trailing distance the integration appends. */
    val name: String get() = label.substringBefore(" — ").trim()
}

/** A route sensor found on the HA instance. */
data class RouteEntity(val entityId: String, val name: String)
