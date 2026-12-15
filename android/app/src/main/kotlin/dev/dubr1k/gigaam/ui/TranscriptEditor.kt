package dev.dubr1k.gigaam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.Edit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptEditor(
    draft: Edit,
    change: (Int, String?, String?) -> Unit,
    save: () -> Unit,
    discard: () -> Unit,
) {
    var confirming by remember(draft.original.id) { mutableStateOf(false) }
    fun back() {
        if (draft.saving) return
        if (draft.changes.isEmpty()) discard() else confirming = true
    }
    BackHandler { back() }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.edit_discard_title)) },
        confirmButton = { TextButton(onClick = discard) { Text(stringResource(R.string.edit_discard)) } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.edit_continue)) } },
    )
    Scaffold(modifier = Modifier.imePadding(), topBar = {
        TopAppBar(
            title = { Text(draft.original.fileName, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
            navigationIcon = {
                IconButton(onClick = ::back, enabled = !draft.saving) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                }
            },
            actions = {
                FilledTonalButton(onClick = save, enabled = draft.canSave, modifier = Modifier.testTag("edit-save")) {
                    Text(stringResource(if (draft.saving) R.string.edit_saving else R.string.edit_save))
                }
            },
        )
    }) { insets ->
        Column(Modifier.padding(insets).fillMaxSize()) {
            if (draft.failed) Text(stringResource(R.string.edit_failed), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(stringResource(R.string.edit_hint), style = MaterialTheme.typography.bodyMedium) }
                items(draft.original.segments.size) { i ->
                    val row = draft.row(i)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("${formatTime(row.startSeconds)} — ${formatTime(row.endSeconds)}",
                                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                if (i in draft.changes) TextButton(enabled = !draft.saving, onClick = {
                                    change(i, null, null)
                                }) { Text(stringResource(R.string.edit_reset)) }
                            }
                            OutlinedTextField(row.speaker.orEmpty(), { change(i, null, it) },
                                label = { Text(stringResource(R.string.edit_voice)) }, singleLine = true,
                                enabled = !draft.saving, modifier = Modifier.fillMaxWidth().testTag("edit-speaker-$i"))
                            val invalid = i in draft.changes && row.text.isBlank()
                            OutlinedTextField(row.text, { change(i, it, null) },
                                label = { Text(stringResource(R.string.edit_words)) }, minLines = 2, maxLines = 9,
                                enabled = !draft.saving, isError = invalid,
                                modifier = Modifier.fillMaxWidth().testTag("edit-text-$i"))
                            if (invalid) Text(stringResource(R.string.edit_blank), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
