package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.history.HistoryRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Journal rows open normally; a checkbox or long press enters selection mode. */
@Composable
fun JournalContent(
    records: List<HistoryRecord>,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
    modifier: Modifier = Modifier,
    selectedIds: Set<String>? = null,
    onToggleSelect: (String) -> Unit = {},
) {
    if (records.isEmpty()) {
        // Кнопку выбора файла рисует только плавающая кнопка в правом
        // нижнем углу: две одинаковые на одном экране — лишний шум.
        JournalEmptyState(
            icon = AppIcons.FolderOpen,
            title = stringResource(R.string.empty_title),
            body = stringResource(R.string.empty_body),
            modifier = modifier,
        )
        return
    }

    val locale = LocalConfiguration.current.locales[0]
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.journal_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            Text(
                text = stringResource(R.string.journal_count, records.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // Снизу — место под плавающие кнопки, чтобы они не закрывали последнюю запись.
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(records, key = { it.id }) { record ->
                RecordCard(record, locale, onOpenRecord, onDeleteRecord, selectedIds, onToggleSelect)
            }
        }
    }
}

/** Пустой список: крупный значок в тонированном круге, заголовок и пояснение по центру. */
@Composable
internal fun JournalEmptyState(
    icon: ImageVector,
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 32.dp, end = 32.dp, top = 48.dp, bottom = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(88.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp))
            }
        }
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Цвет карточки журнала: выбранная заметно отличается от остальных. */
@Composable
internal fun journalCardColors(selected: Boolean) = CardDefaults.cardColors(
    containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHigh,
)

@Composable
private fun RecordCard(
    record: HistoryRecord,
    locale: Locale,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
    selectedIds: Set<String>?,
    onToggleSelect: (String) -> Unit,
) {
    val selected = selectedIds?.contains(record.id) == true
    val selectDescription = stringResource(R.string.journal_select)
    Card(
        colors = journalCardColors(selected),
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.material3.CardDefaults.shape)
            .combinedClickable(
                onClick = {
                    if (selectedIds == null) onOpenRecord(record.id) else onToggleSelect(record.id)
                },
                onLongClickLabel = selectDescription,
                onLongClick = { onToggleSelect(record.id) },
            )
            .semantics { if (selectedIds != null) this.selected = selected },
    ) {
        // Флажок слева, текст по центру, удаление — значком справа: раньше
        // удаление занимало отдельную строку под каждой карточкой. Флажок и
        // значок выровнены по вертикальному центру карточки, отступы сверху и
        // снизу равны — иначе квадратик «висит» у верхнего края.
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect(record.id) },
                modifier = Modifier
                    .testTag("journal-select-${record.id}")
                    .semantics { contentDescription = "$selectDescription ${record.fileName}" },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp)
                    .padding(end = if (selectedIds == null) 0.dp else 12.dp),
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
                        formatDate(record.createdAtMillis, locale),
                        formatDuration(record.durationSeconds),
                        androidx.compose.runtime.remember(record) { record.toTranscript().replies().size },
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
            }
            if (selectedIds == null) {
                IconButton(onClick = { onDeleteRecord(record.id) }) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "${stringResource(R.string.action_delete)} ${record.fileName}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun previewOf(record: HistoryRecord): String {
    val text = record.segments.map { it.text }.filter { it.isNotBlank() }.joinToString(" ")
    return if (text.length <= 120) text else text.take(120).trimEnd() + "…"
}

/**
 * Дата в формате «9 декабря, 18:55» — так короче и читаемее, чем ISO.
 * Месяц пишется на языке интерфейса: в английской версии — «9 December».
 */
fun formatDate(epochMillis: Long, locale: Locale = Locale.getDefault()): String {
    val formatter = SimpleDateFormat("d MMMM, HH:mm", locale)
    return formatter.format(Date(epochMillis)).replace(".", "")
}

fun formatDuration(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}
