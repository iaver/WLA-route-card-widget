package app.routecardwidget.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.routecardwidget.R
import app.routecardwidget.data.HaException
import app.routecardwidget.data.HaServer
import app.routecardwidget.data.CleartextSkipped
import app.routecardwidget.data.isCleartextToRemote
import app.routecardwidget.data.ServerSettings
import app.routecardwidget.data.StopOption
import app.routecardwidget.logic.filterStops
import app.routecardwidget.logic.foldStopText
import kotlinx.coroutines.launch

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** A human message for a failed connection test. */
@Composable
fun errorText(e: Throwable): String = when (e) {
    is HaException.Auth -> stringResource(R.string.error_auth)
    is HaException.Network -> if (CleartextSkipped.isIn(e)) {
        stringResource(R.string.error_cleartext_skipped)
    } else {
        stringResource(R.string.error_network, e.message ?: "")
    }
    is HaException.NotConfigured -> stringResource(R.string.error_not_configured)
    is HaException.Http -> stringResource(R.string.error_http, e.code)
    is HaException.Command -> when (e.code) {
        "not_loaded" -> stringResource(R.string.error_not_loaded)
        "unknown_command" -> stringResource(R.string.error_no_integration)
        else -> e.message ?: e.code
    }
    is InvalidToken -> stringResource(R.string.error_token_shape)
    else -> e.message ?: e.toString()
}

private class InvalidToken : Exception("Not an access token")

/** A long-lived access token is a JWT: only RFC 6750 token characters, no spaces or line breaks. */
fun isTokenShaped(token: String): Boolean = token.length in 20..4096 && TOKEN_CHARS.matches(token)

private val TOKEN_CHARS = Regex("^[A-Za-z0-9._~+/=-]+$")

/** After pasting the token, don't leave it on the clipboard for every other app and keyboard. */
private fun clearClipboardIfHolds(context: Context, secret: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim() }.getOrNull()
    if (text != secret) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
    else cm.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
}

/**
 * The Home Assistant connection form: URL, optional fallback URL, token.
 * "Save and test" stores it and asks HA for its version; `onSaved` runs after
 * a successful test.
 */
@Composable
fun ServerForm(onSaved: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ServerSettings(context) }
    var url by rememberSaveable { mutableStateOf(settings.url) }
    var fallback by rememberSaveable { mutableStateOf(settings.fallbackUrl) }
    // The saved token is never put back into the field (anyone holding the unlocked phone
    // could reveal and copy it), and the typed one is kept out of saved instance state.
    var token by remember { mutableStateOf("") }
    var hasSavedToken by remember { mutableStateOf(settings.token.isNotBlank()) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    val scope = rememberCoroutineScope()
    val okTemplate = stringResource(R.string.connection_ok)
    val scannedText = stringResource(R.string.scan_done)
    val deniedText = stringResource(R.string.scan_permission_denied)
    var scanning by rememberSaveable { mutableStateOf(false) } // stays open when the phone is turned
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    // The camera permission is asked for only when someone taps "Scan", never up front.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else status = deniedText
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.server_url)) },
            placeholder = { Text("http://homeassistant.local:8123") },
            supportingText = cleartextWarning(url),
            isError = isCleartextToRemote(url),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = fallback,
            onValueChange = { fallback = it },
            label = { Text(stringResource(R.string.server_fallback_url)) },
            placeholder = { Text("https://example.ui.nabu.casa") },
            supportingText = cleartextWarning(fallback) ?: { Text(stringResource(R.string.server_fallback_help)) },
            isError = isCleartextToRemote(fallback),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text(stringResource(if (hasSavedToken) R.string.server_token_saved_label else R.string.server_token)) },
            placeholder = if (hasSavedToken) {
                { Text(stringResource(R.string.server_token_saved)) }
            } else {
                null
            },
            supportingText = { Text(stringResource(R.string.server_token_help)) },
            singleLine = true,
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            trailingIcon = {
                IconButton(onClick = { showToken = !showToken }) {
                    Icon(painterResource(R.drawable.ic_key_alert_outline), stringResource(R.string.show_token))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (hasCamera) {
            OutlinedButton(onClick = {
                status = null
                error = null
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (granted) scanning = true else cameraPermission.launch(Manifest.permission.CAMERA)
            }) {
                Icon(painterResource(R.drawable.ic_qrcode_scan), null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.scan_token))
            }
        }
        if (scanning) {
            QrTokenScanner(
                onToken = {
                    // Only fills the field: the URL stays as typed, and nothing is sent
                    // until "Save and test" is tapped.
                    token = it
                    showToken = false
                    scanning = false
                    status = scannedText
                },
                onDismiss = { scanning = false },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = !busy && url.isNotBlank() && (token.isNotBlank() || hasSavedToken),
                onClick = {
                    busy = true
                    status = null
                    error = null
                    scope.launch {
                        try {
                            val typed = token.trim()
                            if (typed.isNotEmpty() && !isTokenShaped(typed)) throw InvalidToken()
                            val useToken = typed.ifEmpty { settings.token }
                            val server = HaServer(url, fallback.ifBlank { null }, useToken)
                            if (server.urls().isEmpty()) throw HaException.NotConfigured()
                            val client = settings.clientFor(server)
                            client.ping()
                            val version = client.version() ?: "?"
                            settings.url = url
                            settings.fallbackUrl = fallback
                            settings.token = useToken
                            if (typed.isNotEmpty()) {
                                clearClipboardIfHolds(context, typed)
                                token = ""
                                showToken = false
                                hasSavedToken = true
                            }
                            status = okTemplate.format(version)
                            onSaved()
                        } catch (e: Exception) {
                            error = e
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.save_and_test)) }
            Spacer(Modifier.width(12.dp))
            if (busy) CircularProgressIndicator(Modifier.padding(4.dp))
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        error?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
    }
}

/** "The token would travel unencrypted" under a URL field, when it would. */
private fun cleartextWarning(url: String): (@Composable () -> Unit)? =
    if (isCleartextToRemote(url)) {
        { Text(stringResource(R.string.server_cleartext_warning)) }
    } else {
        null
    }

/** Searchable stop list, as the card's combobox: type to narrow, nearest first. */
@Composable
fun StopSearch(
    stops: List<StopOption>,
    label: String,
    onPick: (StopOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val folded = remember(stops) { stops.map { foldStopText(it.label) } }
    val (matches, total) = remember(query, stops) { filterStops(stops, query, 50, folded) }
    Column(modifier) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            if (total > matches.size) {
                stringResource(R.string.matches_more, matches.size, total)
            } else {
                pluralStringResource(R.plurals.matches, total, total)
            },
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(matches, key = { it.value }) { stop ->
                Text(
                    stop.label,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(stop) }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                )
                HorizontalDivider()
            }
        }
    }
}
