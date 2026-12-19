package dev.dubr1k.gigaam.recording

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.PcmListener
import dev.dubr1k.gigaam.audio.Recorder
import dev.dubr1k.gigaam.audio.RecordingException
import dev.dubr1k.gigaam.core.asr.Transcript
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Состояние диктофона. */
sealed interface RecordingState {

    data object Idle : RecordingState

    data class Recording(
        val fileName: String,
        val seconds: Double,
        val level: Float,
        val paused: Boolean = false,
        val liveMode: Boolean = false,
        val liveLagMs: Long = 0L,
        val liveWarning: String? = null,
    ) : RecordingState

    /** Микрофон остановлен; WAV закрывается, дорабатывается финальный хвост Live. */
    data object Stopping : RecordingState

    data class Failed(val message: String?, @StringRes val fallback: Int = R.string.recording_failed) : RecordingState
}

private fun Exception.failure(@StringRes fallback: Int) =
    RecordingState.Failed(message, (this as? RecordingException)?.messageId ?: fallback)

/**
 * Запись с микрофона: обычный диктофон (по умолчанию) и опциональный
 * Live-режим с выводом фраз во время записи.
 *
 * Сам рекордер и Live-распознаватель передаются снаружи, поэтому поведение
 * полностью проверяется на хосте без микрофона и весов.
 */
