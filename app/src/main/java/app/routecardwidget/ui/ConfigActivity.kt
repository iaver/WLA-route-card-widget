package app.routecardwidget.ui

import app.routecardwidget.data.HaClient

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.routecardwidget.R
import app.routecardwidget.data.AdhocState
import app.routecardwidget.data.RouteEntity
import app.routecardwidget.data.ServerSettings
import app.routecardwidget.data.StopOption
import app.routecardwidget.data.WidgetConfig
import app.routecardwidget.sync.BackstopWorker
import app.routecardwidget.sync.RefreshWorker
import app.routecardwidget.sync.StopsCache
import app.routecardwidget.sync.Ticker
import app.routecardwidget.sync.WidgetRepo
import kotlinx.coroutines.launch

/**
 * Sets up one widget, like the route card's editor: a configured route
 * sensor, or two stops to plan between; plus heading, alternatives, pins,
 * attribution, language, theme and the dashboard the header opens.
 */
class ConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out leaves no half-configured widget behind.
        setResult(Activity.RESULT_CANCELED, resultIntent())
        // Exported for the launcher: refuse ids that are not one of our widgets.
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || provider?.packageName != packageName) {
            finish()
            return
        }
        lifecycleScope.launch {
            val id = WidgetRepo.glanceId(this@ConfigActivity, appWidgetId)
            val existing = WidgetRepo.read(this@ConfigActivity, id).config
            setContent {
                AppTheme {
                    ConfigScreen(existing ?: WidgetConfig(), onSave = ::save, onCancel = ::finish)
                }
            }
        }
    }

    private fun resultIntent() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    private fun save(config: WidgetConfig) {
        lifecycleScope.launch {
            val id = WidgetRepo.glanceId(this@ConfigActivity, appWidgetId)
            val now = System.currentTimeMillis()
            WidgetRepo.edit(this@ConfigActivity, id) { old ->
                val sameSource = old.config?.entity == config.entity &&
                    old.config.from == config.from && old.config.to == config.to
                old.copy(
                    config = config,
                    plan = if (sameSource) old.plan else null,
                    entityState = if (sameSource) old.entityState else null,
                    error = null,
                    loading = true,
                    nextRefreshAtMs = 0,
                    adhoc = if (sameSource) {
                        old.adhoc.copy(lastInteractionMs = now)
                    } else {
                        AdhocState(from = config.from, to = config.to, lastInteractionMs = now)
                    },
                    nowMs = now,
                )
            }
            BackstopWorker.schedule(this@ConfigActivity)
            Ticker.schedule(this@ConfigActivity)
            RefreshWorker.enqueue(this@ConfigActivity, appWidgetId, userInitiated = true)
            setResult(Activity.RESULT_OK, resultIntent())
            finish()
        }
    }
}

