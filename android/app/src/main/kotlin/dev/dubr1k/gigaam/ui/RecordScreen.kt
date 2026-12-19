package dev.dubr1k.gigaam.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.ui.theme.AppearanceStore

/** Метка индикатора громкости: по ней тест проверяет, что уровень живой. */
const val RECORD_LEVEL_TAG = "record-level"

/** Метка области живого текста на экране записи. */
const val RECORD_LIVE_TEXT_TAG = "record-live-text"

/** Метка переключателя Live-распознавания во время записи. */
const val RECORD_LIVE_TOGGLE_TAG = "record-live-toggle"

/**
 * Переключатель «Расшифровывать во время записи» с показом выбранной модели и языка.
 * По умолчанию выключен (обычный диктофон); не переопределяет `AppearanceStore.streaming`.
 */
@Composable
fun LiveRecordModeControl(
    enabled: Boolean,
    modelSummary: String,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.live_record_toggle),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (enabled && modelSummary.isNotBlank()) {
                Text(
                    text = stringResource(R.string.live_record_model_summary, modelSummary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.testTag(RECORD_LIVE_TOGGLE_TAG),
        )
    }
}

/**
 * Экран диктофона: таймер, уровень, опциональная область живого текста,
 * сохранение с расшифровкой или без неё и отмена.
 *
 * Уровень — не украшение: по нему видно, что микрофон действительно пишет, а
 * не молчит из-за занятого устройства.
 *
 * Когда живого текста нет, содержимое стоит по центру экрана и прокручивается
 * на маленьком экране или крупном шрифте. Когда есть живой текст, основная
 * часть экрана отдаётся списку реплик с выбранным кеглем стенограммы.
 */
@Composable
fun RecordScreen(
    state: RecordingState,
    onStop: () -> Unit,
    onStopAndTranscribe: () -> Unit,
    onCancel: () -> Unit,
    onPauseRecording: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
    liveLines: List<String> = emptyList(),
    liveDraft: String? = null,
    onTranscriptScaleChange: ((Int) -> Unit)? = null,
) {
    var scaleSheetOpen by remember { mutableStateOf(false) }

    if (state is RecordingState.Recording && (state.liveMode || liveLines.isNotEmpty() || !liveDraft.isNullOrBlank())) {
        LiveRecordingContent(
            state = state,
            liveLines = liveLines,
            liveDraft = liveDraft,
            transcriptScalePercent = transcriptScalePercent,
            onOpenScale = onTranscriptScaleChange?.let { { scaleSheetOpen = true } },
            onStop = onStop,
            onStopAndTranscribe = onStopAndTranscribe,
            onCancel = onCancel,
            onPauseRecording = onPauseRecording,
            modifier = modifier,
        )
    } else {
        BoxWithConstraints(modifier) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                when (state) {
                    is RecordingState.Recording -> RecordingContent(
                        state = state,
                        onStop = onStop,
                        onStopAndTranscribe = onStopAndTranscribe,
                        onCancel = onCancel,
                        onPauseRecording = onPauseRecording,
                        transcriptScalePercent = transcriptScalePercent,
                        onOpenScale = onTranscriptScaleChange?.let { { scaleSheetOpen = true } },
                    )

                    RecordingState.Stopping -> {
                        CircularProgressIndicator(modifier = Modifier.size(48.dp))
                        Text(
                            text = stringResource(R.string.recording_stop_status),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }

                    is RecordingState.Failed -> {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = stringResource(R.string.recording_failed),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { heading() },
                        )
                        Text(
                            text = state.message ?: stringResource(state.fallback),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.action_back),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    RecordingState.Idle -> Unit
                }
            }
        }
    }

    if (scaleSheetOpen && onTranscriptScaleChange != null) {
        TranscriptScaleSheet(
            scalePercent = transcriptScalePercent,
            onScaleChange = onTranscriptScaleChange,
            onDismiss = { scaleSheetOpen = false },
        )
    }
}

