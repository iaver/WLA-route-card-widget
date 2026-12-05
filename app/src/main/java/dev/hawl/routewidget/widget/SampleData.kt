package dev.hawl.routewidget.widget

import dev.hawl.routewidget.data.AccessStep
import dev.hawl.routewidget.data.LegStop
import dev.hawl.routewidget.data.LineColor
import dev.hawl.routewidget.data.RouteAttrs
import dev.hawl.routewidget.data.RouteJson
import dev.hawl.routewidget.data.RouteLeg
import dev.hawl.routewidget.data.RouteStop
import dev.hawl.routewidget.data.RouteTransfer
import dev.hawl.routewidget.data.RouteTrip
import dev.hawl.routewidget.data.WidgetConfig
import dev.hawl.routewidget.data.WidgetState
import dev.hawl.routewidget.logic.VIENNA
import java.time.Instant
import java.time.format.DateTimeFormatter

/** A sample connection (the integration's README example: Neubaugasse →
 *  Klinik Penzing, U3 then 48A) for the widget picker's preview. */
object SampleData {
    private val ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    private fun iso(ms: Long): String = ISO.format(Instant.ofEpochMilli(ms).atZone(VIENNA).withNano(0))

    fun attrs(nowMs: Long): RouteAttrs {
        val base = (nowMs / 60_000 + 1) * 60_000
        fun at(min: Int) = iso(base + min * 60_000L)
        fun stop(name: String, min: Int, platform: String? = null, id: String? = null) =
            RouteStop(name, id, platform, at(min), at(min), 0)
        fun trip(offset: Int, tight: Boolean): RouteTrip {
            val o = offset
            return RouteTrip(
                departure = at(o),
                arrival = at(o + 24),
                duration_minutes = 24,
                interchanges = 1,
                risk = if (tight) "tight" else "ok",
                legs = listOf(
                    RouteLeg(
                        line = "U3", type = "ptMetro", towards = "Ottakring",
                        origin = stop("Neubaugasse", o, "2", "60200956"),
                        destination = stop("Ottakring", o + 9),
                        realtime = true, stop_count = 7, duration_minutes = 9, walk_after_minutes = 4,
                        headway_minutes = 4,
                        stops = listOf("Zieglergasse", "Westbahnhof", "Schweglerstraße", "Johnstraße", "Hütteldorfer Straße", "Kendlerstraße")
                            .mapIndexed { i, n -> LegStop(n, null, at(o + 1 + i)) },
                    ),
                    RouteLeg(
                        line = "48A", type = "ptBusCity", towards = "Klinik Penzing",
                        origin = stop("Ottakring (Huttengasse)", o + 14),
                        destination = stop("Klinik Penzing", o + 24),
                        stop_count = 8, duration_minutes = 10,
                        next_departures = listOf(at(o + 17), at(o + 23)),
                        headway_minutes = 6,
                    ),
                ),
                transfers = listOf(
                    RouteTransfer(
                        at = "Ottakring", walk_minutes = 4, slack_minutes = if (tight) 1 else 3,
                        risk = if (tight) "tight" else "ok",
                        access = listOf(AccessStep("stairs", "down"), AccessStep("stairs", "up")),
                    ),
                ),
            )
        }
        return RouteAttrs(
            origin = "Neubaugasse",
            destination = "Klinik Penzing",
            active = true,
            fetched_at = iso(nowMs),
            trips = listOf(trip(0, true), trip(6, true), trip(11, false), trip(18, false)),
            line_colors = mapOf("U3" to LineColor("EF7C00", "FFFFFF"), "48A" to LineColor("0A295D", "FFFFFF")),
            attribution = "Datenquelle: Wiener Linien (data.wien.gv.at), CC BY 4.0",
        )
    }

    fun state(nowMs: Long): WidgetState = WidgetState(
        config = WidgetConfig(entity = "sensor.sample_next_connection", alternatives = 3),
        plan = RouteJson.encodeToString(RouteAttrs.serializer(), attrs(nowMs)),
        entityState = iso(nowMs),
        lastFetchMs = nowMs,
        nowMs = nowMs,
        alternativesOpen = true,
    )
}
