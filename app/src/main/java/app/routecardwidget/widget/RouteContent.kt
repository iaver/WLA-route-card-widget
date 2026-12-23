package app.routecardwidget.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import app.routecardwidget.R
import app.routecardwidget.data.AdhocState
import app.routecardwidget.data.RouteAttrs
import app.routecardwidget.data.RouteLeg
import app.routecardwidget.data.RouteStop
import app.routecardwidget.data.RouteTransfer
import app.routecardwidget.data.RouteTrip
import app.routecardwidget.data.WidgetConfig
import app.routecardwidget.data.WidgetState
import app.routecardwidget.logic.ATTRIBUTION_FALLBACK
import app.routecardwidget.logic.RideFrequency
import app.routecardwidget.logic.Retry
import app.routecardwidget.logic.Strings
import app.routecardwidget.logic.adhocErrorSpec
import app.routecardwidget.logic.awaitsFirstPlan
import app.routecardwidget.logic.budgetNote
import app.routecardwidget.logic.canReplanFrom
import app.routecardwidget.logic.catchableDeparture
import app.routecardwidget.logic.clockOf
import app.routecardwidget.logic.dayText
import app.routecardwidget.logic.delayedClock
import app.routecardwidget.logic.earlierStep
import app.routecardwidget.logic.heroSub
import app.routecardwidget.logic.laterStep
import app.routecardwidget.logic.legTypeIcon
import app.routecardwidget.logic.minutesUntil
import app.routecardwidget.logic.mustWait
import app.routecardwidget.logic.notices
import app.routecardwidget.logic.pagerWait
import app.routecardwidget.logic.platformText
import app.routecardwidget.logic.replanDeparture
import app.routecardwidget.logic.rideFrequency
import app.routecardwidget.logic.rideKey
import app.routecardwidget.logic.roundedClock
import app.routecardwidget.logic.sameStop
import app.routecardwidget.logic.secondsUntil
import app.routecardwidget.logic.stopMapUrl
import app.routecardwidget.logic.transitLegs
import app.routecardwidget.logic.tripKey
import app.routecardwidget.logic.upcomingTrips
import app.routecardwidget.logic.viennaClock
import app.routecardwidget.logic.viennaInputToMs
import app.routecardwidget.logic.viennaShortDate
import app.routecardwidget.logic.walkAccess
import app.routecardwidget.logic.windowDays
import app.routecardwidget.logic.windowRange
import app.routecardwidget.sync.Refresher

/** Below this height the widget shows only the answer: when to leave, and on what. */
private val COMPACT_HEIGHT: Dp = 150.dp

/** Everything the renderer needs, worked out once per composition. */
class RenderCtx(
    val context: Context,
    val appWidgetId: Int,
    val state: WidgetState,
    val cfg: WidgetConfig,
    val strings: Strings,
    val p: Palette,
    val nowMs: Long,
    val width: Dp,
    /** The stop catalogue, for "Ab hier suchen". */
    val catalogue: Set<String>?,
    val preview: Boolean,
) {
    /** Width of the strand's text column. */
    val bodyWidth: Dp get() = width - 28.dp - GUTTER - RAIL - COL_GAP * 2

    fun t(key: String, vararg args: Pair<String, Any>) = strings.t(key, *args)

    fun run(callback: Class<out androidx.glance.appwidget.action.ActionCallback>, vararg params: androidx.glance.action.ActionParameters.Pair<out Any>): Action? =
        if (preview) null else actionRunCallback(callback, actionParametersOf(*params))

    fun open(intent: android.content.Intent): Action? = if (preview) null else actionStartActivity(intent)
}

private fun GlanceModifier.maybeClickable(action: Action?): GlanceModifier =
    if (action != null) clickable(action) else this

typealias Item = @Composable () -> Unit

@Composable
fun WidgetContent(
    state: WidgetState,
    appWidgetId: Int,
    catalogue: Set<String>?,
    preview: Boolean = false,
) {
    val context = LocalContext.current
    val cfg = state.config
    val strings = Strings.forSetting(cfg?.language ?: "auto")
    val p = Palette.forTheme(cfg?.theme ?: "auto")
    val size = LocalSize.current
    val now = if (preview && state.nowMs > 0) state.nowMs else maxOf(System.currentTimeMillis(), state.nowMs)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(R.drawable.widget_bg), colorFilter = tint(p.background))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (cfg == null) {
            EmptyState(
                R.drawable.ic_cog,
                strings.t("widget_not_configured"),
                strings.t("widget_not_configured_detail"),
                p,
                if (preview) null else actionStartActivity(Launch.configure(context, appWidgetId)),
            )
            return@Column
        }
        val ctx = RenderCtx(context, appWidgetId, state, cfg, strings, p, now, size.width, catalogue, preview)
        Header(ctx)
        val items = if (size.height < COMPACT_HEIGHT) compactItems(ctx) else bodyItems(ctx)
        LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            items(items.size) { i -> items[i]() }
        }
    }
}