@Composable
private fun LiveRecordingContent(
    state: RecordingState.Recording,
    liveLines: List<String>,
    liveDraft: String?,
    transcriptScalePercent: Int,
    onOpenScale: (() -> Unit)?,
    onStop: () -> Unit,
    onStopAndTranscribe: () -> Unit,
    onCancel: () -> Unit,
    onPauseRecording: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberScalePreservingLazyListState(transcriptScalePercent)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecordingStatusBadge(paused = state.paused, modifier = Modifier.weight(1f))
            Text(
                text = formatRecordingTime(state.seconds),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            if (onOpenScale != null) {
                TranscriptScaleButton(
                    scalePercent = transcriptScalePercent,
                    onClick = onOpenScale,
                )
            }
        }
        LevelMeter(state.level)
        if (state.liveLagMs > 1_000L) {
            Text(
                text = stringResource(R.string.live_record_lag, state.liveLagMs / 1000.0),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (!state.liveWarning.isNullOrBlank()) {
            Text(
                text = state.liveWarning,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(RECORD_LIVE_TEXT_TAG),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (liveLines.isEmpty() && liveDraft.isNullOrBlank()) {
                    item(key = "live-waiting") {
                        Text(
                            text = stringResource(R.string.live_record_waiting),
                            style = MaterialTheme.typography.bodyMedium.scaledBy(transcriptScalePercent),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                itemsIndexed(liveLines) { _, line ->
                    SelectionContainer {
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodyLarge.scaledBy(transcriptScalePercent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (!liveDraft.isNullOrBlank()) {
                    item(key = "live-draft") {
                        val draftLabel = stringResource(R.string.recording_live_draft)
                        SelectionContainer {
                            Text(
                                text = liveDraft,
                                style = MaterialTheme.typography.bodyLarge.scaledBy(transcriptScalePercent),
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { stateDescription = draftLabel },
                            )
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onPauseRecording(!state.paused) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(if (state.paused) AppIcons.Resume else AppIcons.Pause, contentDescription = null)
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    text = stringResource(if (state.paused) R.string.bg_resume else R.string.bg_pause),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onStop,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(AppIcons.Stop, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    text = stringResource(R.string.recording_stop_only),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onStopAndTranscribe,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.action_stop_record),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onCancel) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RecordingStatusBadge(paused: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (paused) {
            Icon(AppIcons.Pause, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        } else {
            // Мигающая точка — привычный знак «идёт запись».
            val pulse by rememberInfiniteTransition(label = "rec-dot").animateFloat(
                initialValue = 1f,
                targetValue = 0.25f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 800), RepeatMode.Reverse),
                label = "rec-dot-alpha",
            )
            Box(
                Modifier
                    .size(10.dp)
                    .alpha(pulse)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error),
            )
        }
        Text(
            text = stringResource(if (paused) R.string.bg_paused else R.string.recording_live),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
private fun RecordingContent(
    state: RecordingState.Recording,
    onStop: () -> Unit,
    onStopAndTranscribe: () -> Unit,
    onCancel: () -> Unit,
    onPauseRecording: (Boolean) -> Unit,
    transcriptScalePercent: Int,
    onOpenScale: (() -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RecordingStatusBadge(paused = state.paused)
        if (onOpenScale != null) {
            TranscriptScaleButton(
                scalePercent = transcriptScalePercent,
                onClick = onOpenScale,
            )
        }
    }
    Text(
        text = formatRecordingTime(state.seconds),
        // Цифры одинаковой ширины: таймер не «дрожит», когда меняются секунды.
        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = state.fileName,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.MiddleEllipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    LevelMeter(state.level)
    Button(
        onClick = { onPauseRecording(!state.paused) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Icon(if (state.paused) AppIcons.Resume else AppIcons.Pause, contentDescription = null)
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(if (state.paused) R.string.bg_resume else R.string.bg_pause))
    }
    OutlinedButton(
        onClick = onStop,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
    ) {
        Icon(AppIcons.Stop, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.recording_stop_only))
    }
    OutlinedButton(onClick = onStopAndTranscribe, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.action_stop_record),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.action_cancel),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Text(
        text = stringResource(R.string.recording_outcomes_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Уровень сигнала: толстая скруглённая полоса с плавным ходом. Для TalkBack
 * это индикатор от 0 до 1, как и прежний LinearProgressIndicator.
 */
@Composable
private fun LevelMeter(level: Float) {
    val shown by animateFloatAsState(
        targetValue = level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120),
        label = "record-level",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(level.coerceIn(0f, 1f), 0f..1f) }
            .testTag(RECORD_LEVEL_TAG),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(shown)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/** Время записи: «0:07», «12:41» — как на обычном диктофоне. */
fun formatRecordingTime(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
