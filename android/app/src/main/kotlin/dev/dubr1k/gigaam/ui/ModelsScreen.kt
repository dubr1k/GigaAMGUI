package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.Preset
import dev.dubr1k.gigaam.core.models.AsrModelKind
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.SetupRequest
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import android.content.res.Resources
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.transcription.JobModel
import androidx.compose.foundation.selection.toggleable
import dev.dubr1k.gigaam.models.DownloadTitle
import dev.dubr1k.gigaam.models.ModelsState

/**
 * Экран моделей: выбор распознающей модели, диаризация и язык TinyASR.
 *
 * Экран собран на [Scaffold] со своей верхней панелью: без неё контент уезжал
 * под строку состояния (приложение работает edge-to-edge), и заголовок
 * накладывался на системную полосу. Возврат — стрелкой, как в Material 3;
 * текстовая кнопка «К файлам» из тела экрана убрана.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    state: ModelsState,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDownloadDiarization: () -> Unit = {},
    onDiarizationChange: (Boolean) -> Unit = {},
    audioMode: Int = -1,
    onAudioModeChange: (Int) -> Unit = {},
    /** Возврат к файлам: null — экран показан как обязательный. */
    onBack: (() -> Unit)? = null,
    tinyLanguage: TinyAsrLanguage = TinyAsrLanguage.AUTO,
    onTinyLanguageChange: (TinyAsrLanguage) -> Unit = {},
    /** Удалить веса модели: только для уже скачанных строк. */
    onRemoveModel: (String) -> Unit = {},
    /** Удалить общие модели спикеров. */
    onRemoveDiarization: () -> Unit = {},
    /** Ложь, пока идёт запись или распознавание: веса заняты движком. */
    allowRemoval: Boolean = true,
    onChangeDirectory: ((java.io.File) -> Unit)? = null,
) {

    // Диалог подтверждения один на экран: ключ модели или метка спикеров.
    var confirmRemoval by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(allowRemoval) {
        if (!allowRemoval) confirmRemoval = null
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            CenterAlignedTopAppBar(
                actions = {
                    if (onChangeDirectory != null) {
                        ModelLocation(allowRemoval && state !is ModelsState.Downloading &&
                            state !is ModelsState.Checking, onChangeDirectory)
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.models_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back_to_files),
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.models_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            // Почему кнопки «Удалить» неактивны: без объяснения серый текст
            // читается как ошибка интерфейса.
            if (!allowRemoval) {
                Text(
                    text = stringResource(R.string.models_delete_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when (state) {
                is ModelsState.Checking -> CircularProgressIndicator()

                is ModelsState.Ready -> {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag(MODELS_LIST_TAG),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.options, key = { it.spec.key }) { option ->
                            ModelCard(
                                option = option,
                                onSelect = onSelect,
                                allowRemoval = allowRemoval,
                                onRemove = { confirmRemoval = option.spec.key },
                            )
                            if (option.selected && !option.installed) {
                                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.models_download))
                                }
                            }
                            if (option.spec.kind == AsrModelKind.TINY_ASR) {
                                LanguageCard(language = tinyLanguage, onChange = onTinyLanguageChange)
                            }
                        }

                        item {
                            DiarizationCard(
                                installed = state.diarizationInstalled,
                                enabled = state.diarizationEnabled,
                                allowRemoval = allowRemoval,
                                onDownload = onDownloadDiarization,
                                onChange = onDiarizationChange,
                                onRemove = { confirmRemoval = DIARIZATION_REMOVAL },
                            )
                        }

                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    val choices = listOf(stringResource(R.string.ff_auto), "FFmpeg") +
                                        (1..dev.dubr1k.gigaam.models.AsrModelPreferences.MAX_TRACK).map {
                                            stringResource(R.string.ff_track, it)
                                        }
                                    ChoiceButton(
                                        stringResource(R.string.ff_setting, choices[audioMode + 1]),
                                        stringResource(R.string.ff_title), choices, audioMode + 1,
                                    ) { onAudioModeChange(it - 1) }
                                    Text(stringResource(R.string.ff_hint), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }

                is ModelsState.Downloading -> {
                    Text(
                        text = when (val title = state.title) {
                            is DownloadTitle.Model -> title.name
                            DownloadTitle.Speakers -> stringResource(R.string.models_diarization)
                        },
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
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    // Подтверждение удаления: имя и размер — чтобы нажатие не стирало
    // гигабайты случайно, но и не требовало второго экрана.
    val removal = confirmRemoval
    if (removal != null) {
        val speakers = removal == DIARIZATION_REMOVAL
        RemoveDialog(
            title = stringResource(
                if (speakers) R.string.diarization_delete_title else R.string.models_delete_title,
            ),
            body = if (speakers) {
                stringResource(
                    R.string.diarization_delete_body,
                    formatSize(ModelCatalog.totalSize(ModelCatalog.diarizationFiles)),
                )
            } else {
                val spec = ModelCatalog.byKey(removal)
                stringResource(
                    R.string.models_delete_body,
                    spec.title,
                    formatSize(ModelCatalog.totalSize(spec.files)),
                )
            },
            enabled = allowRemoval,
            onConfirm = {
                if (allowRemoval) {
                    confirmRemoval = null
                    if (speakers) onRemoveDiarization() else onRemoveModel(removal)
                }
            },
            onDismiss = { confirmRemoval = null },
        )
    }
}

/** Язык TinyASR: быстрый выбор базовых языков и поиск по всему каталогу. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageCard(language: TinyAsrLanguage, onChange: (TinyAsrLanguage) -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.models_tiny_language),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.models_tiny_language_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(TINY_LANGUAGE_TAG),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TinyAsrLanguage.entries.take(4).forEach { option ->
                    FilterChip(
                        selected = option == language,
                        onClick = { onChange(option) },
                        label = { Text(option.title, maxLines = 1) },
                    )
                }
            }
            val choices = languageChoices()
            val title = stringResource(R.string.models_tiny_language)
            ChoiceButton(if (language.ordinal < 4) stringResource(R.string.tiny_all_languages) else choices[language.ordinal],
                title, choices, language.ordinal) { onChange(TinyAsrLanguage.entries[it]) }
        }
    }
}

@Composable
private fun ChoiceButton(
    label: String,
    title: String,
    choices: List<String>,
    current: Int,
    onChange: (Int) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(label, textAlign = TextAlign.Center)
    }
    if (open) {
        ChoiceDialog(title, choices, current, { open = false }) {
            open = false
            onChange(it)
        }
    }
}

@Composable
private fun ModelPicker(models: ModelsState.Ready, key: String, tag: String, select: (String) -> Unit) {
    val options = models.options.filter { it.installed }
    val current = options.indexOfFirst { it.spec.key == key }
    if (options.isEmpty()) return
    val labels = options.map { JobModel(it.spec).label }
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.downloaded_models)
    androidx.compose.material3.FilledTonalButton(
        onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag(tag),
    ) { Text((labels.getOrNull(current) ?: title) + "  ▾", textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    if (open) ChoiceDialog(title, labels, current, { open = false }) {
        open = false
        if (it != current) select(options[it].spec.key)
    }
}

@Composable
private fun SpeakerSwitch(label: String, checked: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag)
        .clip(MaterialTheme.shapes.large)
        .toggleable(checked, role = androidx.compose.ui.semantics.Role.Switch,
        onValueChange = change).heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun HomeSetup(
    models: ModelsState.Ready,
    defaultLanguage: TinyAsrLanguage,
    preset: Preset,
    defaultCount: Int,
    onChange: (Preset) -> Unit,
    onSelect: (String) -> Unit = {},
) {
    val separate = preset.separate ?: models.diarizationEnabled
    val tiny = models.usable && models.selected.spec.kind == AsrModelKind.TINY_ASR
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 174.dp).animateContentSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 4.dp)) {
            ModelPicker(models, models.selectedKey, "home-model", onSelect)
            SpeakerSwitch(stringResource(R.string.diarization_enable), separate, "home-speakers") {
                onChange(preset.copy(separate = it))
            }
            androidx.compose.animation.AnimatedVisibility(visible = tiny || separate) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tiny) {
                        val lang = preset.language ?: defaultLanguage
                        HomeChoice(R.string.home_language, languageChoices(), lang.ordinal) {
                            onChange(preset.copy(language = TinyAsrLanguage.entries[it]))
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(visible = separate) {
                        HomeChoice(R.string.diarization_title, speakerChoices(), preset.count ?: defaultCount) {
                            onChange(preset.copy(count = it))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeChoice(titleId: Int, choices: List<String>, index: Int, onChoice: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(titleId)
    androidx.compose.material3.AssistChip(onClick = { open = true }, label = { Text("$title: ${choices[index]}") })
    if (open) ChoiceDialog(title, choices, index, { open = false }) {
        open = false
        onChoice(it)
    }
}

@Composable
private fun languageChoices(): List<String> {
    val auto = stringResource(R.string.speakers_auto)
    val english = LocalConfiguration.current.locales[0].language == "en"
    return TinyAsrLanguage.entries.map {
        when {
            it == TinyAsrLanguage.AUTO -> auto
            it.ordinal < 4 -> it.title
            else -> (if (english) it.english else it.title) + " · " + it.code
        }
    }
}

@Composable
private fun speakerChoices() = listOf(stringResource(R.string.speakers_auto)) +
    (1..dev.dubr1k.gigaam.models.DiarizationPreferences.MAX_SPEAKERS).map { it.toString() }

@Composable
internal fun ProcessingSetup(
    request: SetupRequest,
    models: ModelsState,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
    defaultLanguage: TinyAsrLanguage = TinyAsrLanguage.AUTO,
    onAdd: () -> Unit = {},
    onRemove: (Int) -> Unit = {},
    onConfirm: (Int?, TinyAsrLanguage?, JobModel) -> Unit,
) {
    var separate by rememberSaveable { mutableStateOf(request.selected != null) }
    var count by rememberSaveable { mutableStateOf(request.initialCount) }
    var language by rememberSaveable { mutableStateOf(request.language ?: defaultLanguage) }
    var key by rememberSaveable { mutableStateOf(request.model.spec.key) }
    val ready = models as? ModelsState.Ready
    val chosen = ready?.options?.firstOrNull { it.installed && it.spec.key == key }?.spec
    val tiny = chosen?.kind == AsrModelKind.TINY_ASR
    val available = (models as? ModelsState.Ready)?.diarizationInstalled == true
    val downloading = models is ModelsState.Downloading || models is ModelsState.Checking
    val speakerLabel = stringResource(R.string.setup_separate)
    Scaffold(bottomBar = {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_cancel)) }
            Button(enabled = request.files.isNotEmpty() && chosen != null && !downloading && (!separate || available), modifier = Modifier.weight(1f), onClick = {
                chosen?.let { onConfirm(count.takeIf { separate }, language.takeIf { tiny }, JobModel(it)) }
            }) { Text(stringResource(R.string.setup_start)) }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("setup-page"), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineSmall)
                if (ready != null) ModelPicker(ready, key, "setup-model") { key = it }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (tiny) {
                            val choices = languageChoices()
                            val title = stringResource(R.string.models_tiny_language)
                            ChoiceButton("$title: ${choices[language.ordinal]}", title, choices, language.ordinal) {
                                language = TinyAsrLanguage.entries[it]
                            }
                        }
                        SpeakerSwitch(speakerLabel, separate, "setup-speakers") { separate = it }
                        androidx.compose.animation.AnimatedVisibility(visible = separate) {
                            val choices = speakerChoices()
                            val title = stringResource(R.string.speakers_title)
                            ChoiceButton("$title: ${choices[count]}", title, choices, count) { count = it }
                        }
                        if (!available && (separate || downloading)) {
                            when (models) {
                                is ModelsState.Downloading -> LinearProgressIndicator(progress = { models.progress }, modifier = Modifier.fillMaxWidth())
                                ModelsState.Checking -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                else -> {
                                    Text((models as? ModelsState.Ready)?.speakerDownloadError
                                        ?: (models as? ModelsState.Failed)?.message
                                        ?: stringResource(R.string.diarization_requires_download))
                                    TextButton(onClick = onDownload) { Text(stringResource(R.string.diarization_download)) }
                                }
                            }
                        }
                    }
                }
            }
            item {
                androidx.compose.material3.OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().testTag("queue-add")) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(stringResource(R.string.queue_add), modifier = Modifier.padding(start = 8.dp))
                }
                Text(
                    when (request.files.size) {
                        0 -> stringResource(R.string.queue_empty)
                        1 -> stringResource(R.string.queue_single)
                        else -> stringResource(R.string.speakers_queue, request.files.size)
                    },
                    modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall,
                )
            }
            items(request.files.size) { index ->
                val file = request.files[index]
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (request.files.size > 1) Text("${index + 1}.", color = MaterialTheme.colorScheme.primary)
                    Text(file.name, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                    IconButton(onClick = { onRemove(index) }, modifier = Modifier.testTag("queue-remove-$index")) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.queue_remove, index + 1, file.name))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    choices: List<String>,
    current: Int,
    onDismiss: () -> Unit,
    onChange: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            val languages = choices.size == TinyAsrLanguage.entries.size
            val search = androidx.compose.foundation.text.input.rememberTextFieldState()
            val query = search.text.toString()
            val matches = choices.indices.filter { index ->
                if (!languages || query.isBlank()) true else {
                    val lang = TinyAsrLanguage.entries[index]
                    listOf(lang.russian, lang.native, lang.english, lang.code ?: "auto", lang.decoder.orEmpty())
                        .any { it.contains(query.trim(), ignoreCase = true) }
                }
            }.sortedBy { index ->
                when {
                    !languages -> index
                    TinyAsrLanguage.entries[index].code.equals(query.trim(), true) -> -1
                    index == 0 -> 0
                    index == current -> 1
                    else -> 2
                }
            }
            Column(if (languages) Modifier.fillMaxWidth().heightIn(min = 340.dp, max = 420.dp) else Modifier) {
                if (languages) {
                    androidx.compose.material3.OutlinedTextField(
                        state = search, lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                        label = { Text(stringResource(R.string.tiny_language_search)) },
                        modifier = Modifier.fillMaxWidth().testTag("language-search"),
                    )
                    Text(stringResource(R.string.models_tiny_language_hint), style = MaterialTheme.typography.bodySmall)
                    if (matches.isEmpty()) Text(stringResource(R.string.tiny_empty))
                }
                val listModifier = if (languages) Modifier.weight(1f).fillMaxWidth() else Modifier
                LazyColumn(listModifier.selectableGroup().testTag("choice-list")) {
                    items(matches.size, key = { matches[it] }) { position ->
                        val index = matches[position]
                        Row(
                            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).selectable(
                                selected = index == current,
                                role = androidx.compose.ui.semantics.Role.RadioButton,
                                onClick = { onChange(index) },
                            ).padding(horizontal = 8.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = index == current, onClick = null)
                            Column {
                                Text(choices[index])
                                if (languages && index > 3) {
                                    val lang = TinyAsrLanguage.entries[index]
                                    Text("${lang.native} · ${lang.mb} MB", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Диаризация: общая для всех моделей, поэтому отдельной карточкой. */
@Composable
private fun DiarizationCard(
    installed: Boolean,
    enabled: Boolean,
    allowRemoval: Boolean,
    onDownload: () -> Unit,
    onChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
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
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Модели спикеров общие для всех распознающих моделей: удаление
            // выключает разделение, но не трогает расшифровки.
            if (installed) {
                RemovalButton(
                    tag = DIARIZATION_DELETE_TAG,
                    label = stringResource(R.string.models_delete_action_row, stringResource(R.string.diarization_title)),
                    enabled = allowRemoval,
                    onClick = onRemove,
                )
            }
        }
    }
}

@Composable
private fun ModelCard(
    option: ModelOption,
    onSelect: (String) -> Unit,
    allowRemoval: Boolean,
    onRemove: () -> Unit,
) {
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
            .clip(CardDefaults.shape)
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.spec.title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = when (option.spec.key) {
                        "v3_ctc", "v3_e2e_rnnt" -> stringResource(R.string.model_russian)
                        "v4_ctc", "v4_rnnt" -> stringResource(R.string.model_bilingual)
                        "multilingual_ctc" -> stringResource(R.string.model_multi)
                        "multilingual_v2_rnnt" -> stringResource(R.string.model_multi_v2)
                        else -> option.spec.note
                    },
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

            // Удаление есть только у скачанной модели: у отсутствующей
            // нет файлов, а «скачать» остаётся кнопкой загрузки.
            if (option.installed) {
                RemovalButton(
                    tag = modelDeleteTag(option.spec.key),
                    label = stringResource(R.string.models_delete_action_row, option.spec.title),
                    enabled = allowRemoval,
                    onClick = onRemove,
                )
            }
        }
    }
}

/** Метка списка моделей: по ней тест прокручивает до нужной строки. */
const val MODELS_LIST_TAG = "models-list"

/** Метка ряда с выбором языка TinyASR. */
const val TINY_LANGUAGE_TAG = "tiny-language"

/** Размер для интерфейса: единицы берутся из ресурсов языка устройства. */
@Composable
fun formatSize(bytes: Long): String = formatSize(bytes, LocalContext.current.resources)

/** Размер в человеческом виде: 227 МБ, 1,2 ГБ. Единицы — из ресурсов языка устройства. */
fun formatSize(bytes: Long, resources: Resources): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes >= 1024) {
        resources.getString(R.string.size_gigabytes, "%.1f".format(megabytes / 1024))
    } else {
        resources.getString(R.string.size_megabytes, "%.0f".format(megabytes))
    }
}

