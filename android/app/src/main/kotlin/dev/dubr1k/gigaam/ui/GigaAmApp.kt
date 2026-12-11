package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.recording.SavedRecording
import java.io.File
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme

/**
 * Корневой экран: журнал, текущая задача и открытая запись — три состояния
 * одного экрана, без стека навигации.
 *
 * Вёрстка ничего не вычисляет и не ходит в систему: всё приходит параметрами,
 * поэтому каждый экран проверяется тестом на хосте.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GigaAmApp(
    state: TranscriptionState,
    records: List<HistoryRecord>,
    opened: HistoryRecord?,
    onPickFile: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onDeleteRecord: (String) -> Unit,
    onExport: (ExportFormat) -> Unit,
    onCloseRecord: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    accent: AccentPalette? = null,
    dynamicColor: Boolean = false,
    dynamicAvailable: Boolean = false,
    onAccentChange: (AccentPalette?) -> Unit = {},
    onDynamicChange: (Boolean) -> Unit = {},
    streaming: Boolean = true,
    onStreamingChange: (Boolean) -> Unit = {},
    onOpenModels: () -> Unit = {},
    onRecord: () -> Unit = {},
    onStopRecording: () -> Unit = {},
    onStopAndTranscribe: () -> Unit = {},
    recordings: List<SavedRecording> = emptyList(),
    onTranscribeRecording: (File) -> Unit = {},
    onShareRecording: (File) -> Unit = {},
    onCancelRecording: () -> Unit = {},
    /** Назад: стрелка в панели и системный жест вызывают одно и то же. */
    onBack: () -> Unit = {},
    /** Номер сборки для шторки оформления. */
    versionName: String = "",
    recording: dev.dubr1k.gigaam.recording.RecordingState = dev.dubr1k.gigaam.recording.RecordingState.Idle,
    onJournalAction: (JournalAction, JournalSelection) -> Unit = { _, _ -> },
) {
    var appearanceMenu by remember { mutableStateOf(false) }
    var showRecordings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var selectionTab: Boolean? by remember { mutableStateOf(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<JournalSelection?>(null) }
    var pendingSingleDeleteId by remember { mutableStateOf<String?>(null) }

    fun clearSelection() {
        selectionTab = null
        selectedIds = emptySet()
    }

    val availableIds = remember(showRecordings, records, recordings) {
        if (showRecordings) recordings.map { it.file.absolutePath }.toSet() else records.map { it.id }.toSet()
    }
    val activeIds = if (selectedIds.isEmpty()) selectedIds else selectedIds.intersect(availableIds)
    val selecting = selectionTab == showRecordings && activeIds.isNotEmpty()
    val journalVisible = recording is RecordingState.Idle && opened == null && state is TranscriptionState.Empty

    LaunchedEffect(availableIds, selectionTab) {
        if (selectionTab != null) {
            if (selectionTab != showRecordings) clearSelection() else {
                selectedIds = selectedIds.intersect(availableIds)
                if (selectedIds.isEmpty()) clearSelection()
            }
        }
    }
    LaunchedEffect(journalVisible) {
        if (!journalVisible && selectionTab != null) clearSelection()
    }

    fun selectionSnapshot(): JournalSelection =
        if (showRecordings) JournalSelection.Audio(recordings.filter { it.file.absolutePath in activeIds })
        else JournalSelection.Text(records.filter { it.id in activeIds })

    fun dispatchSelection(action: JournalAction) {
        val snapshot = selectionSnapshot()
        if (action == JournalAction.DELETE) {
            pendingDelete = snapshot
        } else {
            clearSelection()
            onJournalAction(action, snapshot)
        }
    }

    fun toggleSelection(id: String) {
        if (id !in availableIds) return
        if (selectionTab != showRecordings) {
            selectionTab = showRecordings
            selectedIds = setOf(id)
        } else {
            selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
            if (selectedIds.isEmpty()) clearSelection()
        }
    }

    // Есть ли куда возвращаться: результат, запись, ошибка или работа.
    val canGoBack = recording !is RecordingState.Idle ||
        opened != null ||
        state is TranscriptionState.Done ||
        state is TranscriptionState.Failed ||
        state is TranscriptionState.Decoding ||
        state is TranscriptionState.Transcribing

    // Системный жест «назад» и кнопка на панели делают одно и то же —
    // так требует Android: приложение не должно заставлять искать кнопку.
    androidx.activity.compose.BackHandler(enabled = selecting || canGoBack) {
        if (selecting) clearSelection() else onBack()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            if (journalVisible && selecting) {
                JournalSelectionTopBar(
                    count = activeIds.size,
                    allSelected = activeIds.size == availableIds.size,
                    audio = showRecordings,
                    onClear = ::clearSelection,
                    onSelectAll = {
                        if (activeIds.size == availableIds.size) clearSelection()
                        else selectedIds = availableIds
                    },
                    onAction = ::dispatchSelection,
                )
            } else CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (canGoBack) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    }
                },
                actions = {
                    TextButton(onClick = onOpenModels) {
                        Text(
                            text = stringResource(R.string.action_models),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                    TextButton(onClick = { appearanceMenu = true }) {
                        Text(
                            text = "Aa",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (!selecting && opened == null && state is TranscriptionState.Empty && recording is RecordingState.Idle) {
                // Обе кнопки живут в правом нижнем углу: диктофон — слева,
                // выбор файла — крайняя правая. В теле экрана кнопок нет.
                // Перегрузка с content вместо text+icon: пустая иконка
                // оставляла место под себя и сдвигала надпись от центра.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Явный акцент: по умолчанию плавающая кнопка берёт
                    // primaryContainer, а он на тёмном фоне почти неотличим
                    // от соседней палитры — выбор цвета выглядел как «ни на
                    // что не влияет».
                    val accentColor = MaterialTheme.colorScheme.primary
                    val onAccent = MaterialTheme.colorScheme.onPrimary

                    ExtendedFloatingActionButton(
                        onClick = onRecord,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.action_record),
                            textAlign = TextAlign.Center,
                        )
                    }
                    ExtendedFloatingActionButton(
                        onClick = onPickFile,
                        containerColor = accentColor,
                        contentColor = onAccent,
                    ) {
                        Text(
                            text = stringResource(R.string.action_pick_files),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when {
            recording !is dev.dubr1k.gigaam.recording.RecordingState.Idle -> RecordScreen(
                modifier = contentModifier,
                state = recording,
                onStop = {
                    showRecordings = true
                    onStopRecording()
                },
                onStopAndTranscribe = onStopAndTranscribe,
                onCancel = onCancelRecording,
            )

            opened != null -> ResultContent(
                modifier = contentModifier,
                fileName = opened.fileName,
                modelLabel = opened.modelLabel,
                transcript = opened.toTranscript(),
                onExport = onExport,
                onClose = onCloseRecord,
                onDelete = { pendingSingleDeleteId = opened.id },
            )

            state is TranscriptionState.Done -> ResultContent(
                modifier = contentModifier,
                fileName = state.fileName,
                modelLabel = state.modelLabel,
                transcript = state.transcript,
                onExport = onExport,
                onClose = onReset,
                onDelete = null,
                failed = state.failed,
                completed = state.completed,
            )

            state is TranscriptionState.Decoding -> ProgressContent(
                modifier = contentModifier,
                title = stringResource(R.string.state_decoding),
                fileName = state.fileName,
                modelLabel = state.modelLabel,
                index = state.index,
                total = state.total,
                progress = null,
                partial = if (streaming) state.partial else null,
                onReset = onReset,
            )

            state is TranscriptionState.Transcribing -> ProgressContent(
                modifier = contentModifier,
                title = stringResource(R.string.state_transcribing),
                fileName = state.fileName,
                modelLabel = state.modelLabel,
                index = state.index,
                total = state.total,
                progress = state.progress,
                partial = if (streaming) state.partial else null,
                onReset = onReset,
            )

            state is TranscriptionState.Failed -> FailureContent(contentModifier, state, onReset, onPickFile)

            else -> JournalTabs(
                showRecordings = showRecordings,
                onTabChange = {
                    if (showRecordings != it) clearSelection()
                    showRecordings = it
                },
                recordings = recordings,
                onTranscribeRecording = onTranscribeRecording,
                onShareRecording = onShareRecording,
                records = records,
                onOpenRecord = onOpenRecord,
                onDeleteRecord = { pendingSingleDeleteId = it },
                modifier = contentModifier,
                selectedIds = if (selecting) activeIds else null,
                onToggleSelect = ::toggleSelection,
            )
        }
    }

    if (appearanceMenu) {
        AppearanceSheet(
            accent = accent,
            dynamicColor = dynamicColor,
            dynamicAvailable = dynamicAvailable,
            streaming = streaming,
            versionName = versionName,
            onAccentChange = onAccentChange,
            onDynamicChange = onDynamicChange,
            onStreamingChange = onStreamingChange,
            onDismiss = { appearanceMenu = false },
        )
    }
    val singleDelete = records.firstOrNull { it.id == pendingSingleDeleteId }
        ?: opened?.takeIf { it.id == pendingSingleDeleteId }
    if (singleDelete != null) {
        JournalDeleteDialog(
            audio = false,
            names = listOf(singleDelete.fileName),
            onDismiss = { pendingSingleDeleteId = null },
            onConfirm = {
                pendingSingleDeleteId = null
                onDeleteRecord(singleDelete.id)
            },
        )
    }
    pendingDelete?.let { selection ->
        val audio = selection is JournalSelection.Audio
        val names = when (selection) {
            is JournalSelection.Audio -> selection.entries.map { it.file.name }
            is JournalSelection.Text -> selection.entries.map { it.fileName }
        }
        JournalDeleteDialog(
            audio = audio,
            names = names,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                clearSelection()
                onJournalAction(JournalAction.DELETE, selection)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalSelectionTopBar(
    count: Int,
    allSelected: Boolean,
    audio: Boolean,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onAction: (JournalAction) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Text(
                stringResource(R.string.journal_selected_count, count),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.journal_clear_selection))
            }
        },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(
                    if (allSelected) Icons.Filled.Close else Icons.Filled.Check,
                    contentDescription = stringResource(
                        if (allSelected) R.string.journal_deselect_all else R.string.journal_select_all,
                    ),
                )
            }
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.journal_more_actions))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                val actions = buildList {
                    add(JournalAction.SHARE to R.string.journal_share)
                    add(JournalAction.SHARE_ZIP to R.string.journal_share_zip)
                    add(JournalAction.SAVE_ZIP to R.string.journal_save_zip)
                    if (audio) add(JournalAction.TRANSCRIBE to R.string.recording_transcribe)
                    add(JournalAction.DELETE to R.string.action_delete)
                }
                actions.forEach { (action, label) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(label),
                                color = if (action == JournalAction.DELETE) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onAction(action)
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun JournalDeleteDialog(
    audio: Boolean,
    names: List<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val visibleNames = names.take(3).joinToString("\n")
    val remainder = names.size - 3
    val namesText = if (remainder > 0) {
        "$visibleNames\n${stringResource(R.string.journal_delete_more, remainder)}"
    } else visibleNames
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (audio) R.string.journal_delete_audio_title else R.string.journal_delete_text_title))
        },
        text = {
            Text(
                stringResource(
                    if (audio) R.string.journal_delete_audio_message else R.string.journal_delete_text_message,
                    names.size,
                    namesText,
                ),
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("journal-confirm-delete")) {
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ProgressContent(
    modifier: Modifier,
    title: String,
    fileName: String,
    modelLabel: String,
    index: Int,
    total: Int,
    progress: Float?,
    partial: String?,
    onReset: () -> Unit,
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        if (total > 1) {
            Text(
                text = stringResource(R.string.queue_position, index, total),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text = fileName,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        ActualModelLabel(modelLabel)
        if (progress == null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        } else {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text(
                text = stringResource(R.string.progress_percent, (progress * 100).toInt()),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Текст по ходу распознавания: в прокручиваемой области с меткой,
        // чтобы длинная реплика не выталкивала кнопку отмены за экран.
        if (!partial.isNullOrBlank()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag(LIVE_TEXT_TAG),
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Text(
                            text = partial,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else if (progress != null && partial != null) {
            Text(
                text = stringResource(R.string.queue_partial_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        TextButton(onClick = onReset) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}

@Composable
private fun ActualModelLabel(label: String) {
    Text(
        text = stringResource(R.string.actual_model, label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Метка области с текстом, который появляется по ходу распознавания. */
const val LIVE_TEXT_TAG = "live-text"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResultContent(
    modifier: Modifier,
    fileName: String,
    modelLabel: String?,
    transcript: Transcript,
    onExport: (ExportFormat) -> Unit,
    onClose: () -> Unit,
    onDelete: (() -> Unit)?,
    failed: List<String> = emptyList(),
    completed: Int = 1,
) {
    val clipboard = LocalClipboardManager.current
    var exportMenu by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = fileName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (modelLabel != null) ActualModelLabel(modelLabel)
            if (completed + failed.size > 1 && failed.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.queue_done, completed, completed + failed.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (failed.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.queue_failed, failed.joinToString(", ")),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = stringResource(
                    R.string.result_summary,
                    transcript.segments.count { it.text.isNotBlank() },
                    (transcript.durationSeconds / 60).toInt(),
                    transcript.durationSeconds.toInt() % 60,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { clipboard.setText(AnnotatedString(transcript.text)) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.action_copy),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedButton(
                    onClick = { exportMenu = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.action_export),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TranscriptShareButton(fileName, transcript, modifier = Modifier.weight(1f))
                // «Назад» рисуется стрелкой в верхней панели — здесь её нет.
                if (onDelete != null) {
                    TextButton(onClick = onDelete, modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.action_delete),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        if (transcript.segments.isEmpty()) {
            Text(
                text = stringResource(R.string.result_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(transcript.segments) { segment -> SegmentRow(segment) }
            }
        }
    }

    if (exportMenu) {
        ModalBottomSheet(onDismissRequest = { exportMenu = false }) {
            ExportMenu(
                hasSpeakers = remember(transcript) {
                    transcript.segments.any { !it.speaker.isNullOrBlank() && it.text.isNotBlank() }
                },
                onSelect = { format ->
                    exportMenu = false
                    onExport(format)
                },
            )
        }
    }
}

@Composable
private fun ExportMenu(hasSpeakers: Boolean, onSelect: (ExportFormat) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.export_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        HorizontalDivider()
        ExportFormat.entries.forEach { format ->
            if (format.needsSpeakers && !hasSpeakers) return@forEach
            TextButton(
                onClick = { onSelect(format) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(format.labelRes()),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.heightIn(min = 24.dp))
    }
}

/** Подписи форматов для меню выгрузки. */
fun ExportFormat.labelRes(): Int = when (this) {
    ExportFormat.TXT -> R.string.format_txt
    ExportFormat.TXT_TIMECODES -> R.string.format_txt_timecodes
    ExportFormat.TXT_DIARIZE -> R.string.format_txt_diarize
    ExportFormat.TXT_DIARIZE_TIMECODES -> R.string.format_txt_diarize_timecodes
    ExportFormat.MARKDOWN -> R.string.format_markdown
    ExportFormat.SRT -> R.string.format_srt
    ExportFormat.VTT -> R.string.format_vtt
}

@Composable
private fun SegmentRow(segment: TranscriptSegment) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = buildString {
                append(formatTime(segment.startSeconds))
                append(" — ")
                append(formatTime(segment.endSeconds))
                segment.speaker?.let { append(" · $it") }
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = segment.text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun formatTime(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

@Composable
private fun FailureContent(
    modifier: Modifier,
    state: TranscriptionState.Failed,
    onReset: () -> Unit,
    onPickFile: () -> Unit,
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.state_failed),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = state.fileName,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.MiddleEllipsis,
        )
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.action_pick_files),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 411, heightDp = 891)
@Composable
private fun EmptyPreview() {
    GigaAmTheme(dynamicColor = false) {
        GigaAmApp(
            state = TranscriptionState.Empty,
            records = emptyList(),
            opened = null,
            onPickFile = {},
            onOpenRecord = {},
            onDeleteRecord = {},
            onExport = {},
            onCloseRecord = {},
            onReset = {},
        )
    }
}
