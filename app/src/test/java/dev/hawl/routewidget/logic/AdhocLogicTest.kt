package dev.hawl.routewidget.logic

import dev.hawl.routewidget.data.AdhocState
import dev.hawl.routewidget.data.PageStep
import dev.hawl.routewidget.data.RouteAttrs
import dev.hawl.routewidget.data.RouteLeg
import dev.hawl.routewidget.data.RouteStop
import dev.hawl.routewidget.data.RouteTrip
import dev.hawl.routewidget.data.StopOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime

class AdhocLogicTest {
    private val now = ms("2026-09-14T07:50:00+02:00")

    private fun ms(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun departing(iso: String) = RouteTrip(departure = iso)

    @Test
    fun refreshesAfterTheNextDepartureWithinFloorAndCadence() {
        fun delay(iso: String) = adhocRefreshDelay(listOf(departing(iso)), now, 10_000)
        assertEquals(ADHOC_REFRESH_MS, delay("2026-09-14T07:57:00+02:00"))
        assertEquals(80_000L, delay("2026-09-14T07:50:40+02:00"))
        assertEquals(ADHOC_ROLLOVER_FLOOR_MS, delay("2026-09-14T07:50:10+02:00"))
        assertEquals(ADHOC_REFRESH_MS, delay("2026-09-14T07:40:00+02:00"))
        assertEquals(ADHOC_REFRESH_MS, adhocRefreshDelay(emptyList(), now, 10_000))
    }

    @Test
    fun jitterStaysInTheCardsSpread() {
        repeat(200) { assertTrue(rolloverJitter() in 2_000L..30_000L) }
    }

    @Test
    fun waitsOutTheBudgetAfterAStalePlan() {
        val trips = listOf(departing("2026-09-14T07:57:00+02:00"))
        assertEquals(ADHOC_REFRESH_MS, adhocPlanRefreshDelay(RouteAttrs(trips = trips), now, 10_000))
        assertEquals(900_000L, adhocPlanRefreshDelay(RouteAttrs(trips = trips, stale = true, retry_after = 900.0), now, 10_000))
        assertEquals(ADHOC_REFRESH_MS, adhocPlanRefreshDelay(RouteAttrs(trips = trips, stale = true, retry_after = 5.0), now, 10_000))
        assertEquals(ADHOC_REFRESH_MS, adhocPlanRefreshDelay(RouteAttrs(trips = trips, retry_after = 900.0), now, 10_000))
        val planned = RouteAttrs(trips = trips, planned_for = "2026-09-14T09:00:00+02:00")
        assertEquals(ADHOC_PLANNED_REFRESH_MS, adhocPlanRefreshDelay(planned, now, 10_000))
    }

    @Test
    fun retriesOnlyWhatCanSucceedOnItsOwn() {
        fun retry(code: String, after: Double?, key: String? = null) = adhocRetryDelay(adhocErrorSpec(code, key), after)
        assertEquals(30_000L, retry("rate_limited", 30.0))
        assertEquals(60_000L, retry("rate_limited", null))
        assertEquals(5_000L, retry("upstream", 5.0))
        assertEquals(60_000L, retry("upstream", null))
        assertEquals(60_000L, retry("something_new", null))
        assertEquals(ADHOC_NOT_LOADED_RETRY_MS, retry("not_loaded", null))
        assertNull(retry("invalid_stop", null))
        assertNull(retry("same_stop", null))
        assertNull(retry("invalid_query", null, "route_too_close"))
        assertNull(retry("invalid_query", null, "route_stop_invalid"))
        assertNull(retry("invalid_query", null, "who_knows"))
        assertEquals(ADHOC_NO_TIMETABLE_RETRY_MS, retry("invalid_query", null, "route_outside_timetable"))
        assertEquals("adhoc_error_too_close", adhocErrorSpec("invalid_query", "route_too_close").title)
        assertEquals("adhoc_error_refused", adhocErrorSpec("invalid_query", null).title)
        assertEquals("adhoc_error_upstream", adhocErrorSpec("upstream", null).title)
        assertEquals("adhoc_error_unknown", adhocErrorSpec("something_new", null).title)
    }

    // -- paging -------------------------------------------------------------

    private val from = StopOption("60201468", "Westbahnhof")
    private val to = StopOption("60201040", "Praterstern")

    private fun plan(dep: String, arr: String, planned: String? = null) = RouteAttrs(
        trips = listOf(
            RouteTrip(
                departure = dep,
                arrival = arr,
                legs = listOf(
                    RouteLeg(
                        line = "U6",
                        origin = RouteStop(planned = dep),
                        destination = RouteStop(planned = arr),
                    ),
                ),
            ),
        ),
        planned_for = planned,
    )

    private fun answeredState(mode: String = AdhocState.TIME_NOW, whenText: String = "", history: List<PageStep> = emptyList()): AdhocState {
        val base = AdhocState(from = from, to = to, timeMode = mode, whenText = whenText, pageHistory = history)
        return base.copy(planKey = base.queryKey(false))
    }

    @Test
    fun queryKeyMatchesTheCard() {
        assertEquals("1>2|now|", queryKey("1", "2", PageStep("now", "x"), false))
        assertEquals("1>2|depart@2026-09-14T08:00|step-free", queryKey("1", "2", PageStep("depart", "2026-09-14T08:00"), true))
    }

    @Test
    fun laterStepsToTheMinuteAfterTheBestLeaves() {
        val p = plan("2026-09-14T07:57:00+02:00", "2026-09-14T08:11:00+02:00")
        val a = answeredState()
        assertEquals(PageStep("depart", "2026-09-14T07:58"), laterStep(a, p, false, now))
        // An unanswered question has nothing to step from.
        assertNull(laterStep(a.copy(planKey = "other"), p, false, now))
    }

    @Test
    fun earlierRetracesLaterThenArrivesBefore() {
        val p = plan("2026-09-14T08:30:00+02:00", "2026-09-14T08:45:00+02:00", planned = "2026-09-14T08:30:00+02:00")
        // On "now" with no history: nothing earlier, it has left.
        assertNull(earlierStep(answeredState(), p, false, now))
        // After a "Später": back to exactly where it came from.
        val back = PageStep("now", "")
        val afterLater = answeredState("depart", "2026-09-14T07:58", listOf(back))
        assertEquals(back, earlierStep(afterLater, p, false, now))
        // A chosen time with no history: arrive a minute before this one arrives.
        val chosen = answeredState("depart", "2026-09-14T08:30")
        assertEquals(PageStep("arrive", "2026-09-14T08:44"), earlierStep(chosen, p, false, now))
        assertTrue(canGoEarlier(chosen, p, false, now))
    }

    @Test
    fun budgetHoldsStepsBackOnlyWhenNoRecentAnswer() {
        val step = PageStep("depart", "2026-09-14T07:58")
        val spent = answeredState().copy(requestsLeft = 0, requestsNextAtMs = now + 40_000)
        assertTrue(mustWait(spent, step, false, now))
        val recently = spent.copy(answeredAt = mapOf(spent.queryKey(false, step) to now - 60_000))
        assertFalse(mustWait(recently, step, false, now))
        val long = spent.copy(answeredAt = mapOf(spent.queryKey(false, step) to now - ADHOC_HELD_MS))
        assertTrue(mustWait(long, step, false, now))
        assertFalse(mustWait(spent.copy(requestsLeft = 3), step, false, now))
    }

    @Test
    fun budgetNoteSpeaksUpLate() {
        val de = Strings("de")
        // The card's strings use no-break spaces before units; compare with plain ones.
        fun note(a: AdhocState) = budgetNote(a, now, de).replace('\u00A0', ' ').replace('\u202F', ' ')
        assertEquals("", note(AdhocState(requestsLeft = 5)))
        assertEquals("Noch 2 Abfragen", note(AdhocState(requestsLeft = 2)))
        assertEquals("Noch 1 Abfrage, +1 in 30 s", note(AdhocState(requestsLeft = 1, requestsNextAtMs = now + 30_000)))
        assertEquals("Nächste Abfrage in 40 s", note(AdhocState(requestsLeft = 0, requestsNextAtMs = now + 39_500)))
        assertEquals("", note(AdhocState()))
    }

    @Test
    fun rememberAnswerDropsWhatTheBackendNoLongerHolds() {
        val kept = rememberAnswer(mapOf("old" to now - ADHOC_HELD_MS, "fresh" to now - 1_000), "new", now, now)
        assertEquals(setOf("fresh", "new"), kept.keys)
    }

    @Test
    fun replanGate() {
        val catalogue = setOf("60201012", "60201040")
        assertTrue(canReplanFrom("60201012", "60201040", true, 2, catalogue))
        assertFalse(canReplanFrom("60201012", "60201040", false, 2, catalogue))
        assertFalse(canReplanFrom("60201012", "60201040", true, 0, catalogue))
        assertFalse(canReplanFrom("60201040", "60201040", true, 2, catalogue))
        assertFalse(canReplanFrom("99999999", "60201040", true, 2, catalogue))
        assertFalse(canReplanFrom("60201012", "60201040", true, 2, null))
    }

    @Test
    fun stopFilteringRanksLikeTheCard() {
        val stops = listOf(
            StopOption("1", "Neubaugasse (Wien) — 300 m"),
            StopOption("2", "Stephansplatz (Wien)"),
            StopOption("3", "Währinger Straße-Volksoper (Wien)"),
            StopOption("4", "Schottenring (Wien) · U2, U4"),
            StopOption("5", "Rathaus (Wien)"),
        )
        fun values(q: String, limit: Int = 50) = filterStops(stops, q, limit).first.map { it.value }
        assertEquals("wahringer strasse", foldStopText("Währinger Straße"))
        assertEquals(listOf("3"), values("WAHRINGER strasse"))
        assertEquals(listOf("1"), values("gasse"))
        assertEquals(listOf("3", "4"), values("ring"))
        assertEquals(listOf("2", "3"), values("st"))
        assertEquals(listOf("3"), values("oper"))
        assertEquals(listOf("5"), values("haus"))
        assertEquals(listOf("4"), values("u4 schotten"))
        assertEquals(emptyList<String>(), values("nothing here"))
        assertEquals(listOf("1", "2", "3", "4", "5"), values("   "))
        assertEquals(5, filterStops(stops, "wien", 3).second)
        assertEquals("Neubaugasse (Wien)", stops[0].name)
    }

    /** Every string key the widget asks for exists in German and in English. */
    @Test
    fun everyStringKeyExists() {
        val src = File("src/main/java/dev/hawl/routewidget")
        assertTrue("run from the module directory", src.isDirectory)
        val text = src.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val keys = Regex("""\bt\("([a-z_]+)"""").findAll(text).map { it.groupValues[1] }.toSet() +
            Regex("""strings\.t\("([a-z_]+)"""").findAll(text).map { it.groupValues[1] }.toSet() +
            Regex("""ErrorSpec\([^,]+,\s*"([a-z_]+)",\s*(?:"([a-z_]+)"|null)""").findAll(text)
                .flatMap { listOfNotNull(it.groupValues[1], it.groupValues[2].ifEmpty { null }) }.toSet() +
            listOf("elevator", "stairs", "escalator", "ramp").flatMap { listOf("access_$it", "access_${it}_up", "access_${it}_down") }
        assertTrue(keys.size > 40)
        for (lang in listOf("de", "en")) {
            val s = Strings(lang)
            for (key in keys) assertTrue("$lang is missing '$key'", s.has(key))
        }
    }
}
