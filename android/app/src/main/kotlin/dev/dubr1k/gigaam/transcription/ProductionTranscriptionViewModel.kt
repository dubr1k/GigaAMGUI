package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.models.ModelStore
import java.io.File

/** ViewModel приложения: движок и журнал создаются один раз и живут с экраном. */
class ProductionTranscriptionViewModel(
    private val engine: TranscriptionEngine,
    history: HistoryStore,
    writeText: suspend (Uri, String) -> Unit,
) : TranscriptionViewModel(
    decode = engine::decode,
    transcribe = engine::transcribe,
    history = history,
    writeText = writeText,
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
                @Suppress("UNCHECKED_CAST")
                return ProductionTranscriptionViewModel(
                    engine = TranscriptionEngine(application, ModelStore(File(application.filesDir, "models"))),
                    history = history,
                    writeText = writeText,
                ) as T
            }
        }
    }
}
