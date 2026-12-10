package dev.dubr1k.gigaam.recording

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.audio.Recorder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Состояние диктофона. */
sealed interface RecordingState {

    data object Idle : RecordingState

    data class Recording(
        val fileName: String,
        val seconds: Double,
        val level: Float,
    ) : RecordingState

    /** Запись закончена: файл готовится к распознаванию. */
    data class Saving(val fileName: String) : RecordingState

    data class Failed(val message: String) : RecordingState
}

/**
 * Запись с микрофона: запуск, таймер с индикатором и передача файла в
 * распознавание.
 *
 * Сам рекордер приходит интерфейсом [Recorder], поэтому состояние проверяется
 * на хосте без микрофона и без Android-аудио.
 */
open class RecordingViewModel(
    private val recorder: Recorder,
    /** Что делать с готовой записью: имя файла и сам файл. */
    private val onRecorded: (File, String) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nameFor: (Long) -> String = { millis -> defaultName(millis) },
    private val now: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var ticker: Job? = null
    private var target: File? = null

    fun start(directory: File) {
        if (_state.value is RecordingState.Recording) return

        val stamp = now()
        val name = nameFor(stamp)
        val file = File(directory, name)
        target = file

        try {
            recorder.start(file)
        } catch (error: Exception) {
            target = null
            _state.value = RecordingState.Failed(
                error.message ?: "Микрофон недоступен: возможно, его занимает другое приложение",
            )
            return
        }

        _state.value = RecordingState.Recording(fileName = name, seconds = 0.0, level = 0f)

        ticker?.cancel()
        ticker = viewModelScope.launch(dispatcher) {
            while (true) {
                delay(TICK_MILLIS)
                val current = _state.value
                if (current !is RecordingState.Recording) break
                _state.value = current.copy(
                    seconds = recorder.seconds,
                    level = recorder.level,
                )
            }
        }
    }

    /** Останавливает запись и отдаёт файл дальше. */
    fun stop() {
        val current = _state.value
        if (current !is RecordingState.Recording) return

        ticker?.cancel()
        ticker = null

        val file = recorder.stop()
        target = null
        if (file == null || file.length() <= 0) {
            _state.value = RecordingState.Failed("Запись пустая — ничего не сохранилось")
            return
        }

        _state.value = RecordingState.Saving(current.fileName)
        onRecorded(file, current.fileName)
        _state.value = RecordingState.Idle
    }

    fun cancel() {
        ticker?.cancel()
        ticker = null
        if (_state.value is RecordingState.Recording) recorder.cancel()
        target = null
        _state.value = RecordingState.Idle
    }

    /** Внешняя ошибка — например, пользователь не дал доступ к микрофону. */
    fun reportError(message: String) {
        if (_state.value is RecordingState.Recording) return
        _state.value = RecordingState.Failed(message)
    }

    fun dismissError() {
        if (_state.value is RecordingState.Failed) _state.value = RecordingState.Idle
    }

    override fun onCleared() {
        ticker?.cancel()
        if (_state.value is RecordingState.Recording) recorder.cancel()
        super.onCleared()
    }

    companion object {
        const val TICK_MILLIS = 100L

        /** Имя записи: дата и время, чтобы файлы не перетирали друг друга. */
        fun defaultName(epochMillis: Long): String {
            val format = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US)
            return "Запись ${format.format(java.util.Date(epochMillis))}.wav"
        }
    }
}