// ---------------------------------------------------------------------------
// Header: heading left, "Zuletzt aktualisiert" right (tap: refresh)
// ---------------------------------------------------------------------------

@Composable
private fun Header(ctx: RenderCtx) {
    val attrs = ctx.state.attrs
    val heading = ctx.cfg.title.ifBlank {
        when {
            ctx.cfg.isAdhoc -> ctx.t("adhoc_heading")
            attrs?.origin != null && attrs.destination != null -> "${attrs.origin} → ${attrs.destination}"
            else -> ctx.t("heading_fallback")
        }
    }
    val fetched = viennaClock(attrs?.fetched_at)
    val updated = when {
        ctx.state.loading -> ctx.t("loading")
        fetched.isEmpty() -> ctx.t("refresh")
        ctx.width < 260.dp -> fetched
        else -> ctx.t("updated", "time" to fetched)
    }
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.defaultWeight().maybeClickable(ctx.open(Launch.openHomeAssistant(ctx.context, ctx.cfg))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(R.drawable.ic_map_marker_path, ctx.p.secondary, 18.dp)
            HSpace(8.dp)
            Text(heading, style = style(ctx.p.text, 14.sp, bold = true), maxLines = 1)
        }
        HSpace(8.dp)
        Row(
            modifier = GlanceModifier.maybeClickable(ctx.run(RefreshAction::class.java)).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (fetched.isEmpty()) R.drawable.ic_refresh else R.drawable.ic_update, ctx.p.secondary, 13.dp)
            HSpace(3.dp)
            Text(updated, style = style(ctx.p.secondary, 11.sp), maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------------------
// Body
// ---------------------------------------------------------------------------

private fun bodyItems(ctx: RenderCtx): List<Item> {
    val items = mutableListOf<Item>()
    val attrs = ctx.state.attrs
    if (ctx.cfg.isAdhoc) adhocItems(ctx, items) else routeItems(ctx, attrs, items)
    if (!ctx.cfg.hideAttribution) {
        val attribution = attrs?.attribution?.takeIf { it.isNotBlank() } ?: ATTRIBUTION_FALLBACK
        items += {
            Text(
                attribution,
                modifier = GlanceModifier.padding(top = 10.dp),
                style = style(ctx.p.secondary, 10.sp),
            )
        }
    }
    return items
}

/** Problems reaching HA itself. With a plan on screen: a banner over it. */
private fun transportProblem(ctx: RenderCtx): Triple<Int, String, String?>? {
    val err = ctx.state.error ?: return null
    return when (err.code) {
        "not_configured" -> Triple(R.drawable.ic_cog, ctx.t("not_configured"), ctx.t("not_configured_detail"))
        "auth" -> Triple(R.drawable.ic_key_alert_outline, ctx.t("auth_failed"), ctx.t("auth_failed_detail"))
        "network" -> Triple(
            R.drawable.ic_cloud_off_outline,
            ctx.t("ha_unreachable"),
            if (ctx.state.lastFetchMs > 0) {
                ctx.t("ha_unreachable_detail", "time" to viennaClock(ctx.state.lastFetchMs))
            } else {
                ctx.t("ha_unreachable_empty")
            },
        )
        "http" -> Triple(R.drawable.ic_alert_circle_outline, ctx.t("http_error"), err.message)
        else -> null
    }
}

private fun problemItem(ctx: RenderCtx, problem: Triple<Int, String, String?>, asBanner: Boolean): Item = {
    val code = ctx.state.error?.code
    val action = if (code == "auth" || code == "not_configured") {
        ctx.open(Launch.settings(ctx.context))
    } else {
        ctx.run(RefreshAction::class.java)
    }
    if (asBanner) {
        Box(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp).maybeClickable(action)) {
            NoticeBox(problem.second, problem.third ?: "", ctx.p)
        }
    } else {
        EmptyState(problem.first, problem.second, problem.third, ctx.p, action)
    }
}

private fun routeItems(ctx: RenderCtx, attrs: RouteAttrs?, items: MutableList<Item>) {
    val problem = transportProblem(ctx)
    val stateValue = ctx.state.entityState
    if (ctx.state.error?.code == "entity_missing") {
        items += { EmptyState(R.drawable.ic_alert_outline, ctx.t("entity_missing", "entity" to ctx.cfg.entity), null, ctx.p) }
        return
    }
    if (attrs == null || stateValue == null) {
        items += if (problem != null) {
            problemItem(ctx, problem, asBanner = false)
        } else {
            { EmptyState(R.drawable.ic_timer_sand, ctx.t("loading"), null, ctx.p) }
        }
        return
    }
    if (problem != null) items += problemItem(ctx, problem, asBanner = true)
    val isRoute = attrs.trips != null && attrs.origin != null && attrs.destination != null && attrs.active != null
    if (!isRoute && stateValue != "unavailable") {
        items += { EmptyState(R.drawable.ic_swap_horizontal, ctx.t("not_a_route"), null, ctx.p) }
        return
    }
    if (stateValue == "unavailable") {
        items += { EmptyState(R.drawable.ic_cloud_off_outline, ctx.t("unavailable"), ctx.t("unavailable_detail"), ctx.p) }
        return
    }
    if (attrs.active == false) {
        val whenText = listOf(windowDays(attrs.active_window, ctx.strings.lang), windowRange(attrs.active_window))
            .filter { it.isNotEmpty() }.joinToString(" ")
        items += {
            EmptyState(
                R.drawable.ic_sleep,
                ctx.t("inactive"),
                if (whenText.isNotEmpty()) ctx.t("inactive_detail", "when" to whenText) else null,
                ctx.p,
            )
        }
        return
    }
    if (awaitsFirstPlan(attrs)) {
        items += { EmptyState(R.drawable.ic_timer_sand, ctx.t("route_loading"), null, ctx.p) }
        return
    }
    val trips = upcomingTrips(attrs, ctx.nowMs)
    if (trips.isEmpty()) {
        items += { EmptyState(R.drawable.ic_timetable, ctx.t("no_trips"), ctx.t("no_trips_detail"), ctx.p) }
        return
    }
    tripItems(ctx, trips, attrs, items)
}

private fun adhocItems(ctx: RenderCtx, items: MutableList<Item>) {
    val a = ctx.state.adhoc
    items += { Pickers(ctx) }
    items += { TimeModes(ctx) }
    if (a.from != null && a.to != null && a.from.value != a.to.value) items += { Pager(ctx) }
    a.replanFrom?.let { origin ->
        items += {
            Row(
                modifier = GlanceModifier.padding(bottom = 6.dp).maybeClickable(ctx.run(BackToOriginAction::class.java)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(R.drawable.ic_arrow_u_left_top, ctx.p.accent, 16.dp)
                HSpace(4.dp)
                Text(ctx.t("replan_back", "stop" to origin.name), style = style(ctx.p.accent, 13.sp, bold = true))
            }
        }
    }
    if (a.from == null || a.to == null) {
        items += { EmptyState(R.drawable.ic_map_marker_path, ctx.t("adhoc_pick"), ctx.t("adhoc_pick_detail"), ctx.p) }
        return
    }
    val problem = transportProblem(ctx)
    val err = ctx.state.error
    val plan = ctx.state.attrs
    if (err != null && problem == null) {
        // One of the integration's own errors.
        val spec = adhocErrorSpec(err.code, err.translationKey)
        val wait = secondsUntil(err.retryAtMs, ctx.nowMs)
        val detail = if (spec.retry == Retry.Countdown && wait > 0) {
            ctx.t("adhoc_error_retry_detail", "s" to wait)
        } else {
            spec.detail?.let { ctx.t(it) }
        }
        items += { EmptyState(spec.icon, ctx.t(spec.title), detail, ctx.p, ctx.run(RefreshAction::class.java)) }
        return
    }
    if (problem != null && plan == null) {
        items += problemItem(ctx, problem, asBanner = false)
        return
    }
    if (problem != null) items += problemItem(ctx, problem, asBanner = true)
    val paused = Refresher.isPaused(ctx.state, ctx.nowMs)
    if (paused) {
        items += {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .background(ImageProvider(R.drawable.notice_bg), colorFilter = tint(ctx.p.divider))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(R.drawable.ic_pause_circle_outline, ctx.p.secondary, 16.dp)
                HSpace(6.dp)
                Text(ctx.t("adhoc_paused"), modifier = GlanceModifier.defaultWeight(), style = style(ctx.p.text, 12.sp))
                Text(
                    ctx.t("adhoc_resume"),
                    modifier = GlanceModifier.maybeClickable(ctx.run(ResumeAction::class.java)),
                    style = style(ctx.p.accent, 12.sp, bold = true),
                )
            }
        }
    }
    if (plan == null) {
        if (!paused) items += { EmptyState(R.drawable.ic_timer_sand, ctx.t("adhoc_loading"), null, ctx.p) }
        return
    }
    if (plan.stale == true && !paused) {
        val time = viennaClock(plan.fetched_at)
        val note = when {
            a.requestsLeft == null -> ctx.t("adhoc_stale")
            time.isNotEmpty() -> ctx.t("adhoc_stale_short_at", "time" to time)
            else -> ctx.t("adhoc_stale_short")
        }
        items += {
            Row(modifier = GlanceModifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_timer_sand, ctx.p.secondary, 14.dp)
                HSpace(4.dp)
                Text(note, style = style(ctx.p.secondary, 12.sp))
            }
        }
    }
    val trips = upcomingTrips(plan, ctx.nowMs)
    if (trips.isEmpty()) {
        if (!paused) {
            items += { EmptyState(R.drawable.ic_timetable, ctx.t("adhoc_no_trips"), ctx.t("adhoc_no_trips_detail"), ctx.p) }
        }
        return
    }
    tripItems(ctx, trips, plan, items)
}

