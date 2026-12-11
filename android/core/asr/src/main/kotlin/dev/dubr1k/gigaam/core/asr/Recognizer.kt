package dev.dubr1k.gigaam.core.asr

/**
 * Распознаватель одного окна признаков. Под интерфейсом живут CTC и RNNT:
 * остальной пайплайн не должен знать, какая модель внутри.
 */
interface Recognizer {
    fun recognize(features: Array<FloatArray>): RecognitionResult
}
