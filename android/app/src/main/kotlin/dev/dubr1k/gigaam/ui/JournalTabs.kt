package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.SavedRecording
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalTabs(
    showRecordings: Boolean,
    onTabChange: (Boolean) -> Unit,
    recordings: List<SavedRecording>,
    onTranscribeRecording: (File) -> Unit,
    onShareRecording: (File) -> Unit,
    records: List<HistoryRecord>,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
    modifier: Modifier = Modifier,
    selectedIds: Set<String>? = null,
    onToggleSelect: (String) -> Unit = {},
) {
    Column(modifier) {
        PrimaryTabRow(selectedTabIndex = if (showRecordings) 1 else 0) {
            Tab(selected = !showRecordings, onClick = { onTabChange(false) }, text = {
                Text(stringResource(R.string.recording_tab_transcripts))
            })
            Tab(selected = showRecordings, onClick = { onTabChange(true) }, text = {
                Text(stringResource(R.string.recording_tab_audio))
            })
        }
        if (!showRecordings) {
            JournalContent(records, onOpenRecord, onDeleteRecord, selectedIds = selectedIds, onToggleSelect = onToggleSelect)
        } else if (recordings.isEmpty()) {
            Text(stringResource(R.string.recording_journal_empty), modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(recordings, key = { it.file.absolutePath }) { row ->
                    val id = row.file.absolutePath
                    val selected = selectedIds?.contains(id) == true
                    val selectDescription = stringResource(R.string.journal_select)
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (selectedIds == null) onTranscribeRecording(row.file) else onToggleSelect(id)
                                },
                                onLongClickLabel = selectDescription,
                                onLongClick = { onToggleSelect(id) },
                            )
                            .semantics { if (selectedIds != null) this.selected = selected },
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = selected,
                                    onCheckedChange = { onToggleSelect(id) },
                                    modifier = Modifier
                                        .testTag("journal-select-$id")
                                        .semantics { contentDescription = "$selectDescription ${row.file.name}" },
                                )
                                Text(
                                    row.file.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                )
                            }
                            Text(formatDate(row.savedAtMillis), style = MaterialTheme.typography.bodySmall)
                            if (selectedIds == null) {
                                Row {
                                    TextButton(onClick = { onTranscribeRecording(row.file) }) {
                                        Text(stringResource(R.string.recording_transcribe))
                                    }
                                    TextButton(onClick = { onShareRecording(row.file) }) {
                                        Text(stringResource(R.string.recording_share_audio))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
