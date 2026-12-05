package app.routecardwidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import app.routecardwidget.sync.BackstopWorker
import app.routecardwidget.sync.Refresher
import app.routecardwidget.sync.RefreshWorker
import app.routecardwidget.sync.StopsCache
import app.routecardwidget.sync.Ticker
import app.routecardwidget.sync.WidgetRepo
import app.routecardwidget.sync.receiverScope
import kotlinx.coroutines.launch

/** The route card as a home-screen widget. */
class RouteWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override val previewSizeMode = SizeMode.Responsive(setOf(DpSize(300.dp, 420.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = WidgetRepo.appWidgetId(context, id)
        val catalogue = StopsCache.divaSet(context)
        provideContent {
            val state = WidgetRepo.decode(currentState<Preferences>())
            WidgetContent(state, appWidgetId, catalogue)
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val state = SampleData.state(System.currentTimeMillis())
        provideContent {
            WidgetContent(state, AppWidgetManager.INVALID_APPWIDGET_ID, null, preview = true)
        }
    }
}

class RouteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RouteWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        BackstopWorker.schedule(context)
        Ticker.schedule(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        BackstopWorker.schedule(context)
        Ticker.schedule(context)
        // A widget restored on a new launcher, or after an app update: fetch if due.
        receiverScope.launch {
            val now = System.currentTimeMillis()
            for (appWidgetId in appWidgetIds) {
                val id = runCatching { WidgetRepo.glanceId(context, appWidgetId) }.getOrNull() ?: continue
                if (Refresher.isDue(WidgetRepo.read(context, id), now)) {
                    RefreshWorker.enqueue(context, appWidgetId, userInitiated = false)
                }
            }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        BackstopWorker.cancel(context)
        Ticker.cancel(context)
    }
}
