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
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecognitionResult) return false
        return inputFrames == other.inputFrames &&
            outputFrames == other.outputFrames &&
            text == other.text &&
            tokens.contentEquals(other.tokens)
    }

    override fun hashCode(): Int {
        var result = tokens.contentHashCode()
        result = 31 * result + text.hashCode()
        result = 31 * result + inputFrames
        result = 31 * result + outputFrames
        return result
    }
}
