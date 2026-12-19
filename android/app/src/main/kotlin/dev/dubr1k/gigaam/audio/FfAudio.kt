package dev.dubr1k.gigaam.audio

import dev.dubr1k.gigaam.core.media.PcmSpool

/** Читает открытый дескриптор синхронно. Владелец закрывает его после вызова. */
internal object FfAudio {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("ffaudio")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    const val NO_TRACK = -2
    external fun decode(descriptor: Int, track: Int, sink: PcmSpool): Int
    external fun decodeWithTrack(descriptor: Int, track: Int, sink: PcmSpool, selectedTrackOut: IntArray): Int

    /** Декодировать и вернуть `(status, actualAudioTrackIndex1Based)`. */
    fun decodeReportingTrack(descriptor: Int, track: Int, sink: PcmSpool): Pair<Int, Int> {
        val out = IntArray(1)
        val status = try {
            decodeWithTrack(descriptor, track, sink, out)
        } catch (_: UnsatisfiedLinkError) {
            out[0] = if (track > 0) track else 1
            decode(descriptor, track, sink)
        }
        val actualTrack = if (out[0] > 0) out[0] else if (track > 0) track else 1
        return status to actualTrack
    }
}
