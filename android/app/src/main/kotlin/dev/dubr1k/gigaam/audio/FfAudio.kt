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
}
