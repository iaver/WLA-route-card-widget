package dev.hawl.routewidget.widget

import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider

/**
 * The route card's colours, resolved for a home-screen widget. The card takes
 * them from the HA theme (`--primary-text-color`, `--card-background-color`, …)
 * and mixes a few with `color-mix()`; here they are the default HA light and
 * dark theme values with those mixes worked out.
 */
data class Palette(
    val background: ColorProvider,
    val text: ColorProvider,
    val secondary: ColorProvider,
    val divider: ColorProvider,
    /** Realtime / enough buffer: `--success-color`. */
    val rt: ColorProvider,
    /** Solid alarm chip: error red darkened 12 % (white text ≥ 5:1). */
    val alarm: ColorProvider,
    val onAlarm: ColorProvider,
    /** A tight change: anthracite chip. */
    val tight: ColorProvider,
    /** Notice background: warning amber 18 % over the card. */
    val notice: ColorProvider,
    /** Late time: error red mixed 15 % toward the text colour. */
    val late: ColorProvider,
    /** Selected time mode chip. */
    val accent: ColorProvider,
    val accentSoft: ColorProvider,
    /** The final node: the text colour, as `.node--end`. */
    val endNode: ColorProvider,
    /** The disk behind hollow nodes: the card background. */
    val nodeFill: ColorProvider,
) {
    companion object {
        private val darkBg = Color(0xFF1C1C1C)
        private val lightBg = Color(0xFFFFFFFF)
        private val darkText = Color(0xFFE1E1E1)
        private val lightText = Color(0xFF212121)
        private val darkSecondary = Color(0xFF9B9B9B)
        private val lightSecondary = Color(0xFF727272)

        private fun pick(theme: String, day: Color, night: Color): ColorProvider = when (theme) {
            "light" -> ColorProvider(day)
            "dark" -> ColorProvider(night)
            else -> ColorProvider(day = day, night = night)
        }

        fun forTheme(theme: String): Palette = Palette(
            background = pick(theme, lightBg, darkBg),
            text = pick(theme, lightText, darkText),
            secondary = pick(theme, lightSecondary, darkSecondary),
            divider = pick(theme, Color(0xFFE0E0E0), Color(0xFF333333)),
            rt = pick(theme, Color(0xFF2E7D32), Color(0xFF43A047)),
            alarm = ColorProvider(Color(0xFFC13C30)),
            onAlarm = ColorProvider(Color.White),
            tight = ColorProvider(Color(0xFF3D434A)),
            notice = pick(theme, Color(0xFFFFEED1), Color(0xFF453417)),
            late = pick(theme, Color(0xFFBF3F34), Color(0xFFDC5B51)),
            accent = pick(theme, Color(0xFF0288D1), Color(0xFF4FC3F7)),
            accentSoft = pick(theme, Color(0x2203A9F4), Color(0x3303A9F4)),
            endNode = pick(theme, lightText, darkText),
            nodeFill = pick(theme, lightBg, darkBg),
        )
    }
}
