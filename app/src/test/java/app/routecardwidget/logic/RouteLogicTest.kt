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
import app.routecardwidget.data.TrafficInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** Ported from the integration's src/utils/route.test.ts, same fixtures, same answers. */
class RouteLogicTest {
    private val now = ms("2026-09-14T07:50:00+02:00")

    private fun ms(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun trip(departure: String, cancelled: Boolean = false) = RouteTrip(departure = departure, cancelled = cancelled)

    @Test
    fun minutesUntilFloorsAndNeverGoesNegative() {
        assertEquals(7, minutesUntil("2026-09-14T07:57:00+02:00", now))
        assertEquals(0, minutesUntil("2026-09-14T07:50:59+02:00", now))
        assertEquals(0, minutesUntil("2026-09-14T07:40:00+02:00", now))
        assertNull(minutesUntil("nonsense", now))
        assertNull(minutesUntil(null, now))
    }

    @Test
    fun clockOfPrintsTheServersWallClock() {
        assertEquals("07:57", clockOf("2026-09-14T07:57:00+02:00"))
        assertEquals("", clockOf(null))
        assertEquals("", clockOf("07:57"))
    }

    @Test
    fun aRouteWithoutAnyAnswerYetIsLoading() {
        val fresh = RouteAttrs(origin = "A", destination = "B", active = true, trips = emptyList())
        assertEquals(true, awaitsFirstPlan(fresh))
        assertEquals(false, awaitsFirstPlan(fresh.copy(fetched_at = "2026-09-14T05:50:00+00:00")))
        assertEquals(false, awaitsFirstPlan(fresh.copy(active = false)))
        assertEquals(false, awaitsFirstPlan(null))
    }

    @Test
    fun upcomingTripsDropsDepartedAndCancelled() {
        val attrs = RouteAttrs(
            trips = listOf(
                trip("2026-09-14T07:40:00+02:00"),
                trip("2026-09-14T07:52:00+02:00", cancelled = true),
                trip("2026-09-14T07:55:00+02:00"),
                trip("garbage"),
            ),
        )
        assertEquals(listOf("2026-09-14T07:55:00+02:00", "garbage"), upcomingTrips(attrs, now).map { it.departure })
        assertEquals(emptyList<RouteTrip>(), upcomingTrips(null, now))
    }

    @Test
    fun upcomingTripsKeepsTheGracePeriodAndPlannedAnswers() {
        // Left 20 s ago: still inside the 30 s grace.
        assertEquals(1, upcomingTrips(RouteAttrs(trips = listOf(trip("2026-09-14T07:49:40+02:00"))), now).size)
        val planned = RouteAttrs(trips = listOf(trip("2026-09-14T06:00:00+02:00")), planned_for = "2026-09-14T06:00:00+02:00")
        assertEquals(1, upcomingTrips(planned, now).size)
        assertEquals(0, upcomingTrips(planned.copy(planned_for = null), now).size)
    }

    @Test
    fun transitLegsKeepsOnlyRides() {
        val t = RouteTrip(legs = listOf(RouteLeg(walk = true), RouteLeg(line = "U3"), RouteLeg(line = null)))
        assertEquals(1, transitLegs(t).size)
    }

    @Test
    fun windowRangeAndDays() {
        val window = ActiveWindow("06:30:00", "09:00:00", listOf("mon", "fri"))
        assertEquals("06:30–09:00", windowRange(window))
        assertEquals("", windowRange(ActiveWindow()))
        assertEquals("Mon, Fri", windowDays(window, "en"))
        assertTrue(Regex("^Mo\\.?, Fr\\.?$").matches(windowDays(window, "de")))
        assertEquals("", windowDays(ActiveWindow(days = emptyList()), "de"))
        assertEquals("Mon–Fri", windowDays(ActiveWindow(days = listOf("mon", "tue", "wed", "thu", "fri")), "en"))
        assertEquals("Mon, Tue, Thu–Sat", windowDays(ActiveWindow(days = listOf("mon", "tue", "thu", "fri", "sat")), "en"))
        assertEquals("", windowDays(ActiveWindow(days = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")), "en"))
    }

    @Test
    fun legTypeIconCoversRouteOnlyModes() {
        assertEquals(R.drawable.ic_train, legTypeIcon("ptTrainS", "S80"))
        assertEquals(R.drawable.ic_train, legTypeIcon("ptOther", "S45"))
        assertEquals(R.drawable.ic_train, legTypeIcon(null, "s7"))
        assertEquals(R.drawable.ic_train, legTypeIcon("ptTrain", "REX"))
        assertEquals(R.drawable.ic_bus, legTypeIcon("ptBusRegion", "200"))
        assertEquals(R.drawable.ic_bus, legTypeIcon("ptBusOnDemand", "25B"))
        assertEquals(R.drawable.ic_gondola, legTypeIcon("ptCableCar", null))
        assertEquals(R.drawable.ic_ferry, legTypeIcon("ptShip", null))
        assertEquals(R.drawable.ic_subway_variant, legTypeIcon("ptMetro", "U1"))
        assertNull(legTypeIcon("ptSomethingNew", "X1"))
    }

    @Test
    fun viennaClockPrintsUtcStampsInViennaTime() {
        assertEquals("07:48", viennaClock("2026-09-14T05:48:00+00:00"))
        assertEquals("06:48", viennaClock("2026-01-14T05:48:00+00:00"))
        assertEquals("", viennaClock("nonsense"))
        assertEquals("", viennaClock(null as String?))
    }

    @Test
    fun viennaInputValueRoundsUpToFiveMinutes() {
        assertEquals("2026-09-14T07:55", viennaInputValue(ms("2026-09-14T07:51:30+02:00")))
        assertEquals("2026-09-14T07:55", viennaInputValue(ms("2026-09-14T07:55:00+02:00")))
        assertEquals("2026-09-15T00:00", viennaInputValue(ms("2026-09-14T21:58:00Z")))
    }

    @Test
    fun replanDepartureIsArrivalPlusWalkNeverInThePast() {
        fun stop(planned: String, estimated: String? = null) =
            RouteStop("Stephansplatz", "60201012", null, planned, estimated, null)
        assertEquals("2026-09-14T08:08", replanDeparture(stop("2026-09-14T08:04:00+02:00"), 4, now))
        assertEquals(
            "2026-09-14T08:15",
            replanDeparture(stop("2026-09-14T08:04:00+02:00", "2026-09-14T08:11:00+02:00"), 4, now),
        )
        assertEquals("2026-09-14T07:50", replanDeparture(stop("2026-09-14T06:00:00+02:00"), 0, now))
        assertNull(replanDeparture(stop(""), 4, now))
    }

    @Test
    fun inputDateTimeAndDayOffset() {
        assertTrue(isInputDateTime("2026-09-15T08:30"))
        assertFalse(isInputDateTime(""))
        assertFalse(isInputDateTime("2026-09-15"))
        assertEquals(0L, viennaDayOffset("2026-09-14T23:30:00+02:00", now))
        assertEquals(1L, viennaDayOffset("2026-09-15T00:10:00+02:00", now))
        assertEquals(-1L, viennaDayOffset("2026-09-13T12:00:00+02:00", now))
        assertNull(viennaDayOffset("nonsense", now))
    }

    @Test
    fun rideFrequencyGivesHeadwayOrNextTimes() {
        val next = listOf("2026-09-14T08:07:00+02:00", "2026-09-14T08:14:00+02:00")
        fun leg(headway: Int?, nd: List<String>? = null) = RouteLeg(line = "13A", headway_minutes = headway, next_departures = nd)
        assertEquals(RideFrequency.Every(5), rideFrequency(leg(5, next)))
        assertEquals(RideFrequency.Upcoming(listOf("08:07", "08:14")), rideFrequency(leg(7, next)))
        assertEquals(RideFrequency.Every(12), rideFrequency(leg(12)))
        assertNull(rideFrequency(leg(null)))
    }

    @Test
    fun delayedClockPairsPlannedAndExpected() {
        fun at(t: String) = "2026-09-14T${t}+02:00"
        fun s(p: String?, e: String?) = RouteStop(planned = p, estimated = e)
        assertEquals(Delayed("09:22", "09:25"), delayedClock(s(at("09:22:00"), at("09:25:10"))))
        assertEquals(Delayed("09:22", "09:25"), delayedClock(s(at("09:22:00"), at("09:24:40"))))
        assertNull(delayedClock(s(at("09:22:00"), at("09:22:00"))))
        assertNull(delayedClock(s(at("09:22:00"), at("09:22:20"))))
        assertNull(delayedClock(s(at("09:22:00"), at("09:21:00"))))
        assertNull(delayedClock(s(at("09:22:00"), null)))
        assertNull(delayedClock(s(null, at("09:25:00"))))
    }

    @Test
    fun roundedClockRoundsToTheNearestMinute() {
        assertEquals("09:38", roundedClock("2026-09-14T09:37:40+02:00"))
        assertEquals("09:37", roundedClock("2026-09-14T09:37:20+02:00"))
    }

    @Test
    fun catchableDepartureOnlyForAtRiskChanges() {
        val arriving = RouteLeg(line = "U3", destination = RouteStop(planned = "2026-09-14T08:04:00+02:00"))
        val departing = RouteLeg(
            line = "N31",
            next_departures = listOf("2026-09-14T08:06:00+02:00", "2026-09-14T08:18:00+02:00"),
        )
        val atRisk = RouteTransfer(walk_minutes = 4, slack_minutes = -2, risk = "at_risk")
        assertEquals("2026-09-14T08:18:00+02:00", catchableDeparture(arriving, atRisk, departing))
        assertNull(catchableDeparture(arriving, atRisk.copy(risk = "tight"), departing))
    }

    @Test
    fun sameStopByIdOrCoordinatesNotName() {
        assertTrue(sameStop(RouteStop("A", stop_id = "1"), RouteStop("B", stop_id = "1")))
        assertTrue(sameStop(RouteStop("A", latitude = 1.0, longitude = 2.0), RouteStop("B", latitude = 1.0, longitude = 2.0)))
        assertFalse(sameStop(RouteStop("Ottakring"), RouteStop("Ottakring")))
    }

    @Test
    fun chipPaletteNightlineThenGtfsThenFallback() {
        val colours = mapOf("U3" to LineColor("EF7C00", "FFFFFF"), "13A" to LineColor("0A295D"))
        assertEquals(ChipColors(NIGHTLINE_BG, NIGHTLINE_FG), chipPalette("N31", colours))
        assertEquals(ChipColors(0xFFEF7C00.toInt(), 0xFFFFFFFF.toInt()), chipPalette("U3", colours))
        assertEquals(ChipColors(0xFF0A295D.toInt(), null), chipPalette("13A", colours))
        assertEquals(ChipColors(FALLBACK_LINE_BG, null), chipPalette("D", colours))
    }

    @Test
    fun walkAccessCollectsTheWalksAtEitherEnd() {
        val t = RouteTrip(
            legs = listOf(
                RouteLeg(walk = true, access = listOf(AccessStep("stairs", "down"))),
                RouteLeg(line = "U3", access = listOf(AccessStep("elevator", "up"))),
                RouteLeg(walk = true, access = listOf(AccessStep("escalator", "up"), AccessStep("stairs", "up"))),
            ),
        )
        assertEquals(listOf(AccessStep("stairs", "down")), walkAccess(t, true))
        // The card collects the end walk back to front and reverses the lot, which
        // also turns one leg's own steps around; the port keeps that exact order.
        assertEquals(listOf(AccessStep("stairs", "up"), AccessStep("escalator", "up")), walkAccess(t, false))
    }

    @Test
    fun accessKeysAndEscalatorDirections() {
        assertEquals("access_elevator_down", accessKey(AccessStep("elevator", "down")))
        assertEquals("access_stairs", accessKey(AccessStep("stairs")))
        assertNull(accessKey(AccessStep("teleporter")))
        val up = AccessStep("escalator", "up", "60201012")
        assertTrue(escalatorOut(up, listOf(Outage(direction = "up", stop_ids = listOf("60201012")))))
        assertFalse(escalatorOut(up, listOf(Outage(direction = "down", stop_ids = listOf("60201012")))))
        assertTrue(escalatorOut(up, listOf(Outage(direction = "both", stop_ids = listOf("60201012")))))
        assertTrue(escalatorOut(up, listOf(Outage(direction = null, stop_ids = listOf("60201012")))))
        assertFalse(escalatorOut(up, listOf(Outage(direction = "up", stop_ids = listOf("1")))))
    }

    @Test
    fun noticesPutOutagesFirstAndCapDisruptions() {
        val strings = Strings("de")
        val t = RouteTrip(
            legs = listOf(RouteLeg(line = "U3", access = listOf(AccessStep("elevator", "down", "42")))),
        )
        val attrs = RouteAttrs(
            elevator_info = listOf(Outage(station = "Volkstheater", description = "Ausgang  Museumsplatz", reason = "Reparatur", stop_ids = listOf("42"))),
            traffic_info = listOf(
                TrafficInfo("U3: Verspätungen", related_lines = listOf("U3")),
                TrafficInfo("U3: Rettungseinsatz", related_lines = listOf("U3")),
                TrafficInfo("U3: Dritte", related_lines = listOf("U3")),
                TrafficInfo("U6: Andere Linie", related_lines = listOf("U6")),
            ),
        )
        val list = notices(t, attrs, strings)
        assertEquals(3, list.size)
        assertEquals("Aufzug außer Betrieb: Volkstheater", list[0].title)
        assertEquals("Ausgang Museumsplatz · Reparatur", list[0].detail)
        assertEquals("U3: Verspätungen", list[1].title)
        assertTrue(accessOut(AccessStep("elevator", "down", "42"), attrs))
    }

    @Test
    fun mapUrlPrefersTheCityMap() {
        assertEquals(
            "https://stadtplan.wien.gv.at/#/@16.37,48.2,17.5,0,0,standard/themes",
            stopMapUrl("Stephansplatz", 48.2, 16.37),
        )
        assertEquals(
            "https://www.openstreetmap.org/search?query=Wien%20Mitte%2C%20Wien",
            stopMapUrl("Wien Mitte", null, null),
        )
        assertNull(stopMapUrl(null, null, null))
    }

    @Test
    fun textsAsTheCardWritesThem() {
        val de = Strings("de")
        val t = RouteTrip(duration_minutes = 24, interchanges = 1)
        assertEquals("24 min, 1 Umstieg", heroSub(t, de))
        assertEquals("Knapp: 1 min Puffer", riskText(RouteTransfer(slack_minutes = 1, risk = "tight"), de))
        assertEquals("Anschluss gefährdet: 2 min zu wenig", riskText(RouteTransfer(slack_minutes = -2, risk = "at_risk"), de))
        assertEquals("3 min to spare", riskText(RouteTransfer(slack_minutes = 3), Strings("en")))
        assertEquals("Gleis 2", platformText(RouteLeg(type = "ptMetro", origin = RouteStop(platform = "2")), de))
        assertEquals("Steig A", platformText(RouteLeg(type = "ptBusCity", origin = RouteStop(platform = "A")), de))
    }
}
