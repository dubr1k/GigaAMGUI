package dev.dubr1k.gigaam.core.features

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/**
 * Мел-фильтрбанк в шкале HTK без нормировки — копия `torchaudio.functional.melscale_fbanks`
 * с параметрами GigaAM (`mel_scale="htk"`, `norm=None`).
 *
 * Фильтры считаются один раз при создании объекта: набор зависит только от частоты
 * дискретизации, числа мел-каналов и размера БПФ.
 */
internal class MelFilterBank(
    sampleRate: Int,
    nMels: Int,
    nFft: Int,
    private val fMin: Double = 0.0,
    private val fMax: Double? = null,
) {
    private val upperFrequency: Double = fMax ?: (sampleRate / 2.0)
    private val nFreqs = nFft / 2 + 1

    /** Строки — мел-каналы, столбцы — частотные бины. */
    val weights: Array<DoubleArray> = build(sampleRate, nMels)

    private fun build(sampleRate: Int, nMels: Int): Array<DoubleArray> {
        val allFreqs = DoubleArray(nFreqs) { index ->
            index * (sampleRate / 2.0) / (nFreqs - 1)
        }

        val melMin = hzToMel(fMin)
        val melMax = hzToMel(upperFrequency)
        val melPoints = DoubleArray(nMels + 2) { index ->
            melMin + index * (melMax - melMin) / (nMels + 1)
        }
        val hzPoints = DoubleArray(nMels + 2) { index -> melToHz(melPoints[index]) }

        return Array(nMels) { mel ->
            val left = hzPoints[mel]
            val center = hzPoints[mel + 1]
            val right = hzPoints[mel + 2]
            DoubleArray(nFreqs) { bin ->
                val freq = allFreqs[bin]
                val down = (freq - left) / (center - left)
                val up = (right - freq) / (right - center)
                val value = min(down, up)
                if (value > 0.0) value else 0.0
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)

    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    companion object {
        /** Число кадров при `center=false`: как в `torch.stft`. */
        fun frameCount(sampleCount: Int, nFft: Int, hopLength: Int): Int =
            if (sampleCount < nFft) 0 else 1 + (sampleCount - nFft) / hopLength

        /** Окно Ханна в периодической форме — умолчание `torch.hann_window`. */
        fun hannWindow(length: Int): DoubleArray = DoubleArray(length) { index ->
            0.5 - 0.5 * cos(2.0 * PI * index / length)
        }

        /** `SpecScaler` из `gigaam/preprocess.py`: `log(clamp(x, 1e-9, 1e9))`. */
        fun scale(value: Double): Float = ln(value.coerceIn(1e-9, 1e9)).toFloat()

        fun ceilDiv(value: Int, divisor: Int): Int = ceil(value.toDouble() / divisor).toInt()
    }
}
