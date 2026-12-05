package dev.hawl.routewidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import dev.hawl.routewidget.data.ServerSettings
import dev.hawl.routewidget.data.WidgetConfig
import dev.hawl.routewidget.ui.ConfigActivity
import dev.hawl.routewidget.ui.SettingsActivity
import dev.hawl.routewidget.ui.StopPickerActivity
import dev.hawl.routewidget.ui.TimePickActivity

/** Intents the widget opens. Each gets a distinct data URI so the
 *  PendingIntents Glance makes for different widgets never collapse into one. */
object Launch {
    const val COMPANION = "io.homeassistant.companion.android"
    const val COMPANION_MINIMAL = "io.homeassistant.companion.android.minimal"

    /** The HA companion app (at the configured dashboard path when it has one),
     *  or the HA URL in a browser if the companion app is missing. */
    fun openHomeAssistant(context: Context, cfg: WidgetConfig?): Intent {
        val pm = context.packageManager
        val path = cfg?.openPath?.trim()?.trim('/') ?: ""
        val pkg = listOf(COMPANION, COMPANION_MINIMAL).firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        if (pkg != null) {
            if (path.isNotEmpty()) {
                return Intent(Intent.ACTION_VIEW, "homeassistant://navigate/$path".toUri()).setPackage(pkg)
            }
            return pm.getLaunchIntentForPackage(pkg)!!
        }
        val base = ServerSettings(context).url.trim().trimEnd('/')
        if (base.isNotEmpty()) {
            val withScheme = if ("://" in base) base else "http://$base"
            return Intent(Intent.ACTION_VIEW, (if (path.isEmpty()) withScheme else "$withScheme/$path").toUri())
        }
        return settings(context)
    }

    fun settings(context: Context): Intent =
        Intent(context, SettingsActivity::class.java)
            .setData("wlroute://settings".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun configure(context: Context, appWidgetId: Int): Intent =
        Intent(context, ConfigActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .setData("wlroute://configure/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    fun pickStop(context: Context, appWidgetId: Int, which: String): Intent =
        Intent(context, StopPickerActivity::class.java)
            .setData("wlroute://pick/$which/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .putExtra(StopPickerActivity.EXTRA_WHICH, which)

    fun pickTime(context: Context, appWidgetId: Int, mode: String): Intent =
        Intent(context, TimePickActivity::class.java)
            .setData("wlroute://time/$mode/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .putExtra(TimePickActivity.EXTRA_MODE, mode)

    fun view(url: String): Intent = Intent(Intent.ACTION_VIEW, url.toUri())
}