open class RecordingViewModel(
    private val recorder: Recorder,
    private val store: RecordingStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nameFor: (Long) -> String = { millis -> "${stamp(millis)}.wav" },
    private val onErrorDismissed: () -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
    private val liveRecognizerFactory: (() -> LiveWindowRecognizer?)? = null,
    private val onLiveCompleted: ((File, Transcript) -> Unit)? = null,
) : ViewModel() {

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private val _liveSnapshot = MutableStateFlow(LiveRecognitionSnapshot())
    val liveSnapshot: StateFlow<LiveRecognitionSnapshot> = _liveSnapshot.asStateFlow()

    private val _recoveredWav = MutableStateFlow<File?>(null)
    val recoveredWav: StateFlow<File?> = _recoveredWav.asStateFlow()

    private var ticker: Job? = null
    private var liveCollector: Job? = null
    private var liveEngine: LiveRecognition? = null
    private val _recordings = MutableStateFlow<List<SavedRecording>>(emptyList())
    val recordings: StateFlow<List<SavedRecording>> = _recordings.asStateFlow()
    private var refresh: Job? = null

    init {
        refreshRecordings()
    }

    fun refreshRecordings() {
        refresh?.cancel()
        refresh = viewModelScope.launch {
            _recordings.value = withContext(dispatcher) { store.list() }
        }
    }

    fun notifyRecoveredDraft(file: File?) {
        _recoveredWav.value = file
    }

    fun dismissRecoveredDraft() {
        _recoveredWav.value = null
    }

    fun deleteRecordings(entries: List<SavedRecording>, onFailure: (Int) -> Unit) {
        viewModelScope.launch {
            val failed = withContext(dispatcher) { entries.count { !store.delete(it) } }
            refreshRecordings()
            if (failed != 0) onFailure(failed)
        }
    }

    fun start(liveMode: Boolean = false) {
        if (_state.value !is RecordingState.Idle) return

        val stamp = now()
        val name = nameFor(stamp)
        var draft: File? = null

        val liveRecognizer = if (liveMode) liveRecognizerFactory?.invoke() else null
        val engine = if (liveMode && liveRecognizer != null) {
            LiveRecognition(recognizer = liveRecognizer)
        } else {
            null
        }

        try {
            draft = store.newDraft()
            if (engine != null) {
                recorder.setPcmListener(PcmListener { startSample, pcm16, count ->
                    engine.offer(startSample, pcm16, count)
                })
            } else {
                recorder.setPcmListener(null)
            }
            recorder.start(draft)
        } catch (error: Exception) {
            recorder.setPcmListener(null)
            engine?.cancel()
            draft?.delete()
            _state.value = error.failure(R.string.recording_mic_unavailable)
            return
        }

        liveEngine = engine
        _liveSnapshot.value = engine?.snapshot?.value ?: LiveRecognitionSnapshot()
        _state.value = RecordingState.Recording(
            fileName = name,
            seconds = 0.0,
            level = 0f,
            liveMode = engine != null,
        )

        liveCollector?.cancel()
        if (engine != null) {
            liveCollector = viewModelScope.launch {
                engine.snapshot.collect { snap ->
                    _liveSnapshot.value = snap
                    val cur = _state.value as? RecordingState.Recording ?: return@collect
                    if (cur.liveLagMs != snap.lagMs || cur.liveWarning != snap.warning) {
                        _state.value = cur.copy(liveLagMs = snap.lagMs, liveWarning = snap.warning)
                    }
                }
            }
        }

        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (true) {
                delay(TICK_MILLIS)
                val current = _state.value
                if (current !is RecordingState.Recording) break
                if (recorder.captureFailed) {
                    stop()
                    break
                }
                _state.value = current.copy(
                    seconds = recorder.seconds,
                    level = recorder.level,
                )
            }
        }
    }

    fun pause(paused: Boolean) {
        val current = _state.value as? RecordingState.Recording ?: return
        try {
            recorder.setPaused(paused)
            if (paused) liveEngine?.pause() else liveEngine?.resume()
            _state.value = current.copy(paused = paused, level = 0f)
        } catch (_: Exception) {
            stop()
        }
    }

    /** Always publish the finished audio before handing it to the optional transcription job. */
    fun stop(onSaved: ((File) -> Unit)? = null) = finish(save = true, onSaved)

    fun cancel() = finish(save = false)

    private fun finish(save: Boolean, onSaved: ((File) -> Unit)? = null) {
        val current = _state.value
        if (current !is RecordingState.Recording) return

        ticker?.cancel()
        ticker = null
        liveCollector?.cancel()
        liveCollector = null
        val activeLive = liveEngine
        liveEngine = null

        _state.value = RecordingState.Stopping
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var savedFile: File? = null
            var liveTranscript: Transcript? = null
            try {
                // Once Stop is accepted, closing and publishing must finish even if the screen closes.
                withContext(dispatcher + NonCancellable) {
                    recorder.setPcmListener(null)
                    if (!save) {
                        activeLive?.cancel()
                        recorder.cancel()
                        return@withContext
                    }
                    // Сначала закрываем и сохраняем WAV, затем дорабатываем хвост и пропуски Live.
                    val draft = recorder.stop() ?: throw RecordingException(R.string.recording_empty_audio)
                    val saved = store.save(draft, current.fileName)
                    savedFile = saved
                    if (activeLive != null) {
                        activeLive.finish(saved)
                        val snap = activeLive.snapshot.value
                        val duration = maxOf(current.seconds, recorder.seconds)
                        val built = snap.toTranscript(duration)
                        if (!built.isEmpty) {
                            liveTranscript = built
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _liveSnapshot.value = LiveRecognitionSnapshot()
                _state.value = error.failure(R.string.recording_save_failed)
                return@launch
            }
            if (savedFile != null) refreshRecordings()
            _liveSnapshot.value = LiveRecognitionSnapshot()
            _state.value = RecordingState.Idle
            val finishedFile = savedFile
            if (finishedFile != null) {
                val transcript = liveTranscript
                if (transcript != null && onSaved == null) {
                    onLiveCompleted?.invoke(finishedFile, transcript)
                } else {
                    onSaved?.invoke(finishedFile)
                }
            }
        }
    }

    /** Внешняя ошибка — например, пользователь не дал доступ к микрофону. */
    fun reportError(message: String) {
        if (_state.value !is RecordingState.Idle) return
        _state.value = RecordingState.Failed(message)
    }

    fun dismissError() {
        if (_state.value is RecordingState.Failed) {
            _state.value = RecordingState.Idle
            onErrorDismissed()
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        liveCollector?.cancel()
        liveEngine?.cancel()
        liveEngine = null
        recorder.setPcmListener(null)
        if (_state.value is RecordingState.Recording) recorder.cancel()
        super.onCleared()
    }

    companion object {
        const val TICK_MILLIS = 100L

        /** Отметка времени в имени файла: записи не перетирают друг друга. */
        fun stamp(epochMillis: Long): String =
            java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US)
                .format(java.util.Date(epochMillis))

        /**
         * Имя записи: подпись из ресурсов плюс отметка времени. Подпись приходит
         * снаружи — в приложении это строка на языке устройства.
         */
        fun defaultName(epochMillis: Long, prefix: String): String = "$prefix ${stamp(epochMillis)}.wav"
    }
}
