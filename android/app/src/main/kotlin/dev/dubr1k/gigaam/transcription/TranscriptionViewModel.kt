package dev.dubr1k.gigaam.transcription

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.core.history.toHistoryRecord
import dev.dubr1k.gigaam.core.media.AudioClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Состояние приложения: журнал прошлых расшифровок, текущая задача и открытая
 * запись.
 *
 * Декодирование, распознавание, журнал и запись файла передаются снаружи,
 * поэтому поведение проверяется на хосте без телефона, MediaCodec и весов.
 */
open class TranscriptionViewModel(
    private val decode: suspend (Uri) -> AudioClip,
    private val transcribe: suspend (AudioClip, (Double) -> Unit) -> Transcript,
    private val history: HistoryStore? = null,
    private val writeText: suspend (Uri, String) -> Unit = { _, _ -> },
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    private val _state = MutableStateFlow<TranscriptionState>(TranscriptionState.Empty)
    val state: StateFlow<TranscriptionState> = _state.asStateFlow()

    private val _records = MutableStateFlow<List<HistoryRecord>>(emptyList())
    val records: StateFlow<List<HistoryRecord>> = _records.asStateFlow()

    private val _opened = MutableStateFlow<HistoryRecord?>(null)
    val opened: StateFlow<HistoryRecord?> = _opened.asStateFlow()

    private var job: Job? = null

    init {
        refreshHistory()
    }

    fun refreshHistory() {
        val store = history ?: return
        viewModelScope.launch {
            _records.value = withContext(Dispatchers.IO) { store.list() }
        }
    }

    fun start(uri: Uri, fileName: String) {
        if (job?.isActive == true) return
        _opened.value = null

        job = viewModelScope.launch {
            _state.value = TranscriptionState.Decoding(fileName)
            try {
                val clip = withContext(Dispatchers.Default) { decode(uri) }
                if (clip.samples.isEmpty()) {
                    _state.value = TranscriptionState.Failed(fileName, "В файле нет звука")
                    return@launch
                }

                val duration = clip.samples.size.toDouble() / clip.sampleRate
                _state.value = TranscriptionState.Transcribing(fileName, duration, 0.0)

                val transcript = withContext(Dispatchers.Default) {
                    transcribe(clip) { processed ->
                        _state.value = TranscriptionState.Transcribing(
                            fileName = fileName,
                            durationSeconds = duration,
                            processedSeconds = processed,
                        )
                    }
                }
                _state.value = TranscriptionState.Done(fileName, transcript)
                remember(fileName, transcript)
            } catch (error: Exception) {
                _state.value = TranscriptionState.Failed(
                    fileName = fileName,
                    message = error.message ?: "Не удалось обработать файл",
                )
            }
        }
    }

    private suspend fun remember(fileName: String, transcript: Transcript) {
        val store = history ?: return
        val record = transcript.toHistoryRecord(id = newId(), fileName = fileName, createdAtMillis = now())
        withContext(Dispatchers.IO) { store.save(record) }
        _records.value = withContext(Dispatchers.IO) { store.list() }
    }

    fun openRecord(id: String) {
        val record = _records.value.firstOrNull { it.id == id } ?: history?.load(id) ?: return
        _opened.value = record
        _state.value = TranscriptionState.Empty
    }

    fun closeRecord() {
        _opened.value = null
    }

    fun deleteRecord(id: String) {
        val store = history ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.delete(id) }
            if (_opened.value?.id == id) _opened.value = null
            _records.value = withContext(Dispatchers.IO) { store.list() }
        }
    }

    /** Текущий транскрипт: открытая запись журнала или только что распознанный файл. */
    fun currentTranscript(): Pair<String, Transcript>? {
        _opened.value?.let { record -> return record.fileName to record.toTranscript() }
        val current = _state.value
        return if (current is TranscriptionState.Done) current.fileName to current.transcript else null
    }

    /** Выгружает текущий транскрипт в выбранный файл. */
    fun export(to: Uri, format: ExportFormat) {
        val (fileName, transcript) = currentTranscript() ?: return
        val title = fileName.substringBeforeLast('.', fileName)
        viewModelScope.launch {
            try {
                val text = TranscriptExporter.render(transcript, format, title)
                withContext(Dispatchers.IO) { writeText(to, text) }
            } catch (error: Exception) {
                _state.value = TranscriptionState.Failed(fileName, error.message ?: "Не удалось сохранить файл")
            }
        }
    }

    fun reset() {
        job?.cancel()
        job = null
        _state.value = TranscriptionState.Empty
        _opened.value = null
    }

    /** Сколько фрагментов в записи — для строки журнала. */
    fun segmentCount(record: HistoryRecord): Int = record.segments.count { it.text.isNotBlank() }

    /** Первая строка текста — предпросмотр записи в списке. */
    fun preview(record: HistoryRecord, limit: Int = 90): String {
        val text = record.segments.map(TranscriptSegment::text).filter { it.isNotBlank() }.joinToString(" ")
        return if (text.length <= limit) text else text.take(limit).trimEnd() + "…"
    }
}
