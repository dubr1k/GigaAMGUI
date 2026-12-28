package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.media.PcmSource

/**
 * Детектор речи: по моно-сигналу отдаёт вероятность речи на кадр.
 *
 * Частота кадров задаётся реализацией; VAD-сегментация работает с массивом
 * вероятностей и шагом кадра, поэтому на тестах детектор подменяется
 * тривиальной реализацией без ONNX.
 */
interface VadDetector {
    /** Время в секундах на кадр (шаг кадрирования). */
    val frameDurationSeconds: Double

    fun speechProbabilities(clip: PcmSource): FloatArray
}
