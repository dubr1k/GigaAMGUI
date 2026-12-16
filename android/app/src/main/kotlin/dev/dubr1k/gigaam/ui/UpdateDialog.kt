package dev.dubr1k.gigaam.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dubr1k.gigaam.BuildConfig
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.updates.AppUpdates

@Composable
internal fun UpdateDialog(updates: AppUpdates, busy: Boolean) {
    val state by updates.state.collectAsStateWithLifecycle()
    val prefs = updates.settings
    var automatic by remember { mutableStateOf(prefs.automatic) }
    var download by remember { mutableStateOf(prefs.download) }
    val release = state.release
    val close = { updates.visible.value = false }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.updates_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.updates_intro, BuildConfig.VERSION_NAME))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.updates_auto), Modifier.weight(1f))
                    Switch(automatic, { automatic = it; prefs.automatic = it })
                }
                if (automatic) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.updates_autodownload), Modifier.weight(1f))
                        Switch(download, { download = it; prefs.download = it })
                    }
                }
                HorizontalDivider()
                if (release != null) {
                    val size = Formatter.formatFileSize(LocalContext.current, release.size)
                    Text(stringResource(R.string.updates_found, release.version, size),
                        style = MaterialTheme.typography.titleMedium)
                }
                state.message?.let { Text(stringResource(it)) }
                if (state.running) {
                    val done = state.downloaded
                    if (done == null || release == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { done.toFloat() / release.size }, modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.progress_percent, (100 * done / release.size).toInt()))
                    }
                }
                if (release != null && !state.running) {
                    if (busy) Text(stringResource(R.string.updates_busy))
                    TextButton(onClick = updates::skip) { Text(stringResource(R.string.updates_skip)) }
                    TextButton(onClick = { updates.checkNow(false) }) { Text(stringResource(R.string.updates_check)) }
                    if (release.notes.isNotBlank()) Text(release.notes)
                }
            }
        },
        confirmButton = {
            when {
                state.running -> TextButton(onClick = updates::cancel) { Text(stringResource(R.string.action_cancel)) }
                state.ready -> Button(onClick = updates::install, enabled = !busy) { Text(stringResource(R.string.updates_install)) }
                release != null -> Button(onClick = updates::download) { Text(stringResource(R.string.updates_download)) }
                else -> Button(onClick = { updates.checkNow(false) }) { Text(stringResource(R.string.updates_check)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.updates_close)) } },
    )
}
