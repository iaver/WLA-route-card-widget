package dev.hawl.routewidget.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.graphics.Color
import dev.hawl.routewidget.R
import dev.hawl.routewidget.data.AccessStep
import dev.hawl.routewidget.data.RouteAttrs
import dev.hawl.routewidget.data.RouteLeg
import dev.hawl.routewidget.data.RouteStop
import dev.hawl.routewidget.data.RouteTransfer
import dev.hawl.routewidget.logic.ChipColors
import dev.hawl.routewidget.logic.Strings
import dev.hawl.routewidget.logic.accessIcon
import dev.hawl.routewidget.logic.accessKey
import dev.hawl.routewidget.logic.accessOut
import dev.hawl.routewidget.logic.chipPalette
import dev.hawl.routewidget.logic.clockOf
import dev.hawl.routewidget.logic.delayedClock
import dev.hawl.routewidget.logic.riskIcon
import dev.hawl.routewidget.logic.riskText

/*
 * Building blocks for the route card's look in Glance (RemoteViews): the
 * three-column strand row (time gutter · rail · text), nodes, line badges,
 * risk chips, notices. Sizes follow the card's CSS (16px = 1rem → ~14sp).
 */

/** The strand's columns, as the card's `--gutter`, `--rail` and `--col-gap`. */
val GUTTER: Dp = 44.dp
val RAIL: Dp = 22.dp
val COL_GAP: Dp = 6.dp

/** Where a node's centre sits below a row's top: half the first text line. */
val NODE_CENTRE: Dp = 10.dp

/** The leg-stop rows are smaller text; their dot sits a little higher. */
val SMALL_NODE_CENTRE: Dp = 9.dp

fun color(argb: Int): ColorProvider = ColorProvider(Color(argb))

fun tint(c: ColorProvider) = ColorFilter.tint(c)

fun style(
    c: ColorProvider,
    size: TextUnit = 14.sp,
    bold: Boolean = false,
    align: TextAlign? = null,
    strike: Boolean = false,
) = TextStyle(
    color = c,
    fontSize = size,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    textAlign = align,
    textDecoration = if (strike) TextDecoration.LineThrough else null,
)

@Composable
fun Icon(res: Int, c: ColorProvider, size: Dp = 16.dp, modifier: GlanceModifier = GlanceModifier) {
    Image(
        provider = ImageProvider(res),
        contentDescription = null,
        modifier = modifier.size(size),
        colorFilter = tint(c),
    )
}

@Composable
fun HSpace(w: Dp) = Spacer(GlanceModifier.width(w))

@Composable
fun VSpace(h: Dp) = Spacer(GlanceModifier.height(h))

/** The line as a coloured badge ("U3" white on orange). */
@Composable
fun LineBadge(line: String, colours: ChipColors, small: Boolean = true) {
    Box(
        modifier = GlanceModifier
            .background(ImageProvider(R.drawable.chip_bg), colorFilter = tint(color(colours.bg)))
            .padding(horizontal = if (small) 6.dp else 8.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            line,
            style = style(color(colours.fg ?: 0xFFFFFFFF.toInt()), if (small) 12.sp else 13.sp, bold = true),
            maxLines = 1,
        )
    }
}

fun legColours(leg: RouteLeg, attrs: RouteAttrs): ChipColors = chipPalette(leg.line ?: "", attrs.line_colors)

/** A stop's time; running late: the expected time in red, the planned one struck through below. */
@Composable
fun StopTime(stop: RouteStop, p: Palette, bold: Boolean) {
    val shown = stop.estimated ?: stop.planned
    val delayed = delayedClock(stop)
    if (delayed == null) {
        Text(clockOf(shown), style = style(p.text, 14.sp, bold = bold, align = TextAlign.End), maxLines = 1)
    } else {
        Column(horizontalAlignment = Alignment.End) {
            Text(delayed.expected, style = style(p.late, 14.sp, bold = true, align = TextAlign.End), maxLines = 1)
            Text(delayed.planned, style = style(p.secondary, 11.sp, strike = true, align = TextAlign.End), maxLines = 1)
        }
    }
}

enum class Seg { NONE, SOLID, DOTTED }

sealed interface Node {
    data object None : Node
    /** Hollow ring in the leg colour: getting off before a change. */
    data object Ring : Node
    /** Filled in the leg colour: a ride with no vehicle icon. */
    data object Start : Node
    /** Filled in the text colour: the destination. */
    data object End : Node
    /** Small ring: a stop in between. */
    data object Dot : Node
    /** The vehicle in a disk of the line colour, where the ride starts. */
    data class Vehicle(val icon: Int, val fg: Int?) : Node
}

