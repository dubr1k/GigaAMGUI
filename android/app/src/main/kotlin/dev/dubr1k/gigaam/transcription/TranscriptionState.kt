package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import dev.dubr1k.gigaam.core.asr.Transcript

/**
 * Состояние работы на экране.
 *
 * Очередь видна прямо в состоянии: пользователь запускает несколько файлов,
 * и интерфейс должен знать, какой из них обрабатывается и сколько осталось.
 */
sealed interface TranscriptionState {

    /** Ничего не выбрано. */
    data object Empty : TranscriptionState

    /** Сколько файлов в очереди и какой по счёту сейчас. */
    val position: String?
        get() = null

    /** Первая фраза итога без очереди. */
    val resultNote: String?
        get() = null

    data class Decoding(
        val fileName: String,
        val modelLabel: String,
        val index: Int = 1,
        val total: Int = 1,
        val fraction: Float = 0f,
        val elapsed: Int? = null,
        /** Уже распознанный текст предыдущих файлов очереди. */
        val partial: String = "",
    ) : TranscriptionState {
        val overall: Float get() = fraction.coerceIn(0f, 1f) * 0.10f
        override val position: String? get() = if (total > 1) "$index из $total" else null
    }

    data class Transcribing(
        val fileName: String,
        val durationSeconds: Double,
        val processedSeconds: Double,
        val modelLabel: String,
        val index: Int = 1,
        val total: Int = 1,
        /** Текст, распознанный по ходу: показывается, если включён стриминг. */
        val partial: String = "",
        val speakers: SpeakerProgress? = null,
        val saving: Boolean = false,
        val separate: Boolean = false,
    ) : TranscriptionState {
        /** Оценка доли работы по файлу. Чтение занимает первые 10%, запись результата — последний 1%. */
        val overall: Float
            get() {
                val limit = if (separate) 0.70f else 0.99f
                if (saving) return limit
                if (speakers != null) {
                    val part = if (speakers.total > 0) (speakers.completed.toFloat() / speakers.total).coerceIn(0f, 1f) else 0f
                    val stages = dev.dubr1k.gigaam.core.diarization.SpeakerStage.entries.size
                    return 0.70f + 0.29f * (speakers.stage.ordinal + part) / stages
                }
                return 0.10f + (limit - 0.10f) * progress
            }

        val progress: Float
            get() = if (durationSeconds <= 0.0) 0f else (processedSeconds / durationSeconds).toFloat().coerceIn(0f, 1f)

        override val position: String? get() = if (total > 1) "$index из $total" else null
    }

    data class Done(
        val fileName: String,
        val transcript: Transcript,
        val modelLabel: String,
        /** Сколько файлов обработано в этой очереди. */
        val completed: Int = 1,
        /** Файлы очереди, которые не удалось обработать. */
        val failed: List<String> = emptyList(),
        val unlabelled: List<String> = emptyList(),
        val journalFailed: Boolean = false,
    ) : TranscriptionState {
        override val position: String? get() = if (completed + failed.size > 1) {
            "готово $completed из ${completed + failed.size}"
        } else {
            null
        }
    }

    data class Failed(
        val fileName: String,
        val message: String,
        val index: Int = 1,
        val total: Int = 1,
        /** Файлы, которые уже упали раньше в этой же очереди. */
        val failed: List<String> = emptyList(),
    ) : TranscriptionState {
        override val position: String? get() = if (total > 1) "$index из $total" else null
    }
}
