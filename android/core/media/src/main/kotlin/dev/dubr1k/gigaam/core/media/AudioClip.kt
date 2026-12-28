package dev.dubr1k.gigaam.core.media

/** Моно PCM. Один потребитель, диапазоны [from, to), владелец закрывает после всех проходов. */
interface PcmSource : java.io.Closeable {
    val sampleRate: Int
    val sampleCount: Int
    val durationSeconds: Double get() = sampleCount.toDouble() / sampleRate
    fun read(from: Int, to: Int): FloatArray
}

/**
 * Монофонический фрагмент аудио в диапазоне −1…1.
 *
 * Частота дискретизации хранится рядом с сэмплами, потому что дальше по
 * пайплайну она должна быть именно 16 000 Гц: энкодер GigaAM обучен на ней.
 */
data class AudioClip(
    val samples: FloatArray,
    override val sampleRate: Int,
) : PcmSource {
    override val sampleCount: Int get() = samples.size
    override fun read(from: Int, to: Int) = samples.copyOfRange(from, to)
    override fun close() = Unit

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioClip) return false
        return sampleRate == other.sampleRate && samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int = 31 * samples.contentHashCode() + sampleRate
}
