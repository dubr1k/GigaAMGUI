package dev.dubr1k.gigaam.ui

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dubr1k.gigaam.BuildConfig
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.updates.AppUpdates

@Composable
internal fun UpdateDialog(updates: AppUpdates, busy: Boolean, resumed: Boolean) {
    var requested by rememberSaveable { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        requested?.let(updates::permissionReturned)
        requested = null
    }
    val visible by updates.visible.collectAsStateWithLifecycle()
    if (!visible) return

    val context = LocalContext.current
    val state by updates.state.collectAsStateWithLifecycle()
    LaunchedEffect(resumed, state.step) {
        if (resumed) updates.awaitRestoredResult()
    }
    LaunchedEffect(resumed, busy, state.step, state.confirmation) {
        if (resumed) updates.proceed(busy, permission = { intent ->
            requested = state.release?.sha256
            permission.launch(intent)
        }, confirm = { context.startActivity(it) })
    }
    val prefs = updates.settings
    var automatic by remember { mutableStateOf(prefs.automatic) }
    var download by remember { mutableStateOf(prefs.download) }
    val release = state.release
    val notes = release?.notes?.takeIf { !state.running && it.isNotBlank() }?.let { rememberUpdateNotes(it) }
    val close = { if (!state.running) updates.visible.value = false }
    AlertDialog(
        onDismissRequest = close,
        // Фиксируем доступную ширину: повторные замеры ссылок при wrap_content
        // могут запустить бесконечную переразметку окна.
        properties = DialogProperties(usePlatformDefaultWidth = notes == null),
        modifier = if (notes == null) Modifier else Modifier.padding(12.dp).widthIn(max = 560.dp).fillMaxWidth(),
        title = {
            if (notes != null) notes.Title() else Text(stringResource(R.string.updates_title))
        },
        text = {
            UpdateBody(notes) {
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
                    val size = Formatter.formatFileSize(context, release.size).replace(' ', '\u00a0')
                    Text(stringResource(R.string.updates_found, release.version, size),
                        style = MaterialTheme.typography.titleMedium)
                }
                state.message?.takeUnless { it == R.string.updates_busy && !busy }?.let { Text(stringResource(it)) }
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
                    if (busy && state.message != R.string.updates_busy) Text(stringResource(R.string.updates_busy))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = updates::skip, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.updates_skip), textAlign = TextAlign.Center)
                        }
                        TextButton(onClick = { updates.checkNow(false) }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.updates_check), textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                state.running -> if (state.canCancel) {
                    TextButton(onClick = updates::cancel) { Text(stringResource(R.string.action_cancel)) }
                }
                release != null -> Button(onClick = updates::update, enabled = !busy) { Text(stringResource(R.string.updates_update)) }
                else -> Button(onClick = { updates.checkNow(false) }) { Text(stringResource(R.string.updates_check)) }
            }
        },
        dismissButton = {
            if (!state.running) TextButton(onClick = close) { Text(stringResource(R.string.updates_close)) }
        },
    )
}

@Composable
private fun UpdateBody(notes: UpdateNotes?, controls: @Composable ColumnScope.() -> Unit) {
    val spacing = Arrangement.spacedBy(12.dp)
    if (notes == null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), spacing, content = controls)
    } else {
        notes.Content { Column(Modifier.fillMaxWidth(), spacing, content = controls) }
    }
}
