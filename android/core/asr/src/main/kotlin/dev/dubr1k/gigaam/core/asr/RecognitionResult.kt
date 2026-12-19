package dev.dubr1k.gigaam.core.asr

/** Результат распознавания одного окна. */
data class RecognitionResult(
    /** Индексы токенов после свёртки повторов и удаления blank. */
    val tokens: IntArray,
    val text: String,
    /** Число кадров признаков на входе модели. */
    val inputFrames: Int,
    /** Число кадров на выходе энкодера (после субдискретизации). */
    val outputFrames: Int,
    /** Начальный кадр энкодера для каждого токена (если модель отдаёт кадры). */
    val tokenStartFrames: IntArray? = null,
    /** Конечный кадр энкодера (включительно) для CTC-серий; null для RNN-T. */
    val tokenEndFrames: IntArray? = null,
    /** Длительность одного выходного кадра энкодера в миллисекундах (40 мс для GigaAM). */
    val frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
    /** Временные метки слов относительно начала окна (0 мс). */
    val words: List<TimedWord> = emptyList(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecognitionResult) return false
        return inputFrames == other.inputFrames &&
            outputFrames == other.outputFrames &&
            frameDurationMs == other.frameDurationMs &&
            text == other.text &&
            tokens.contentEquals(other.tokens) &&
            nullableContentEquals(tokenStartFrames, other.tokenStartFrames) &&
            nullableContentEquals(tokenEndFrames, other.tokenEndFrames) &&
            words == other.words
    }

    override fun hashCode(): Int {
        var result = tokens.contentHashCode()
        result = 31 * result + text.hashCode()
        result = 31 * result + inputFrames
        result = 31 * result + outputFrames
        result = 31 * result + (tokenStartFrames?.contentHashCode() ?: 0)
        result = 31 * result + (tokenEndFrames?.contentHashCode() ?: 0)
        result = 31 * result + frameDurationMs.hashCode()
        result = 31 * result + words.hashCode()
        return result
    }

    companion object {
        const val DEFAULT_FRAME_DURATION_MS: Double = 40.0

        private fun nullableContentEquals(a: IntArray?, b: IntArray?): Boolean =
            if (a === b) true else if (a == null || b == null) false else a.contentEquals(b)
    }
}
