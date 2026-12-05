package dev.hawl.routewidget.sync

import android.content.Context
import dev.hawl.routewidget.data.HaClient
import dev.hawl.routewidget.data.RouteJson
import dev.hawl.routewidget.data.StopOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * The integration's stop list (`wiener_linien_austria/stops`), kept on disk.
 * The pickers list it, and "Ab hier suchen" uses it as the gate the backend
 * applies: only a stop in this list can be planned from.
 */
object StopsCache {
    private const val FILE = "stops.json"
    private const val MAX_AGE_MS = 7 * 24 * 3600_000L

    @Volatile private var memory: List<StopOption>? = null
    @Volatile private var divas: Set<String>? = null

    private fun file(context: Context) = File(context.filesDir, FILE)

    suspend fun load(context: Context): List<StopOption>? = withContext(Dispatchers.IO) {
        memory ?: runCatching {
            RouteJson.decodeFromString(ListSerializer(StopOption.serializer()), file(context).readText())
        }.getOrNull()?.also { remember(it) }
    }

    suspend fun divaSet(context: Context): Set<String>? = divas ?: load(context)?.let { divas }

    fun isFresh(context: Context): Boolean =
        file(context).let { it.exists() && System.currentTimeMillis() - it.lastModified() < MAX_AGE_MS }

    /** The cached list if fresh, else asks HA (and caches the answer). */
    suspend fun get(context: Context, client: HaClient, force: Boolean = false): List<StopOption> {
        if (!force && isFresh(context)) load(context)?.let { return it }
        val stops = client.stops()
        withContext(Dispatchers.IO) {
            file(context).writeText(RouteJson.encodeToString(ListSerializer(StopOption.serializer()), stops))
        }
        remember(stops)
        return stops
    }

    private fun remember(stops: List<StopOption>) {
        memory = stops
        divas = stops.mapTo(HashSet()) { it.value }
    }
}
