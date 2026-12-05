package dev.hawl.routewidget.logic

import dev.hawl.routewidget.data.StopOption
import java.text.Normalizer

/** Lower-case, accents and ß folded: "wahringer strasse" finds "Währinger Straße". */
fun foldStopText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace("ß", "ss")
        .lowercase()

/**
 * Stops matching `query`, best first (route card `filterStops`): every word has
 * to appear; a label starting with the query ranks first, then one where a word
 * starts with it, then any other hit; within a rank the list keeps its order,
 * which is nearest to HA's home first.
 */
fun filterStops(
    stops: List<StopOption>,
    query: String,
    limit: Int = 50,
    folded: List<String>? = null,
): Pair<List<StopOption>, Int> {
    val words = foldStopText(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return stops.take(limit) to stops.size
    val first = words.first()
    val wordStart = Regex("(^|[\\s(\\-/·])" + Regex.escape(first))
    data class Ranked(val stop: StopOption, val rank: Int, val index: Int)
    val ranked = stops.mapIndexedNotNull { index, stop ->
        val label = folded?.getOrNull(index) ?: foldStopText(stop.label)
        if (!words.all { label.contains(it) }) return@mapIndexedNotNull null
        val rank = when {
            label.startsWith(first) -> 0
            wordStart.containsMatchIn(label) -> 1
            else -> 2
        }
        Ranked(stop, rank, index)
    }.sortedWith(compareBy({ it.rank }, { it.index }))
    return ranked.take(limit).map { it.stop } to ranked.size
}
