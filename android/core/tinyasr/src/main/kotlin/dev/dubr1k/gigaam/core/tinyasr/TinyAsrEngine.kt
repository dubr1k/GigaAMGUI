package dev.dubr1k.gigaam.core.tinyasr

import dev.dubr1k.gigaam.core.asr.RecognitionResult
import dev.dubr1k.gigaam.core.asr.Recognizer
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Слово с таймкодами: TinyASR отдаёт именно их, а не готовые абзацы. */
data class TinyWord(
    val text: String,
    val startSeconds: Double,
    val endSeconds: Double,
)

/** Сколько паузы считать границей реплики при сборке сегментов. */
private const val SEGMENT_PAUSE_SECONDS = 1.2

/**
 * TinyASR: компактная INT4-модель (en/ru/uk) на Rust-рантайме.
 *
 * Работает не с признаками, а с PCM: внутри свои VAD и определение конца
 * реплики, поэтому файл отдаётся целиком и режется моделью, а не нашим
 * пайплайном. Отсюда отдельный путь вместо [Recognizer].
 */
class TinyAsrEngine(
    asrBytes: ByteArray,
    vadBytes: ByteArray,
    private val threads: Int = 4,
    private val beam: Int = 4,
    private val languages: String? = null,
) : AutoCloseable {

    private val models: Long = TinyAsrNative.load(asrBytes, vadBytes).also { handle ->
        require(handle != 0L) {
            "TinyASR не загрузился: ${TinyAsrNative.lastError().ifBlank { "неизвестная причина" }}"
        }
    }

    init {
        TinyAsrNative.setThreads(models, threads)
    }

    /** Языки, которые знает модель: `en`, `ru`, `uk`. */
    fun version(): Int = TinyAsrNative.version()

    /**
     * Файл целиком: слова с таймкодами в порядке появления.
     *
     * [onChunk] вызывается после каждой порции — по ней интерфейс показывает
     * текст по мере разбора.
     */
    fun words(
        samples: FloatArray,
        onProgress: ((Float) -> Unit)? = null,
        onChunk: ((List<TinyWord>) -> Unit)? = null,
    ): List<TinyWord> {
        val file = TinyAsrNative.fileNew(models, samples, languages, beam)
        require(file != 0L) {
            "TinyASR не начал разбор: ${TinyAsrNative.lastError().ifBlank { "неизвестная причина" }}"
        }

        val collected = ArrayList<TinyWord>()
        try {
            while (true) {
                val chunk = TinyAsrNative.fileNext(file) ?: break
                val words = parseWords(chunk)
                if (words.isNotEmpty()) {
                    collected += words
                    onChunk?.invoke(collected)
                }
                onProgress?.invoke(TinyAsrNative.fileProgress(file))
            }
        } finally {
            TinyAsrNative.fileFree(file)
        }
        return collected
    }

    /** Реплики: слова склеиваются, пока пауза между ними меньше порога. */
    fun transcribe(
        samples: FloatArray,
        durationSeconds: Double,
        listener: TranscriptionListener? = null,
    ): Transcript {
        var reported = 0
        val words = words(
            samples = samples,
            onProgress = { progress -> listener?.onProgress(progress * durationSeconds) },
            onChunk = { collected ->
                // Отдаём только новые реплики: интерфейс не должен получать
                // один и тот же текст повторно.
                val replies = groupIntoReplies(collected)
                for (index in reported until replies.size) {
                    listener?.onSegment(replies[index])
                }
                reported = replies.size
            },
        )
        return Transcript(segments = groupIntoReplies(words), durationSeconds = durationSeconds)
    }

    private fun groupIntoReplies(words: List<TinyWord>): List<TranscriptSegment> {
        if (words.isEmpty()) return emptyList()

        val segments = ArrayList<TranscriptSegment>()
        var text = StringBuilder()
        var start = words.first().startSeconds
        var end = words.first().endSeconds

        for (word in words) {
            val gap = word.startSeconds - end
            if (text.isNotEmpty() && gap > SEGMENT_PAUSE_SECONDS) {
                segments += TranscriptSegment(start, end, text.toString().trim())
                text = StringBuilder()
                start = word.startSeconds
            }
            if (text.isNotEmpty()) text.append(' ')
            text.append(word.text)
            end = maxOf(end, word.endSeconds)
        }
        if (text.isNotBlank()) segments += TranscriptSegment(start, end, text.toString().trim())
        return segments
    }

    private fun parseWords(chunk: String): List<TinyWord> {
        val element = runCatching { Json.parseToJsonElement(chunk) }.getOrNull() ?: return emptyList()
        val array: JsonArray = when (element) {
            is JsonArray -> element
            is JsonObject -> element["words"] as? JsonArray ?: JsonArray(emptyList())
            else -> return emptyList()
        }

        return array.mapNotNull { item ->
            val word = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
            val text = word["text"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (text.isEmpty()) return@mapNotNull null
            TinyWord(
                text = text,
                startSeconds = word["start"]?.jsonPrimitive?.float?.toDouble() ?: return@mapNotNull null,
                endSeconds = word["end"]?.jsonPrimitive?.float?.toDouble() ?: return@mapNotNull null,
            )
        }
    }

    override fun close() {
        TinyAsrNative.free(models)
    }
}

/**
 * Обёртка для пайплайна: TinyASR не умеет работать по признакам, поэтому
 * через [Recognizer] он не распознаёт — этот класс нужен только чтобы
 * показать ошибку прямо, а не молча вернуть пустой текст.
 */
class TinyAsrRecognizerUnsupported : Recognizer {
    override fun recognize(features: Array<FloatArray>): RecognitionResult =
        error("TinyASR работает по звуку, а не по признакам: используйте TinyAsrEngine")
}

/** Общий путь для интерфейса: файл → расшифровка сегментами. */
fun transcribeWithTinyAsr(
    engine: TinyAsrEngine,
    samples: FloatArray,
    sampleRate: Int,
    listener: TranscriptionListener? = null,
): Transcript = engine.transcribe(samples, samples.size.toDouble() / sampleRate, listener)