// ---------------------------------------------------------------------------
// Ad-hoc controls
// ---------------------------------------------------------------------------

@Composable
private fun Pickers(ctx: RenderCtx) {
    val a = ctx.state.adhoc
    Row(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            PickerField(ctx, ctx.t("adhoc_from"), a.from?.name, "from")
            VSpace(6.dp)
            PickerField(ctx, ctx.t("adhoc_to"), a.to?.name, "to")
        }
        HSpace(8.dp)
        Box(
            modifier = GlanceModifier
                .size(40.dp)
                .background(ImageProvider(R.drawable.circle_outline), colorFilter = tint(ctx.p.secondary))
                .maybeClickable(ctx.run(SwapAction::class.java)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(R.drawable.ic_swap_vertical, ctx.p.text, 20.dp)
        }
    }
}

@Composable
private fun PickerField(ctx: RenderCtx, label: String, value: String?, which: String) {
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .background(ImageProvider(R.drawable.field_outline), colorFilter = tint(ctx.p.secondary))
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .maybeClickable(ctx.open(Launch.pickStop(ctx.context, ctx.appWidgetId, which))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = GlanceModifier.width(40.dp), style = style(ctx.p.secondary, 11.sp), maxLines = 1)
        Text(
            value ?: "—",
            modifier = GlanceModifier.defaultWeight(),
            style = style(ctx.p.text, 14.sp),
            maxLines = 1,
        )
        Icon(R.drawable.ic_chevron_down, ctx.p.secondary, 18.dp)
    }
}