@Composable
private fun ConfigScreen(initial: WidgetConfig, onSave: (WidgetConfig) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ServerSettings(context) }
    var connected by remember { mutableStateOf(settings.isConfigured) }
    var reload by remember { mutableIntStateOf(0) }

    var cfg by remember { mutableStateOf(initial) }
    var adhoc by remember { mutableStateOf(initial.isAdhoc && initial.from != null) }
    var routes by remember { mutableStateOf<List<RouteEntity>?>(null) }
    var stops by remember { mutableStateOf<List<StopOption>?>(null) }
    var loadError by remember { mutableStateOf<Throwable?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(connected, reload) {
        if (!connected) return@LaunchedEffect
        loadError = null
        try {
            val client = settings.client()
            val found = client.routeEntities()
            routes = found
            if (initial.entity.isBlank() && initial.from == null && found.isEmpty()) adhoc = true
            // One route on the instance: that's the one.
            if (cfg.entity.isBlank() && found.size == 1) cfg = cfg.copy(entity = found.single().entityId)
            stops = StopsCache.get(context, client)
        } catch (e: Exception) {
            loadError = e
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.config_title), style = MaterialTheme.typography.headlineSmall)

            if (!connected) {
                Text(stringResource(R.string.config_connect_first), style = MaterialTheme.typography.bodyMedium)
                ServerForm(onSaved = { connected = true })
                return@Column
            }

            loadError?.let {
                Text(errorText(it), color = MaterialTheme.colorScheme.error)
                Row {
                    OutlinedButton(onClick = { reload++ }) { Text(stringResource(R.string.retry)) }
                    Spacer(Modifier.padding(4.dp))
                    OutlinedButton(onClick = { connected = false }) { Text(stringResource(R.string.edit_connection)) }
                }
            }

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !adhoc,
                    onClick = { adhoc = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text(stringResource(R.string.mode_route)) }
                SegmentedButton(
                    selected = adhoc,
                    onClick = { adhoc = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text(stringResource(R.string.mode_adhoc)) }
            }

            if (!adhoc) {
                Text(stringResource(R.string.route_help), style = MaterialTheme.typography.bodySmall)
                when (val list = routes) {
                    null -> if (loadError == null) CircularProgressIndicator()
                    else -> {
                        if (list.isEmpty()) {
                            Text(stringResource(R.string.no_routes), style = MaterialTheme.typography.bodyMedium)
                        }
                        list.forEach { route ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { cfg = cfg.copy(entity = route.entityId) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = cfg.entity == route.entityId, onClick = { cfg = cfg.copy(entity = route.entityId) })
                                Column {
                                    Text(route.name)
                                    Text(route.entityId, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = cfg.entity,
                    onValueChange = { cfg = cfg.copy(entity = it.trim()) },
                    label = { Text(stringResource(R.string.entity_manual)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(stringResource(R.string.adhoc_help), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StopButton(stringResource(R.string.from), cfg.from, enabled = stops != null) { picking = "from" }
                        StopButton(stringResource(R.string.to), cfg.to, enabled = stops != null) { picking = "to" }
                    }
                    IconButton(onClick = { cfg = cfg.copy(from = cfg.to, to = cfg.from) }) {
                        Icon(painterResource(R.drawable.ic_swap_vertical), stringResource(R.string.swap))
                    }
                }
                if (stops == null && loadError == null) CircularProgressIndicator()
                SwitchRow(stringResource(R.string.step_free), cfg.stepFree) { cfg = cfg.copy(stepFree = it) }
                SwitchRow(stringResource(R.string.replan_from_change), cfg.replanFromChange) {
                    cfg = cfg.copy(replanFromChange = it)
                }
            }

            OutlinedTextField(
                value = cfg.title,
                onValueChange = { cfg = cfg.copy(title = it) },
                label = { Text(stringResource(R.string.heading)) },
                supportingText = { Text(stringResource(R.string.heading_help)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(stringResource(R.string.alternatives), style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                (0..3).forEach { n ->
                    SegmentedButton(
                        selected = cfg.alternatives == n,
                        onClick = { cfg = cfg.copy(alternatives = n) },
                        shape = SegmentedButtonDefaults.itemShape(n, 4),
                    ) { Text("$n") }
                }
            }

            SwitchRow(stringResource(R.string.show_map_pins), cfg.showMapPins) { cfg = cfg.copy(showMapPins = it) }
            SwitchRow(stringResource(R.string.hide_attribution), cfg.hideAttribution) { cfg = cfg.copy(hideAttribution = it) }

            Text(stringResource(R.string.language), style = MaterialTheme.typography.labelLarge)
            Choice(listOf("auto" to R.string.choice_auto, "de" to R.string.lang_de, "en" to R.string.lang_en), cfg.language) {
                cfg = cfg.copy(language = it)
            }
            Text(stringResource(R.string.theme), style = MaterialTheme.typography.labelLarge)
            Choice(listOf("auto" to R.string.choice_auto, "light" to R.string.theme_light, "dark" to R.string.theme_dark), cfg.theme) {
                cfg = cfg.copy(theme = it)
            }

            OutlinedTextField(
                value = cfg.openPath,
                onValueChange = { cfg = cfg.copy(openPath = it.trim()) },
                label = { Text(stringResource(R.string.open_path)) },
                placeholder = { Text("lovelace/0") },
                supportingText = { Text(stringResource(R.string.open_path_help)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            val valid = if (adhoc) cfg.from != null && cfg.to != null else cfg.entity.startsWith("sensor.") && HaClient.isEntityId(cfg.entity)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
                Button(enabled = valid, onClick = {
                    scope.launch {
                        onSave(if (adhoc) cfg.copy(entity = "") else cfg)
                    }
                }) { Text(stringResource(R.string.save)) }
            }
        }
    }

    val which = picking
    val list = stops
    if (which != null && list != null) {
        AlertDialog(
            onDismissRequest = { picking = null },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { picking = null }) { Text(stringResource(android.R.string.cancel)) } },
            title = { Text(stringResource(if (which == "from") R.string.from else R.string.to)) },
            text = {
                StopSearch(list, stringResource(R.string.search_stop), onPick = { stop ->
                    cfg = if (which == "from") cfg.copy(from = stop) else cfg.copy(to = stop)
                    picking = null
                })
            },
        )
    }
}

@Composable
private fun StopButton(label: String, value: StopOption?, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("$label: ${value?.name ?: "—"}", modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Choice(options: List<Pair<String, Int>>, selected: String, onSelect: (String) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = selected == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(stringResource(label)) }
        }
    }
}
