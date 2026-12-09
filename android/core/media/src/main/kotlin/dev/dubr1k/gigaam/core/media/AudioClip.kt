package dev.dubr1k.gigaam.core.media

/**
 * Монофонический фрагмент аудио в диапазоне −1…1.
 *
 * Частота дискретизации хранится рядом с сэмплами, потому что дальше по
 * пайплайну она должна быть именно 16 000 Гц: энкодер GigaAM обучен на ней.
 */
data class AudioClip(
    val samples: FloatArray,
    val sampleRate: Int,
) {
    val durationSeconds: Double get() = samples.size.toDouble() / sampleRate

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioClip) return false
        return sampleRate == other.sampleRate && samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int = 31 * samples.contentHashCode() + sampleRate
}