@Composable
private fun TimeModes(ctx: RenderCtx) {
    val a = ctx.state.adhoc
    Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ModeChip(ctx, ctx.t("when_now"), a.timeMode == AdhocState.TIME_NOW, ctx.run(TimeNowAction::class.java))
            HSpace(6.dp)
            ModeChip(
                ctx,
                ctx.t("when_depart"),
                a.timeMode == AdhocState.TIME_DEPART,
                ctx.open(Launch.pickTime(ctx.context, ctx.appWidgetId, AdhocState.TIME_DEPART)),
            )
            HSpace(6.dp)
            ModeChip(
                ctx,
                ctx.t("when_arrive"),
                a.timeMode == AdhocState.TIME_ARRIVE,
                ctx.open(Launch.pickTime(ctx.context, ctx.appWidgetId, AdhocState.TIME_ARRIVE)),
            )
        }
        if (a.timeMode != AdhocState.TIME_NOW) {
            val ms = viennaInputToMs(a.whenText)
            val label = if (ms != null) {
                val iso = java.time.Instant.ofEpochMilli(ms).atZone(app.routecardwidget.logic.VIENNA).toOffsetDateTime().toString()
                "${viennaShortDate(iso, ctx.strings.lang)} ${viennaClock(ms)}"
            } else {
                a.whenText
            }
            Row(
                modifier = GlanceModifier
                    .padding(top = 6.dp)
                    .maybeClickable(ctx.open(Launch.pickTime(ctx.context, ctx.appWidgetId, a.timeMode))),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(R.drawable.ic_timetable, ctx.p.secondary, 16.dp)
                HSpace(6.dp)
                Text(label, style = style(ctx.p.text, 13.sp, bold = true))
                HSpace(4.dp)
                Icon(R.drawable.ic_chevron_down, ctx.p.secondary, 16.dp)
            }
        }
    }
}

@Composable
private fun ModeChip(ctx: RenderCtx, label: String, selected: Boolean, action: Action?) {
    Box(
        modifier = GlanceModifier
            .background(
                ImageProvider(if (selected) R.drawable.pill_fill else R.drawable.pill_outline),
                colorFilter = tint(if (selected) ctx.p.accentSoft else ctx.p.secondary),
            )
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .maybeClickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = style(if (selected) ctx.p.accent else ctx.p.text, 12.sp, bold = true), maxLines = 1)
    }
}

@Composable
private fun Pager(ctx: RenderCtx) {
    val a = ctx.state.adhoc
    val plan = ctx.state.attrs
    val stepFree = ctx.cfg.stepFree
    val later = laterStep(a, plan, stepFree, ctx.nowMs)
    val earlier = earlierStep(a, plan, stepFree, ctx.nowMs)
    val laterOff = later == null || mustWait(a, later, stepFree, ctx.nowMs)
    val earlierOff = earlier == null || mustWait(a, earlier, stepFree, ctx.nowMs)
    val note = if (ctx.state.error != null) "" else budgetNote(a, ctx.nowMs, ctx.strings)
    val waiting = pagerWait(a, ctx.nowMs) > 0
    Row(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PageButton(ctx, ctx.t("page_earlier"), R.drawable.ic_chevron_left, iconFirst = true, off = earlierOff, mode = "earlier")
        Row(
            modifier = GlanceModifier.defaultWeight().padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (note.isNotEmpty()) {
                if (waiting) {
                    Icon(R.drawable.ic_timer_sand, ctx.p.secondary, 13.dp)
                    HSpace(2.dp)
                }
                Text(note, style = style(ctx.p.secondary, 11.sp, align = TextAlign.Center), maxLines = 2)
            }
        }
        PageButton(ctx, ctx.t("page_later"), R.drawable.ic_chevron_right, iconFirst = false, off = laterOff, mode = "later")
    }
}

