package dev.hawl.routewidget.ui

import android.appwidget.AppWidgetManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.hawl.routewidget.R
import dev.hawl.routewidget.data.AdhocState
import dev.hawl.routewidget.data.ServerSettings
import dev.hawl.routewidget.data.StopOption
import dev.hawl.routewidget.logic.isInputDateTime
import dev.hawl.routewidget.logic.viennaInputValue
import dev.hawl.routewidget.sync.RefreshWorker
import dev.hawl.routewidget.sync.StopsCache
import dev.hawl.routewidget.sync.WidgetRepo
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Shared bits of the two small dialogs the widget opens. */
abstract class WidgetDialogActivity : ComponentActivity() {
    protected var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) finish()
    }

    /** Apply a change to the widget's ad-hoc question, then plan it. */
    protected fun applyAndPlan(change: (AdhocState) -> AdhocState) {
        lifecycleScope.launch {
            val id = WidgetRepo.glanceId(this@WidgetDialogActivity, appWidgetId)
            val now = System.currentTimeMillis()
            WidgetRepo.edit(this@WidgetDialogActivity, id) { s ->
                val adhoc = change(s.adhoc).copy(lastInteractionMs = now)
                s.copy(
                    adhoc = adhoc,
                    // The card remembers the last pick on the device; the widget keeps it in its config.
                    config = s.config?.copy(from = adhoc.from, to = adhoc.to),
                    loading = true,
                    error = null,
                    nowMs = now,
                )
            }
            RefreshWorker.enqueue(this@WidgetDialogActivity, appWidgetId, userInitiated = true)
            finish()
        }
    }
}

/** "Von" / "Nach" on the widget: search the integration's stop list. */
class StopPickerActivity : WidgetDialogActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val which = intent?.getStringExtra(EXTRA_WHICH) ?: "from"
        setContent {
            AppTheme {
                StopPickerDialog(which, onDismiss = ::finish) { stop ->
                    applyAndPlan { a ->
                        val next = if (which == "from") a.copy(from = stop) else a.copy(to = stop)
                        // A new pair of stops is a new question: no pages, no search from a change.
                        next.copy(pageHistory = emptyList(), replanFrom = null, revealAlternatives = false)
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_WHICH = "which"
    }
}

@Composable
private fun StopPickerDialog(which: String, onDismiss: () -> Unit, onPick: (StopOption) -> Unit) {
    val context = LocalContext.current
    var stops by remember { mutableStateOf<List<StopOption>?>(null) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    LaunchedEffect(Unit) {
        try {
            stops = StopsCache.get(context, ServerSettings(context).client())
        } catch (e: Exception) {
            error = e
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        title = { Text(stringResource(if (which == "from") R.string.from else R.string.to)) },
        text = {
            val list = stops
            when {
                error != null -> Text(errorText(error!!), color = MaterialTheme.colorScheme.error)
                list == null -> CircularProgressIndicator()
                else -> StopSearch(list, stringResource(R.string.search_stop), onPick = onPick)
            }
        },
    )
}

/** "Abfahrt um" / "Ankunft bis": pick a date, then a time (Vienna time, like the signs). */
class TimePickActivity : WidgetDialogActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: AdhocState.TIME_DEPART
        lifecycleScope.launch {
            val id = WidgetRepo.glanceId(this@TimePickActivity, appWidgetId)
            val current = WidgetRepo.read(this@TimePickActivity, id).adhoc.whenText
            val initial = if (isInputDateTime(current)) current else viennaInputValue(System.currentTimeMillis())
            setContent {
                AppTheme {
                    DateTimeDialog(mode, LocalDateTime.parse(initial), onDismiss = ::finish) { picked ->
                        val text = picked.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
                        applyAndPlan { a -> a.copy(timeMode = mode, whenText = text, pageHistory = emptyList()) }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
    }
}

@Composable
private fun DateTimeDialog(
    mode: String,
    initial: LocalDateTime,
    onDismiss: () -> Unit,
    onPick: (LocalDateTime) -> Unit,
) {
    var date by remember { mutableStateOf<LocalDate?>(null) }
    val title = stringResource(if (mode == AdhocState.TIME_ARRIVE) R.string.when_arrive else R.string.when_depart)
    if (date == null) {
        // DatePicker speaks UTC midnight millis.
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = initial.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = {
                    val ms = dateState.selectedDateMillis ?: return@TextButton
                    date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                }) { Text(stringResource(R.string.next)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        ) {
            DatePicker(state = dateState, title = { Text(title, Modifier.padding(16.dp)) })
        }
    } else {
        val timeState = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column {
                    TimePicker(state = timeState)
                    Text(stringResource(R.string.vienna_time_note), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onPick(LocalDateTime.of(date!!, LocalTime.of(timeState.hour, timeState.minute)))
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
