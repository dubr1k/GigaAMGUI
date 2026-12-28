package dev.dubr1k.gigaam

import dev.dubr1k.gigaam.audio.DecodedAudio
import dev.dubr1k.gigaam.audio.importAudioWithTrack
import dev.dubr1k.gigaam.audio.importAudio
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.text.LocalizedError
import org.junit.Assert.*
import org.junit.Test

class AudioImportTest {
    private val clip = AudioClip(floatArrayOf(0.5f), 16000)

    @Test fun automaticKeepsGoodAudioAndRetriesCodecFailureOrEmptyTrack() {
        assertSame(clip, importAudio(-1, { clip }) { error("unexpected fallback") })
        val attempts = mutableListOf<Int>()
        val fallback: (Int) -> AudioClip = { attempts.add(it); clip }
        assertSame(clip, importAudio(-1, { throw LocalizedError(R.string.error_codec) }, fallback))
        assertSame(clip, importAudio(-1, { AudioClip(FloatArray(0), 16000) }, fallback))
        assertEquals(listOf(0, 0), attempts)
    }

    @Test fun emptyPlatformSourceClosesBeforeFallbackAndActualTrackIsKept() {
        var closed = false
        val empty = object : PcmSource by AudioClip(floatArrayOf(), 16000) {
            override fun close() { closed = true }
        }
        val result = importAudioWithTrack(-1, { DecodedAudio(empty) }) { track ->
            assertTrue(closed)
            assertEquals(0, track)
            DecodedAudio(clip, 3, "ffmpeg")
        }
        assertEquals(3, result.audioTrackIndex)
        assertSame(clip, result.clip)
    }

    @Test(expected = InterruptedException::class)
    fun cancellationNeverFallsBack() {
        importAudio(-1, { throw InterruptedException() }) { error("unexpected retry") }
    }

    @Test fun manualTrackBypassesAndroid() {
        assertSame(clip, importAudio(2, { error("wrong track") }) { assertEquals(2, it); clip })
    }

    @Test fun memoryAndAccessFailuresAreNotRetried() {
        for (res in listOf(R.string.error_audio_too_long, R.string.error_open_file)) {
            try {
                importAudio(-1, { throw LocalizedError(res) }) { error("unexpected retry") }
                fail()
            } catch (error: LocalizedError) {
                assertEquals(res, error.messageRes)
            }
        }
    }
}