@Composable
private fun PageButton(ctx: RenderCtx, label: String, icon: Int, iconFirst: Boolean, off: Boolean, mode: String) {
    val c = if (off) ctx.p.divider else ctx.p.text
    Row(
        modifier = GlanceModifier
            .background(ImageProvider(R.drawable.pill_outline), colorFilter = tint(if (off) ctx.p.divider else ctx.p.secondary))
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .maybeClickable(if (off) null else ctx.run(PageAction::class.java, ActionKeysPair.mode(mode))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconFirst) Icon(icon, c, 16.dp)
        Text(label, style = style(c, 12.sp, bold = true), maxLines = 1)
        if (!iconFirst) Icon(icon, c, 16.dp)
    }
}

private object ActionKeysPair {
    fun mode(v: String) = ActionKeys.MODE to v
    fun key(v: String) = ActionKeys.KEY to v
}

// ---------------------------------------------------------------------------
// Trips: hero, notices, strand, alternatives, last connection
// ---------------------------------------------------------------------------

private fun tripItems(ctx: RenderCtx, trips: List<RouteTrip>, attrs: RouteAttrs, items: MutableList<Item>) {
    val best = trips.first()
    val alternatives = trips.drop(1).take(ctx.cfg.alternatives.coerceIn(0, 3))
    items += { Hero(ctx, best, attrs) }
    noticeItems(ctx, best, attrs, items)
    strandItems(ctx, best, attrs, "", items)
    if (alternatives.isNotEmpty()) alternativeItems(ctx, alternatives, attrs, items)
    lastConnectionItem(ctx, attrs)?.let { items += it }
}

@Composable
private fun Hero(ctx: RenderCtx, trip: RouteTrip, attrs: RouteAttrs) {
    val planned = !attrs.planned_for.isNullOrEmpty()
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            if (planned) {
                Text(
                    ctx.t("planned_departs", "day" to dayText(trip.departure, ctx.nowMs, ctx.strings)),
                    style = style(ctx.p.secondary, 12.sp),
                )
                Text(clockOf(trip.departure), style = style(ctx.p.text, 32.sp, bold = true), maxLines = 1)
            } else {
                Text(ctx.t("leave_in"), style = style(ctx.p.secondary, 12.sp))
                val minutes = minutesUntil(trip.departure, ctx.nowMs)
                if (minutes == 0) {
                    Text(ctx.t("now"), style = style(ctx.p.text, 32.sp, bold = true), maxLines = 1)
                } else {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("${minutes ?: "–"}", style = style(ctx.p.text, 32.sp, bold = true), maxLines = 1)
                        HSpace(4.dp)
                        Text("min", modifier = GlanceModifier.padding(bottom = 5.dp), style = style(ctx.p.text, 14.sp, bold = true))
                    }
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (planned) {
                    ctx.t("planned_arrives", "time" to clockOf(trip.arrival))
                } else {
                    "${clockOf(trip.departure)} – ${clockOf(trip.arrival)}"
                },
                style = style(ctx.p.text, 16.sp, bold = true, align = TextAlign.End),
                maxLines = 1,
            )
            Text(heroSub(trip, ctx.strings), style = style(ctx.p.secondary, 12.sp, align = TextAlign.End), maxLines = 1)
        }
    }
}

private fun noticeItems(ctx: RenderCtx, trip: RouteTrip, attrs: RouteAttrs, items: MutableList<Item>) {
    for (n in notices(trip, attrs, ctx.strings)) {
        items += {
            Box(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) { NoticeBox(n.title, n.detail, ctx.p) }
        }
    }
}

private fun pinFor(ctx: RenderCtx, stop: RouteStop): Action? {
    if (!ctx.cfg.showMapPins) return null
    val url = stopMapUrl(stop.name, stop.latitude, stop.longitude) ?: return null
    return ctx.open(Launch.view(url))
}

