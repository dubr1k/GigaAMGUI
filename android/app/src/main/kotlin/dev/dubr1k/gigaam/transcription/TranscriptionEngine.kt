package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.media.DecodeProgress
import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import android.content.Context
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.AudioImport
import dev.dubr1k.gigaam.audio.DecodedAudio
import dev.dubr1k.gigaam.core.asr.CtcWordAligner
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
import dev.dubr1k.gigaam.core.features.LogMelFeatures
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.core.media.WavDecoder
import dev.dubr1k.gigaam.models.ModelStore
import dev.dubr1k.gigaam.models.ModelDownloader
import dev.dubr1k.gigaam.core.models.ModelFile
import dev.dubr1k.gigaam.core.models.ModelVerifier
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
import dev.dubr1k.gigaam.recording.LiveWindowOutput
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

    private val cacheDir = context.cacheDir
    private val decoder = AudioImport(context)
    private var recognizer: Recognizer? = null
    private var vad: SileroVad? = null
    private var aligner: CtcWordAligner? = null
    private var pipeline: TranscriptionPipeline? = null

    @Synchronized
    fun decodeWithTrack(source: QueuedFile, onProgress: DecodeProgress = { _, _ -> }): DecodedAudio {
        val recorded = source.file ?: return decoder.decodeWithTrack(source.uri, onProgress = onProgress)
        val clip = PcmSpool.decode(cacheDir, Resampler(), Resampler.TARGET_RATE, onProgress = onProgress) {
            WavDecoder().appendRecording(recorded, it)
        }
        return DecodedAudio(clip = clip, audioTrackIndex = 1, decoderKind = "wav")
    }

    @Synchronized
    fun transcribe(model: JobModel, clip: PcmSource, listener: TranscriptionListener? = null): Transcript {
        if (builtFor != model) reset()

        return if (model.spec.kind == AsrModelKind.TINY_ASR) {
            val engine = tinyAsr ?: buildTiny(model).also {
                tinyAsr = it
                builtFor = model
            }
            transcribeTinyWindows(clip, listener) { samples, progress, chunk -> engine.words(samples, progress, chunk) }
        } else {
            val engine = pipeline ?: buildPipeline(model.spec).also {
                pipeline = it
                builtFor = model
            }
            engine.transcribe(clip, listener)
        }
    }

    private val liveFeatures = LogMelFeatures()

    /**
     * Распознать одно ограниченное Live-окно (16 кГц моно), переиспользуя уже
     * загруженную модель без перечитывания всего растущего WAV.
     */
    @Synchronized
    fun recognizeLiveWindow(model: JobModel, samples: FloatArray): LiveWindowOutput {
        if (samples.isEmpty()) return LiveWindowOutput("")
        if (builtFor != model) reset()

        return if (model.spec.kind == AsrModelKind.TINY_ASR) {
            // Для TinyASR подаём только ограниченное окно PCM, не весь файл.
            val engine = tinyAsr ?: buildTiny(model).also {
                tinyAsr = it
                builtFor = model
            }
            val duration = samples.size.toDouble() / Resampler.TARGET_RATE
            val transcript = engine.transcribe(samples, duration)
            val text = transcript.text
            val words = transcript.segments.flatMap { it.words }
            LiveWindowOutput(text = text, words = if (transcript.segments.size == 1) words else emptyList())
        } else {
            if (pipeline == null) {
                pipeline = buildPipeline(model.spec)
                builtFor = model
            }
            val activeRecognizer = recognizer ?: return LiveWindowOutput("")
            val feats = liveFeatures.extract(samples)
            if (feats.isEmpty()) return LiveWindowOutput("")
            val res = activeRecognizer.recognize(feats)
            LiveWindowOutput(text = res.text.trim(), words = res.words)
        }
    }

    /**
     * TinyASR идёт мимо общего пайплайна: он работает по звуку и сам режет
     * окно по тишине и концам реплик, поэтому признаки ему не нужны.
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

        // Загрузка только на рабочем потоке при первом запуске с этим языком.
        val language = TinyAsrLanguage.fromCode(model.tinyLanguage)
        val pack = language.pack
        if (pack.file != model.spec.primary.name) {
            val file = ModelFile(pack.file, pack.url, pack.size, pack.sha, gzipped = true)
            synchronized(TinyAsrLanguage::class.java) {
                ModelDownloader(ModelVerifier(models.ensureDirectory())).download(listOf(file))
            }
        }
        return TinyAsrEngine(
            asrBytes = models.file(pack.file).readBytes(),
            vadBytes = (models.extra ?: throw LocalizedError(R.string.error_tinyasr_no_vad)).readBytes(),
            threads = TINY_THREADS,
            languages = language.decoder,
        )
    }

    @Synchronized
    fun assignSpeakers(
        model: JobModel,
        clip: PcmSource,
        transcript: Transcript,
        count: Int?,
        progress: (SpeakerProgress) -> Unit,
    ): Transcript {
        val paths = diarizationPaths() ?: throw LocalizedError(R.string.diarization_requires_download)
        val speakerEngine = diarizer ?: Diarizer(
            segmentationPath = paths.first,
            embeddingPath = paths.second,
        ).also { diarizer = it }

        val turns = speakerEngine.diarize(clip, count, progress)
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
            val from = (span.startSeconds * clip.sampleRate).toInt().coerceIn(0, clip.sampleCount)
            val to = (span.endSeconds * clip.sampleRate).toInt().coerceIn(from, clip.sampleCount)
            if (from == to) "" else transcribe(model, AudioClip(clip.read(from, to), clip.sampleRate)).text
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

        // Для v4 RNN-T без номеров кадров подключаем локальный CTC-выравниватель,
        // только если веса v3 CTC уже скачаны (без фоновой загрузки).
        val ctcAligner: CtcWordAligner? = if (spec.key == dev.dubr1k.gigaam.core.models.ModelCatalog.v4Rnnt.key) {
            val ctcStore = ModelStore(currentRoot(), dev.dubr1k.gigaam.core.models.ModelCatalog.v3Ctc)
            val ctcVocabFile = ctcStore.vocabulary
            if (ctcStore.missing().isEmpty() && ctcVocabFile != null && ctcVocabFile.isFile) {
                runCatching {
                    CtcWordAligner(
                        modelPath = ctcStore.primary.absolutePath,
                        vocabulary = Vocabulary.parse(ctcVocabFile.readText()),
                    ).also { aligner = it }
                }.getOrNull()
            } else {
                null
            }
        } else {
            null
        }

        return TranscriptionPipeline(
            recognizer = engine,
            vad = vadDetector,
            sampleRate = Resampler.TARGET_RATE,
            aligner = ctcAligner,
        )
    }

    /** Сбросить загруженные сессии: нужно после смены модели. */
    @Synchronized
    fun reset() {
        runCatching { (recognizer as? AutoCloseable)?.close() }
        runCatching { vad?.close() }
        runCatching { aligner?.close() }
        recognizer = null
        vad = null
        aligner = null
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
