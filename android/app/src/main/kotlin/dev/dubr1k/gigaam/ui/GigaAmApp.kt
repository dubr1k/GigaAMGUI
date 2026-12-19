package dev.dubr1k.gigaam.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.semantics.contentDescription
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
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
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
    onEdit: () -> Unit = {},
    onOpenModels: () -> Unit = {},
    onRecord: () -> Unit = {},
    onStopRecording: () -> Unit = {},
    onPauseRecording: (Boolean) -> Unit = {},
    onStopAndTranscribe: () -> Unit = {},
    recordings: List<SavedRecording> = emptyList(),
    onTranscribeRecording: (File) -> Unit = {},
    onShareRecording: (File) -> Unit = {},
    onCancelRecording: () -> Unit = {},
    /** Назад: стрелка в панели и системный жест вызывают одно и то же. */
    onBack: () -> Unit = {},
    /** Номер сборки для шторки оформления. */
    versionName: String = "",
    onUpdates: () -> Unit = {},
    recording: dev.dubr1k.gigaam.recording.RecordingState = dev.dubr1k.gigaam.recording.RecordingState.Idle,
    setupPanel: (@Composable () -> Unit)? = null,
    onJournalAction: (JournalAction, JournalSelection) -> Unit = { _, _ -> },
) {
    var appearanceMenu by remember { mutableStateOf(false) }
    var creditsOpen by remember { mutableStateOf(false) }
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
                    // Значки вместо надписей: «Модели» и «Aa» занимали полпанели
                    // и на крупном шрифте теснили заголовок.
                    val editable = opened?.segments?.isNotEmpty() ?: (state is TranscriptionState.Done &&
                        !state.journalFailed && state.transcript.segments.isNotEmpty())
                    if (editable && recording is RecordingState.Idle) {
                        IconButton(onClick = onEdit, modifier = Modifier.testTag("edit-transcript")) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_transcript))
                        }
                    }
                    IconButton(onClick = onOpenModels) {
                        Icon(AppIcons.Memory, contentDescription = stringResource(R.string.action_models))
                    }
                    IconButton(onClick = { appearanceMenu = true }) {
                        Icon(AppIcons.Palette, contentDescription = stringResource(R.string.appearance_title))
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
                    val recordLabel = stringResource(R.string.action_record)
                    val pickLabel = stringResource(R.string.action_pick_files)

                    // Надпись внутри ExtendedFloatingActionButton лежит под
                    // clearAndSetSemantics, поэтому в дереве доступности у
                    // кнопки своей подписи нет: TalkBack читал её как «кнопка».
                    // contentDescription возвращает обеим кнопкам имя.
                    ExtendedFloatingActionButton(
                        onClick = onRecord,
                        modifier = Modifier.semantics { contentDescription = recordLabel },
                        icon = { Icon(AppIcons.Mic, contentDescription = null) },
                        text = { Text(recordLabel) },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    ExtendedFloatingActionButton(
                        onClick = onPickFile,
                        modifier = Modifier.semantics { contentDescription = pickLabel },
                        icon = { Icon(AppIcons.FolderOpen, contentDescription = null) },
                        text = { Text(pickLabel) },
                        containerColor = accentColor,
                        contentColor = onAccent,
                    )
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
                onPauseRecording = onPauseRecording,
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
                unlabelled = state.unlabelled,
                journalFailed = state.journalFailed,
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
                title = stringResource(when (state.speakers?.stage) {
                    SpeakerStage.LOADING -> R.string.speaker_loading
                    SpeakerStage.SEGMENTATION -> R.string.speaker_segments
                    SpeakerStage.EMBEDDINGS -> R.string.speaker_features
                    SpeakerStage.CLUSTERING -> R.string.speaker_groups
                    SpeakerStage.ASSIGNMENT -> R.string.speaker_assign
                    null -> if (state.saving) R.string.state_saving else R.string.state_transcribing
                }),
                fileName = state.fileName,
                modelLabel = state.modelLabel,
                index = state.index,
                total = state.total,
                progress = when {
                    state.saving -> null
                    state.speakers != null -> state.speakers.run {
                        if (total > 0) completed.toFloat() / total else null
                    }
                    state.progress >= 1f -> null
                    else -> state.progress
                },
                partial = state.partial.takeIf { streaming && (it.isNotBlank() || state.speakers == null) },
                onReset = onReset,
            )

            state is TranscriptionState.Failed -> FailureContent(contentModifier, state, onReset, onPickFile)

            else -> JournalTabs(
                setupPanel = if (selecting) null else setupPanel,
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
            onUpdates = { appearanceMenu = false; onUpdates() },
            onCredits = { appearanceMenu = false; creditsOpen = true },
            onAccentChange = onAccentChange,
            onDynamicChange = onDynamicChange,
            onStreamingChange = onStreamingChange,
            onDismiss = { appearanceMenu = false },
        )
    }
    if (creditsOpen) {
        CreditsSheet(onDismiss = { creditsOpen = false })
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
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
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
    val showLive = !partial.isNullOrBlank()
    // Без живого текста сведения о задаче стоят по центру экрана, а «Отменить»
    // прижата к низу. С живым текстом место отдано ему, кнопка идёт следом.
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!showLive) Spacer(Modifier.weight(1f))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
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
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        ActualModelLabel(modelLabel)
        Spacer(Modifier.height(4.dp))
        if (progress == null) {
            CircularProgressIndicator(modifier = Modifier.size(48.dp))
        } else {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
            )
            Text(
                text = stringResource(R.string.progress_percent, (progress * 100).toInt()),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Текст по ходу распознавания: в прокручиваемой области с меткой,
        // чтобы длинная реплика не выталкивала кнопку отмены за экран.
        if (showLive) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag(LIVE_TEXT_TAG),
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Text(
                            text = partial.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        } else if (progress != null && partial != null) {
            Text(
                text = stringResource(R.string.queue_partial_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        if (!showLive) Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.action_cancel),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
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
    unlabelled: List<String> = emptyList(),
    journalFailed: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.copied_to_clipboard)
    var exportMenu by remember { mutableStateOf(false) }
    val speakerColors = speakerColors(transcript)
    val replies = remember(transcript) { transcript.replies() }

    Column(modifier = modifier.fillMaxSize()) {
        // Шапка: имя файла и одна-две строки сведений, затем одна полоса
        // действий. Раньше кнопки занимали две строки и вместе со сведениями
        // съедали почти половину экрана до начала текста.
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = fileName,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (modelLabel != null) ActualModelLabel(modelLabel)
            Text(
                text = stringResource(
                    R.string.result_summary,
                    replies.size,
                    (transcript.durationSeconds / 60).toInt(),
                    transcript.durationSeconds.toInt() % 60,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (journalFailed) {
                Text(stringResource(R.string.journal_write_failed), color = MaterialTheme.colorScheme.error)
            }
            if (unlabelled.isNotEmpty()) {
                Text(
                    stringResource(R.string.speakers_missing, unlabelled.joinToString(", ")),
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ResultAction(
                icon = AppIcons.ContentCopy,
                label = stringResource(R.string.action_copy_short),
                enabled = !transcript.isEmpty,
                onClick = {
                    clipboard.setText(AnnotatedString(transcript.text))
                    // С Android 13 система сама показывает, что скопировано.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.weight(1f),
            )
            val share = rememberTranscriptShare(fileName, transcript)
            ResultAction(
                icon = Icons.Filled.Share,
                label = stringResource(R.string.action_share_transcript),
                enabled = share.enabled,
                onClick = share.onClick,
                modifier = Modifier.weight(1f),
            )
            ResultAction(
                icon = AppIcons.Download,
                label = stringResource(R.string.action_export),
                onClick = { exportMenu = true },
                modifier = Modifier.weight(1f),
            )
            // «Назад» рисуется стрелкой в верхней панели — здесь её нет.
            if (onDelete != null) {
                ResultAction(
                    icon = Icons.Outlined.Delete,
                    label = stringResource(R.string.action_delete),
                    onClick = onDelete,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        HorizontalDivider()

        if (replies.isEmpty()) {
            Text(
                text = stringResource(R.string.result_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(replies) { segment ->
                    SegmentRow(segment, segment.speaker?.let { speakerColors[it] })
                }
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

/** Действие результата: значок над короткой подписью — четыре помещаются в одну строку. */
@Composable
private fun ResultAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    val color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Свой цвет каждому говорящему в порядке появления: в длинной беседе реплики
 * разных людей различаются с первого взгляда, а не по подписи мелким шрифтом.
 */
@Composable
private fun speakerColors(transcript: Transcript): Map<String, Color> {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(scheme.primary, scheme.tertiary, scheme.secondary, scheme.error)
    return remember(transcript, palette) {
        transcript.segments.mapNotNull { it.speaker?.takeIf(String::isNotBlank) }
            .distinct()
            .withIndex()
            .associate { (index, speaker) -> speaker to palette[index % palette.size] }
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
private fun SegmentRow(segment: TranscriptSegment, speakerColor: Color?) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${formatTime(segment.startSeconds)} — ${formatTime(segment.endSeconds)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val speaker = segment.speaker
            if (!speaker.isNullOrBlank()) {
                val color = speakerColor ?: MaterialTheme.colorScheme.primary
                Surface(
                    shape = CircleShape,
                    color = color.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = speaker,
                        style = MaterialTheme.typography.labelMedium,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        // Текст можно выделить пальцем и скопировать кусок, а не только всё сразу.
        SelectionContainer {
            Text(
                text = segment.text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

internal fun formatTime(seconds: Double): String {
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
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(72.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(36.dp))
            }
        }
        Text(
            text = stringResource(R.string.state_failed),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = state.fileName,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.MiddleEllipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) {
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
