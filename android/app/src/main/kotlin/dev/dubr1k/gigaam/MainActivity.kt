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
import androidx.compose.runtime.getValue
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
import dev.dubr1k.gigaam.transcription.ProductionTranscriptionViewModel
import dev.dubr1k.gigaam.audio.MicrophoneRecorder
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.recording.RecordingViewModel
import dev.dubr1k.gigaam.transcription.QueuedFile
import dev.dubr1k.gigaam.ui.BackAction
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.backAction
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val transcriptionViewModel: ProductionTranscriptionViewModel by viewModels {
        ProductionTranscriptionViewModel.factory(this)
    }

    private val modelsViewModel: ModelsViewModel by viewModels { ModelsFactory(this) }

    /** Каталог записей: приватный, чтобы диктофон не требовал разрешений на файлы. */
    private val recordingsDir: File by lazy { File(filesDir, "recordings") }

    private val recordingViewModel: RecordingViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = RecordingViewModel(
                recorder = MicrophoneRecorder(),
                onRecorded = { file, name ->
                    // Запись идёт в распознавание тем же путём, что и выбранные
                    // файлы: та же очередь, тот же журнал.
                    transcriptionViewModel.start(listOf(QueuedFile(Uri.fromFile(file), name, file)))
                },
            ) as T
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val appearance = remember { AppearanceStore(this) }
            var accent by remember { mutableStateOf(appearance.accent) }
            var dynamicColor by remember { mutableStateOf(appearance.dynamicColor) }
            var streaming by remember { mutableStateOf(appearance.streaming) }
            var modelsOpen by remember { mutableStateOf(false) }
            val modelPreferences = remember { AsrModelPreferences(this) }
            var tinyLanguage by remember { mutableStateOf(modelPreferences.tinyLanguage) }
            val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val versionName = remember {
                runCatching {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0).versionName
                }.getOrNull().orEmpty()
            }

            GigaAmTheme(darkTheme = isSystemInDarkTheme(), dynamicColor = dynamicColor, accent = accent) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val models by modelsViewModel.state.collectAsStateWithLifecycle()
                    val state by transcriptionViewModel.state.collectAsStateWithLifecycle()
                    val records by transcriptionViewModel.records.collectAsStateWithLifecycle()
                    val opened by transcriptionViewModel.opened.collectAsStateWithLifecycle()

                    val ready = models as? ModelsState.Ready
                    val noModels = ready == null || !ready.usable

                    // Экран моделей открывается и после установки: выбор модели
                    // и диаризация должны оставаться доступными.
                    // На экране моделей системный жест тоже должен возвращать:
                    // там нет основной панели, но правило то же.
                    androidx.activity.compose.BackHandler(enabled = modelsOpen && !noModels) {
                        modelsOpen = false
                    }

                    if (noModels || modelsOpen) {
                        ModelsScreen(
                            state = models,
                            onDownload = modelsViewModel::download,
                            onRetry = modelsViewModel::refresh,
                            onSelect = modelsViewModel::select,
                            onDownloadDiarization = modelsViewModel::downloadDiarization,
                            onDiarizationChange = modelsViewModel::setDiarization,
                            onBack = if (noModels) null else ({ modelsOpen = false }),
                            tinyLanguage = tinyLanguage,
                            onTinyLanguageChange = { chosen ->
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
                            transcriptionViewModel.start(uris.map { QueuedFile(it, displayName(it)) })
                        }
                    }

                    val recording by recordingViewModel.state.collectAsStateWithLifecycle()

                    // Микрофон — опасное разрешение: спрашиваем при первом нажатии,
                    // а не при запуске приложения.
                    val microphone = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            recordingViewModel.start(recordingsDir)
                        } else {
                            recordingViewModel.reportError(getString(R.string.recording_permission_denied))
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

                    GigaAmApp(
                        state = state,
                        records = records,
                        opened = opened,
                        onPickFile = { picker.launch(arrayOf("audio/*", "video/*")) },
                        onOpenModels = { modelsOpen = true },
                        onBack = {
                            when (val action = backAction(modelsOpen, recording, opened != null, state)) {
                                BackAction.CloseModels -> modelsOpen = false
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
                        onRecord = {
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                recordingViewModel.start(recordingsDir)
                            } else {
                                microphone.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onStopRecording = recordingViewModel::stop,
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
                        onOpenRecord = transcriptionViewModel::openRecord,
                        onDeleteRecord = transcriptionViewModel::deleteRecord,
                        onCloseRecord = transcriptionViewModel::closeRecord,
                        onReset = transcriptionViewModel::reset,
                        versionName = versionName,
                        accent = accent,
                        dynamicColor = dynamicColor,
                        dynamicAvailable = dynamicAvailable,
                        onAccentChange = { palette ->
                            accent = palette
                            appearance.accent = palette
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
        return uri.lastPathSegment?.substringAfterLast('/') ?: "файл"
    }

    private class ModelsFactory(private val activity: ComponentActivity) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            val directory = File(activity.applicationContext.filesDir, "models")
            val context = activity.applicationContext
            val verifier = ModelVerifier(directory)
            @Suppress("UNCHECKED_CAST")
            return ModelsViewModel(
                verifier = verifier,
                downloader = ModelDownloader(verifier),
                preferences = AsrModelPreferences(context),
                diarization = DiarizationPreferences(context),
            ) as T
        }
    }
}
