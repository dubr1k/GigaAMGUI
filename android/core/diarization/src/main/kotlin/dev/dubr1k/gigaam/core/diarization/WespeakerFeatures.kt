package dev.dubr1k.gigaam.core.diarization

import org.jtransforms.fft.DoubleFFT_1D
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Kaldi-признаки WeSpeaker: 16 кГц, окно 400 сэмплов, шаг 160, n_fft 512,
 * окно Хамминга, преэмфаза 0,97, вычитание постоянной составляющей, 80
 * мел-каналов и `log(max(x, eps))`.
 *
 * Мел-матрица не считается на месте, а лежит ресурсом: она снята из
 * `onnx-asr` (`fbanks.npz["wespeaker"]`) — ровно та, на которой обучался
 * эмбеддер. Пересчёт «по формуле» дал бы другой фильтрбанк и сдвинул
 * эмбеддинги, а вместе с ними и кластеризацию.
 */
class WespeakerFeatures(
    private val sampleRate: Int = SAMPLE_RATE,
    private val windowLength: Int = WINDOW,
    private val hopLength: Int = HOP,
    private val nFft: Int = N_FFT,
    private val melBins: Int = MEL_BINS,
) {
    private val nFreqs = nFft / 2 + 1
    private val window = FloatArray(windowLength) { index ->
        (0.54 - 0.46 * kotlin.math.cos(2.0 * Math.PI * index / (windowLength - 1))).toFloat()
    }
    private val filterBank: Array<FloatArray> = loadFilterBank()

    // Пропускаем нулевые веса, сохраняя порядок суммирования по частотам.
    private val activeBins = Array(nFreqs) { freq ->
        filterBank[freq].indices.filter { filterBank[freq][it] != 0f }.toIntArray()
    }

    init {
        require(sampleRate == SAMPLE_RATE) { "ожидалась частота $SAMPLE_RATE, получено $sampleRate" }
    }

    /** Число кадров при `snip_edges=true`: кадр целиком внутри сигнала. */
    fun frameCount(sampleCount: Int): Int =
        if (sampleCount < windowLength) 0 else 1 + (sampleCount - windowLength) / hopLength

    /**
     * Признаки: кадры × 80. Вектор языка не нужен, дизеринг выключен —
     * так же, как в `onnx-asr` для wespeaker.
     */
    fun extract(samples: FloatArray): Array<FloatArray> {
        val frames = frameCount(samples.size)
        if (frames == 0) return emptyArray()

        val fft = DoubleFFT_1D(nFft.toLong())
        val buffer = DoubleArray(nFft)
        val spectrum = DoubleArray(nFreqs)
        val result = Array(frames) { FloatArray(melBins) }

        for (frame in 0 until frames) {
            val offset = frame * hopLength
            var mean = 0.0
            for (i in 0 until windowLength) mean += samples[offset + i]
            mean /= windowLength

            // Преэмфаза применяется к сигналу без DC, край берётся «как есть».
            var previous = (samples[offset] - mean).toFloat()
            for (i in 0 until windowLength) {
                val current = (samples[offset + i] - mean).toFloat()
                val emphasised = if (i == 0) current else current - PREEMPHASIS * previous
                previous = current
                buffer[i] = (emphasised * window[i]).toDouble()
            }
            for (i in windowLength until nFft) buffer[i] = 0.0

            fft.realForward(buffer)
            spectrum[0] = buffer[0] * buffer[0]
            spectrum[nFft / 2] = buffer[1] * buffer[1]
            for (k in 1 until nFft / 2) {
                val re = buffer[2 * k]
                val im = buffer[2 * k + 1]
                spectrum[k] = re * re + im * im
            }

            val mel = result[frame]
            for (freq in 0 until nFreqs) {
                val weights = filterBank[freq]
                val power = spectrum[freq]
                for (bin in activeBins[freq]) mel[bin] += (weights[bin] * power).toFloat()
            }
            for (bin in 0 until melBins) {
                mel[bin] = kotlin.math.ln(kotlin.math.max(mel[bin], EPS))
            }
        }
        return result
    }

    /** Средняя мел-энергия по кадрам вычитается: это часть контраста wespeaker. */
    fun subtractMean(features: Array<FloatArray>): Array<FloatArray> {
        if (features.isEmpty()) return features
        val bins = features[0].size
        val means = DoubleArray(bins)
        for (frame in features) {
            for (bin in 0 until bins) means[bin] += frame[bin]
        }
        for (bin in 0 until bins) means[bin] /= features.size
        return Array(features.size) { index ->
            FloatArray(bins) { bin -> (features[index][bin] - means[bin]).toFloat() }
        }
    }

    private fun loadFilterBank(): Array<FloatArray> {
        val stream = javaClass.classLoader?.getResourceAsStream(RESOURCE)
            ?: error("нет ресурса $RESOURCE")
        val bytes = stream.use { it.readBytes() }
        val expected = nFreqs * melBins * 4
        require(bytes.size == expected) {
            "$RESOURCE: ожидалось $expected байт для $nFreqs×$melBins, получено ${bytes.size}"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Матрица лежит как (частоты × мел), как её использует onnx-asr:
        // spectrum (frames, 257) умножается на fbanks (257, 80).
        return Array(nFreqs) {
            FloatArray(melBins) { buffer.float }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW = 400
        const val HOP = 160
        const val N_FFT = 512
        const val MEL_BINS = 80
        const val PREEMPHASIS = 0.97f
        private const val EPS = 1.1920929E-7f
        private const val RESOURCE = "wespeaker_fbank.f32"
    }
}
