package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.net.Uri
import dev.dubr1k.gigaam.audio.PlatformAudioDecoder
import dev.dubr1k.gigaam.core.asr.GigaAmCtcRecognizer
import dev.dubr1k.gigaam.core.asr.SileroVad
import dev.dubr1k.gigaam.core.asr.TranscriptionPipeline
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.VadDetector
import dev.dubr1k.gigaam.core.asr.Vocabulary
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.models.ModelStore

/**
 * Боевой движок приложения: декодер платформы, Silero VAD и GigaAM CTC.
 *
 * Модели загружаются лениво — при первом файле, а не при старте: 225 МБ
 * весов не должны влиять на время запуска и на память до первой задачи.
 */
class TranscriptionEngine(
    context: Context,
    private val models: ModelStore,
) : AutoCloseable {

    private val decoder = PlatformAudioDecoder(context)
    private var recognizer: GigaAmCtcRecognizer? = null
    private var vad: SileroVad? = null
    private var pipeline: TranscriptionPipeline? = null

    @Synchronized
    fun decode(uri: Uri): AudioClip = decoder.decode(uri)

    @Synchronized
    fun transcribe(clip: AudioClip, onProgress: (Double) -> Unit): Transcript =
        (pipeline ?: buildPipeline().also { pipeline = it }).transcribe(clip, onProgress)

    private fun buildPipeline(): TranscriptionPipeline {
        val missing = models.missing()
        check(missing.isEmpty()) {
            "Не установлены модели: ${missing.joinToString(", ") { it.name }}. " +
                "Скопируйте их в папку ${models.ensureDirectory().absolutePath}"
        }

        val vocabulary = Vocabulary.parse(models.asrVocabulary.readText())
        val ctc = GigaAmCtcRecognizer(models.asrModel.absolutePath, vocabulary)
        recognizer = ctc

        val vadDetector: VadDetector? = if (models.vadModel.isFile) {
            SileroVad(models.vadModel.absolutePath, intraOpThreads = 1).also { vad = it }
        } else {
            null
        }

        return TranscriptionPipeline(
            recognizer = ctc,
            vad = vadDetector,
            sampleRate = Resampler.TARGET_RATE,
        )
    }

    override fun close() {
        runCatching { recognizer?.close() }
        runCatching { vad?.close() }
        recognizer = null
        vad = null
        pipeline = null
    }
}
