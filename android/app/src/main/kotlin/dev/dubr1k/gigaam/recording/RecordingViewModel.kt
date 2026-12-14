package dev.dubr1k.gigaam.recording

import androidx.annotation.StringRes
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.RecordingException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.audio.Recorder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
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
    ) : RecordingState

    /** Микрофон остановлен; WAV ещё закрывается и сохраняется. */
    data object Stopping : RecordingState

    data class Failed(val message: String?, @StringRes val fallback: Int = R.string.recording_failed) : RecordingState
}

private fun Exception.failure(@StringRes fallback: Int) =
    RecordingState.Failed(message, (this as? RecordingException)?.messageId ?: fallback)

/**
 * Запись с микрофона: запуск, таймер с индикатором и передача файла в
 * распознавание.
 *
 * Сам рекордер приходит интерфейсом [Recorder], поэтому состояние проверяется
 * на хосте без микрофона и без Android-аудио.
 */
open class RecordingViewModel(
    private val recorder: Recorder,
    private val store: RecordingStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nameFor: (Long) -> String = { millis -> "${stamp(millis)}.wav" },
    private val onErrorDismissed: () -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var ticker: Job? = null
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

    fun deleteRecordings(entries: List<SavedRecording>, onFailure: (Int) -> Unit) {
        viewModelScope.launch {
            val failed = withContext(dispatcher) { entries.count { !store.delete(it) } }
            refreshRecordings()
            if (failed != 0) onFailure(failed)
        }
    }

    fun start() {
        if (_state.value !is RecordingState.Idle) return

        val stamp = now()
        val name = nameFor(stamp)
        var draft: File? = null

        try {
            draft = store.newDraft()
            recorder.start(draft)
        } catch (error: Exception) {
            draft?.delete()
            _state.value = error.failure(R.string.recording_mic_unavailable)
            return
        }

        _state.value = RecordingState.Recording(fileName = name, seconds = 0.0, level = 0f)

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

        _state.value = RecordingState.Stopping
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = try {
                // Once Stop is accepted, closing and publishing must finish even if the screen closes.
                withContext(dispatcher + NonCancellable) {
                    if (!save) {
                        recorder.cancel()
                        return@withContext null
                    }
                    val draft = recorder.stop() ?: throw RecordingException(R.string.recording_empty_audio)
                    store.save(draft, current.fileName)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = error.failure(R.string.recording_save_failed)
                return@launch
            }
            if (saved != null) refreshRecordings()
            _state.value = RecordingState.Idle
            if (saved != null) onSaved?.invoke(saved)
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
