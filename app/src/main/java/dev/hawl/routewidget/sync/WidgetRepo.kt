package dev.hawl.routewidget.sync

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import dev.hawl.routewidget.data.RouteJson
import dev.hawl.routewidget.data.WidgetState
import dev.hawl.routewidget.widget.RouteWidget

/**
 * Each widget's state lives in Glance's own per-widget DataStore, as one JSON
 * document. Writing it and then calling `update` is what makes Glance
 * recompose: the widget content reads the same document via `currentState`.
 */
object WidgetRepo {
    val STATE_KEY = stringPreferencesKey("state")

    fun decode(raw: String?): WidgetState =
        raw?.let { runCatching { RouteJson.decodeFromString(WidgetState.serializer(), it) }.getOrNull() }
            ?: WidgetState()

    fun decode(prefs: Preferences): WidgetState = decode(prefs[STATE_KEY])

    fun encode(state: WidgetState): String = RouteJson.encodeToString(WidgetState.serializer(), state)

    suspend fun read(context: Context, id: GlanceId): WidgetState =
        decode(getAppWidgetState(context, PreferencesGlanceStateDefinition, id))

    /** Transform the state atomically, then redraw that widget. */
    suspend fun edit(
        context: Context,
        id: GlanceId,
        redraw: Boolean = true,
        transform: (WidgetState) -> WidgetState,
    ): WidgetState {
        var result = WidgetState()
        updateAppWidgetState(context, PreferencesGlanceStateDefinition, id) { prefs ->
            val next = transform(decode(prefs[STATE_KEY]))
            result = next
            prefs.toMutablePreferences().apply { this[STATE_KEY] = encode(next) }
        }
        if (redraw) RouteWidget().update(context, id)
        return result
    }

    suspend fun ids(context: Context): List<GlanceId> =
        GlanceAppWidgetManager(context).getGlanceIds(RouteWidget::class.java)

    fun glanceId(context: Context, appWidgetId: Int): GlanceId =
        GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)

    fun appWidgetId(context: Context, id: GlanceId): Int =
        GlanceAppWidgetManager(context).getAppWidgetId(id)
}
