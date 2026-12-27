package dev.dubr1k.gigaam.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.isSpecified
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.notes.NoteAction
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.TranscriptRange
import dev.dubr1k.gigaam.audio.selectedRange
import dev.dubr1k.gigaam.audio.UnavailableReason
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.diarization.ReadingBlock
import dev.dubr1k.gigaam.core.diarization.SpeakerAssignment
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.ui.theme.AppearanceStore

/** Метки элементов экрана расшифровки и управления размером текста. */
const val TRANSCRIPT_LIST_TAG = "transcript-list"
const val TRANSCRIPT_SCALE_BUTTON_TAG = "transcript-scale-button"
const val TRANSCRIPT_SCALE_RESET_TAG = "transcript-scale-reset"
const val RESULT_MENU_BUTTON_TAG = "result-more-actions"
const val PLAYBACK_BAR_TAG = "transcript-playback-bar"
const val PLAYBACK_RETURN_TAG = "transcript-playback-return"
const val PLAYBACK_RELINK_TAG = "transcript-playback-relink"
const val PLAYBACK_MODE_BADGE_TAG = "transcript-playback-mode-badge"

fun transcriptScaleStepTag(percent: Int): String = "transcript-scale-$percent"

/**
 * Применяет масштаб стенограммы поверх системного масштаба шрифта:
 * умножаются только размеры `sp` самого текста, остальной интерфейс не меняется.
 */
internal fun TextStyle.scaledBy(scalePercent: Int): TextStyle {
    val factor = AppearanceStore.normalizeTranscriptScalePercent(scalePercent) / 100f
    if (factor == 1f) return this
    return copy(
        fontSize = if (fontSize.isSpecified) fontSize * factor else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * factor else lineHeight,
    )
}

/**
 * Список с удержанием видимого абзаца при смене кегля стенограммы:
 * сохраняет индекс и долю прокрутки до перестройки и возвращает к ним после.
 */
@Composable
internal fun rememberScalePreservingLazyListState(scalePercent: Int): LazyListState {
    val normalized = AppearanceStore.normalizeTranscriptScalePercent(scalePercent)
    val listState = rememberLazyListState()
    val currentScale = rememberUpdatedState(normalized)
    var appliedScale by remember { mutableIntStateOf(normalized) }
    var anchorIndex by remember { mutableIntStateOf(0) }
    var anchorOffset by remember { mutableIntStateOf(0) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                if (appliedScale == currentScale.value) {
                    anchorIndex = index
                    anchorOffset = offset
                }
            }
    }

    LaunchedEffect(normalized) {
        val oldScale = appliedScale
        if (oldScale != normalized) {
            val targetIndex = anchorIndex
            val targetOffset = ((anchorOffset.toFloat() * normalized) / oldScale.toFloat())
                .toInt()
                .coerceAtLeast(0)
            appliedScale = normalized
            if (targetIndex > 0 || targetOffset > 0) {
                listState.scrollToItem(targetIndex, targetOffset)
            }
        }
    }
    return listState
}

/**
 * Кнопка «Аа» в верхней панели результата и Live.
 *
 * Размер символа фиксирован в dp, как у значков панели, чтобы кнопка не
 * распирала шапку на крупном системном шрифте.
 */
@Composable
internal fun TranscriptScaleButton(
    scalePercent: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalized = AppearanceStore.normalizeTranscriptScalePercent(scalePercent)
    val title = stringResource(R.string.transcript_scale_title)
    val valueText = stringResource(R.string.transcript_scale_value, normalized)
    val iconFontSp = with(LocalDensity.current) { 16.dp.toSp() }
    val iconLineHeightSp = with(LocalDensity.current) { 20.dp.toSp() }

    IconButton(
        onClick = onClick,
        modifier = modifier
            .testTag(TRANSCRIPT_SCALE_BUTTON_TAG)
            .semantics {
                contentDescription = title
                stateDescription = valueText
            },
    ) {
        Text(
            text = stringResource(R.string.transcript_scale_symbol),
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = iconFontSp,
                lineHeight = iconLineHeightSp,
            ),
            maxLines = 1,
            softWrap = false,
            color = if (normalized != AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT) {
                MaterialTheme.colorScheme.primary
            } else {
                LocalContentColor.current
            },
        )
    }
}

