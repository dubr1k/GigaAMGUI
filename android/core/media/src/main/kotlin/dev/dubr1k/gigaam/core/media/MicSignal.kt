package dev.dubr1k.gigaam.core.media

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class MicSource { AUTO, MIC, RECOGNITION, RAW }

data class MicSettings(
    val source: MicSource = MicSource.AUTO,
    val autoGain: Boolean = true,
    val gainDb: Int = 0,
    val autoThreshold: Boolean = true,
    val thresholdDb: Int = -48,
) {
    fun bounded() = copy(gainDb = gainDb.coerceIn(0, 24), thresholdDb = thresholdDb.coerceIn(-72, -18))
}

/** Вход и фон измерены до усиления, порог и уровень Live — после. */
data class MicReading(
    val inputDb: Int,
    val noiseDb: Int,
    val levelDb: Int,
    val thresholdDb: Int,
    val gainDb: Int,
    val limited: Boolean,
    val speech: Boolean,
    val scale: Float,
)

/** Один экземпляр на непрерывный участок захвата. Обычный шаг AudioRecord — 100 мс. */
class MicDetector {
    private var noise = 0.0006f
    private var envelope = 0f
    private var speaking = false
    private val history = FloatArray(40)
    private var position = 0
    private var filled = 0

    // Подавляем только почти чистые сетевые тоны. Голос на той же основной
    // частоте содержит обертоны. Ручной порог оставляет выбор пользователю.
    private fun mainsTone(pcm: ShortArray, count: Int, power: Double): Boolean {
        if (count < 800 || power == 0.0) return false
        for (hz in MAINS) {
            val coefficient = 2.0 * kotlin.math.cos(2.0 * Math.PI * hz / 16000)
            var a = 0.0
            var b = 0.0
            for (i in 0 until count) {
                val next = pcm[i] + coefficient * a - b
                b = a
                a = next
            }
            if (2 * (a * a + b * b - coefficient * a * b) >= 0.97 * count * power) return true
        }
        return false
    }

    private companion object { val MAINS = intArrayOf(50, 60, 100, 120) }

    fun inspect(pcm: ShortArray, count: Int, settings: MicSettings): MicReading {
        var power = 0.0
        var peak = 0
        var crossings = 0
        for (i in 0 until count) {
            val sample = pcm[i].toInt()
            if (i > 0 && (sample < 0) != (pcm[i - 1] < 0)) crossings++
            power += sample.toDouble() * sample
            peak = maxOf(peak, abs(sample))
        }
        val rms = sqrt(power / count.coerceAtLeast(1)).toFloat() / 32768f
        // Широкополосный фон на старте: много смен знака, в отличие от гласных.
        // Не ждём калибровки, если человек начал говорить сразу.
        val broadband = count >= 320 && crossings > count * 0.32f
        if (filled == 0 && broadband) noise = rms.coerceAtLeast(0.0001f)
        // Нижний дециль за 4 секунды. Не обучаемся на протяжном голосе:
        // поднимать оценку могут фоновые блоки и широкополосный шум.
        history[position] = if (!broadband && rms > noise * 1.65f) noise else rms
        position = (position + 1) % history.size
        filled = minOf(filled + 1, history.size)
        val low = history.copyOf(filled).apply { sort() }[filled / 10].coerceAtLeast(0.0001f)
        noise += (low - noise) * if (low < noise) 0.5f else 0.12f
        // Быстрая атака и медленный спад, чтобы гласные не раскачивали усиление.
        envelope = maxOf(rms, envelope * 0.92f)
        val gain = if (settings.autoGain) (-22 - db(envelope)).coerceIn(0, 24)
            else settings.gainDb.coerceIn(0, 24)
        val requested = amplitude(gain)
        val scale = minOf(requested, 0.98f * 32768f / peak.coerceAtLeast(1))
        val level = rms * scale
        val threshold = if (settings.autoThreshold) {
            // Сравниваем с фоном того же тракта. Гистерезис удерживает окончания слов.
            maxOf(0.0007f, noise * if (speaking) 1.65f else 2.4f) * scale
        } else amplitude(settings.thresholdDb.coerceIn(-72, -18))
        speaking = level >= threshold && !(settings.autoThreshold && crossings in 1..(count / 50) && mainsTone(pcm, count, power))
        return MicReading(db(rms), db(noise), db(level), db(threshold), gain, scale < requested, speaking, scale)
    }

    private fun db(value: Float) = (20f * log10(value.coerceAtLeast(0.00001f))).roundToInt()
    private fun amplitude(db: Int) = 10f.pow(db / 20f)
}