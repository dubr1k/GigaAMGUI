package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.PlaybackSourceStore
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.text.LocalizedError
import dev.dubr1k.gigaam.text.translate
import java.io.File

/** ViewModel приложения: движок и журнал общие для экрана и службы. */
class ProductionTranscriptionViewModel(
    private val engine: TranscriptionEngine,
    jobModel: () -> JobModel,
    diarization: dev.dubr1k.gigaam.models.DiarizationPreferences,
    history: HistoryStore,
    writeText: suspend (Uri, String) -> Unit,
    streaming: () -> Boolean,
    errorText: (Throwable, Int) -> String,
    playbackSources: PlaybackSourceStore? = null,
) : TranscriptionViewModel(
    decode = { file -> kotlinx.coroutines.runInterruptible { engine.decode(file) } },
    decodeWithTrack = { file -> kotlinx.coroutines.runInterruptible { engine.decodeWithTrack(file) } },
    playbackSources = playbackSources,
    jobModel = jobModel,
    transcribe = engine::transcribe,
    speakerDefault = { if (diarization.enabled) diarization.speakerCount else null },
    rememberCount = { diarization.speakerCount = it },
    assignSpeakers = engine::assignSpeakers,
    history = history,
    writeText = writeText,
    streaming = streaming,
    errorText = errorText,
) {

    /** Вызывается на IO перед удалением весов, чтобы освободить нативные сессии и файлы. */
    fun releaseWeights() = engine.reset()

    /** Переиспользуемый Live-распознаватель на текущей выбранной модели (без повторного чтения WAV). */
    fun liveWindowRecognizer(): dev.dubr1k.gigaam.recording.LiveWindowRecognizer {
        val model = currentJobModel()
        return dev.dubr1k.gigaam.recording.LiveWindowRecognizer { samples, _ ->
            engine.recognizeLiveWindow(model, samples)
        }
    }

    private val currentJobModel: () -> JobModel = jobModel

    override fun onCleared() {
        engine.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            playbackSources: PlaybackSourceStore? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val application = context.applicationContext
                val history = HistoryStore(File(application.filesDir, "history"))
                val writeText: suspend (Uri, String) -> Unit = { uri, text ->
                    application.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                        stream.write(text.toByteArray(Charsets.UTF_8))
                    } ?: throw LocalizedError(R.string.error_open_for_write)
                }
                val preferences = dev.dubr1k.gigaam.models.AsrModelPreferences(application)
                val appearance = dev.dubr1k.gigaam.ui.theme.AppearanceStore(application)
                val diarization = dev.dubr1k.gigaam.models.DiarizationPreferences(application)
                val storage = dev.dubr1k.gigaam.models.ModelStorage(application)

                @Suppress("UNCHECKED_CAST")
                return ProductionTranscriptionViewModel(
                    engine = TranscriptionEngine(
                        context = application,
                        root = storage.selected(),
                        currentRoot = storage::selected,
                        diarizationPaths = {
                            val modelsRoot = storage.selected()
                            val segmentation = File(modelsRoot, dev.dubr1k.gigaam.core.models.ModelCatalog.diarizationSegmentation.name)
                            val embedding = File(modelsRoot, dev.dubr1k.gigaam.core.models.ModelCatalog.diarizationEmbedding.name)
                            if (segmentation.isFile && embedding.isFile) {
                                segmentation.absolutePath to embedding.absolutePath
                            } else {
                                null
                            }
                        },
                    ),
                    diarization = diarization,
                    jobModel = {
                        val spec = preferences.spec()
                        val language = if (spec.kind == dev.dubr1k.gigaam.core.models.AsrModelKind.TINY_ASR) {
                            preferences.tinyLanguage.code
                        } else null
                        JobModel(spec, language)
                    },
                    history = history,
                    writeText = writeText,
                    streaming = { appearance.streaming },
                    errorText = { error, fallback -> error.translate(application, fallback) },
                    playbackSources = playbackSources ?: PlaybackSourceStore(application),
                ) as T
            }
        }
    }
}