/**
 * The rail column of one strand row: a line above the node, a line below it
 * (each solid in the leg colour, dotted for a walk, or none), and the node.
 * Every row paints its own piece, so wrapped rows never leave a gap.
 */
@Composable
fun Rail(
    p: Palette,
    legColour: Int,
    top: Seg,
    bottom: Seg,
    node: Node,
    centre: Dp = NODE_CENTRE,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(modifier = modifier.width(RAIL).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = GlanceModifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Segment(p, legColour, top, GlanceModifier.height(centre))
            Segment(p, legColour, bottom, GlanceModifier.defaultWeight())
        }
        when (node) {
            Node.None -> Unit
            Node.Ring -> NodeImage(R.drawable.ring, 12.dp, centre, color(legColour), p.nodeFill)
            Node.Dot -> NodeImage(R.drawable.ring_small, 8.dp, centre, color(legColour), p.nodeFill)
            Node.Start -> NodeImage(R.drawable.circle, 12.dp, centre, color(legColour), null)
            Node.End -> NodeImage(R.drawable.circle, 12.dp, centre, p.endNode, null)
            is Node.Vehicle -> {
                val size = RAIL
                val top = (centre - size / 2).coerceAtLeast(0.dp)
                Box(
                    modifier = GlanceModifier
                        .padding(top = top)
                        .size(size)
                        .background(ImageProvider(R.drawable.circle), colorFilter = tint(color(legColour))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(node.icon, color(node.fg ?: 0xFFFFFFFF.toInt()), 14.dp)
                }
            }
        }
    }
}

@Composable
private fun NodeImage(res: Int, size: Dp, centre: Dp, ring: ColorProvider, fill: ColorProvider?) {
    val top = (centre - size / 2).coerceAtLeast(0.dp)
    Box(modifier = GlanceModifier.padding(top = top), contentAlignment = Alignment.Center) {
        if (fill != null) {
            Image(ImageProvider(R.drawable.circle), null, GlanceModifier.size(size), colorFilter = tint(fill))
        }
        Image(ImageProvider(res), null, GlanceModifier.size(size), colorFilter = tint(ring))
    }
}

@Composable
private fun ColumnScope.Segment(p: Palette, legColour: Int, seg: Seg, modifier: GlanceModifier) {
    when (seg) {
        Seg.NONE -> Spacer(modifier.width(4.dp))
        Seg.SOLID -> Spacer(modifier.width(4.dp).background(color(legColour)))
        Seg.DOTTED -> Spacer(
            modifier.width(2.dp).background(ImageProvider(R.drawable.dotted_line), colorFilter = tint(p.secondary)),
        )
    }
}

/** One row of the strand: time gutter, rail, text. */
@Composable
fun StrandRow(
    p: Palette,
    legColour: Int,
    top: Seg,
    bottom: Seg,
    node: Node,
    centre: Dp = NODE_CENTRE,
    bottomPadding: Dp = 0.dp,
    gutter: @Composable () -> Unit = {},
    body: @Composable ColumnScope.() -> Unit,
) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(modifier = GlanceModifier.width(GUTTER), contentAlignment = Alignment.TopEnd) { gutter() }
        HSpace(COL_GAP)
        Rail(p, legColour, top, bottom, node, centre)
        HSpace(COL_GAP)
        Column(modifier = GlanceModifier.defaultWeight().padding(bottom = bottomPadding)) { body() }
    }
}

/**
 * A stop's name with its map pin right after it. RemoteViews can't hold the
 * pin to the name's last letters the way the card does, so a name too long
 * for the line takes the free width (and wraps) and the pin goes to its end.
 */
@Composable
fun StopName(name: String, p: Palette, bold: Boolean, pin: Action?, availableWidth: Dp, size: TextUnit = 14.sp) {
    val charWidth = size.value * if (bold) 0.6f else 0.55f
    val fits = pin == null || name.length * charWidth + 22f < availableWidth.value
    Row(
        modifier = if (fits) GlanceModifier else GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            modifier = if (fits) GlanceModifier else GlanceModifier.defaultWeight(),
            style = style(p.text, size, bold = bold),
            maxLines = 2,
        )
        if (pin != null) {
            HSpace(4.dp)
            Box(modifier = GlanceModifier.clickable(pin).padding(2.dp)) {
                Icon(R.drawable.ic_map_marker, p.secondary, 15.dp)
            }
        }
    }
}

