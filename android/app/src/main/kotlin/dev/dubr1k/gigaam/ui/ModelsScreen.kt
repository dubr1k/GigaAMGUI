package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.models.ModelsState

/**
 * Экран моделей: выбор распознающей модели и её загрузка.
 *
 * Модели отличаются не только размером: CTC не ставит пунктуацию, RNN-T v4 её
 * ставит, multilingual понимает 21 язык. Поэтому у каждой строки есть
 * пояснение, а не только название.
 */
@Composable
fun ModelsScreen(
    state: ModelsState,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDownloadDiarization: () -> Unit = {},
    onDiarizationChange: (Boolean) -> Unit = {},
    /** Возврат к файлам: null — экран показан как обязательный. */
    onBack: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.models_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        Text(
            text = stringResource(R.string.models_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (onBack != null) {
            androidx.compose.material3.TextButton(onClick = onBack) {
                Text(stringResource(R.string.action_back_to_files))
            }
        }

        when (state) {
            is ModelsState.Checking -> CircularProgressIndicator()

            is ModelsState.Ready -> {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .testTag(MODELS_LIST_TAG),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.options, key = { it.spec.key }) { option ->
                        ModelCard(option, onSelect)
                    }
                }

                DiarizationCard(
                    installed = state.diarizationInstalled,
                    enabled = state.diarizationEnabled,
                    onDownload = onDownloadDiarization,
                    onChange = onDiarizationChange,
                )

                val selected = state.selected
                if (selected.installed) {
                    Text(
                        text = stringResource(R.string.models_ready_selected, selected.spec.title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.models_needed_body, formatSize(selected.spec.files.sumOf { it.sizeBytes })),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.models_download),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            is ModelsState.Downloading -> {
                Text(
                    text = state.title,
                    style = MaterialTheme.typography.titleMedium,
                )
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(
                        R.string.models_downloading,
                        formatSize(state.downloadedBytes),
                        formatSize(state.totalBytes),
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.models_download_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is ModelsState.Failed -> {
                Text(
                    text = stringResource(R.string.state_failed),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(
                    text = stringResource(R.string.models_retry),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                }
            }
        }
    }
}

/** Диаризация: общая для всех моделей, поэтому отдельной карточкой. */
@Composable
private fun DiarizationCard(
    installed: Boolean,
    enabled: Boolean,
    onDownload: () -> Unit,
    onChange: (Boolean) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.diarization_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.diarization_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = enabled && installed,
                    onCheckedChange = onChange,
                    enabled = installed,
                )
            }
            if (!installed) {
                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.diarization_download),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelCard(option: ModelOption, onSelect: (String) -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (option.selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = option.selected) { onSelect(option.spec.key) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioButton(selected = option.selected, onClick = { onSelect(option.spec.key) })
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = option.spec.title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = option.spec.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        if (option.installed) R.string.models_installed else R.string.models_not_installed,
                        option.spec.kindLabel,
                        formatSize(option.spec.files.sumOf { it.sizeBytes }),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (option.installed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/** Метка списка моделей: по ней тест прокручивает до нужной строки. */
const val MODELS_LIST_TAG = "models-list"

/** Размер в человеческом виде: 227 МБ, 1,2 ГБ. */
fun formatSize(bytes: Long): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes >= 1024) {
        "%.1f ГБ".format(megabytes / 1024)
    } else {
        "%.0f МБ".format(megabytes)
    }
}
