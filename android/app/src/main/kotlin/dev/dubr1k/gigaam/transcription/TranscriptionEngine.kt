package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.net.Uri
import dev.dubr1k.gigaam.audio.PlatformAudioDecoder
import dev.dubr1k.gigaam.core.asr.GigaAmCtcRecognizer
import dev.dubr1k.gigaam.core.asr.GigaAmRnntRecognizer
import dev.dubr1k.gigaam.core.asr.Recognizer
import dev.dubr1k.gigaam.core.asr.SileroVad
import dev.dubr1k.gigaam.core.asr.TranscriptionPipeline
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.VadDetector
import dev.dubr1k.gigaam.core.asr.Vocabulary
import dev.dubr1k.gigaam.core.diarization.Diarizer
import dev.dubr1k.gigaam.core.diarization.withSpeakers
import dev.dubr1k.gigaam.core.models.AsrModelKind
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.models.ModelStore

/**
 * Боевой движок приложения: декодер платформы, Silero VAD и выбранная модель.
 *
 * Модели загружаются лениво — при первом файле, а не при старте: сотни
 * мегабайт весов не должны влиять на время запуска и на память до первой
 * задачи. Смена модели сбрасывает движок: старые сессии ONNX закрываются,
 * иначе два набора весов остаются в памяти одновременно.
 */
class TranscriptionEngine(
    context: Context,
    private val root: java.io.File,
    private val specProvider: () -> dev.dubr1k.gigaam.core.models.AsrModelSpec,
    /** Включена ли диаризация: без моделей флаг ничего не даёт. */
    private val diarizationEnabled: () -> Boolean = { false },
    /** Пути к моделям диаризации, если они на диске. */
    private val diarizationPaths: () -> Pair<String, String>? = { null },
) : AutoCloseable {

    private val decoder = PlatformAudioDecoder(context)
    private var recognizer: Recognizer? = null
    private var vad: SileroVad? = null
    private var pipeline: TranscriptionPipeline? = null

    @Synchronized
    fun decode(uri: Uri): AudioClip = decoder.decode(uri)

    @Synchronized
    fun transcribe(clip: AudioClip, onProgress: (Double) -> Unit): Transcript {
        // Модель могли сменить между файлами: старые сессии не должны
        // оставаться в памяти рядом с новыми.
        if (builtFor != specProvider().key) reset()
        val transcript = (pipeline ?: buildPipeline().also { pipeline = it }).transcribe(clip, onProgress)
        return withSpeakers(clip, transcript)
    }

    /**
     * Диаризация идёт после распознавания: сначала текст с таймкодами, потом
     * голоса. Если моделей нет или флаг выключен, возвращается исходный текст
     * без подписей — распознавание от этого не страдает.
     */
    private fun withSpeakers(clip: AudioClip, transcript: Transcript): Transcript {
        if (!diarizationEnabled()) return transcript
        val paths = diarizationPaths() ?: return transcript

        val speakerEngine = diarizer ?: Diarizer(
            segmentationPath = paths.first,
            embeddingPath = paths.second,
        ).also { diarizer = it }

        val turns = speakerEngine.diarize(clip.samples, clip.sampleRate)
        return if (turns.isEmpty()) transcript else transcript.withSpeakers(turns)
    }

    private var builtFor: String? = null
    private var diarizer: Diarizer? = null

    private fun buildPipeline(): TranscriptionPipeline {
        val spec = specProvider()
        val models = ModelStore(root, spec)
        val missing = models.missing()
        check(missing.isEmpty()) {
            "Не установлены модели: ${missing.joinToString(", ") { it.name }}. " +
                "Скачайте их на экране моделей или скопируйте в ${models.ensureDirectory().absolutePath}"
        }

        val vocabulary = Vocabulary.parse(models.vocabulary.readText())

        val engine: Recognizer = when (spec.kind) {
            AsrModelKind.CTC -> GigaAmCtcRecognizer(models.primary.absolutePath, vocabulary)

            AsrModelKind.RNNT -> GigaAmRnntRecognizer(
                encoderPath = models.primary.absolutePath,
                advancePath = checkNotNull(models.advance) { "у ${spec.title} нет шага RNN-T" }.absolutePath,
                vocabulary = vocabulary,
                languageSlots = spec.languageSlots,
            )
        }
        recognizer = engine

        val vadDetector: VadDetector? = if (models.vadModel.isFile) {
            SileroVad(models.vadModel.absolutePath, intraOpThreads = 1).also { vad = it }
        } else {
            null
        }

        builtFor = spec.key
        return TranscriptionPipeline(
            recognizer = engine,
            vad = vadDetector,
            sampleRate = Resampler.TARGET_RATE,
        )
    }

    /** Сбросить загруженные сессии: нужно после смены модели. */
    @Synchronized
    fun reset() {
        runCatching { (recognizer as? AutoCloseable)?.close() }
        runCatching { vad?.close() }
        recognizer = null
        vad = null
        pipeline = null
        builtFor = null
        runCatching { diarizer?.close() }
        diarizer = null
    }

    override fun close() = reset()
}
