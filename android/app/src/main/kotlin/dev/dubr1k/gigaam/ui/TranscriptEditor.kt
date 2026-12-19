package dev.dubr1k.gigaam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.UnavailableReason
import dev.dubr1k.gigaam.core.asr.PlaybackTarget
import dev.dubr1k.gigaam.core.asr.PlaybackTimeline
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.Edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val EDIT_PLAY_PAUSE_TAG = "edit-play-pause"

/** Позиция курсора в редактируемом тексте: индекс фрагмента и UTF-16 смещение. */
internal data class EditorCursor(val segmentId: Int, val utf16Offset: Int)

/**
 * Строка для временной шкалы. Метки слов после правки считаются по
 * `text.trim()` (так их переносит WordEditMapper и так сохраняется запись).
 */
private fun Edit.playbackRow(index: Int): TranscriptSegment {
    val source = original.segments[index]
    val row = changes[index] ?: return source
    val trimmed = row.text.trim()
    return if (trimmed == row.text) row else row.copy(text = trimmed)
}

/**
 * Цель воспроизведения с курсора. Слово берётся только из надёжно перенесённых
 * [dev.dubr1k.gigaam.core.asr.WordEditMapper] меток; если у слова метки нет
 * (вставка, замена, неоднозначный повтор), звучит текущий фрагмент с начала.
 */
internal fun editorPlaybackTarget(draft: Edit, cursor: EditorCursor?): PlaybackTarget? {
    val segments = draft.original.segments
    if (segments.isEmpty()) return null
    // Время слов абсолютное. Проверяем одну реплику, а не весь документ на каждую правку.
    val segmentId = cursor?.segmentId?.takeIf { it in segments.indices } ?: 0
    val row = draft.playbackRow(segmentId)
    val timeline = PlaybackTimeline.fromSegments(listOf(row))
    if (cursor == null || cursor.segmentId != segmentId) return timeline.target(0)
    val displayText = draft.row(segmentId).text
    val playbackText = row.text
    val leading = if (playbackText.isEmpty()) 0 else displayText.indexOf(playbackText).coerceAtLeast(0)
    val offset = (cursor.utf16Offset - leading).coerceIn(0, (playbackText.length - 1).coerceAtLeast(0))
    val word = timeline.wordIndexAtUtf16(0, offset)
        ?: if (offset > 0) timeline.wordIndexAtUtf16(0, offset - 1) else null
    return timeline.target(0, word)?.copy(segmentId = segmentId)
}

/**
 * Экран правки владеет сессией воспроизведения своей записи: подключает
 * существующий источник из [resolveSource] один раз и приостанавливает звук на ON_STOP.
 */