/** "Knapp: 1 min Puffer" as a solid chip; enough buffer as a quiet line with a check. */
@Composable
fun RiskChip(transfer: RouteTransfer, p: Palette, strings: Strings) {
    val text = riskText(transfer, strings)
    when (transfer.risk) {
        "tight", "at_risk" -> Row(
            modifier = GlanceModifier
                .background(
                    ImageProvider(R.drawable.chip_bg),
                    colorFilter = tint(if (transfer.risk == "tight") p.tight else p.alarm),
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(riskIcon(transfer.risk), p.onAlarm, 14.dp)
            HSpace(4.dp)
            Text(text, style = style(p.onAlarm, 12.sp, bold = true), maxLines = 1)
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(riskIcon(transfer.risk), p.rt, 14.dp)
            HSpace(4.dp)
            Text(text, style = style(p.secondary, 12.sp), maxLines = 1)
        }
    }
}

/**
 * Lifts and stairs, packed onto as few lines as fit (RemoteViews rows can't
 * wrap the way the card's flex line does); a broken one as an alarm chip.
 */
@Composable
fun AccessLines(steps: List<AccessStep>?, attrs: RouteAttrs, p: Palette, strings: Strings, availableWidth: Dp) {
    val known = (steps ?: emptyList()).filter { accessKey(it) != null }
    if (known.isEmpty()) return
    fun width(step: AccessStep): Float {
        val out = accessOut(step, attrs)
        val label = strings.t(accessKey(step)!!) + if (out) " · ${strings.t("lift_out")}" else ""
        return 18f + label.length * (if (out) 5.0f else 4.7f) + (if (out) 12f else 0f)
    }
    val lines = mutableListOf<MutableList<AccessStep>>()
    var used = 0f
    for (step in known) {
        val w = width(step)
        if (lines.isEmpty() || used + 10f + w > availableWidth.value) {
            lines += mutableListOf(step)
            used = w
        } else {
            lines.last() += step
            used += 10f + w
        }
    }
    lines.forEach { pair ->
        Row(modifier = GlanceModifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            pair.forEachIndexed { i, step ->
                if (i > 0) HSpace(10.dp)
                val out = accessOut(step, attrs)
                val label = strings.t(accessKey(step)!!) + if (out) " · ${strings.t("lift_out")}" else ""
                if (out) {
                    Row(
                        modifier = GlanceModifier
                            .background(ImageProvider(R.drawable.chip_bg), colorFilter = tint(p.alarm))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(R.drawable.ic_alert_outline, p.onAlarm, 14.dp)
                        HSpace(2.dp)
                        Text(label, style = style(p.onAlarm, 11.sp, bold = true), maxLines = 1)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(accessIcon(step), p.secondary, 14.dp)
                        HSpace(2.dp)
                        Text(label, style = style(p.secondary, 11.sp), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** A disruption or outage: amber tint, alert icon, title, detail. */
@Composable
fun NoticeBox(title: String, detail: String, p: Palette) {
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .background(ImageProvider(R.drawable.notice_bg), colorFilter = tint(p.notice))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(R.drawable.ic_alert_outline, p.text, 16.dp)
        HSpace(8.dp)
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(title, style = style(p.text, 12.sp), maxLines = 3)
            if (detail.isNotEmpty()) Text(detail, style = style(p.secondary, 11.sp), maxLines = 3)
        }
    }
}

/** A runtime state with nothing to draw: icon, title, detail. */
@Composable
fun EmptyState(icon: Int, title: String, detail: String?, p: Palette, onClick: Action? = null) {
    val base = GlanceModifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 8.dp)
    Column(
        modifier = if (onClick != null) base.clickable(onClick) else base,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, p.secondary, 32.dp)
        VSpace(6.dp)
        Text(title, style = style(p.text, 14.sp, bold = true, align = TextAlign.Center))
        if (!detail.isNullOrEmpty()) {
            VSpace(2.dp)
            Text(detail, style = style(p.secondary, 12.sp, align = TextAlign.Center))
        }
    }
}

@Composable
fun Divider(p: Palette) {
    Spacer(GlanceModifier.fillMaxWidth().height(1.dp).background(p.divider))
}
