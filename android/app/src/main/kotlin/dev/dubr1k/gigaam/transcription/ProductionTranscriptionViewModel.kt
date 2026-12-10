package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.core.history.HistoryStore
import java.io.File

/** ViewModel приложения: движок и журнал создаются один раз и живут с экраном. */
class ProductionTranscriptionViewModel(
    private val engine: TranscriptionEngine,
    history: HistoryStore,
    writeText: suspend (Uri, String) -> Unit,
    streaming: () -> Boolean,
) : TranscriptionViewModel(
    decode = engine::decode,
    transcribe = engine::transcribe,
    history = history,
    writeText = writeText,
    streaming = streaming,
) {

    override fun onCleared() {
        engine.close()
        super.onCleared()
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val application = context.applicationContext
                val history = HistoryStore(File(application.filesDir, "history"))
                val writeText: suspend (Uri, String) -> Unit = { uri, text ->
                    application.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                        stream.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
                val preferences = dev.dubr1k.gigaam.models.AsrModelPreferences(application)
                val diarization = dev.dubr1k.gigaam.models.DiarizationPreferences(application)
                val modelsRoot = File(application.filesDir, "models")
                val segmentation = File(modelsRoot, dev.dubr1k.gigaam.core.models.ModelCatalog.diarizationSegmentation.name)
                val embedding = File(modelsRoot, dev.dubr1k.gigaam.core.models.ModelCatalog.diarizationEmbedding.name)

                @Suppress("UNCHECKED_CAST")
                return ProductionTranscriptionViewModel(
                    engine = TranscriptionEngine(
                        context = application,
                        root = modelsRoot,
                        specProvider = preferences::spec,
                        diarizationEnabled = { diarization.enabled },
                        tinyLanguage = { preferences.tinyLanguage.code },
                        diarizationPaths = {
                            if (segmentation.isFile && embedding.isFile) {
                                segmentation.absolutePath to embedding.absolutePath
                            } else {
                                null
                            }
                        },
                    ),
                    history = history,
                    writeText = writeText,
                    streaming = { dev.dubr1k.gigaam.ui.theme.AppearanceStore(application).streaming },
                ) as T
            }
        }
    }
}
