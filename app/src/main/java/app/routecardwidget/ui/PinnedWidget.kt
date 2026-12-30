package app.routecardwidget.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.routecardwidget.sync.WidgetRepo
import app.routecardwidget.widget.Launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull

/**
 * Opens the setup screen for a widget added with "Add widget to home screen".
 *
 * Launchers place pinned widgets without running the configure activity, and Android
 * doesn't let the pin callback start an activity. So the callback is a broadcast that only
 * notes the new widget's id, and the settings screen opens the setup once it is in front.
 */
object PinnedWidget {
    private val pending = MutableStateFlow<Int?>(null)

    /** The success callback for `requestPinAppWidget`. MUTABLE: the system adds the widget id. */
    fun callback(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, PinnedReceiver::class.java),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    internal fun added(appWidgetId: Int) {
        pending.value = appWidgetId
    }

    /** Opens the setup for each newly added widget; run while the activity is resumed. */
    suspend fun openSetupWhenAdded(context: Context) = pending.filterNotNull().collect { appWidgetId ->
        pending.value = null
        // Removed or already set up from the home screen in the meantime: nothing to ask.
        val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)
        if (info?.provider?.packageName != context.packageName) return@collect
        if (WidgetRepo.read(context, WidgetRepo.glanceId(context, appWidgetId)).config != null) return@collect
        context.startActivity(Launch.configure(context, appWidgetId))
    }
}

/** Not exported: only the system reaches it, through [PinnedWidget.callback]. */
class PinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) PinnedWidget.added(id)
    }
}