/** The best connection's (or an opened alternative's) strand, row by row. */
private fun strandItems(ctx: RenderCtx, trip: RouteTrip, attrs: RouteAttrs, scope: String, items: MutableList<Item>) {
    val legs = transitLegs(trip)
    if (legs.isEmpty()) return
    legs.forEachIndexed { i, leg ->
        val colours = legColours(leg, attrs)
        legItems(ctx, leg, colours.bg, colours.fg, i == 0, attrs, if (i == 0) walkAccess(trip, true) else null, scope, items)
        val next = legs.getOrNull(i + 1)
        if (next != null) changeItems(ctx, leg, next, colours.bg, trip.transfers.getOrNull(i), attrs, items)
    }
    val last = legs.last()
    val lastColour = legColours(last, attrs).bg
    items += {
        StrandRow(
            ctx.p, lastColour, top = Seg.SOLID, bottom = Seg.NONE, node = Node.End,
            gutter = { StopTime(last.destination, ctx.p, bold = true) },
        ) {
            StopName(last.destination.name, ctx.p, bold = true, pin = pinFor(ctx, last.destination), availableWidth = ctx.bodyWidth)
            AccessLines(walkAccess(trip, false), attrs, ctx.p, ctx.strings, ctx.bodyWidth)
        }
    }
}

private fun legItems(
    ctx: RenderCtx,
    leg: RouteLeg,
    colour: Int,
    fg: Int?,
    first: Boolean,
    attrs: RouteAttrs,
    accessBefore: List<app.routecardwidget.data.AccessStep>?,
    scope: String,
    items: MutableList<Item>,
) {
    val icon = legTypeIcon(leg.type, leg.line)
    val between = leg.stops ?: emptyList()
    val late = delayedClock(leg.origin) != null
    val key = if (scope.isNotEmpty()) "$scope#${rideKey(leg)}" else rideKey(leg)
    val open = between.isNotEmpty() && key in ctx.state.openRides
    val platform = platformText(leg, ctx.strings)
    val colours = legColours(leg, attrs)

    // Boarding stop: time, vehicle node, name + pin, then badge · towards · platform · live.
    items += {
        StrandRow(
            ctx.p, colour,
            top = if (first) Seg.NONE else Seg.DOTTED,
            bottom = Seg.SOLID,
            node = if (icon != null) Node.Vehicle(icon, fg) else Node.Start,
            gutter = { StopTime(leg.origin, ctx.p, bold = true) },
        ) {
            StopName(leg.origin.name, ctx.p, bold = true, pin = pinFor(ctx, leg.origin), availableWidth = ctx.bodyWidth)
            if (first) AccessLines(accessBefore, attrs, ctx.p, ctx.strings, ctx.bodyWidth)
            Row(modifier = GlanceModifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                LineBadge(leg.line ?: "", colours)
                HSpace(6.dp)
                val towards = leg.towards?.let { ctx.t("towards", "towards" to it) } ?: ""
                val text = listOf(towards, platform).filter { it.isNotEmpty() }.joinToString(", ")
                Text(text, modifier = GlanceModifier.defaultWeight(), style = style(ctx.p.text, 13.sp), maxLines = 2)
                if (leg.realtime) {
                    HSpace(4.dp)
                    Icon(R.drawable.ic_access_point, ctx.p.rt, 16.dp)
                }
                if (leg.low_floor && attrs.step_free == true) {
                    HSpace(4.dp)
                    Icon(R.drawable.ic_wheelchair_accessibility, ctx.p.secondary, 16.dp)
                }
            }
        }
    }

    // Ride detail: duration in the gutter, "7 Stationen ⌄" and how often the line runs.
    items += {
        val stopsText = if (leg.stop_count == 1) ctx.t("stops_one") else ctx.t("stops_many", "n" to leg.stop_count)
        StrandRow(
            ctx.p, colour, top = Seg.SOLID, bottom = Seg.SOLID, node = Node.None,
            gutter = {
                Text(
                    leg.duration_minutes?.let { ctx.t("minutes", "n" to it) } ?: "",
                    modifier = GlanceModifier.padding(top = 6.dp),
                    style = style(ctx.p.secondary, 12.sp, align = TextAlign.End),
                    maxLines = 1,
                )
            },
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (between.isNotEmpty()) {
                    Row(
                        modifier = GlanceModifier.maybeClickable(ctx.run(ToggleRideAction::class.java, ActionKeysPair.key(key)))
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stopsText, style = style(ctx.p.secondary, 12.sp), maxLines = 1)
                        HSpace(2.dp)
                        Icon(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, ctx.p.secondary, 18.dp)
                    }
                } else {
                    Text(stopsText, style = style(ctx.p.secondary, 12.sp), maxLines = 1)
                }
                Spacer(GlanceModifier.defaultWeight())
                val freq = when (val f = rideFrequency(leg)) {
                    is RideFrequency.Every -> ctx.t("every_minutes", "n" to f.minutes)
                    is RideFrequency.Upcoming -> ctx.t("then_at", "times" to f.times.joinToString(", "))
                    null -> ""
                }
                if (freq.isNotEmpty()) Text(freq, style = style(ctx.p.secondary, 12.sp), maxLines = 1)
            }
        }
    }

    // The stops in between, when opened.
    if (open) {
        between.forEachIndexed { i, stop ->
            items += {
                StrandRow(
                    ctx.p, colour, top = Seg.SOLID, bottom = Seg.SOLID, node = Node.Dot,
                    centre = SMALL_NODE_CENTRE,
                    bottomPadding = if (i == between.lastIndex) 10.dp else 4.dp,
                    gutter = {
                        Text(
                            if (late) roundedClock(stop.time) else clockOf(stop.time),
                            style = if (late) style(ctx.p.late, 12.sp, bold = true, align = TextAlign.End)
                            else style(ctx.p.secondary, 12.sp, align = TextAlign.End),
                            maxLines = 1,
                        )
                    },
                ) {
                    Text(stop.name, style = style(ctx.p.text, 12.sp), maxLines = 2)
                }
            }
        }
    }
}

