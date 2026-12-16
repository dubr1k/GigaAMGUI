package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import android.content.Context
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.AudioImport
import dev.dubr1k.gigaam.core.asr.GigaAmCtcRecognizer
import dev.dubr1k.gigaam.core.asr.GigaAmRnntRecognizer
import dev.dubr1k.gigaam.core.asr.GigaAmV3RnntRecognizer
import dev.dubr1k.gigaam.core.asr.Recognizer
import dev.dubr1k.gigaam.core.asr.SileroVad
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.asr.TranscriptionPipeline
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.VadDetector
import dev.dubr1k.gigaam.core.asr.Vocabulary
import dev.dubr1k.gigaam.core.diarization.Diarizer
import dev.dubr1k.gigaam.core.diarization.alignSpeakers
import dev.dubr1k.gigaam.core.models.AsrModelKind
import dev.dubr1k.gigaam.core.models.AsrModelSpec
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrEngine
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.core.media.WavDecoder
import dev.dubr1k.gigaam.models.ModelStore
import dev.dubr1k.gigaam.text.LocalizedError

/** Снимок выбора при запуске задачи; те же веса и подпись используются для всей очереди. */
data class JobModel(val spec: AsrModelSpec, val tinyLanguage: String? = null) {
    val label: String = if (spec.title.endsWith(spec.kindLabel)) spec.title else "${spec.title} (${spec.kindLabel})"
}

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
    root: java.io.File,
    /** Пути к моделям диаризации, если они на диске. */
    private val diarizationPaths: () -> Pair<String, String>? = { null },
    private val currentRoot: () -> java.io.File = { root },
) : AutoCloseable {

    private val decoder = AudioImport(context)
    private var recognizer: Recognizer? = null
    private var vad: SileroVad? = null
    private var pipeline: TranscriptionPipeline? = null

    @Synchronized
    /**
     * Запись диктофона — это уже WAV 16 кГц моно, её не нужно прогонять через
     * MediaExtractor: читаем заголовок и берём образцы как есть.
     */
    fun decode(source: QueuedFile): AudioClip {
        val recorded = source.file
        if (recorded == null) return decoder.decode(source.uri)

        val clip = WavDecoder().decode(recorded.readBytes())
        if (clip.sampleRate == Resampler.TARGET_RATE) return clip
        return Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE)
    }

    @Synchronized
    fun transcribe(model: JobModel, clip: AudioClip, listener: TranscriptionListener? = null): Transcript {
        if (builtFor != model) reset()

        return if (model.spec.kind == AsrModelKind.TINY_ASR) {
            val engine = tinyAsr ?: buildTiny(model).also {
                tinyAsr = it
                builtFor = model
            }
            engine.transcribe(clip.samples, clip.samples.size.toDouble() / clip.sampleRate, listener)
        } else {
            val engine = pipeline ?: buildPipeline(model.spec).also {
                pipeline = it
                builtFor = model
            }
            engine.transcribe(clip, listener)
        }
    }

    /**
     * TinyASR идёт мимо общего пайплайна: он работает по звуку и сам режет
     * файл по тишине и концам реплик, поэтому признаки ему не нужны.
     */
    private fun buildTiny(model: JobModel): TinyAsrEngine {
        val models = ModelStore(currentRoot(), model.spec)
        val missing = models.missing()
        if (missing.isNotEmpty()) {
            throw LocalizedError(
                R.string.error_models_missing,
                listOf(missing.joinToString(", ") { it.name }, models.ensureDirectory().absolutePath),
            )
        }

        return TinyAsrEngine(
            asrBytes = models.primary.readBytes(),
            vadBytes = (models.extra ?: throw LocalizedError(R.string.error_tinyasr_no_vad)).readBytes(),
            threads = TINY_THREADS,
            languages = model.tinyLanguage,
        )
    }

    @Synchronized
    fun assignSpeakers(
        model: JobModel,
        clip: AudioClip,
        transcript: Transcript,
        count: Int?,
        progress: (SpeakerProgress) -> Unit,
    ): Transcript {
        val paths = diarizationPaths() ?: throw LocalizedError(R.string.diarization_requires_download)
        val speakerEngine = diarizer ?: Diarizer(
            segmentationPath = paths.first,
            embeddingPath = paths.second,
        ).also { diarizer = it }

        val turns = speakerEngine.diarize(clip.samples, clip.sampleRate, count, progress)
        if (turns.isEmpty()) return transcript
        return transcript.alignSpeakers(turns, prefixes = { segment, fractions ->
            progress(SpeakerProgress(dev.dubr1k.gigaam.core.diarization.SpeakerStage.ASSIGNMENT))
            if (model.spec.kind != AsrModelKind.RNNT || model.spec.splitRnnt) null else {
                if (builtFor != model) reset()
                val engine = pipeline ?: buildPipeline(model.spec).also { pipeline = it; builtFor = model }
                engine.prefixTexts(clip, segment, fractions)
            }
        }) { span ->
            progress(SpeakerProgress(dev.dubr1k.gigaam.core.diarization.SpeakerStage.ASSIGNMENT))
            val from = (span.startSeconds * clip.sampleRate).toInt().coerceIn(0, clip.samples.size)
            val to = (span.endSeconds * clip.sampleRate).toInt().coerceIn(from, clip.samples.size)
            if (from == to) "" else transcribe(model, AudioClip(clip.samples.copyOfRange(from, to), clip.sampleRate)).text
        }
    }

    private var builtFor: JobModel? = null
    private var diarizer: Diarizer? = null
    private var tinyAsr: TinyAsrEngine? = null

    private fun buildPipeline(spec: AsrModelSpec): TranscriptionPipeline {
        val models = ModelStore(currentRoot(), spec)
        val missing = models.missing()
        if (missing.isNotEmpty()) {
            throw LocalizedError(
                R.string.error_models_missing,
                listOf(missing.joinToString(", ") { it.name }, models.ensureDirectory().absolutePath),
            )
        }

        val vocabularyFile = models.vocabulary
            ?: throw LocalizedError(R.string.error_no_vocabulary, listOf(models.spec.title))
        val vocabulary = Vocabulary.parse(vocabularyFile.readText())

        val engine: Recognizer = when (spec.kind) {
            AsrModelKind.CTC -> GigaAmCtcRecognizer(models.primary.absolutePath, vocabulary)

            AsrModelKind.RNNT -> if (spec.splitRnnt) {
                GigaAmV3RnntRecognizer(
                    encoderPath = models.primary.absolutePath,
                    decoderPath = (
                        models.decoder ?: throw LocalizedError(R.string.error_no_predictor, listOf(spec.title))
                        ).absolutePath,
                    jointPath = (
                        models.joint ?: throw LocalizedError(R.string.error_no_joint, listOf(spec.title))
                        ).absolutePath,
                    vocabulary = vocabulary,
                )
            } else {
                GigaAmRnntRecognizer(
                    encoderPath = models.primary.absolutePath,
                    advancePath = (
                        models.advance ?: throw LocalizedError(R.string.error_no_rnnt_step, listOf(spec.title))
                        ).absolutePath,
                    vocabulary = vocabulary,
                    languageSlots = spec.languageSlots,
                )
            }

            // Сюда управление не доходит: TinyASR идёт отдельным путём и по признакам не работает.
            AsrModelKind.TINY_ASR -> error("TinyASR распознаёт звук, а не признаки")
        }
        recognizer = engine

        val vadDetector: VadDetector? = if (models.vadModel.isFile) {
            SileroVad(models.vadModel.absolutePath, intraOpThreads = 1).also { vad = it }
        } else {
            null
        }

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
        runCatching { tinyAsr?.close() }
        tinyAsr = null
    }

    override fun close() = reset()

    private companion object {
        /** Столько потоков просит Rust-рантайм: на телефоне это big-кластер. */
        const val TINY_THREADS = 4
    }
}
