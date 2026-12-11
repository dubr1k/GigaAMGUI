package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.recording.RecordingState

/** Метка индикатора громкости: по ней тест проверяет, что уровень живой. */
const val RECORD_LEVEL_TAG = "record-level"

/**
 * Экран диктофона: таймер, уровень, сохранение с расшифровкой или без неё и отмена.
 *
 * Уровень — не украшение: по нему видно, что микрофон действительно пишет, а
 * не молчит из-за занятого устройства.
 */
@Composable
fun RecordScreen(
    state: RecordingState,
    onStop: () -> Unit,
    onStopAndTranscribe: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.recording_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )

        when (state) {
            is RecordingState.Recording -> {
                Text(
                    text = formatRecordingTime(state.seconds),
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = state.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                LinearProgressIndicator(
                    progress = { state.level.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(RECORD_LEVEL_TAG),
                )
                Text(
                    text = stringResource(R.string.recording_outcomes_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.recording_stop_only))
                }
                androidx.compose.material3.OutlinedButton(onClick = onStopAndTranscribe, modifier = Modifier.fillMaxWidth()) {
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
            }

            RecordingState.Stopping -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator()
                }
                Text(
                    text = stringResource(R.string.recording_stop_status),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }

            is RecordingState.Failed -> {
                Text(
                    text = stringResource(R.string.recording_failed),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = state.message ?: stringResource(state.fallback),
                    style = MaterialTheme.typography.bodyMedium,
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

/** Время записи: «0:07», «12:41» — как на обычном диктофоне. */
fun formatRecordingTime(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