/** Getting off, then the change: walk, grade, lifts, next catchable, "Ab hier suchen". */
private fun changeItems(
    ctx: RenderCtx,
    leg: RouteLeg,
    nextLeg: RouteLeg,
    colour: Int,
    transfer: RouteTransfer?,
    attrs: RouteAttrs,
    items: MutableList<Item>,
) {
    items += {
        StrandRow(
            ctx.p, colour, top = Seg.SOLID, bottom = Seg.DOTTED, node = Node.Ring,
            gutter = { StopTime(leg.destination, ctx.p, bold = false) },
        ) {
            val pin = if (!sameStop(leg.destination, nextLeg.origin)) pinFor(ctx, leg.destination) else null
            StopName(leg.destination.name, ctx.p, bold = false, pin = pin, availableWidth = ctx.bodyWidth)
        }
    }
    if (transfer == null) return
    val catchable = catchableDeparture(leg, transfer, nextLeg)
    val replanWhen = replanDeparture(leg.destination, transfer.walk_minutes, ctx.nowMs)
    val canReplan = replanWhen != null && ctx.cfg.isAdhoc && canReplanFrom(
        nextLeg.origin.stop_id,
        ctx.state.adhoc.to?.value,
        ctx.cfg.replanFromChange,
        ctx.cfg.alternatives,
        ctx.catalogue,
    )
    items += {
        StrandRow(ctx.p, colour, top = Seg.DOTTED, bottom = Seg.DOTTED, node = Node.None, bottomPadding = 6.dp) {
            Column(modifier = GlanceModifier.padding(top = 6.dp)) {
                val walking = transfer.walk_minutes > 0
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (walking) R.drawable.ic_walk else R.drawable.ic_swap_horizontal, ctx.p.secondary, 16.dp)
                    HSpace(4.dp)
                    Text(
                        ctx.t("transfer") + if (walking) ", ${ctx.t("walk", "n" to transfer.walk_minutes)}" else "",
                        style = style(ctx.p.secondary, 12.sp),
                        maxLines = 1,
                    )
                }
                VSpace(4.dp)
                RiskChip(transfer, ctx.p, ctx.strings)
                AccessLines(transfer.access, attrs, ctx.p, ctx.strings, ctx.bodyWidth)
                if (catchable != null) {
                    Text(
                        ctx.t("next_catchable", "time" to roundedClock(catchable)),
                        modifier = GlanceModifier.padding(top = 2.dp),
                        style = style(ctx.p.text, 12.sp, bold = true),
                    )
                }
                if (canReplan) {
                    Row(
                        modifier = GlanceModifier
                            .padding(top = 4.dp)
                            .maybeClickable(
                                ctx.run(
                                    ReplanAction::class.java,
                                    ActionKeys.STOP_ID to (nextLeg.origin.stop_id ?: ""),
                                    ActionKeys.STOP_NAME to nextLeg.origin.name,
                                    ActionKeys.WHEN to replanWhen,
                                ),
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(R.drawable.ic_directions_fork, ctx.p.accent, 16.dp)
                        HSpace(4.dp)
                        Text(ctx.t("replan_from_here"), style = style(ctx.p.accent, 12.sp, bold = true))
                    }
                }
            }
        }
    }
}

private fun alternativeItems(ctx: RenderCtx, trips: List<RouteTrip>, attrs: RouteAttrs, items: MutableList<Item>) {
    val open = ctx.state.alternativesOpen
    items += {
        Column(modifier = GlanceModifier.fillMaxWidth().padding(top = 10.dp)) {
            Divider(ctx.p)
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .maybeClickable(ctx.run(ToggleAlternativesAction::class.java)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, ctx.p.text, 20.dp)
                HSpace(6.dp)
                Text(ctx.t("alternatives", "n" to trips.size), style = style(ctx.p.text, 14.sp, bold = true))
            }
        }
    }
    if (!open) return
    trips.forEachIndexed { index, trip ->
        val key = tripKey(trip)
        val tripOpen = key in ctx.state.openAlternatives
        items += {
            Column(modifier = GlanceModifier.fillMaxWidth()) {
                if (index > 0) Divider(ctx.p)
                AlternativeSummary(ctx, trip, attrs, key, tripOpen)
            }
        }
        if (tripOpen) {
            noticeItems(ctx, trip, attrs, items)
            strandItems(ctx, trip, attrs, "alt-$key", items)
            items += { VSpace(8.dp) }
        }
    }
}

