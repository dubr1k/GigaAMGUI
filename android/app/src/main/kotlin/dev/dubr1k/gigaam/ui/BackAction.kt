package dev.dubr1k.gigaam.ui

import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState

/**
 * Что должно произойти по системному «назад» и по стрелке в панели.
 *
 * Логика вынесена из композабла в чистую функцию: и жест, и стрелка обязаны
 * вести себя одинаково, а проверить это на хосте иначе нечем. Порядок важен —
 * сверху лежит то, что человек видит поверх остального.
 */
sealed interface BackAction {

    /** Закрыть экран моделей и вернуться к файлам. */
    data object CloseModels : BackAction

    /** Прервать запись с микрофона и вернуться. */
    data object CancelRecording : BackAction

    /** Закрыть запись журнала и вернуться к списку. */
    data object CloseRecord : BackAction

    /** Вернуться из результата, ошибки или обработки к журналу. */
    data object ResetTranscription : BackAction

    /** Возвращаться некуда: жест обрабатывает система. */
    data object Exit : BackAction
}

/**
 * @param modelsOpen открыт ли поверх всего экран моделей
 * @param recording состояние диктофона
 * @param opened открыта ли запись журнала
 * @param state состояние распознавания
 */
fun backAction(
    modelsOpen: Boolean,
    recording: RecordingState,
    opened: Boolean,
    state: TranscriptionState,
): BackAction = when {
    modelsOpen -> BackAction.CloseModels
    recording !is RecordingState.Idle -> BackAction.CancelRecording
    opened -> BackAction.CloseRecord
    state is TranscriptionState.Empty -> BackAction.Exit
    else -> BackAction.ResetTranscription
}