@Composable
internal fun TranscriptEditorRoute(
    draft: Edit,
    change: (Int, String?, String?) -> Unit,
    save: () -> Unit,
    discard: () -> Unit,
    realign: ((Int) -> Unit)? = null,
    controller: TranscriptPlayerController,
    resolveSource: (String) -> ResolvedPlaybackSource,
) {
    val recordId = draft.original.id
    val playbackState by controller.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(recordId) {
        val resolved = withContext(Dispatchers.IO) {
            try {
                resolveSource(recordId)
            } catch (_: java.io.IOException) {
                ResolvedPlaybackSource.Unavailable(PlaybackSourceEntry(recordId), UnavailableReason.FILE_MISSING)
            } catch (_: SecurityException) {
                ResolvedPlaybackSource.Unavailable(PlaybackSourceEntry(recordId), UnavailableReason.PERMISSION_REVOKED)
            }
        }
        controller.attach(recordId, draft.original.toTranscript(), resolved)
    }
    DisposableEffect(recordId) {
        onDispose { controller.detach() }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) controller.pauseForExternalEvent()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.pauseForExternalEvent()
        }
    }

    TranscriptEditor(
        draft = draft,
        change = change,
        save = save,
        discard = discard,
        realign = realign,
        playbackState = playbackState,
        onPlayFromCursor = controller::seekAndPlay,
        onPause = controller::pauseForExternalEvent,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptEditor(
    draft: Edit,
    change: (Int, String?, String?) -> Unit,
    save: () -> Unit,
    discard: () -> Unit,
    realign: ((Int) -> Unit)? = null,
    playbackState: PlaybackUiState? = null,
    onPlayFromCursor: ((PlaybackTarget) -> Unit)? = null,
    onPause: (() -> Unit)? = null,
) {
    var confirming by remember(draft.original.id) { mutableStateOf(false) }
    var cursor by remember(draft.original.id) { mutableStateOf<EditorCursor?>(null) }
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
    val ownedState = playbackState?.takeIf { it.recordId == draft.original.id }
    val playing = ownedState?.isPlaying == true
    val canPlay = ownedState?.sourceAvailable == true &&
        onPlayFromCursor != null && draft.original.segments.isNotEmpty()
    Scaffold(modifier = Modifier.imePadding(), topBar = {
        TopAppBar(
            title = { Text(draft.original.fileName, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
            navigationIcon = {
                IconButton(onClick = ::back, enabled = !draft.saving) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                }
            },
            actions = {
                IconButton(
                    onClick = {
                        if (playing) {
                            onPause?.invoke()
                        } else {
                            val target = editorPlaybackTarget(draft, cursor)
                            if (target != null) onPlayFromCursor?.invoke(target)
                        }
                    },
                    enabled = if (playing) onPause != null else canPlay,
                    modifier = Modifier.testTag(EDIT_PLAY_PAUSE_TAG),
                ) {
                    Icon(
                        imageVector = if (playing) AppIcons.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (playing) R.string.playback_pause else R.string.edit_play_from_cursor),
                    )
                }
                FilledTonalButton(onClick = save, enabled = draft.canSave, modifier = Modifier.testTag("edit-save")) {
                    Text(stringResource(if (draft.saving) R.string.edit_saving else R.string.edit_save))
                }
            },
        )
    }) { insets ->
        Column(Modifier.padding(insets).fillMaxSize()) {
            if (draft.failed) Text(stringResource(R.string.edit_failed), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
            val state = ownedState
            if (state != null) {
                val notice = when {
                    !state.sourceAvailable -> stringResource(
                        if (state.unavailableReason == UnavailableReason.PERMISSION_REVOKED) {
                            R.string.playback_source_revoked
                        } else {
                            R.string.playback_source_unavailable
                        },
                    )
                    state.errorMessage != null -> state.errorMessage
                    else -> null
                }
                if (notice != null) {
                    Text(
                        notice,
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(stringResource(R.string.edit_hint), style = MaterialTheme.typography.bodyMedium) }
                items(draft.original.segments.size) { i ->
                    val row = draft.row(i)
                    var field by remember(draft.original.id, i) { mutableStateOf(TextFieldValue(row.text)) }
                    val shown = if (field.text == row.text) {
                        field
                    } else {
                        field.copy(
                            text = row.text,
                            selection = TextRange(
                                field.selection.start.coerceAtMost(row.text.length),
                                field.selection.end.coerceAtMost(row.text.length),
                            ),
                        )
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("${formatTime(row.startSeconds)} — ${formatTime(row.endSeconds)}",
                                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                if (i in draft.changes) {
                                    if (realign != null && row.text.trim() != draft.original.segments[i].text) {
                                        TextButton(enabled = !draft.saving, onClick = { realign(i) }) {
                                            Text(stringResource(R.string.edit_realign))
                                        }
                                    }
                                    TextButton(enabled = !draft.saving, onClick = {
                                        change(i, null, null)
                                    }) { Text(stringResource(R.string.edit_reset)) }
                                }
                            }
                            OutlinedTextField(row.speaker.orEmpty(), { change(i, null, it) },
                                label = { Text(stringResource(R.string.edit_voice)) }, singleLine = true,
                                enabled = !draft.saving, modifier = Modifier.fillMaxWidth().testTag("edit-speaker-$i"))
                            val invalid = i in draft.changes && row.text.isBlank()
                            OutlinedTextField(
                                value = shown,
                                onValueChange = { value ->
                                    field = value
                                    cursor = EditorCursor(i, value.selection.min)
                                    if (value.text != row.text) change(i, value.text, null)
                                },
                                label = { Text(stringResource(R.string.edit_words)) }, minLines = 2, maxLines = 9,
                                enabled = !draft.saving, isError = invalid,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edit-text-$i")
                                    .onFocusChanged { focus ->
                                        if (focus.isFocused) cursor = EditorCursor(i, shown.selection.min)
                                    },
                            )
                            if (invalid) Text(stringResource(R.string.edit_blank), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