@Composable
private fun AlternativeSummary(ctx: RenderCtx, trip: RouteTrip, attrs: RouteAttrs, key: String, open: Boolean) {
    val worst = app.routecardwidget.logic.worstTransfer(trip)
    val first = trip.legs.firstOrNull()
    val delayed = if (first != null && !first.walk) delayedClock(first.origin) else null
    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .maybeClickable(ctx.run(ToggleAlternativeAction::class.java, ActionKeysPair.key(key))),
    ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (delayed != null) {
                Text(delayed.planned, style = style(ctx.p.secondary, 13.sp, strike = true), maxLines = 1)
                HSpace(3.dp)
                Text(delayed.expected, style = style(ctx.p.late, 13.sp, bold = true), maxLines = 1)
                Text(" – ${clockOf(trip.arrival)}", style = style(ctx.p.text, 13.sp, bold = true), maxLines = 1)
            } else {
                Text(
                    "${clockOf(trip.departure)} – ${clockOf(trip.arrival)}",
                    style = style(ctx.p.text, 13.sp, bold = true),
                    maxLines = 1,
                )
            }
            HSpace(8.dp)
            transitLegs(trip).take(4).forEach { leg ->
                LineBadge(leg.line ?: "", legColours(leg, attrs))
                HSpace(4.dp)
            }
            Spacer(GlanceModifier.defaultWeight())
            Text(
                trip.duration_minutes?.let { ctx.t("minutes", "n" to it) } ?: "",
                style = style(ctx.p.secondary, 12.sp),
                maxLines = 1,
            )
            Icon(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, ctx.p.secondary, 18.dp)
        }
        if (worst != null) {
            Box(modifier = GlanceModifier.padding(top = 4.dp)) { RiskChip(worst, ctx.p, ctx.strings) }
        }
    }
}

private fun lastConnectionItem(ctx: RenderCtx, attrs: RouteAttrs): Item? {
    val last = attrs.last_connection ?: return null
    if (upcomingTrips(RouteAttrs(trips = listOf(last)), ctx.nowMs).isEmpty()) return null
    return {
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(R.drawable.ic_weather_night, ctx.p.secondary, 16.dp)
            HSpace(6.dp)
            Text(
                ctx.t("last_connection", "time" to clockOf(last.departure)),
                modifier = GlanceModifier.defaultWeight(),
                style = style(ctx.p.secondary, 12.sp),
                maxLines = 2,
            )
            transitLegs(last).take(3).forEach { leg ->
                HSpace(4.dp)
                LineBadge(leg.line ?: "", legColours(leg, attrs))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Compact (a short widget): only the answer
// ---------------------------------------------------------------------------

private fun compactItems(ctx: RenderCtx): List<Item> {
    val attrs = ctx.state.attrs
    val trips = upcomingTrips(attrs, ctx.nowMs)
    val best = trips.firstOrNull()
    val problem = transportProblem(ctx)
    val openHa = ctx.open(Launch.openHomeAssistant(ctx.context, ctx.cfg))
    if (best == null || attrs == null) {
        val message: Item = {
            val text = when {
                problem != null -> problem.second
                ctx.cfg.isAdhoc && (ctx.state.adhoc.from == null || ctx.state.adhoc.to == null) -> ctx.t("adhoc_pick")
                attrs?.active == false -> ctx.t("inactive")
                ctx.state.error != null -> ctx.t(adhocErrorSpec(ctx.state.error.code, ctx.state.error.translationKey).title)
                attrs == null -> ctx.t("loading")
                !ctx.cfg.isAdhoc && awaitsFirstPlan(attrs) -> ctx.t("route_loading")
                else -> ctx.t("no_trips")
            }
            Text(text, modifier = GlanceModifier.maybeClickable(ctx.run(RefreshAction::class.java)), style = style(ctx.p.secondary, 13.sp))
        }
        return listOf(message)
    }
    val hero: Item = {
        Box(modifier = GlanceModifier.fillMaxWidth().maybeClickable(openHa)) { Hero(ctx, best, attrs) }
    }
    val lines: Item = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            transitLegs(best).take(5).forEach { leg ->
                LineBadge(leg.line ?: "", legColours(leg, attrs))
                HSpace(4.dp)
            }
            val worst = app.routecardwidget.logic.worstTransfer(best)
            if (worst != null && worst.risk != "ok") {
                HSpace(2.dp)
                RiskChip(worst, ctx.p, ctx.strings)
            }
        }
    }
    return listOf(hero, lines)
}
