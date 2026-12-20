package dev.dubr1k.gigaam

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.models.ModelVerifier
import dev.dubr1k.gigaam.models.AsrModelPreferences
import dev.dubr1k.gigaam.models.DiarizationPreferences
import dev.dubr1k.gigaam.models.ModelDownloader
import dev.dubr1k.gigaam.models.ModelsState
import dev.dubr1k.gigaam.models.ModelsViewModel
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.text.translate
import dev.dubr1k.gigaam.share.shareFileIntent
import dev.dubr1k.gigaam.transcription.QueuedFile
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.BackAction
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.JournalAction
import dev.dubr1k.gigaam.ui.JournalSelection
import dev.dubr1k.gigaam.ui.rememberJournalTransfer
import dev.dubr1k.gigaam.ui.backAction
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val transcriptionViewModel get() = giga.processing
    private val recordingViewModel get() = giga.recording
    private var command by mutableStateOf<String?>(null)

    private fun receiveShortcut(source: android.content.Intent) {
        if (source.getStringExtra("access") != shortcutKey()) return
        command = source.action
        source.removeExtra("access")
        modelsOpen = false
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receiveShortcut(intent)
    }

    /** Переход на модели не прячет журнал при отсутствии весов. */
    private var modelsOpen by mutableStateOf(false)
    private var pendingAsr by mutableStateOf<List<QueuedFile>?>(null)

    private fun isTranscriptionActive(): Boolean =
        giga.session.value != null || transcriptionViewModel.state.value.let {
            it is TranscriptionState.Decoding || it is TranscriptionState.Transcribing
        }

    /** Все входы в ASR проходят через одну проверку выбранной модели. */
    private fun requestTranscription(files: List<QueuedFile>) {
        if (files.isEmpty() || isTranscriptionActive()) return
        val ready = modelsViewModel.state.value as? ModelsState.Ready
        if (ready?.usable == true) {
            transcriptionViewModel.start(files)
        } else {
            pendingAsr = files
            modelsOpen = true
        }
    }

    private fun transcribeRecording(file: File) {
        requestTranscription(listOf(QueuedFile(Uri.fromFile(file), file.name, file)))
    }

    private val modelsViewModel: ModelsViewModel by viewModels {
        ModelsFactory(this, transcriptionViewModel::releaseWeights)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) receiveShortcut(intent)
        setContent {
            val appearance = remember { AppearanceStore(this) }
            var accent by remember { mutableStateOf(appearance.accent) }
            var dynamicColor by remember { mutableStateOf(appearance.dynamicColor) }
            var streaming by remember { mutableStateOf(appearance.streaming) }
            var liveRecordMode by remember { mutableStateOf(appearance.liveRecordMode) }
            var transcriptScalePercent by remember { mutableIntStateOf(appearance.transcriptScalePercent) }
            // Состояние навигации хранится в Activity: очередь может прийти
            // позднее из асинхронно сохраняемого диктофона или выбора файлов.
            val modelPreferences = remember { AsrModelPreferences(this) }
            var audioMode by remember { mutableStateOf(modelPreferences.audioMode) }
            var tinyLanguage by remember { mutableStateOf(modelPreferences.tinyLanguage) }
            val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val versionName = remember {
                runCatching {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0).versionName
                }.getOrNull().orEmpty()
            }

            GigaAmTheme(
                darkTheme = isSystemInDarkTheme(),
                dynamicColor = dynamicColor,
                accent = accent ?: dev.dubr1k.gigaam.ui.theme.AccentPalette.Default,
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val models by modelsViewModel.state.collectAsStateWithLifecycle()
                    val state by transcriptionViewModel.state.collectAsStateWithLifecycle()
                    val records by transcriptionViewModel.records.collectAsStateWithLifecycle()
                    val opened by transcriptionViewModel.opened.collectAsStateWithLifecycle()
                    val recording by recordingViewModel.state.collectAsStateWithLifecycle()
                    val recordings by recordingViewModel.recordings.collectAsStateWithLifecycle()
                    val liveSnapshot by recordingViewModel.liveSnapshot.collectAsStateWithLifecycle()
                    val recoveredWav by recordingViewModel.recoveredWav.collectAsStateWithLifecycle()
                    var showMissingLiveModelDialog by remember { mutableStateOf(false) }

                    val cancelling by transcriptionViewModel.cancelling.collectAsStateWithLifecycle()
                    if (cancelling) {
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = {}, confirmButton = {},
                            text = { androidx.compose.material3.Text(getString(R.string.bg_cancelling)) },
                        )
                    }
                    val ready by giga.ready.collectAsStateWithLifecycle()
                    val recovery by giga.recovery.collectAsStateWithLifecycle()
                    val active by giga.session.collectAsStateWithLifecycle()
                    val handoff by giga.savedAudio.collectAsStateWithLifecycle()
                    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
                    val resumed = lifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED
                    val updates = giga.updates
                    val showUpdates by updates.visible.collectAsStateWithLifecycle()
                    val updateBusy = !ready || active != null || recovery != null ||
                        recording !is RecordingState.Idle || models is ModelsState.Downloading ||
                        transcriptionViewModel.running || cancelling
                    LaunchedEffect(resumed, updateBusy) {
                        if (resumed && !updateBusy) updates.checkNow(background = true)
                    }
                    if (showUpdates) {
                        dev.dubr1k.gigaam.ui.UpdateDialog(updates, updateBusy)
                    }
                    var requestingNotice by remember { mutableStateOf(false) }
                    val notices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
                        requestingNotice = false
                        if (!allowed) android.widget.Toast.makeText(this, R.string.bg_notice, android.widget.Toast.LENGTH_LONG).show()
                    }
                    if (!ready) {
                        androidx.compose.material3.Text(getString(R.string.bg_loading))
                        return@Surface
                    }
                    LaunchedEffect(resumed) {
                        val prefs = getSharedPreferences("notices", MODE_PRIVATE)
                        if (resumed && Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked", false) &&
                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            prefs.edit().putBoolean("asked", true).apply()
                            requestingNotice = true
                            notices.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    recovery?.takeIf { active == null }?.let { queue ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = {},
                            title = { androidx.compose.material3.Text(getString(R.string.bg_interrupted)) },
                            text = { androidx.compose.material3.Text(getString(R.string.bg_restore, queue.files.size - queue.next)) },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = { giga.launchWork(queue) }) {
                                    androidx.compose.material3.Text(getString(R.string.bg_resume))
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = { giga.discardQueue() }) {
                                    androidx.compose.material3.Text(getString(R.string.bg_discard))
                                }
                            },
                        )
                    }
                    val editing by transcriptionViewModel.edit.collectAsStateWithLifecycle()
                    if (editing != null && active == null && recording is RecordingState.Idle) {
                        dev.dubr1k.gigaam.ui.TranscriptEditorRoute(
                            checkNotNull(editing), transcriptionViewModel::changeRow,
                            transcriptionViewModel::saveEdit, transcriptionViewModel::discardEdit,
                            controller = giga.playbackController,
                            resolveSource = giga.playbackSources::resolve,
                        )
                        return@Surface
                    }
                    LaunchedEffect(handoff, active, resumed) {
                        val audio = handoff
                        if (audio != null && active == null && resumed) {
                            giga.savedAudio.value = null
                            transcribeRecording(audio)
                        }
                    }
                    // Догрузка выбранных весов завершена: продолжаем ровно
                    // тот запрос, ради которого открывали экран моделей.
                    LaunchedEffect(models, pendingAsr, resumed) {
                        val files = pendingAsr
                        if (resumed && files != null && (models as? ModelsState.Ready)?.usable == true) {
                            pendingAsr = null
                            modelsOpen = false
                            transcriptionViewModel.start(files)
                        }
                    }

                    // Записи/расшифровки доступны без ASR. Модели открываются
                    // только по явной кнопке или отложенному запросу распознавания.
                    androidx.activity.compose.BackHandler(enabled = modelsOpen) {
                        pendingAsr = null
                        modelsOpen = false
                    }

                    if (modelsOpen) {
                        ModelsScreen(
                            state = models,
                            onChangeDirectory = { directory ->
                                if (!isTranscriptionActive() && recordingViewModel.state.value is RecordingState.Idle) {
                                    modelsViewModel.changeDirectory(directory)
                                }
                            },
                            onDownload = modelsViewModel::download,
                            onRetry = modelsViewModel::refresh,
                            onSelect = modelsViewModel::select,
                            onDownloadDiarization = { modelsViewModel.downloadDiarization() },
                            onDiarizationChange = {
                                transcriptionViewModel.setPreset(transcriptionViewModel.preset.value.copy(separate = null, count = null))
                                modelsViewModel.setDiarization(it)
                            },
                            audioMode = audioMode,
                            onAudioModeChange = { mode ->
                                modelPreferences.audioMode = mode
                                audioMode = mode
                            },
                            onRemoveModel = { key ->
                                if (!isTranscriptionActive() &&
                                    recordingViewModel.state.value is RecordingState.Idle
                                ) modelsViewModel.removeModel(key)
                            },
                            onRemoveDiarization = {
                                if (!isTranscriptionActive() &&
                                    recordingViewModel.state.value is RecordingState.Idle
                                ) modelsViewModel.removeDiarization()
                            },
                            allowRemoval = active == null && state !is TranscriptionState.Decoding &&
                                state !is TranscriptionState.Transcribing &&
                                recording is RecordingState.Idle,
                            onBack = {
                                pendingAsr = null
                                modelsOpen = false
                            },
                            tinyLanguage = tinyLanguage,
                            onTinyLanguageChange = { chosen ->
                                transcriptionViewModel.setPreset(transcriptionViewModel.preset.value.copy(language = null))
                                tinyLanguage = chosen
                                modelPreferences.tinyLanguage = chosen
                            },
                        )
                        return@Surface
                    }

                    // Несколько файлов сразу: пользователь отмечает их в
                    // системном выборе, дальше они идут очередью.
                    val picker = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenMultipleDocuments(),
                    ) { uris: List<Uri> ->
                        if (uris.isNotEmpty()) {
                            requestTranscription(uris.map { QueuedFile(it, displayName(it)) })
                        }
                    }

                    var appendTo by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
                    val appendPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                        val id = appendTo
                        appendTo = null
                        if (id != null && uris.isNotEmpty()) {
                            transcriptionViewModel.appendFiles(id, uris.map { QueuedFile(it, displayName(it)) })
                        }
                    }

                    // Микрофон — опасное разрешение: спрашиваем при первом нажатии,
                    // а не при запуске приложения.
                    val microphone = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            command = "record"
                        } else {
                            recordingViewModel.reportError(getString(R.string.recording_permission_denied))
                        }
                    }

                    fun record(forceOrdinary: Boolean = false) {
                        if (isTranscriptionActive()) return
                        val wantLive = liveRecordMode && !forceOrdinary
                        if (wantLive && (models as? ModelsState.Ready)?.usable != true) {
                            showMissingLiveModelDialog = true
                            return
                        }
                        if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            giga.launchWork(liveMode = wantLive)
                        } else microphone.launch(Manifest.permission.RECORD_AUDIO)
                    }

                    if (showMissingLiveModelDialog) {
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { showMissingLiveModelDialog = false },
                            title = { androidx.compose.material3.Text(getString(R.string.live_record_missing_model_title)) },
                            text = { androidx.compose.material3.Text(getString(R.string.live_record_missing_model_body)) },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    showMissingLiveModelDialog = false
                                    modelsOpen = true
                                }) {
                                    androidx.compose.material3.Text(getString(R.string.live_record_download_model))
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    showMissingLiveModelDialog = false
                                    record(forceOrdinary = true)
                                }) {
                                    androidx.compose.material3.Text(getString(R.string.live_record_without_asr))
                                }
                            },
                        )
                    }

                    recoveredWav?.takeIf { active == null && recording is RecordingState.Idle }?.let { wav ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { recordingViewModel.dismissRecoveredDraft() },
                            title = { androidx.compose.material3.Text(getString(R.string.live_recovered_title)) },
                            text = { androidx.compose.material3.Text(getString(R.string.live_recovered_body, wav.name)) },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    recordingViewModel.dismissRecoveredDraft()
                                    transcribeRecording(wav)
                                }) {
                                    androidx.compose.material3.Text(getString(R.string.live_recovered_transcribe))
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    recordingViewModel.dismissRecoveredDraft()
                                }) {
                                    androidx.compose.material3.Text(getString(R.string.live_recovered_later))
                                }
                            },
                        )
                    }
                    LaunchedEffect(command, resumed, requestingNotice) {
                        val action = command ?: return@LaunchedEffect
                        if (!resumed || requestingNotice) return@LaunchedEffect
                        command = null
                        if (active != null || recovery != null || recording !is RecordingState.Idle ||
                            transcriptionViewModel.setupRequest.value != null) return@LaunchedEffect
                        when {
                            action == "record" -> record()
                            action == "files" -> picker.launch(arrayOf("audio/*", "video/*"))
                            action.startsWith("result:") -> {
                                val id = action.substringAfter(':')
                                if (state !is TranscriptionState.Done || id != transcriptionViewModel.lastResultId) {
                                    transcriptionViewModel.openRecord(id)
                                }
                            }
                        }
                    }
                    var pendingFormat by remember { mutableStateOf<ExportFormat?>(null) }
                    val exportFile = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument("text/plain"),
                    ) { uri: Uri? ->
                        val format = pendingFormat
                        if (uri != null && format != null) transcriptionViewModel.export(uri, format)
                        pendingFormat = null
                    }

                    val preset by transcriptionViewModel.preset.collectAsStateWithLifecycle()
                    val setup by transcriptionViewModel.setupRequest.collectAsStateWithLifecycle()
                    setup?.let { request ->
                        androidx.compose.runtime.key(request.id) {
                            androidx.activity.compose.BackHandler { transcriptionViewModel.dismissSetup() }
                            dev.dubr1k.gigaam.ui.ProcessingSetup(
                                request = request,
                                models = models,
                                onDownload = { modelsViewModel.downloadDiarization(enableByDefault = false) },
                                onDismiss = transcriptionViewModel::dismissSetup,
                                onAdd = {
                                    appendTo = request.id
                                    appendPicker.launch(arrayOf("audio/*", "video/*"))
                                },
                                onRemove = { transcriptionViewModel.removeFile(request, it) },
                                defaultLanguage = preset.language ?: tinyLanguage,
                                onConfirm = { speakers, language, chosen ->
                                    transcriptionViewModel.confirmSetup(request, speakers, language, chosen)
                                },
                            )
                        }
                    }
                    if (setup != null) return@Surface
                    val playbackState by giga.playbackController.state.collectAsStateWithLifecycle()
                    var relinkNonce by remember { mutableIntStateOf(0) }
                    var pendingRelinkConfirm by remember {
                        mutableStateOf<Triple<String, Uri, dev.dubr1k.gigaam.audio.RelinkOutcome.NeedsConfirmation>?>(null)
                    }

                    val activePlaybackTarget = remember(opened, state, transcriptionViewModel.lastResultId, recording) {
                        if (recording !is RecordingState.Idle) null
                        else if (opened != null) Triple(opened!!.id, opened!!.fileName, opened!!.toTranscript())
                        else if (state is TranscriptionState.Done && transcriptionViewModel.lastResultId != null) {
                            val done = state as TranscriptionState.Done
                            Triple(transcriptionViewModel.lastResultId!!, done.fileName, done.transcript)
                        } else null
                    }

                    LaunchedEffect(activePlaybackTarget?.first, activePlaybackTarget?.third, relinkNonce) {
                        val target = activePlaybackTarget
                        if (target == null) {
                            giga.playbackController.detach()
                        } else {
                            val resolved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                giga.playbackSources.resolve(target.first)
                            }
                            giga.playbackController.attach(target.first, target.third, resolved)
                        }
                    }

                    androidx.compose.runtime.DisposableEffect(lifecycle) {
                        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                                giga.playbackController.pauseForExternalEvent()
                            }
                        }
                        lifecycle.addObserver(observer)
                        onDispose {
                            lifecycle.removeObserver(observer)
                            giga.playbackController.pauseForExternalEvent()
                        }
                    }

                    val relinkPicker = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument(),
                    ) { uri: Uri? ->
                        val target = activePlaybackTarget ?: return@rememberLauncherForActivityResult
                        if (uri == null) return@rememberLauncherForActivityResult
                        val (actualName, actualSize) = dev.dubr1k.gigaam.audio.PlaybackSourceStore.queryDocumentMeta(this@MainActivity, uri)
                        val expectedDurationMs = (target.third.durationSeconds * 1000.0).toLong().coerceAtLeast(0L)
                        when (
                            val outcome = giga.playbackSources.relink(
                                recordId = target.first,
                                uri = uri,
                                expectedDisplayName = target.second,
                                expectedDurationMs = expectedDurationMs,
                                actualDisplayName = actualName,
                                actualDurationMs = null,
                                actualSizeBytes = actualSize,
                                confirmed = false,
                            )
                        ) {
                            is dev.dubr1k.gigaam.audio.RelinkOutcome.Linked -> relinkNonce++
                            is dev.dubr1k.gigaam.audio.RelinkOutcome.NeedsConfirmation -> {
                                pendingRelinkConfirm = Triple(target.first, uri, outcome)
                            }
                            is dev.dubr1k.gigaam.audio.RelinkOutcome.Rejected -> {
                                android.widget.Toast.makeText(this@MainActivity, outcome.reason, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }

                    pendingRelinkConfirm?.let { (recId, uri, info) ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { pendingRelinkConfirm = null },
                            title = { androidx.compose.material3.Text(getString(R.string.playback_relink_confirm_title)) },
                            text = {
                                androidx.compose.material3.Text(
                                    getString(R.string.playback_relink_confirm_body, info.actualName, info.expectedName),
                                )
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    giga.playbackSources.relink(
                                        recordId = recId,
                                        uri = uri,
                                        expectedDisplayName = info.expectedName,
                                        expectedDurationMs = info.expectedDurationMs,
                                        actualDisplayName = info.actualName,
                                        actualDurationMs = info.actualDurationMs,
                                        confirmed = true,
                                    )
                                    pendingRelinkConfirm = null
                                    relinkNonce++
                                }) {
                                    androidx.compose.material3.Text(getString(R.string.playback_relink_confirm_action))
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = { pendingRelinkConfirm = null }) {
                                    androidx.compose.material3.Text(getString(R.string.action_cancel))
                                }
                            },
                        )
                    }

                    var micOpen by remember(active) { mutableStateOf(false) }
                    if (micOpen) {
                        MicSettingsRoute(
                            giga = giga,
                            modelReady = (models as? ModelsState.Ready)?.usable == true,
                            canTest = active == null && !isTranscriptionActive() && recovery == null,
                            onDismiss = { micOpen = false },
                        )
                    }
                    val transfer = rememberJournalTransfer()
                    GigaAmApp(
                        state = state,
                        records = records,
                        setupPanel = {
                            (models as? ModelsState.Ready)?.let { readyModels ->
                                dev.dubr1k.gigaam.ui.HomeSetup(
                                    readyModels, tinyLanguage, preset, transcriptionViewModel.defaultSpeakerCount(), transcriptionViewModel::setPreset, modelsViewModel::select,
                                )
                            }
                        },
                        onJournalAction = { action, selection ->
                            when (action) {
                                JournalAction.TRANSCRIBE -> if (selection is JournalSelection.Audio) {
                                    requestTranscription(selection.entries.map { row ->
                                        QueuedFile(Uri.fromFile(row.file), row.file.name, row.file)
                                    })
                                }
                                JournalAction.DELETE -> when (selection) {
                                    is JournalSelection.Audio ->
                                        recordingViewModel.deleteRecordings(selection.entries, ::reportDeleteFailures)
                                    is JournalSelection.Text ->
                                        transcriptionViewModel.deleteRecords(selection.entries.map { it.id }, ::reportDeleteFailures)
                                }
                                JournalAction.SHARE, JournalAction.SHARE_ZIP, JournalAction.SAVE_ZIP ->
                                    transfer(action, selection)
                            }
                        },
                        opened = opened,
                        onPickFile = { picker.launch(arrayOf("audio/*", "video/*")) },
                        onEdit = transcriptionViewModel::beginEdit,
                        onOpenModels = { modelsOpen = true },
                        onBack = {
                            when (val action = backAction(modelsOpen, recording, opened != null, state)) {
                                BackAction.CloseModels -> {
                                    pendingAsr = null
                                    modelsOpen = false
                                }
                                BackAction.CancelRecording ->
                                    if (recording is RecordingState.Failed) {
                                        recordingViewModel.dismissError()
                                    } else {
                                        recordingViewModel.cancel()
                                    }
                                BackAction.CloseRecord -> transcriptionViewModel.closeRecord()
                                BackAction.ResetTranscription -> transcriptionViewModel.reset()
                                BackAction.Exit -> Unit
                            }
                        },
                        recording = recording,
                        recordings = recordings,
                        onTranscribeRecording = ::transcribeRecording,
                        onShareRecording = { file ->
                            try {
                                val send = shareFileIntent(this, file, "audio/wav")
                                startActivity(android.content.Intent.createChooser(send, getString(R.string.recording_share_audio)))
                            } catch (_: android.content.ActivityNotFoundException) {
                                recordingViewModel.reportError(getString(R.string.recording_share_unavailable))
                            }
                        },
                        onMicrophone = { micOpen = true },
                        onRecord = { record() },
                        onPauseRecording = recordingViewModel::pause,
                        onStopRecording = { recordingViewModel.stop() },
                        onStopAndTranscribe = { recordingViewModel.stop { giga.savedAudio.value = it } },
                        onCancelRecording = {
                            if (recording is RecordingState.Failed) {
                                recordingViewModel.dismissError()
                            } else {
                                recordingViewModel.cancel()
                            }
                        },
                        streaming = streaming,
                        onStreamingChange = { enabled ->
                            streaming = enabled
                            appearance.streaming = enabled
                        },
                        transcriptScalePercent = transcriptScalePercent,
                        onTranscriptScaleChange = { percent ->
                            val normalized = AppearanceStore.normalizeTranscriptScalePercent(percent)
                            transcriptScalePercent = normalized
                            appearance.transcriptScalePercent = normalized
                        },
                        playbackState = if (activePlaybackTarget != null) playbackState else null,
                        onBlockTap = giga.playbackController::onBlockTap,
                        onTogglePlayPause = giga.playbackController::togglePlayPause,
                        onSeekTo = giga.playbackController::seekTo,
                        onCycleSpeed = giga.playbackController::cycleSpeed,
                        onManualScroll = giga.playbackController::onManualScroll,
                        onReturnToPlayback = giga.playbackController::returnToPlayback,
                        onRelinkSource = { relinkPicker.launch(arrayOf("audio/*", "video/*")) },
                        liveLines = liveSnapshot.confirmed.map { it.text },
                        liveDraft = liveSnapshot.draft?.text,
                        liveRecordMode = liveRecordMode,
                        onLiveRecordModeChange = { enabled ->
                            liveRecordMode = enabled
                            appearance.liveRecordMode = enabled
                        },
                        liveModelSummary = remember(models, tinyLanguage) {
                            val spec = modelPreferences.spec()
                            val base = "${spec.title} (${spec.kindLabel})"
                            if (spec.kind == dev.dubr1k.gigaam.core.models.AsrModelKind.TINY_ASR) {
                                "$base · ${tinyLanguage.code ?: "auto"}"
                            } else base
                        },
                        onOpenRecord = transcriptionViewModel::openRecord,
                        onDeleteRecord = { transcriptionViewModel.deleteRecords(listOf(it), ::reportDeleteFailures) },
                        onCloseRecord = transcriptionViewModel::closeRecord,
                        onReset = transcriptionViewModel::reset,
                        versionName = versionName,
                        onUpdates = { updates.visible.value = true },
                        accent = accent,
                        dynamicColor = dynamicColor,
                        dynamicAvailable = dynamicAvailable,
                        onAccentChange = { palette ->
                            accent = palette
                            appearance.accent = palette
                            dynamicColor = false
                        },
                        onDynamicChange = { enabled ->
                            dynamicColor = enabled
                            appearance.dynamicColor = enabled
                        },
                        onExport = { format ->
                            val current = transcriptionViewModel.currentTranscript()
                            if (current != null) {
                                val (fileName, _) = current
                                val stem = fileName.substringBeforeLast('.', fileName)
                                pendingFormat = format
                                exportFile.launch(format.fileName(stem))
                            }
                        },
                    )
                }
            }
        }
    }

    private fun reportDeleteFailures(count: Int) {
        android.widget.Toast.makeText(this, getString(R.string.journal_delete_failures, count), android.widget.Toast.LENGTH_LONG).show()
    }

    /** Имя файла для показа: провайдер может отдать своё, иначе берём последний сегмент пути. */
    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: getString(R.string.file_unnamed)
    }

    private class ModelsFactory(
        private val activity: ComponentActivity,
        private val releaseWeights: () -> Unit,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            val context = activity.applicationContext
            val storage = dev.dubr1k.gigaam.models.ModelStorage(context)
            val verifier = ModelVerifier(storage.selected())
            @Suppress("UNCHECKED_CAST")
            return ModelsViewModel(
                verifier = verifier,
                downloader = ModelDownloader(verifier),
                storage = storage,
                preferences = AsrModelPreferences(context),
                diarization = DiarizationPreferences(context),
                releaseWeights = releaseWeights,
                errorText = { error, fallback -> error.translate(context, fallback) },
            ) as T
        }
    }
}
