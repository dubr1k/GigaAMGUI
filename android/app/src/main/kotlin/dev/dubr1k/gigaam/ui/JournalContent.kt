package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.history.HistoryRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал расшифровок: последние записи сверху. Каждая карточка — один файл,
 * тап открывает результат, долгое нажатие не нужен — удаление кнопкой внутри.
 */
@Composable
fun JournalContent(
    records: List<HistoryRecord>,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
    onPickFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (records.isEmpty()) {
        Column(
            modifier = modifier.padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.empty_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
            )
            Text(
                text = stringResource(R.string.empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_pick_file))
            }
        }
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.journal_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                .semantics { heading() },
        )
        Text(
            text = stringResource(R.string.journal_count, records.size),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(records, key = { it.id }) { record ->
                RecordCard(record, onOpenRecord, onDeleteRecord)
            }
        }
    }
}

@Composable
private fun RecordCard(
    record: HistoryRecord,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
) {
    Card(
        onClick = { onOpenRecord(record.id) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = record.fileName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(
                    R.string.record_meta,
                    formatDate(record.createdAtMillis),
                    formatDuration(record.durationSeconds),
                    record.segments.count { it.text.isNotBlank() },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = previewOf(record),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onDeleteRecord(record.id) }) {
                    Text(stringResource(R.string.action_delete))
                }
            }
        }
    }
}

private fun previewOf(record: HistoryRecord): String {
    val text = record.segments.map { it.text }.filter { it.isNotBlank() }.joinToString(" ")
    return if (text.length <= 120) text else text.take(120).trimEnd() + "…"
}

/** Дата в формате «9 декабря, 18:55» — так короче и читаемее, чем ISO. */
fun formatDate(epochMillis: Long): String {
    val formatter = SimpleDateFormat("d MMMM, HH:mm", Locale("ru", "RU"))
    return formatter.format(Date(epochMillis)).replace(".", "")
}

fun formatDuration(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}
