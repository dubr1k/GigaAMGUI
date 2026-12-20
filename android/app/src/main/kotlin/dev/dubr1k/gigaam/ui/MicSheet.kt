package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.media.MicReading
import dev.dubr1k.gigaam.core.media.MicSettings
import dev.dubr1k.gigaam.core.media.MicSource
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MicSheet(
    settings: MicSettings,
    onChange: (MicSettings) -> Unit,
    onDismiss: () -> Unit,
    rawSupported: Boolean = false,
    recording: Boolean = false,
    paused: Boolean = false,
    testing: Boolean = false,
    reading: MicReading? = null,
    preview: String? = null,
    error: String? = null,
    modelReady: Boolean = false,
    onTest: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.mic_title), style = MaterialTheme.typography.titleLarge)
            if (onTest != null) {
                Button(onTest, Modifier.fillMaxWidth()) {
                    Text(stringResource(if (testing) R.string.mic_stop else R.string.mic_test))
                }
                Text(stringResource(R.string.mic_instructions), style = MaterialTheme.typography.bodyMedium)
                if (!modelReady) Text(stringResource(R.string.mic_no_model))
            }
            if (paused) Text(stringResource(R.string.bg_paused))
            else if (reading != null) MicMeter(reading)
            if (testing && modelReady) {
                Text(if (preview.isNullOrBlank()) stringResource(R.string.live_record_waiting)
                    else stringResource(R.string.mic_preview, preview), maxLines = 4)
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Text(stringResource(R.string.mic_hint), style = MaterialTheme.typography.bodyMedium)
            MicSwitch(stringResource(R.string.mic_gain_auto), settings.autoGain) {
                onChange(settings.copy(autoGain = it))
            }
            if (!settings.autoGain || reading != null) {
                val db = if (settings.autoGain) reading?.gainDb ?: 0 else settings.gainDb
                val label = stringResource(R.string.mic_gain, db)
                Text(label)
                if (!settings.autoGain) Slider(
                    value = db.toFloat(), valueRange = 0f..24f, steps = 23,
                    onValueChange = { onChange(settings.copy(gainDb = it.roundToInt())) },
                    modifier = Modifier.semantics { contentDescription = label },
                )
            }
            MicSwitch(stringResource(R.string.mic_threshold_auto), settings.autoThreshold) {
                onChange(settings.copy(autoThreshold = it))
            }
            if (!settings.autoThreshold) {
                val label = stringResource(R.string.mic_threshold, settings.thresholdDb)
                Text(label)
                Slider(
                    value = settings.thresholdDb.toFloat(), valueRange = -72f..-18f, steps = 53,
                    onValueChange = { onChange(settings.copy(thresholdDb = it.roundToInt())) },
                    modifier = Modifier.semantics { contentDescription = label },
                )
                Text(stringResource(R.string.mic_sensitivity), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Text(stringResource(R.string.mic_source), style = MaterialTheme.typography.titleMedium)
            if (recording) Text(stringResource(R.string.mic_next))
            Column(Modifier.selectableGroup()) {
                MicSource.entries.filter { it != MicSource.RAW || rawSupported }.forEach { source ->
                    val selected = settings.source == source
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                            .selectable(selected, enabled = !recording && !testing, role = Role.RadioButton) {
                                onChange(settings.copy(source = source))
                            }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected, onClick = null, enabled = !recording && !testing)
                        Text(stringResource(when (source) {
                            MicSource.AUTO -> R.string.mic_auto
                            MicSource.MIC -> R.string.mic_mic
                            MicSource.RECOGNITION -> R.string.mic_recognition
                            MicSource.RAW -> R.string.mic_raw
                        }))
                    }
                }
            }
            TextButton(onClick = { onChange(MicSettings()) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mic_reset))
            }
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}

@Composable
private fun MicSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun MicMeter(reading: MicReading) {
    Text(stringResource(R.string.mic_reading, reading.inputDb, reading.noiseDb))
    LinearProgressIndicator(progress = { ((reading.inputDb + 80) / 80f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    Text(stringResource(R.string.mic_output, reading.levelDb, reading.thresholdDb))
    Text(stringResource(if (reading.speech) R.string.mic_triggered else R.string.mic_waiting),
        color = MaterialTheme.colorScheme.primary)
    Text(stringResource(when {
        reading.limited -> R.string.mic_limited
        reading.inputDb <= -90 -> R.string.mic_silent
        reading.noiseDb >= -38 -> R.string.mic_noise
        reading.speech -> R.string.mic_speech
        else -> R.string.mic_quiet
    }), style = MaterialTheme.typography.bodySmall)
}