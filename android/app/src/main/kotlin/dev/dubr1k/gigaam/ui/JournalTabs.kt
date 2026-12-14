package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.SavedRecording
import java.io.File
import java.util.Locale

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
    setupPanel: (@Composable () -> Unit)? = null,
    onToggleSelect: (String) -> Unit = {},
) {
    Column(modifier) {
        setupPanel?.invoke()
        PrimaryTabRow(selectedTabIndex = if (showRecordings) 1 else 0) {
            Tab(modifier = Modifier.clip(androidx.compose.material3.MaterialTheme.shapes.large), selected = !showRecordings, onClick = { onTabChange(false) }, text = {
                Text(stringResource(R.string.recording_tab_transcripts))
            })
            Tab(modifier = Modifier.clip(androidx.compose.material3.MaterialTheme.shapes.large), selected = showRecordings, onClick = { onTabChange(true) }, text = {
                Text(stringResource(R.string.recording_tab_audio))
            })
        }
        if (!showRecordings) {
            JournalContent(records, onOpenRecord, onDeleteRecord, selectedIds = selectedIds, onToggleSelect = onToggleSelect)
        } else if (recordings.isEmpty()) {
            JournalEmptyState(icon = AppIcons.Mic, body = stringResource(R.string.recording_journal_empty))
        } else {
            val locale = LocalConfiguration.current.locales[0]
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(recordings, key = { it.file.absolutePath }) { row ->
                    RecordingCard(row, locale, selectedIds, onToggleSelect, onTranscribeRecording, onShareRecording)
                }
            }
        }
    }
}

/**
 * Карточка аудиозаписи. Касание карточки ничего не запускает: расшифровка —
 * тяжёлая операция на минуты, её начинают только явной кнопкой.
 */
@Composable
private fun RecordingCard(
    row: SavedRecording,
    locale: Locale,
    selectedIds: Set<String>?,
    onToggleSelect: (String) -> Unit,
    onTranscribeRecording: (File) -> Unit,
    onShareRecording: (File) -> Unit,
) {
    val id = row.file.absolutePath
    val selected = selectedIds?.contains(id) == true
    val selectDescription = stringResource(R.string.journal_select)
    val date = formatDate(row.savedAtMillis, locale)
    Card(
        colors = journalCardColors(selected),
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.material3.CardDefaults.shape)
            .combinedClickable(
                onClick = { if (selectedIds != null) onToggleSelect(id) },
                onLongClickLabel = selectDescription,
                onLongClick = { onToggleSelect(id) },
            )
            .semantics { if (selectedIds != null) this.selected = selected },
    ) {
        // Флажок — по вертикальному центру всей карточки (вместе с кнопками),
        // отступы сверху и снизу равны: так он стоит ровно, как в «Расшифровках».
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect(id) },
                modifier = Modifier
                    .testTag("journal-select-$id")
                    .semantics { contentDescription = "$selectDescription ${row.file.name}" },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    row.file.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = row.durationSeconds?.let {
                        stringResource(R.string.recording_audio_meta, date, formatDuration(it))
                    } ?: date,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (selectedIds == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { onShareRecording(row.file) }) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.recording_share_audio), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(onClick = { onTranscribeRecording(row.file) }) {
                            Text(stringResource(R.string.recording_transcribe), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
