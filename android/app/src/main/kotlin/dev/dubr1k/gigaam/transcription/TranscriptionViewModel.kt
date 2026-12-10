package dev.dubr1k.gigaam.transcription

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.core.history.toHistoryRecord
import dev.dubr1k.gigaam.core.media.AudioClip
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Файл в очереди: адрес для чтения и имя для показа.
 *
 * Запись диктофона приходит уже файлом в приватном каталоге: открывать её
 * через `contentResolver` бессмысленно, а WAV читается напрямую.
 */
data class QueuedFile(val uri: Uri, val name: String, val file: java.io.File? = null)

/**
 * Состояние приложения: журнал прошлых расшифровок, текущая задача и открытая
 * запись.
 *
 * Декодирование, распознавание, журнал и запись файла передаются снаружи,
 * поэтому поведение проверяется на хосте без телефона, MediaCodec и весов.
 */
open class TranscriptionViewModel(
    private val decode: suspend (QueuedFile) -> AudioClip,
    private val transcribe: suspend (AudioClip, TranscriptionListener?) -> Transcript,
    private val history: HistoryStore? = null,
    private val writeText: suspend (Uri, String) -> Unit = { _, _ -> },
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Показывать ли текст по ходу распознавания: настройка пользователя. */
    private val streaming: () -> Boolean = { true },
    /** Тяжёлая работа: декодирование и распознавание. */
    private val background: CoroutineDispatcher = Dispatchers.Default,
    /** Диск: журнал и выгрузка. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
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
            _records.value = withContext(io) { store.list() }
        }
    }

    fun start(uri: Uri, fileName: String) = start(listOf(QueuedFile(uri, fileName)))

    /**
     * Запускает очередь: файлы обрабатываются по одному, каждый пополняет
     * журнал. Ошибка одного файла не останавливает остальные — иначе на
     * длинной очереди терялся бы весь прогресс.
     */
    fun start(files: List<QueuedFile>) {
        if (job?.isActive == true || files.isEmpty()) return
        _opened.value = null

        job = viewModelScope.launch {
            val failures = mutableListOf<String>()
            var completed = 0
            var lastDone: TranscriptionState.Done? = null

            files.forEachIndexed { index, file ->
                val position = index + 1
                _state.value = TranscriptionState.Decoding(
                    fileName = file.name,
                    index = position,
                    total = files.size,
                    partial = "",
                )

                try {
                    val clip = withContext(background) { decode(file) }
                    if (clip.samples.isEmpty()) error("В файле нет звука")

                    val duration = clip.samples.size.toDouble() / clip.sampleRate
                    _state.value = TranscriptionState.Transcribing(
                        fileName = file.name,
                        durationSeconds = duration,
                        processedSeconds = 0.0,
                        index = position,
                        total = files.size,
                    )

                    // Текст собирается в замыкании: StateFlow обновляем теми же
                    // вызовами, что и прогресс, иначе на быстром файле экран
                    // покажет только последний кусок.
                    val partial = StringBuilder()
                    val listener = object : TranscriptionListener {
                        override fun onProgress(processedSeconds: Double) {
                            publish(file, duration, processedSeconds, partial.toString(), position, files.size)
                        }

                        override fun onSegment(segment: TranscriptSegment) {
                            if (segment.text.isBlank()) return
                            if (partial.isNotEmpty()) partial.append(' ')
                            partial.append(segment.text.trim())
                            publish(file, duration, 0.0, partial.toString(), position, files.size)
                        }
                    }

                    val transcript = withContext(background) { transcribe(clip, listener) }
                    completed += 1
                    lastDone = TranscriptionState.Done(
                        fileName = file.name,
                        transcript = transcript,
                        completed = completed,
                        failed = failures.toList(),
                    )
                    _state.value = lastDone
                    remember(file.name, transcript)
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failures += file.name
                    _state.value = TranscriptionState.Failed(
                        fileName = file.name,
                        message = error.message ?: "Не удалось обработать файл",
                        index = position,
                        total = files.size,
                        failed = failures.toList(),
                    )
                }
            }

            // Очередь закончилась: если хоть один файл прошёл, показываем его
            // расшифровку, а не последнюю ошибку.
            lastDone?.let { done ->
                _state.value = done.copy(failed = failures.toList())
            }
        }
    }

    private fun publish(
        file: QueuedFile,
        duration: Double,
        processedSeconds: Double,
        partial: String,
        index: Int,
        total: Int,
    ) {
        val current = _state.value
        val shown = if (streaming()) partial else ""
        _state.value = when {
            current is TranscriptionState.Transcribing && current.fileName == file.name -> current.copy(
                processedSeconds = maxOf(current.processedSeconds, processedSeconds),
                partial = shown,
            )

            else -> TranscriptionState.Transcribing(
                fileName = file.name,
                durationSeconds = duration,
                processedSeconds = processedSeconds,
                index = index,
                total = total,
                partial = shown,
            )
        }
    }

    private suspend fun remember(fileName: String, transcript: Transcript) {
        val store = history ?: return
        val record = transcript.toHistoryRecord(id = newId(), fileName = fileName, createdAtMillis = now())
        withContext(io) { store.save(record) }
        _records.value = withContext(io) { store.list() }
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
            withContext(io) { store.delete(id) }
            if (_opened.value?.id == id) _opened.value = null
            _records.value = withContext(io) { store.list() }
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
                withContext(io) { writeText(to, text) }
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
        val text = record.segments.map(TranscriptSegment::text).filter(String::isNotBlank).joinToString(" ")
        return if (text.length <= limit) text else text.take(limit).trimEnd() + "…"
    }
}