/**
 * Выбор размера текста стенограммы: фиксированные шаги и сброс на 100%.
 * Используется в шторке «Аа» и в общих настройках оформления.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranscriptScaleSelector(
    scalePercent: Int,
    onScaleChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = AppearanceStore.normalizeTranscriptScalePercent(scalePercent)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AppearanceStore.TRANSCRIPT_SCALE_STEPS.forEach { step ->
                val label = stringResource(R.string.transcript_scale_value, step)
                val isSelected = step == current
                FilterChip(
                    selected = isSelected,
                    onClick = { onScaleChange(step) },
                    label = { Text(label, maxLines = 1, softWrap = false) },
                    modifier = Modifier
                        .testTag(transcriptScaleStepTag(step))
                        .semantics {
                            contentDescription = label
                            selected = isSelected
                        },
                )
            }
        }
        TextButton(
            onClick = { onScaleChange(AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT) },
            enabled = current != AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(TRANSCRIPT_SCALE_RESET_TAG),
        ) {
            Text(stringResource(R.string.transcript_scale_reset))
        }
    }
}

/** Шторка быстрого выбора кегля текста с мгновенным предпросмотром. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptScaleSheet(
    scalePercent: Int,
    onScaleChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.transcript_scale_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.transcript_scale_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TranscriptScaleSelector(
                scalePercent = scalePercent,
                onScaleChange = onScaleChange,
            )
        }
    }
}

/**
 * Компактная верхняя панель результата: возврат, имя файла в одну строку,
 * размер текста («Аа»), правка и меню остальных действий.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResultTopBar(
    onSearch: () -> Unit,
    continuous: Boolean,
    onToggleView: () -> Unit,
    fileName: String,
    transcript: Transcript,
    transcriptScalePercent: Int,
    editable: Boolean,
    onBack: () -> Unit,
    onOpenScale: () -> Unit,
    onEdit: () -> Unit,
    onShowDetails: () -> Unit,
    onShowExport: () -> Unit,
    onNote: (NoteAction) -> Unit,
    onDelete: (() -> Unit)?,
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.copied_to_clipboard)
    val share = rememberTranscriptShare(fileName, transcript)
    var menuOpen by remember { mutableStateOf(false) }

    TopAppBar(
        expandedHeight = 56.dp,
        title = {
            Text(
                text = fileName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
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
            if (!transcript.isEmpty) {
                IconButton(onClick = onSearch, modifier = Modifier.testTag("find-open")) {
                    Icon(Icons.Default.Search, stringResource(R.string.find_transcript))
                }
            }
            TranscriptScaleButton(
                scalePercent = transcriptScalePercent,
                onClick = onOpenScale,
            )
            if (editable) {
                IconButton(onClick = onEdit, modifier = Modifier.testTag("edit-transcript")) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.edit_transcript),
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag(RESULT_MENU_BUTTON_TAG),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.result_more_actions),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (!transcript.isEmpty) {
                        DropdownMenuItem(
                            modifier = Modifier.testTag("transcript-toggle-view"),
                            text = { Text(stringResource(if (continuous) R.string.view_segments else R.string.view_continuous)) },
                            onClick = { menuOpen = false; onToggleView() },
                        )
                    }
                    DropdownMenuItem(
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
                        leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                        text = { Text(stringResource(R.string.result_details_action)) },
                        onClick = {
                            menuOpen = false
                            onShowDetails()
                        },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
                        leadingIcon = { Icon(AppIcons.ContentCopy, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_copy_short)) },
                        enabled = !transcript.isEmpty,
                        onClick = {
                            menuOpen = false
                            clipboard.setText(AnnotatedString(transcript.text))
                            // С Android 13 система сама показывает, что скопировано.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
                        leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_share_transcript)) },
                        enabled = share.enabled,
                        onClick = {
                            menuOpen = false
                            share.onClick()
                        },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.clip(MaterialTheme.shapes.large),
                        leadingIcon = { Icon(AppIcons.Download, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_export)) },
                        onClick = {
                            menuOpen = false
                            onShowExport()
                        },
                    )
                    NoteAction.entries.forEach { action ->
                        DropdownMenuItem(
                            text = { Text(stringResource(action.label)) },
                            enabled = !transcript.isEmpty,
                            onClick = { menuOpen = false; onNote(action) },
                        )
                    }
                    if (onDelete != null) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            modifier = Modifier.clip(MaterialTheme.shapes.large),
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            text = {
                                Text(
                                    stringResource(R.string.action_delete),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        },
    )
}

/**
 * Экран чтения стенограммы: минимум хрома сверху, максимум места тексту.
 * Ошибки сохранения и диаризации остаются заметны сразу под верхней панелью.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResultContent(
    searchQuery: String?,
    continuous: Boolean = false,
    modifier: Modifier,
    fileName: String,
    modelLabel: String?,
    transcript: Transcript,
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
    onExport: (ExportFormat) -> Unit,
    failed: List<String> = emptyList(),
    completed: Int = 1,
    unlabelled: List<String> = emptyList(),
    journalFailed: Boolean = false,
    createdAtMillis: Long? = null,
    showDetails: Boolean = false,
    onDismissDetails: () -> Unit = {},
    showExport: Boolean = false,
    onDismissExport: () -> Unit = {},
    initialPlayback: PlaybackUiState?,
    playbackSession: TranscriptPlaybackSession?,
    videoWindow: VideoWindow,
    onBlockTap: ((ReadingBlock, Int) -> Unit)? = null,
    onTogglePlayPause: (() -> Unit)? = null,
    onSeekTo: ((Long) -> Unit)? = null,
    onCycleSpeed: (() -> Unit)? = null,
    onManualScroll: (() -> Unit)? = null,
    onReturnToPlayback: (() -> Unit)? = null,
    onRelinkSource: (() -> Unit)? = null,
) {
    val playbackState = playbackSession?.state(transcript) ?: initialPlayback
    var selectedBlock by remember(transcript, continuous) { mutableIntStateOf(-1) }
    var selectedText by remember(transcript, continuous) { mutableStateOf(TextRange.Zero) }
    var selection by remember(transcript, continuous) { mutableStateOf<TranscriptRange?>(null) }
    val speakerColors = speakerColors(transcript)
    val blocks = remember(transcript) { SpeakerAssignment.readingBlocks(transcript.segments) }
    val listState = rememberScalePreservingLazyListState(transcriptScalePercent)
    val document = remember(blocks, continuous) {
        if (continuous && blocks.isNotEmpty()) ContinuousDocument(blocks) else null
    }
    val matches = rememberMatches(blocks, searchQuery, document?.text)
    var readingAnchor by remember(blocks) { mutableIntStateOf(-1) }
    val hit = matches?.current
    var pending by remember(matches) { mutableStateOf<TextHit?>(null) }
    val target = remember { BringIntoViewRequester() }
    val hasNotices = journalFailed || unlabelled.isNotEmpty() || failed.isNotEmpty()

    // Ручная прокрутка отключает слежение; кнопка «К воспроизведению» возвращает его.
    val manualScrollCallback = rememberUpdatedState(onManualScroll)
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) {
        if (dragging) manualScrollCallback.value?.invoke()
    }

    val activePos = playbackState?.activePosition
    val followActive = playbackState?.isFollowing == true && searchQuery == null && !videoWindow.expanded
    val finding = searchQuery != null && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val inlineSearch = finding && !searchQuery.isNullOrBlank() &&
        LocalConfiguration.current.run { screenWidthDp >= 540 && screenWidthDp > screenHeightDp }
    var viewportHeight by remember { mutableIntStateOf(0) }
    LaunchedEffect(matches, hit) {
        pending = null
        if (hit != null) {
            manualScrollCallback.value?.invoke()
            if (document != null) return@LaunchedEffect
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == hit.block }) {
                listState.scrollToItem(hit.block)
            }
            pending = hit
        }
    }
    val followNonce = playbackState?.followScrollNonce ?: 0
    LaunchedEffect(document) {
        if (document == null && readingAnchor >= 0) listState.scrollToItem(readingAnchor)
    }
    LaunchedEffect(activePos?.segmentId, followActive, followNonce, document) {
        if (document != null || !followActive || activePos == null) return@LaunchedEffect
        val targetBlockIdx = blocks.binarySearch { block ->
            when {
                block.parts.last().segmentIndex < activePos.segmentId -> -1
                block.parts.first().segmentIndex > activePos.segmentId -> 1
                else -> 0
            }
        }
        if (targetBlockIdx >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == targetBlockIdx }) {
            listState.scrollToItem(targetBlockIdx)
        }
    }

    TranscriptMedia(
        modifier = modifier.then(if (searchQuery != null && !videoWindow.expanded) Modifier.imePadding() else Modifier),
        fileName = fileName,
        state = playbackState,
        controller = playbackSession?.controller,
        window = videoWindow,
        selection = selection,
        hideControlsForIme = finding,
        sidePanel = if (inlineSearch) ({ MatchNavigation(matches) }) else null,
        transport = {
            if (playbackState != null) {
                TranscriptPlaybackBar(
                    state = playbackState,
                    onTogglePlayPause = { onTogglePlayPause?.invoke() },
                    onSeekTo = { onSeekTo?.invoke(it) },
                    onCycleSpeed = { onCycleSpeed?.invoke() },
                    onReturnToPlayback = { onReturnToPlayback?.invoke() },
                    onRelinkSource = onRelinkSource,
                    compact = videoWindow.expanded,
                )
            }
        },
    ) {
        HorizontalDivider()
        if (!inlineSearch && !searchQuery.isNullOrBlank()) MatchNavigation(matches)
        if (hasNotices) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (journalFailed) {
                    Text(
                        text = stringResource(R.string.journal_write_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (unlabelled.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.speakers_missing, unlabelled.joinToString(", ")),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 3,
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
            HorizontalDivider()
        }

        if (blocks.isEmpty()) {
            Text(
                text = stringResource(R.string.result_empty),
                style = MaterialTheme.typography.bodyMedium.scaledBy(transcriptScalePercent),
                modifier = Modifier
                    .weight(1f)
                    .padding(16.dp),
            )
        } else if (document != null) {
            ContinuousTranscript(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(TRANSCRIPT_LIST_TAG),
                document = document,
                initialBlock = { listState.firstVisibleItemIndex },
                onAnchor = { readingAnchor = it },
                scalePercent = transcriptScalePercent,
                matches = matches,
                active = activePos,
                follow = followActive,
                followNonce = followNonce,
                onManualScroll = onManualScroll,
                onTap = if (playbackState?.sourceAvailable == true) onBlockTap else null,
                expanded = videoWindow.expanded,
                onSelection = { if (!videoWindow.expanded) selection = it },
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { viewportHeight = it.height }
                    .testTag(TRANSCRIPT_LIST_TAG),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(blocks) { index, block ->
                    ReadingBlockRow(
                        hits = matches?.byBlock?.get(index).orEmpty(),
                        current = hit?.takeIf { it.block == index },
                        reveal = if (pending?.block == index && pending == hit) target else null,
                        onRevealed = { if (pending == hit) pending = null },
                        block = block,
                        blockIndex = index,
                        speakerColor = block.speaker?.let { speakerColors[it] },
                        transcriptScalePercent = transcriptScalePercent,
                        activePosition = activePos?.takeIf {
                            it.segmentId in block.parts.first().segmentIndex..block.parts.last().segmentIndex
                        },
                        follow = followActive,
                        followNonce = followNonce,
                        viewportHeight = viewportHeight,
                        selection = if (selectedBlock == index) selectedText else TextRange.Zero,
                        onSelect = { range ->
                            if (!videoWindow.expanded && (!range.collapsed || selectedBlock == index || selectedText.collapsed)) {
                                selectedBlock = index
                                selectedText = range
                                selection = block.selectedRange(range.start, range.end)
                                if (!range.collapsed) onManualScroll?.invoke()
                            }
                        },
                        onTapUtf16 = if (playbackState?.sourceAvailable == true && onBlockTap != null) {
                            { offset ->
                                selectedText = TextRange.Zero
                                selection = null
                                onBlockTap(block, offset)
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    if (showDetails) {
        ResultDetailsDialog(
            fileName = fileName,
            modelLabel = modelLabel,
            replyCount = blocks.size,
            durationSeconds = transcript.durationSeconds,
            createdAtMillis = createdAtMillis,
            completed = completed,
            failed = failed,
            onDismiss = onDismissDetails,
        )
    }

    if (showExport) {
        ModalBottomSheet(onDismissRequest = onDismissExport) {
            ExportMenu(
                hasSpeakers = remember(transcript) {
                    transcript.segments.any { !it.speaker.isNullOrBlank() && it.text.isNotBlank() }
                },
                onSelect = { format ->
                    onDismissExport()
                    onExport(format)
                },
            )
        }
    }
}

@Composable
private fun ResultDetailsDialog(
    fileName: String,
    modelLabel: String?,
    replyCount: Int,
    durationSeconds: Double,
    createdAtMillis: Long?,
    completed: Int,
    failed: List<String>,
    onDismiss: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.result_details_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (modelLabel != null) {
                    ActualModelLabel(modelLabel)
                }
                Text(
                    text = stringResource(
                        R.string.result_summary,
                        replyCount,
                        (durationSeconds / 60).toInt(),
                        durationSeconds.toInt() % 60,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (createdAtMillis != null) {
                    Text(
                        text = formatDate(createdAtMillis, locale),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (completed + failed.size > 1) {
                    Text(
                        text = stringResource(R.string.queue_done, completed, completed + failed.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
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
internal fun ReadingBlockRow(
    hits: List<TextHit> = emptyList(),
    current: TextHit? = null,
    reveal: BringIntoViewRequester? = null,
    onRevealed: () -> Unit = {},
    block: ReadingBlock,
    blockIndex: Int,
    speakerColor: Color?,
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
    activePosition: ActivePosition? = null,
    follow: Boolean,
    followNonce: Int,
    viewportHeight: Int,
    selection: TextRange,
    onSelect: (TextRange) -> Unit,
    onTapUtf16: ((Int) -> Unit)? = null,
) {
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val colors = MaterialTheme.colorScheme
    val styledText = remember(block, activePosition, colors, hits, current) {
        buildAnnotatedString {
            append(block.text)
            if (activePosition != null) {
                val activePart = block.parts.firstOrNull { it.segmentIndex == activePosition.segmentId }
                if (activePart != null) {
                    val wordIdx = activePosition.wordIndex
                    val range = if (wordIdx != null && wordIdx in activePart.words.indices) {
                        val w = activePart.words[wordIdx]
                        w.fromUtf16.coerceIn(0, block.text.length) to w.toUtf16.coerceIn(0, block.text.length)
                    } else {
                        val from = activePart.textOffsetUtf16.coerceIn(0, block.text.length)
                        val to = (activePart.textOffsetUtf16 + activePart.textLengthUtf16).coerceIn(from, block.text.length)
                        from to to
                    }
                    if (range.second > range.first) {
                        addStyle(
                            SpanStyle(background = highlightBg, color = highlightFg),
                            start = range.first,
                            end = range.second,
                        )
                    }
                }
            }
            if (hits.isNotEmpty()) {
                val normal = SpanStyle(background = colors.tertiaryContainer, color = colors.onTertiaryContainer)
                val focused = SpanStyle(background = colors.tertiary, color = colors.onTertiary)
                hits.forEach { addStyle(if (it == current) focused else normal, it.start, it.end) }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${formatTime(block.startSeconds)} — ${formatTime(block.endSeconds)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            val speaker = block.speaker
            if (!speaker.isNullOrBlank()) {
                val color = speakerColor ?: MaterialTheme.colorScheme.primary
                Surface(
                    shape = CircleShape,
                    color = color.copy(alpha = 0.14f),
                    modifier = Modifier.weight(1f, fill = false),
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
        // Короткое нажатие — переход и запуск звука; долгое нажатие — стандартное выделение текста.
        var layoutResult by remember(block) { mutableStateOf<TextLayoutResult?>(null) }
        // Реплика может занимать несколько экранов: прокручиваем до самой строки.
        if (reveal != null && current != null) {
            LaunchedEffect(reveal, current, layoutResult) {
                val layout = layoutResult ?: return@LaunchedEffect
                reveal.bringIntoView(layout.getBoundingBox(current.start))
                onRevealed()
            }
        }
        val textStyle = MaterialTheme.typography.bodyLarge.scaledBy(transcriptScalePercent)
        val textModifier = Modifier.fillMaxWidth().testTag("transcript-block-$blockIndex")
            .then(if (reveal != null) Modifier.bringIntoViewRequester(reveal) else Modifier)
        if (onTapUtf16 == null) {
            SelectionContainer {
                Text(styledText, style = textStyle, onTextLayout = { layoutResult = it }, modifier = textModifier)
            }
        } else {
            val followLine = remember { BringIntoViewRequester() }
            if (follow && activePosition != null) {
                LaunchedEffect(activePosition, followNonce, layoutResult?.size, viewportHeight) {
                    val layout = layoutResult ?: return@LaunchedEffect
                    val part = block.parts.firstOrNull { it.segmentIndex == activePosition.segmentId } ?: return@LaunchedEffect
                    val word = activePosition.wordIndex?.let { part.words.getOrNull(it) }
                    followLine.bringIntoView(layout.getBoundingBox(word?.fromUtf16 ?: part.textOffsetUtf16))
                }
            } else if (!follow && !selection.collapsed) {
                LaunchedEffect(viewportHeight, layoutResult?.size) {
                    val layout = layoutResult ?: return@LaunchedEffect
                    followLine.bringIntoView(layout.getBoundingBox(selection.min))
                }
            }
            val tap by rememberUpdatedState(onTapUtf16)
            val selecting by rememberUpdatedState(!selection.collapsed)
            BasicTextField(
                value = TextFieldValue(styledText, selection),
                onValueChange = { onSelect(it.selection) },
                readOnly = true,
                textStyle = textStyle.copy(color = colors.onSurface),
                onTextLayout = { layoutResult = it },
                modifier = textModifier.bringIntoViewRequester(followLine).pointerInput(block) {
                    // Наблюдаем ввод, не забирая события у маркеров системного выделения и прокрутки.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (selecting) return@awaitEachGesture
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.singleOrNull() ?: break
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                                change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                            if (!change.pressed) {
                                val layout = layoutResult ?: break
                                tap(layout.getOffsetForPosition(change.position))
                                break
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun TranscriptPlaybackBar(
    state: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onReturnToPlayback: () -> Unit,
    onRelinkSource: (() -> Unit)?,
    compact: Boolean = false,
) {
    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(PLAYBACK_BAR_TAG),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!state.sourceAvailable) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val reasonRes = if (state.unavailableReason == UnavailableReason.PERMISSION_REVOKED) {
                        R.string.playback_source_revoked
                    } else {
                        R.string.playback_source_unavailable
                    }
                    Text(
                        text = state.errorMessage ?: stringResource(reasonRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (onRelinkSource != null) {
                        TextButton(
                            onClick = onRelinkSource,
                            modifier = Modifier.testTag(PLAYBACK_RELINK_TAG),
                        ) {
                            Text(stringResource(R.string.playback_choose_source), maxLines = 1)
                        }
                    }
                }
            } else {
                val duration = state.durationMs.coerceAtLeast(1L)
                var dragging by remember { mutableStateOf(false) }
                var beganDetached by remember { mutableStateOf(false) }
                val showReturn = !compact && (if (dragging) beganDetached else !state.isFollowing)
                var dragValue by remember { mutableFloatStateOf(state.positionMs.toFloat()) }
                val sliderValue = if (dragging) dragValue else state.positionMs.toFloat().coerceIn(0f, duration.toFloat())

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            imageVector = if (state.isPlaying) AppIcons.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (state.isPlaying) R.string.playback_pause else R.string.playback_play,
                            ),
                        )
                    }
                    val second = sliderValue.toLong() / 1000L
                    Text(
                        text = remember(second, duration) {
                            "${formatTime(second.toDouble())} / ${formatTime(duration / 1000.0)}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.widthIn(max = if (showReturn) 66.dp else 96.dp),
                        autoSize = TextAutoSize.StepBased(7.sp, 12.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Slider(
                        value = sliderValue,
                        onValueChange = {
                            if (!dragging) beganDetached = !state.isFollowing
                            dragging = true
                            dragValue = it
                            onSeekTo(it.toLong())
                        },
                        onValueChangeFinished = { dragging = false },
                        valueRange = 0f..duration.toFloat(),
                        modifier = Modifier.weight(1f).testTag("playback-seek"),
                    )
                    val speedLabel = if (state.speed % 1f == 0f) {
                        "${state.speed.toInt()}x"
                    } else {
                        "${state.speed}x"
                    }
                    TextButton(
                        onClick = onCycleSpeed,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.widthIn(max = 60.dp).semantics { contentDescription = speedLabel },
                    ) {
                        Text(speedLabel, maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 14.sp))
                    }
                    if (showReturn) {
                        IconButton(onClick = onReturnToPlayback, modifier = Modifier.testTag(PLAYBACK_RETURN_TAG)) {
                            Icon(AppIcons.FollowPlayback, stringResource(R.string.playback_return))
                        }
                    }
                }

                if (!compact && (!state.hasWordTimestamps || state.errorMessage != null || state.videoUnsupported)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!state.hasWordTimestamps && !state.videoUnsupported && state.errorMessage == null) {
                            Text(
                                text = stringResource(R.string.playback_by_segments),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag(PLAYBACK_MODE_BADGE_TAG),
                            )
                        }
                        if (state.errorMessage != null || state.videoUnsupported) {
                            Text(
                                text = state.errorMessage ?: stringResource(R.string.video_unsupported),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.errorMessage != null) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SegmentRow(
    segment: TranscriptSegment,
    speakerColor: Color?,
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${formatTime(segment.startSeconds)} — ${formatTime(segment.endSeconds)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            val speaker = segment.speaker
            if (!speaker.isNullOrBlank()) {
                val color = speakerColor ?: MaterialTheme.colorScheme.primary
                Surface(
                    shape = CircleShape,
                    color = color.copy(alpha = 0.14f),
                    modifier = Modifier.weight(1f, fill = false),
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
                style = MaterialTheme.typography.bodyLarge.scaledBy(transcriptScalePercent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

internal fun formatTime(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
