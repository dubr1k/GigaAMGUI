package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import dev.dubr1k.gigaam.notes.NotesScreen
import dev.dubr1k.gigaam.notes.Page
import dev.dubr1k.gigaam.notes.noteLines
import dev.dubr1k.gigaam.notes.rememberNotebook
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.recording.SavedRecording
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import java.io.File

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
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
    onTranscriptScaleChange: (Int) -> Unit = {},
    playbackState: dev.dubr1k.gigaam.audio.PlaybackUiState? = null,
    playbackSession: TranscriptPlaybackSession? = null,
    onBlockTap: ((dev.dubr1k.gigaam.core.diarization.ReadingBlock, Int) -> Unit)? = null,
    onTogglePlayPause: (() -> Unit)? = null,
    onSeekTo: ((Long) -> Unit)? = null,
    onCycleSpeed: (() -> Unit)? = null,
    onManualScroll: (() -> Unit)? = null,
    onReturnToPlayback: (() -> Unit)? = null,
    onRelinkSource: (() -> Unit)? = null,
    liveLines: List<String> = emptyList(),
    liveDraft: String? = null,
    liveRecordMode: Boolean = false,
    onLiveRecordModeChange: ((Boolean) -> Unit)? = null,
    liveModelSummary: String = "",
    onMicrophone: (() -> Unit)? = null,
) {
    var appearanceMenu by remember { mutableStateOf(false) }
    var creditsOpen by remember { mutableStateOf(false) }
    var scaleSheetOpen by remember { mutableStateOf(false) }
    var resultDetailsOpen by remember { mutableStateOf(false) }
    var resultExportOpen by remember { mutableStateOf(false) }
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
    val showingRecording = recording !is RecordingState.Idle
    val showingResult = !showingRecording && (opened != null || state is TranscriptionState.Done)
    val showingStreamingProgress = !showingRecording && !showingResult && streaming &&
        (state is TranscriptionState.Decoding || state is TranscriptionState.Transcribing)
    val activeResultKey = when {
        !showingResult -> null
        opened != null -> "record:${opened.id}"
        state is TranscriptionState.Done -> "done:${state.fileName}"
        else -> null
    }

    var searchQuery by remember(activeResultKey) { mutableStateOf<String?>(null) }
    var continuous by androidx.compose.runtime.saveable.rememberSaveable(activeResultKey) { mutableStateOf(false) }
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
    LaunchedEffect(activeResultKey) {
        resultDetailsOpen = false
        resultExportOpen = false
    }
    LaunchedEffect(showingResult, showingRecording, showingStreamingProgress) {
        if (!showingResult && !showingRecording && !showingStreamingProgress) {
            scaleSheetOpen = false
        }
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
        if (searchQuery != null) searchQuery = null else if (selecting) clearSelection() else onBack()
    }

    val notebook = rememberNotebook()
    if (notebook.page != Page.HOME) {
        NotesScreen(notebook)
        return
    }
    val videoWindow = rememberVideoWindow(playbackSession?.recordId)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            when {
                showingResult && videoWindow.expanded -> Unit
                journalVisible && selecting -> JournalSelectionTopBar(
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

                showingResult && searchQuery != null -> TranscriptSearchBar(
                    searchQuery.orEmpty(), { searchQuery = it }, { searchQuery = null },
                )
                showingResult -> {
                    val resultFileName = opened?.fileName ?: (state as TranscriptionState.Done).fileName
                    val resultTranscript = opened?.toTranscript() ?: (state as TranscriptionState.Done).transcript
                    val editable = opened?.segments?.isNotEmpty() ?: ((state as TranscriptionState.Done).let {
                        !it.journalFailed && it.transcript.segments.isNotEmpty()
                    })
                    val deleteAction: (() -> Unit)? = if (opened != null) {
                        { pendingSingleDeleteId = opened.id }
                    } else {
                        null
                    }
                    ResultTopBar(
                        onSearch = { searchQuery = "" },
                        continuous = continuous,
                        onToggleView = { continuous = !continuous },
                        fileName = resultFileName,
                        transcript = resultTranscript,
                        transcriptScalePercent = transcriptScalePercent,
                        editable = editable,
                        onBack = onBack,
                        onOpenScale = { scaleSheetOpen = true },
                        onEdit = onEdit,
                        onShowDetails = { resultDetailsOpen = true },
                        onShowExport = { resultExportOpen = true },
                        onNote = { notebook.route(it, resultFileName, resultTranscript.noteLines()) },
                        onDelete = deleteAction,
                    )
                }

                showingRecording -> TopAppBar(
                    expandedHeight = 56.dp,
                    title = {
                        Text(
                            text = stringResource(R.string.recording_title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    actions = {
                        if (recording is RecordingState.Recording && onMicrophone != null) {
                            IconButton(onClick = onMicrophone) {
                                Icon(AppIcons.Mic, contentDescription = stringResource(R.string.mic_title))
                            }
                        }
                        TranscriptScaleButton(
                            scalePercent = transcriptScalePercent,
                            onClick = { scaleSheetOpen = true },
                        )
                    },
                )

                showingStreamingProgress -> TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    actions = {
                        TranscriptScaleButton(
                            scalePercent = transcriptScalePercent,
                            onClick = { scaleSheetOpen = true },
                        )
                        IconButton(onClick = onOpenModels) {
                            Icon(AppIcons.Memory, contentDescription = stringResource(R.string.action_models))
                        }
                        IconButton(onClick = { appearanceMenu = true }) {
                            Icon(AppIcons.Palette, contentDescription = stringResource(R.string.appearance_title))
                        }
                    },
                )

                else -> CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.app_name),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (!canGoBack) {
                            IconButton(onClick = { notebook.list() }, modifier = Modifier.testTag("notes-open")) {
                                Icon(Icons.Default.Edit, stringResource(R.string.note_notes))
                            }
                        } else {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenModels) {
                            Icon(AppIcons.Memory, contentDescription = stringResource(R.string.action_models))
                        }
                        IconButton(onClick = { appearanceMenu = true }) {
                            Icon(AppIcons.Palette, contentDescription = stringResource(R.string.appearance_title))
                        }
                    },
                )
            }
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
        val contentModifier = Modifier.fillMaxSize().then(
            if (showingResult && videoWindow.expanded) Modifier else Modifier.padding(innerPadding),
        )

        when {
            recording !is dev.dubr1k.gigaam.recording.RecordingState.Idle -> RecordScreen(
                modifier = contentModifier,
                state = recording,
                onStop = {
                    if ((recording as? RecordingState.Recording)?.liveMode != true) {
                        showRecordings = true
                    }
                    onStopRecording()
                },
                onStopAndTranscribe = onStopAndTranscribe,
                onCancel = onCancelRecording,
                onPauseRecording = onPauseRecording,
                transcriptScalePercent = transcriptScalePercent,
                liveLines = liveLines,
                liveDraft = liveDraft,
            )

            opened != null -> key(opened.id) {
                ResultContent(
                    searchQuery = searchQuery,
                    continuous = continuous,
                    modifier = contentModifier,
                    fileName = opened.fileName,
                    modelLabel = opened.modelLabel,
                    transcript = remember(opened) { opened.toTranscript() },
                    transcriptScalePercent = transcriptScalePercent,
                    onExport = onExport,
                    createdAtMillis = opened.createdAtMillis,
                    showDetails = resultDetailsOpen,
                    onDismissDetails = { resultDetailsOpen = false },
                    showExport = resultExportOpen,
                    onDismissExport = { resultExportOpen = false },
                    initialPlayback = playbackState,
                    playbackSession = playbackSession,
                    videoWindow = videoWindow,
                    onBlockTap = onBlockTap,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeekTo = onSeekTo,
                    onCycleSpeed = onCycleSpeed,
                    onManualScroll = onManualScroll,
                    onReturnToPlayback = onReturnToPlayback,
                    onRelinkSource = onRelinkSource,
                )
            }

            state is TranscriptionState.Done -> ResultContent(
                searchQuery = searchQuery,
                continuous = continuous,
                modifier = contentModifier,
                fileName = state.fileName,
                modelLabel = state.modelLabel,
                transcript = state.transcript,
                transcriptScalePercent = transcriptScalePercent,
                onExport = onExport,
                failed = state.failed,
                completed = state.completed,
                unlabelled = state.unlabelled,
                journalFailed = state.journalFailed,
                showDetails = resultDetailsOpen,
                onDismissDetails = { resultDetailsOpen = false },
                showExport = resultExportOpen,
                onDismissExport = { resultExportOpen = false },
                initialPlayback = playbackState,
                playbackSession = playbackSession,
                videoWindow = videoWindow,
                onBlockTap = onBlockTap,
                onTogglePlayPause = onTogglePlayPause,
                onSeekTo = onSeekTo,
                onCycleSpeed = onCycleSpeed,
                onManualScroll = onManualScroll,
                onReturnToPlayback = onReturnToPlayback,
                onRelinkSource = onRelinkSource,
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
                transcriptScalePercent = transcriptScalePercent,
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
                transcriptScalePercent = transcriptScalePercent,
                onReset = onReset,
            )

            state is TranscriptionState.Failed -> FailureContent(contentModifier, state, onReset, onPickFile)

            else -> JournalTabs(
                setupPanel = if (selecting) null else {
                    if (setupPanel != null || onLiveRecordModeChange != null) {
                        {
                            Column {
                                setupPanel?.invoke()
                                if (onLiveRecordModeChange != null) {
                                    LiveRecordModeControl(
                                        enabled = liveRecordMode,
                                        modelSummary = liveModelSummary,
                                        onToggle = onLiveRecordModeChange,
                                    )
                                }
                            }
                        }
                    } else null
                },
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
            onMicrophone = onMicrophone?.let { open -> { appearanceMenu = false; open() } },
            onUpdates = { appearanceMenu = false; onUpdates() },
            onCredits = { appearanceMenu = false; creditsOpen = true },
            onAi = { appearanceMenu = false; notebook.settings() },
            onAccentChange = onAccentChange,
            onDynamicChange = onDynamicChange,
            onStreamingChange = onStreamingChange,
            onDismiss = { appearanceMenu = false },
            transcriptScalePercent = transcriptScalePercent,
            onTranscriptScaleChange = onTranscriptScaleChange,
        )
    }
    if (creditsOpen) {
        CreditsSheet(onDismiss = { creditsOpen = false })
    }
    if (scaleSheetOpen) {
        TranscriptScaleSheet(
            scalePercent = transcriptScalePercent,
            onScaleChange = onTranscriptScaleChange,
            onDismiss = { scaleSheetOpen = false },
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
    transcriptScalePercent: Int,
    onReset: () -> Unit,
) {
    val showLive = !partial.isNullOrBlank()
    val liveListState = rememberScalePreservingLazyListState(transcriptScalePercent)
    val liveParagraphs = remember(partial) { partial.orEmpty().lines().filter { it.isNotBlank() } }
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
                    state = liveListState,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(liveParagraphs) { _, line ->
                        SelectionContainer {
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodyLarge.scaledBy(transcriptScalePercent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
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
internal fun ActualModelLabel(label: String) {
    Text(
        text = stringResource(R.string.actual_model, label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Метка области с текстом, который появляется по ходу распознавания. */
const val LIVE_TEXT_TAG = "live-text"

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
