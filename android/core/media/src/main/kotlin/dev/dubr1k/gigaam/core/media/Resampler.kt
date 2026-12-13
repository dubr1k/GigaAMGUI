package dev.dubr1k.gigaam.core.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Пересчёт частоты дискретизации в 16 кГц для энкодера GigaAM.
 *
 * Оконная sinc-интерполяция: таблица ядра по фазам, окно Кайзера, срез полосы
 * при понижении частоты. Побитового совпадения с ffmpeg или torchaudio здесь не
 * требуется и не достигается — требуется не испортить сигнал, поэтому критерий
 * в тестах задан через отношение сигнал/шум на синусах и на реальной записи.
 *
 * Класс не потокобезопасен: таблица ядра одна на экземпляр.
 */
class Resampler(
    private val taps: Int = DEFAULT_TAPS,
    private val phases: Int = DEFAULT_PHASES,
    private val rolloff: Double = DEFAULT_ROLLOFF,
    private val kaiserBeta: Double = DEFAULT_KAISER_BETA,
) {
    init {
        require(taps >= 8 && taps % 2 == 0) { "taps должно быть чётным и не меньше 8" }
        require(phases >= 16) { "phases должно быть не меньше 16" }
        require(rolloff in 0.5..1.0) { "rolloff должен быть в диапазоне 0.5…1.0" }
    }

    fun resample(input: FloatArray, fromRate: Int, toRate: Int): AudioClip {
        require(fromRate > 0 && toRate > 0) { "частоты должны быть положительными" }
        if (fromRate == toRate || input.isEmpty()) {
            return AudioClip(input.copyOf(), toRate)
        }

        val ratio = toRate.toDouble() / fromRate
        val cutoff = minOf(1.0, ratio) * rolloff
        val kernel = buildKernel(cutoff)
        val outputLength = maxOf(1, (input.size * ratio).roundToInt())
        val output = FloatArray(outputLength)
        val half = taps / 2

        for (index in 0 until outputLength) {
            val position = index / ratio
            val base = position.toInt()
            val fraction = position - base
            val phase = ((fraction * phases).toInt()).coerceIn(0, phases - 1)
            val weights = kernel[phase]

            var sum = 0.0
            for (tap in 0 until taps) {
                val sampleIndex = base - half + 1 + tap
                if (sampleIndex < 0 || sampleIndex >= input.size) continue
                sum += input[sampleIndex] * weights[tap]
            }
            output[index] = sum.toFloat()
        }

        return AudioClip(output, toRate)
    }

    /** По одному потоку на дорожку. Фаза считается от начала записи, не от границы буфера. */
    inner class Stream(fromRate: Int, toRate: Int, private val emit: (Float) -> Unit) {
        init { require(fromRate > 0 && toRate > 0) }

        private val ratio = toRate.toDouble() / fromRate
        private val kernel = if (fromRate == toRate) null else buildKernel(minOf(1.0, ratio) * rolloff)
        private val ring = FloatArray(taps + kotlin.math.ceil(0.5 / ratio).toInt())
        private var received = 0L
        private var produced = 0L
        private var finished = false

        fun append(values: FloatArray) {
            check(!finished)
            if (kernel == null) {
                for (value in values) emit(value)
                return
            }
            for (value in values) {
                ring[(received % ring.size).toInt()] = value
                received++
                // Ждём правую половину фильтра. При сильном прореживании
                // последний сэмпл должен также войти в округлённую длину.
                while ((produced / ratio).toLong() + taps / 2 < received &&
                    produced < maxOf(1L, (received * ratio).roundToLong())) {
                    emitNext()
                }
            }
        }

        fun finish() {
            check(!finished)
            finished = true
            if (kernel == null || received == 0L) return
            val length = maxOf(1L, (received * ratio).roundToLong())
            while (produced < length) emitNext()
        }

        private fun emitNext() {
            val position = produced / ratio
            val base = position.toLong()
            val phase = ((position - base) * phases).toInt().coerceIn(0, phases - 1)
            val weights = checkNotNull(kernel)[phase]
            var sum = 0.0
            var slot = ((base - taps / 2 + 1 + ring.size) % ring.size).toInt()
            for (tap in 0 until taps) {
                val sample = base - taps / 2 + 1 + tap
                if (sample >= 0 && sample < received) sum += ring[slot] * weights[tap]
                if (++slot == ring.size) slot = 0
            }
            emit(sum.toFloat())
            produced++
        }
    }

    /** Ядро по фазам: [phases][taps], сумма весов в каждой строке равна 1. */
    private fun buildKernel(cutoff: Double): Array<DoubleArray> {
        val half = taps / 2
        val kernel = Array(phases) { DoubleArray(taps) }
        for (phase in 0 until phases) {
            val fraction = phase.toDouble() / phases
            var sum = 0.0
            for (tap in 0 until taps) {
                val x = (tap - half + 1) - fraction
                val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * cutoff * x) / (PI * cutoff * x)
                val windowArgument = x / half
                val window = if (abs(windowArgument) >= 1.0) 0.0 else kaiser(windowArgument)
                val weight = cutoff * sinc * window
                kernel[phase][tap] = weight
                sum += weight
            }
            if (sum != 0.0) {
                for (tap in 0 until taps) kernel[phase][tap] /= sum
            }
        }
        return kernel
    }

    private fun kaiser(normalized: Double): Double {
        val value = 1.0 - normalized * normalized
        if (value <= 0.0) return 0.0
        return besselI0(kaiserBeta * sqrt(value)) / besselI0(kaiserBeta)
    }

    /** Функция Бесселя первого рода нулевого порядка (ряд по степеням). */
    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        val halfX = x / 2.0
        for (k in 1..32) {
            term *= (halfX / k) * (halfX / k)
            sum += term
            if (term < 1e-12 * sum) break
        }
        return sum
    }

    companion object {
        const val DEFAULT_TAPS = 48
        const val DEFAULT_PHASES = 512
        const val DEFAULT_ROLLOFF = 0.94
        const val DEFAULT_KAISER_BETA = 8.6

        /** Частота, на которой работает энкодер GigaAM. */
        const val TARGET_RATE = 16_000
    }
}