/** Одна кнопка удаления: текст, метка строки и общий для карточек вид. */
@Composable
private fun RemovalButton(tag: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier
            .testTag(tag)
            .semantics { contentDescription = label },
    ) {
        Text(text = stringResource(R.string.action_delete), maxLines = 1)
    }
}

/** Подтверждение удаления: необратимо, поэтому с явным именем и отменой. */
@Composable
private fun RemoveDialog(
    title: String,
    body: String,
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(DELETE_DIALOG_TAG),
        title = { Text(text = title) },
        text = { Text(text = body) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = enabled,
                modifier = Modifier.testTag(DELETE_CONFIRM_TAG),
            ) {
                Text(text = stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(DELETE_CANCEL_TAG)) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

/** Метка кнопки удаления у модели: своя на каждую строку списка. */
fun modelDeleteTag(key: String): String = "model-delete-$key"

/** Метка кнопки удаления общих моделей спикеров. */
const val DIARIZATION_DELETE_TAG = "diarization-delete"

/** Метка диалога подтверждения удаления и его кнопок. */
const val DELETE_DIALOG_TAG = "model-delete-dialog"
const val DELETE_CONFIRM_TAG = "model-delete-confirm"
const val DELETE_CANCEL_TAG = "model-delete-cancel"

/** Подтверждение относится к спикерам, а не к строке модели. */
private const val DIARIZATION_REMOVAL = "diarization"
