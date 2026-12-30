package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.media.DecodeProgress
import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
import dev.dubr1k.gigaam.models.DiarizationPreferences
import android.net.Uri
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
import dev.dubr1k.gigaam.core.models.AsrModelKind
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import dev.dubr1k.gigaam.R
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.audio.DecodedAudio
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.PlaybackSourceStore
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.asr.WordEditMapper
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.core.history.toHistoryRecord
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.text.LocalizedError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.ensureActive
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
    private val decode: (QueuedFile, DecodeProgress) -> DecodedAudio,
    private val jobModel: () -> JobModel,
    private val transcribe: suspend (JobModel, PcmSource, TranscriptionListener?) -> Transcript,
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
    /**
     * Текст ошибки для пользователя: в приложении — строка ресурса на языке
     * устройства, в тестах — сообщение исключения как есть.
     */
    private val errorText: (Throwable, Int) -> String = { error, _ -> error.message.orEmpty() },
    // null — диаризация выключена, 0 — автоматический выбор.
    private val speakerDefault: () -> Int? = { null },
    private val rememberCount: (Int) -> Unit = {},
    private val assignSpeakers: (JobModel, PcmSource, Transcript, Int?, (SpeakerProgress) -> Unit) -> Transcript =
        { _, _, _, _, _ -> error("Нет движка диаризации") },
    private val realignSegment: (suspend (HistoryRecord, Int, String) -> List<TimedWord>)? = null,
    internal val playbackSources: PlaybackSourceStore? = null,
) : ViewModel() {
    data class SetupRequest(val files: List<QueuedFile>, val model: JobModel, val selected: Int?, val initialCount: Int = selected ?: 0,
        val id: String = UUID.randomUUID().toString(),
    ) {
        val language = if (model.spec.kind == AsrModelKind.TINY_ASR) {
            TinyAsrLanguage.entries.firstOrNull { it.code == model.tinyLanguage } ?: TinyAsrLanguage.AUTO
        } else null
    }

    /** Overrides for the next selection only. An explicit false differs from an unset default. */
    data class Preset(val separate: Boolean? = null, val count: Int? = null, val language: TinyAsrLanguage? = null)
    private val _preset = MutableStateFlow(Preset())
    val preset = _preset.asStateFlow()

    internal fun defaultSpeakerCount(): Int = speakerDefault() ?: 0

    fun setPreset(value: Preset) {
        require(value.count == null || value.count in 0..DiarizationPreferences.MAX_SPEAKERS)
        if (_request.value == null) _preset.value = value
    }

    private val _request = MutableStateFlow<SetupRequest?>(null)
    val setupRequest = _request.asStateFlow()

    fun appendFiles(id: String, files: List<QueuedFile>) {
        val request = _request.value ?: return
        if (request.id != id || running || files.isEmpty()) return
        val known = request.files.mapTo(mutableSetOf()) { it.uri }
        val added = files.filter { known.add(it.uri) }
        if (added.isNotEmpty()) _request.value = request.copy(files = request.files + added)
    }

    fun removeFile(request: SetupRequest, index: Int) {
        if (_request.value !== request || running || index !in request.files.indices) return
        _request.value = request.copy(files = request.files.filterIndexed { i, _ -> i != index })
    }

    fun confirmSetup(request: SetupRequest, count: Int?, language: TinyAsrLanguage?, chosen: JobModel = request.model) {
        if (_request.value !== request || running || request.files.isEmpty()) return
        require(count == null || count in 0..DiarizationPreferences.MAX_SPEAKERS)
        require((language != null) == (chosen.spec.kind == AsrModelKind.TINY_ASR))
        val model = chosen.copy(tinyLanguage = language?.code)
        val queue = WorkQueue(request.files, request.files.map { newId() }, model, count)
        _request.value = null
        _preset.value = Preset()
        if (count != null) rememberCount(count)
        dispatch?.invoke(queue) ?: execute(queue)
    }

    fun dismissSetup() {
        _request.value = null
    }

    private val _state = MutableStateFlow<TranscriptionState>(TranscriptionState.Empty)
    val state: StateFlow<TranscriptionState> = _state.asStateFlow()

    private val _records = MutableStateFlow<List<HistoryRecord>>(emptyList())
    val records: StateFlow<List<HistoryRecord>> = _records.asStateFlow()

    data class Edit(val original: HistoryRecord, val changes: Map<Int, TranscriptSegment> = emptyMap(),
        val saving: Boolean = false, val failed: Boolean = false) {
        fun row(index: Int) = changes[index] ?: original.segments[index]
        val canSave get() = !saving && changes.isNotEmpty() && changes.values.none { it.text.isBlank() }
    }

    private val _edit = MutableStateFlow<Edit?>(null)
    val edit = _edit.asStateFlow()

    fun beginEdit() {
        if (running || _edit.value != null) return
        val done = _state.value as? TranscriptionState.Done
        val record = _opened.value ?: run {
            val id = lastResultId ?: return@run null
            if (done == null || done.journalFailed) return@run null
            val loaded = history?.load(id)
                ?: _records.value.firstOrNull { it.id == id }
                ?: return@run null
            if (loaded.segments.map { it.copy(words = emptyList()) } !=
                done.transcript.segments.map { it.copy(words = emptyList()) }
            ) {
                return@run null
            }
            loaded
        } ?: return
        if (record.segments.isNotEmpty()) _edit.value = Edit(record)
    }

    fun changeRow(index: Int, text: String?, speaker: String?) {
        val draft = _edit.value ?: return
        if (draft.saving) return
        val source = draft.original.segments.getOrNull(index) ?: return
        val current = draft.row(index)
        val row = when {
            text == null && speaker == null -> source
            text != null -> {
                val mappedWords = WordEditMapper.preserveTimingsOnEdit(
                    oldText = source.text,
                    newText = text.trim(),
                    oldWords = source.words,
                )
                current.copy(text = text, words = mappedWords)
            }
            else -> current.copy(
                speaker = speaker!!.lineSequence().joinToString(" ").ifEmpty { null },
            )
        }
        val changes = if (row == source) draft.changes - index else draft.changes + (index to row)
        _edit.value = draft.copy(changes = changes, failed = false)
    }

    val canRealignEdits: Boolean get() = realignSegment != null

    /** Повторно привязать изменённую фразу локальным выравниванием без изменения её текста. */
    fun realignRow(index: Int) {
        val aligner = realignSegment ?: return
        val draft = _edit.value ?: return
        if (draft.saving) return
        val current = draft.row(index)
        val text = current.text.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            val aligned = runCatching { withContext(background) { aligner(draft.original, index, text) } }
                .getOrDefault(emptyList())
            val latest = _edit.value ?: return@launch
            if (latest.original.id != draft.original.id || latest.saving) return@launch
            if (latest.row(index).text.trim() != text || aligned.isEmpty()) return@launch
            val updatedRow = latest.row(index).copy(words = aligned)
            _edit.value = latest.copy(changes = latest.changes + (index to updatedRow), failed = false)
        }
    }

    fun discardEdit() {
        if (_edit.value?.saving == false) _edit.value = null
    }

    fun saveEdit() {
        val draft = _edit.value ?: return
        val store = history ?: return
        if (!draft.canSave || running) return
        val original = draft.original
        _edit.value = draft.copy(saving = true)
        viewModelScope.launch {
            try {
                val updated = withContext(io) {
                    check(store.load(original.id) == original)
                    val rows = original.segments.toMutableList()
                    for ((i, row) in draft.changes) {
                        val source = original.segments[i]
                        val cleanText = row.text.trim()
                        val cleanSpeaker = row.speaker?.trim()?.ifBlank { null }
                        val finalWords = when {
                            cleanText == source.text -> source.words
                            row.words.isNotEmpty() -> row.words
                            else -> WordEditMapper.preserveTimingsOnEdit(
                                oldText = source.text,
                                newText = cleanText,
                                oldWords = source.words,
                            )
                        }
                        rows[i] = row.copy(text = cleanText, speaker = cleanSpeaker, words = finalWords)
                    }
                    original.copy(segments = rows).also { store.save(it) }
                }
                val summary = updated.copy(segments = updated.segments.map { it.copy(words = emptyList()) })
                _records.value = _records.value.map { if (it.id == updated.id) summary else it }
                if (_opened.value?.id == updated.id) _opened.value = updated
                val done = _state.value as? TranscriptionState.Done
                if (done != null && lastResultId == updated.id) _state.value = done.copy(transcript = updated.toTranscript())
                _edit.value = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _edit.value = draft.copy(failed = true)
            }
        }
    }

    private val _opened = MutableStateFlow<HistoryRecord?>(null)
    val opened: StateFlow<HistoryRecord?> = _opened.asStateFlow()

    private var job: Job? = null
    private val _cancelling = MutableStateFlow(false)
    internal val cancelling = _cancelling.asStateFlow()
    internal var dispatch: ((WorkQueue) -> Unit)? = null
    internal var queueStore: QueueStore? = null
    internal var lastResultId: String? = null
        private set
    internal val running get() = job?.isCompleted == false

    internal suspend fun awaitStopped() = job?.join()

    internal fun interrupted() {
        job?.cancel()
        _state.value = TranscriptionState.Failed("", errorText(LocalizedError(R.string.bg_interrupted), R.string.bg_interrupted))
    }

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
     * Запрашивает параметры до запуска. Файлы обрабатываются по одному, каждый пополняет
     * журнал. Ошибка одного файла не останавливает остальные — иначе на
     * длинной очереди терялся бы весь прогресс.
     */
    fun start(files: List<QueuedFile>) {
        if (running || files.isEmpty() || _request.value != null) return
        val defaults = speakerDefault()
        val options = _preset.value
        val model = jobModel()
        val active = if (model.spec.kind == AsrModelKind.TINY_ASR && options.language != null) {
            model.copy(tinyLanguage = options.language.code)
        } else model
        val count = options.count ?: defaults ?: 0
        val selected = count.takeIf { options.separate ?: (defaults != null) }
        _request.value = SetupRequest(files.toList(), active, selected, count)
    }

    internal fun execute(queue: WorkQueue): Job {
        check(!running)
        _opened.value = null
        lastResultId = queue.lastId
        val (files, ids, model, speakers, nextIndex) = queue
        val task = viewModelScope.launch {
            val store = queueStore
            if (store != null) {
                try {
                    withContext(io) { store.save(queue); store.retain(queue) }
                } catch (e: java.io.IOException) {
                    _state.value = TranscriptionState.Failed(files[nextIndex].name, errorText(e, R.string.journal_write_failed))
                    return@launch
                }
            }
            val failures = queue.failed.toMutableList()
            val unlabelled = queue.unlabelled.toMutableList()
            var completed = nextIndex - failures.size
            var lastDone = queue.lastId?.let { id ->
                withContext(io) { history?.load(id) }?.let {
                    TranscriptionState.Done(it.fileName, it.toTranscript(), model.label, completed)
                }
            }

            files.forEachIndexed { index, file ->
                if (index < nextIndex) return@forEachIndexed
                val position = index + 1
                if (store != null && index != nextIndex) {
                    try {
                        val checkpoint = queue.copy(next = index, failed = failures.toList(),
                            unlabelled = unlabelled.toList(), lastId = lastResultId)
                        withContext(io) { store.save(checkpoint) }
                    } catch (e: java.io.IOException) {
                        _state.value = TranscriptionState.Failed(file.name, errorText(e, R.string.journal_write_failed))
                        return@launch
                    }
                }
                var reading = TranscriptionState.Decoding(
                    fileName = file.name,
                    modelLabel = model.label,
                    index = position,
                    total = files.size,
                    partial = "",
                )

                _state.value = reading

                // При отмене на возврате из диспетчера результат может не дойти до вызывающего.
                // Берём дескриптор под защиту finally ещё в потоке декодера.
                var opened: PcmSource? = null
                try {
                    val decodedAudio = runInterruptible(background) {
                        decode(file) { fraction, seconds ->
                            ensureActive()
                            // Если системный декодер уступил FFmpeg, шкала не идёт назад.
                            val next = reading.copy(
                                fraction = maxOf(reading.fraction, fraction ?: 0f),
                                elapsed = if (fraction == null) seconds else null,
                            )
                            if (_state.compareAndSet(reading, next)) reading = next
                        }.also { opened = it.clip }
                    }
                    val clip = decodedAudio.clip
                    if (clip.sampleCount == 0) throw LocalizedError(R.string.error_no_sound)

                    val duration = clip.durationSeconds
                    var progress = TranscriptionState.Transcribing(
                        fileName = file.name,
                        modelLabel = model.label,
                        durationSeconds = duration,
                        processedSeconds = 0.0,
                        separate = speakers != null,
                        index = position,
                        total = files.size,
                    )
                    _state.value = progress

                    // Текст собирается в замыкании: StateFlow обновляем теми же
                    // вызовами, что и прогресс, иначе на быстром файле экран
                    // покажет только последний кусок.
                    val partial = StringBuilder()
                    val listener = object : TranscriptionListener {
                        private fun publish(seconds: Double) {
                            ensureActive()
                            val text = when {
                                !streaming() -> ""
                                partial.length == progress.partial.length -> progress.partial
                                else -> partial.toString()
                            }
                            val next = progress.copy(
                                processedSeconds = maxOf(progress.processedSeconds, seconds),
                                partial = text,
                            )
                            if (_state.compareAndSet(progress, next)) progress = next
                        }

                        override fun onProgress(processedSeconds: Double) {
                            publish(processedSeconds)
                        }

                        override fun onSegment(segment: TranscriptSegment) {
                            if (segment.text.isBlank()) return
                            if (partial.isNotEmpty()) partial.append(' ')
                            partial.append(segment.text.trim())
                            publish(segment.endSeconds)
                        }
                    }

                    val checkpoint = if (store != null) withContext(io) { history?.load(ids[index]) } else null
                    val raw = checkpoint?.toTranscript() ?: withContext(background) { transcribe(model, clip, listener) }
                    val separate = speakers != null && raw.segments.isNotEmpty() && raw.segments.none { it.speaker != null }
                    fun stage(info: SpeakerProgress?, finalSave: Boolean = false) {
                        ensureActive()
                        if (info != null && info == progress.speakers) return
                        val next = progress.copy(
                            speakers = info,
                            saving = info == null,
                            separate = separate && !finalSave,
                        )
                        if (_state.compareAndSet(progress, next)) progress = next
                    }
                    stage(null)
                    // Контрольная запись: при отмене или сбое остаётся текст без подписей.
                    val id = ids[index]
                    val created = checkpoint?.createdAtMillis ?: now()
                    suspend fun saveResult(result: Transcript): Boolean {
                        try {
                            remember(file.name, result, model.label, id, created)
                            // Передаём владение источником и URI журналу до очистки очереди.
                            playbackSources?.let { sources ->
                                withContext(io) {
                                    sources.register(
                                        PlaybackSourceEntry(
                                            recordId = id,
                                            localRecordingName = file.file?.name,
                                            contentUri = if (file.file == null) file.uri.toString() else null,
                                            audioTrackIndex = decodedAudio.audioTrackIndex,
                                            durationMs = (result.durationSeconds * 1000.0).toLong().coerceAtLeast(0L),
                                            displayName = file.name,
                                            sizeBytes = file.file?.length(),
                                            lastModifiedMs = file.file?.lastModified() ?: created,
                                        ),
                                    )
                                }
                            }
                            return true
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ensureActive()
                            // Не затираем единственную копию следующим файлом очереди.
                            _state.value = TranscriptionState.Done(
                                fileName = file.name, transcript = result, modelLabel = model.label,
                                completed = completed, failed = failures.toList(),
                                unlabelled = unlabelled.toList(), journalFailed = true,
                            )
                            return false
                        }
                    }
                    if (checkpoint == null && !saveResult(raw)) return@launch
                    var transcript = raw
                    if (separate) {
                        stage(SpeakerProgress(SpeakerStage.LOADING))
                        try {
                            val labelled = runInterruptible(background) {
                                assignSpeakers(model, clip, raw, speakers.takeIf { it > 0 }, { stage(it) })
                            }
                            stage(null, finalSave = true)
                            if (labelled.segments.any { !it.speaker.isNullOrBlank() }) {
                                if (!saveResult(labelled)) return@launch
                                transcript = labelled
                            } else {
                                unlabelled += file.name
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ensureActive()
                            android.util.Log.w("Diarization", "${progress.speakers?.stage}: ${error.javaClass.simpleName}")
                            unlabelled += file.name
                        }
                    }
                    lastResultId = id
                    completed += 1
                    lastDone = TranscriptionState.Done(
                        fileName = file.name,
                        transcript = transcript,
                        modelLabel = model.label,
                        completed = completed,
                        failed = failures.toList(),
                    )
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failures += file.name
                    _state.value = TranscriptionState.Failed(
                        fileName = file.name,
                        message = errorText(error, R.string.error_process_file),
                        index = position,
                        total = files.size,
                        failed = failures.toList(),
                    )
                } finally {
                    opened?.let { withContext(NonCancellable + io) { it.close() } }
                }
            }

            if (store != null) withContext(io) { store.clear() }
            // Очередь закончилась: если хоть один файл прошёл, показываем его
            // расшифровку, а не последнюю ошибку.
            lastDone?.let { done ->
                _state.value = done.copy(failed = failures.toList(), unlabelled = unlabelled.toList())
            }
        }
        job = task
        return task
    }

    private suspend fun remember(fileName: String, transcript: Transcript, modelLabel: String, id: String, created: Long) {
        val store = history ?: return
        val record = transcript.toHistoryRecord(
            id = id, fileName = fileName, createdAtMillis = created, modelLabel = modelLabel,
        )
        withContext(io) { store.save(record) }
        _records.value = withContext(io) { store.list() }
    }

    /**
     * Сохранить завершённую Live-запись как одну запись журнала со ссылкой на
     * локальный WAV и открыть её в плеере. Опциональная диаризация выполняется
     * после сохранения и обновляет ту же запись только если пользователь ещё не
     * сохранял ручные правки.
     */
    fun saveLiveTranscript(
        wavFile: java.io.File,
        transcript: Transcript,
        model: JobModel = jobModel(),
        runDiarization: Boolean = speakerDefault() != null,
    ) {
        val store = history ?: return
        val id = newId()
        val created = now()
        viewModelScope.launch {
            val savedRecord = withContext(io) {
                val record = transcript.toHistoryRecord(
                    id = id,
                    fileName = wavFile.name,
                    createdAtMillis = created,
                    modelLabel = model.label,
                )
                store.save(record)
                playbackSources?.register(
                    PlaybackSourceEntry(
                        recordId = id,
                        localRecordingName = wavFile.name,
                        contentUri = null,
                        audioTrackIndex = 1,
                        durationMs = (transcript.durationSeconds * 1000.0).toLong().coerceAtLeast(0L),
                        displayName = wavFile.name,
                        sizeBytes = wavFile.length(),
                        lastModifiedMs = wavFile.lastModified(),
                    ),
                )
                record
            }
            lastResultId = id
            _records.value = withContext(io) { store.list() }
            _opened.value = savedRecord
            _state.value = TranscriptionState.Empty

            if (runDiarization && transcript.segments.isNotEmpty()) {
                val speakersCount = speakerDefault()?.takeIf { it > 0 }
                runCatching {
                    val labelled = runInterruptible(background) {
                        decode(QueuedFile(Uri.fromFile(wavFile), wavFile.name, wavFile)) { _, _ -> }.clip.use { clip ->
                            assignSpeakers(model, clip, transcript, speakersCount) { ensureActive() }
                        }
                    }
                    if (labelled.segments.any { !it.speaker.isNullOrBlank() }) {
                        val updated = withContext(io) {
                            // Не перезаписываем ручные правки пользователя поздней диаризацией!
                            if (store.load(id) != savedRecord) return@withContext null
                            savedRecord.copy(segments = labelled.segments).also { store.save(it) }
                        }
                        if (updated != null) {
                            _records.value = withContext(io) { store.list() }
                            if (_opened.value?.id == id) _opened.value = updated
                        }
                    }
                }
            }
        }
    }

    fun openRecord(id: String) {
        // Для большого журнала подробные метки слов читаются только при открытии записи.
        val record = history?.load(id) ?: _records.value.firstOrNull { it.id == id } ?: return
        _opened.value = record
        _state.value = TranscriptionState.Empty
    }

    fun closeRecord() {
        _opened.value = null
    }

    fun deleteRecords(ids: List<String>, onFailure: (Int) -> Unit) {
        val store = history ?: return
        viewModelScope.launch {
            val failed = withContext(io) {
                ids.count { id ->
                    val deleted = store.delete(id)
                    if (deleted) {
                        playbackSources?.removeRecord(
                            recordId = id,
                            hasExternalOwner = { uri -> queueStore?.hasUri(uri) == true },
                        )
                    }
                    !deleted
                }
            }
            _records.value = withContext(io) { store.list() }
            val openedId = _opened.value?.id
            if (openedId != null && _records.value.none { it.id == openedId }) _opened.value = null
            if (failed != 0) onFailure(failed)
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
                _state.value = TranscriptionState.Failed(fileName, errorText(error, R.string.error_save_file))
            }
        }
    }

    fun reset() {
        dismissSetup()
        val current = job
        if (current != null && !current.isCompleted && dispatch != null) {
            _cancelling.value = true
            current.cancel()
            viewModelScope.launch {
                current.join()
                if (current === job && _cancelling.value) _state.value = TranscriptionState.Empty
                _cancelling.value = false
            }
        } else {
            current?.cancel()
            _state.value = TranscriptionState.Empty
        }
        _opened.value = null
    }

    /** Сколько фрагментов в записи — для строки журнала. */
    fun segmentCount(record: HistoryRecord): Int = record.toTranscript().replies().size

    /** Первая строка текста — предпросмотр записи в списке. */
    fun preview(record: HistoryRecord, limit: Int = 90): String {
        val text = record.segments.map(TranscriptSegment::text).filter(String::isNotBlank).joinToString(" ")
        return if (text.length <= limit) text else text.take(limit).trimEnd() + "…"
    }
}
