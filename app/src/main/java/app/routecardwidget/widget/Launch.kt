package app.routecardwidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.routecardwidget.data.HaServer
import app.routecardwidget.data.ServerSettings
import app.routecardwidget.data.WidgetConfig
import app.routecardwidget.ui.ConfigActivity
import app.routecardwidget.ui.SettingsActivity
import app.routecardwidget.ui.StopPickerActivity
import app.routecardwidget.ui.TimePickActivity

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
        // Built as an http(s) URL on the configured host only, whatever the path holds.
        val base = HaServer.normaliseBaseUrl(ServerSettings(context).url)
        if (base != null) {
            val url = if (path.isEmpty()) base else base.newBuilder().addPathSegments(path).build()
            return Intent(Intent.ACTION_VIEW, url.toString().toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        return settings(context)
    }

    fun settings(context: Context): Intent =
        Intent(context, SettingsActivity::class.java)
            .setData("routecard://settings".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun configure(context: Context, appWidgetId: Int): Intent =
        Intent(context, ConfigActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .setData("routecard://configure/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    fun pickStop(context: Context, appWidgetId: Int, which: String): Intent =
        Intent(context, StopPickerActivity::class.java)
            .setData("routecard://pick/$which/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .putExtra(StopPickerActivity.EXTRA_WHICH, which)

    fun pickTime(context: Context, appWidgetId: Int, mode: String): Intent =
        Intent(context, TimePickActivity::class.java)
            .setData("routecard://time/$mode/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .putExtra(TimePickActivity.EXTRA_MODE, mode)

    fun view(url: String): Intent = Intent(Intent.ACTION_VIEW, url.toUri())
}
