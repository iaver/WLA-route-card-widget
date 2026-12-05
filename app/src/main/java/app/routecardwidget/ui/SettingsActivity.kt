package app.routecardwidget.ui

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.routecardwidget.R
import app.routecardwidget.sync.Refresher
import app.routecardwidget.sync.Ticker
import app.routecardwidget.widget.Launch
import app.routecardwidget.widget.RouteWidgetReceiver
import kotlinx.coroutines.launch

/** The app's own screen: the HA connection, permissions, and how to push updates from HA. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The token is typed here: keep this screen out of the recent-apps thumbnails.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        setContent { AppTheme { SettingsScreen() } }
    }
}

const val PUSH_AUTOMATION_YAML = """alias: "Route card widget: push updates"
mode: queued
triggers:
  - trigger: state
    entity_id: sensor.home_work_next_connection   # your route sensor(s)
actions:
  - action: notify.mobile_app_YOUR_PHONE           # the companion app's notify service
    data:
      message: command_broadcast_intent
      data:
        intent_package_name: app.routecardwidget
        intent_action: app.routecardwidget.REFRESH"""

@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Re-read permission state when coming back from system settings.
    var resumes by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.settings_intro), style = MaterialTheme.typography.bodyMedium)

            Section(stringResource(R.string.section_connection)) {
                ServerForm(onSaved = {
                    scope.launch {
                        Refresher.refreshAll(context)
                        Ticker.schedule(context)
                    }
                })
            }

            Section(stringResource(R.string.section_widget)) {
                Text(stringResource(R.string.add_widget_help), style = MaterialTheme.typography.bodyMedium)
                val manager = context.getSystemService(AppWidgetManager::class.java)
                if (manager.isRequestPinAppWidgetSupported) {
                    OutlinedButton(onClick = {
                        // Launchers place pinned widgets without running the configure
                        // activity; the success callback opens it for the new widget id
                        // (the system fills in EXTRA_APPWIDGET_ID, hence MUTABLE).
                        val configure = PendingIntent.getActivity(
                            context,
                            1,
                            Intent(context, ConfigActivity::class.java)
                                .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE),
                            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        manager.requestPinAppWidget(
                            ComponentName(context, RouteWidgetReceiver::class.java),
                            null,
                            configure,
                        )
                    }) { Text(stringResource(R.string.add_widget)) }
                }
            }

            Section(stringResource(R.string.section_companion)) {
                val pm = context.packageManager
                val companion = listOf(Launch.COMPANION, Launch.COMPANION_MINIMAL)
                    .any { pm.getLaunchIntentForPackage(it) != null }
                Text(
                    stringResource(if (companion) R.string.companion_found else R.string.companion_missing),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(stringResource(R.string.push_help), style = MaterialTheme.typography.bodyMedium)
                Card(Modifier.fillMaxWidth()) {
                    SelectionContainer {
                        Text(
                            PUSH_AUTOMATION_YAML,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                OutlinedButton(onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("automation", PUSH_AUTOMATION_YAML))
                }) { Text(stringResource(R.string.copy_yaml)) }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Section(stringResource(R.string.section_exact)) {
                    val am = context.getSystemService(AlarmManager::class.java)
                    val granted = remember(resumes) { am.canScheduleExactAlarms() }
                    Text(
                        stringResource(if (granted) R.string.exact_granted else R.string.exact_missing),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!granted) {
                        OutlinedButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                            )
                        }) { Text(stringResource(R.string.exact_grant)) }
                    }
                }
            }

            Text(stringResource(R.string.disclaimer), style = MaterialTheme.typography.bodySmall)
            // GPL 3.0 §0 "Appropriate Legal Notices": copyright, no warranty, how to see the licence.
            Text(stringResource(R.string.app_licence), style = MaterialTheme.typography.bodySmall)
            var showLicences by remember { mutableStateOf(false) }
            TextButton(onClick = { showLicences = true }) { Text(stringResource(R.string.licences)) }
            if (showLicences) LicencesDialog(onDismiss = { showLicences = false })
        }
    }
}

@Composable
fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

/** This app's GPL 3.0 notice and text, then the third-party notices. */
@Composable
private fun LicencesDialog(onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val notice = stringResource(R.string.app_licence)
    val text = remember(notice) {
        fun raw(id: Int) = resources.openRawResource(id).bufferedReader().use { it.readText() }
        notice + "\n\n" + raw(R.raw.gpl_3_0) + "\n\n" + raw(R.raw.third_party_notices)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
        title = { Text(stringResource(R.string.licences)) },
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
            )
        },
    )
}
