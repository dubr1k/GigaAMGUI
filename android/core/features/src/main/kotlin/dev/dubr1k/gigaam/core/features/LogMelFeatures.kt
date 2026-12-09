package dev.dubr1k.gigaam.core.features

import org.jtransforms.fft.DoubleFFT_1D
import java.util.Arrays

/**
 * Лог-мел признаки GigaAM: 16 кГц, 64 мел-канала, окно 20 мс, шаг 10 мс,
 * `center=false`, окно Ханна, мощность 2, шкала HTK, затем `log(clamp(x, 1e-9, 1e9))`.
 *
 * Параметры повторяют `v3_e2e_rnnt.yaml` и `gigaam/preprocess.py`, потому что
 * расхождение в них меняет текст распознавания, а не только форму массива.
 * Класс не потокобезопасен: один экземпляр — один поток расчёта.
 */
class LogMelFeatures(
    val sampleRate: Int = SAMPLE_RATE,
    val nMels: Int = N_MELS,
    val nFft: Int = N_FFT,
    val winLength: Int = WIN_LENGTH,
    val hopLength: Int = HOP_LENGTH,
) {
    private val nFreqs = nFft / 2 + 1
    private val window = MelFilterBank.hannWindow(winLength)
    private val filterBank = MelFilterBank(sampleRate, nMels, nFft).weights

    init {
        require(winLength <= nFft) { "winLength ($winLength) не может быть больше nFft ($nFft)" }
        require(hopLength > 0) { "hopLength должен быть положительным" }
    }

    /** Число кадров, которое вернёт [extract] для такого количества сэмплов. */
    fun frameCount(sampleCount: Int): Int = MelFilterBank.frameCount(sampleCount, nFft, hopLength)

    /**
     * Считает признаки: массив кадров, в каждом [nMels] значений.
     * Вход — моно 16 кГц, значения в диапазоне −1…1.
     */
    fun extract(samples: FloatArray): Array<FloatArray> {
        val frames = frameCount(samples.size)
        if (frames == 0) return emptyArray()

        val fft = DoubleFFT_1D(nFft.toLong())
        val buffer = DoubleArray(nFft)
        val power = DoubleArray(nFreqs)
        val result = Array(frames) { FloatArray(nMels) }

        for (frame in 0 until frames) {
            val offset = frame * hopLength
            Arrays.fill(buffer, 0.0)
            for (i in 0 until winLength) {
                buffer[i] = samples[offset + i] * window[i]
            }

            fft.realForward(buffer)
            // Раскладка realForward: buffer[0] — постоянная составляющая,
            // buffer[1] — Найквист, дальше пары (Re, Im) для k = 1 … nFft/2−1.
            power[0] = buffer[0] * buffer[0]
            for (k in 1 until nFft / 2) {
                val re = buffer[2 * k]
                val im = buffer[2 * k + 1]
                power[k] = re * re + im * im
            }
            power[nFft / 2] = buffer[1] * buffer[1]

            val target = result[frame]
            for (mel in 0 until nMels) {
                val weights = filterBank[mel]
                var sum = 0.0
                for (bin in 0 until nFreqs) {
                    sum += power[bin] * weights[bin]
                }
                target[mel] = MelFilterBank.scale(sum)
            }
        }

        return result
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val N_MELS = 64
        const val N_FFT = 320
        const val WIN_LENGTH = 320
        const val HOP_LENGTH = 160
    }
}
