package dev.dubr1k.gigaam.core.history

import dev.dubr1k.gigaam.core.asr.PlaybackTimeline
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.WordOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import kotlin.math.roundToLong

/**
 * Журнал расшифровок: один JSON-файл на запись в каталоге приложения.
 *
 * Файл на запись, а не общая база: запись пишется атомарно (временный файл и
 * переименование), повреждённая или недописанная запись не ломает остальные —
 * она просто не попадает в список. Формат — обычный JSON, его можно прочитать
 * снаружи без приложения.
 *
 * Подробные метки слов (формат v2) сохраняются атомарно вместе с фрагментами:
 * - [list] не разбирает подробные `words`, чтобы большой журнал открывался быстро;
 * - [load] читает полные метки конкретной записи;
 * - при повреждении блока `words` открывается исходный текст фрагмента без меток.
 */
class HistoryStore(private val directory: File) {

    private val json = Json { ignoreUnknownKeys = true }

    fun ensureDirectory(): File {
        if (!directory.exists()) directory.mkdirs()
        return directory
    }

    /** Записи от новых к старым; битые файлы пропускаются. Подробные метки слов грузятся лениво в [load]. */
    fun list(includeWords: Boolean = false): List<HistoryRecord> {
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }
            .orEmpty()
            .mapNotNull { file -> runCatching { parse(file.readText(), includeWords = includeWords) }.getOrNull() }
            .sortedByDescending { it.createdAtMillis }
    }

    fun load(id: String): HistoryRecord? {
        val file = fileFor(id)
        if (!file.isFile) return null
        return runCatching { parse(file.readText(), includeWords = true) }.getOrNull()
    }

    fun save(record: HistoryRecord): File {
        ensureDirectory()
        val target = fileFor(record.id)
        val temporary = File(directory, "${record.id}$TEMP_SUFFIX")
        temporary.writeText(render(record))
        check(temporary.renameTo(target)) { "Не удалось сохранить запись журнала" }
        return target
    }

    fun delete(id: String): Boolean {
        if (id.isEmpty() || File(id).name != id) return false
        val file = fileFor(id)
        return file.isFile && file.delete()
    }

    fun clear() {
        if (!directory.isDirectory) return
        directory.listFiles { file -> file.name.endsWith(EXTENSION) }?.forEach { it.delete() }
    }

    private fun fileFor(id: String): File = File(directory, "$id$EXTENSION")

    private fun render(record: HistoryRecord): String = buildJsonObject {
        put("formatVersion", JsonPrimitive(HistoryRecord.CURRENT_FORMAT_VERSION))
        put("id", JsonPrimitive(record.id))
        put("fileName", JsonPrimitive(record.fileName))
        put("createdAt", JsonPrimitive(record.createdAtMillis))
        put("durationSeconds", JsonPrimitive(record.durationSeconds))
        record.modelLabel?.let { put("modelLabel", JsonPrimitive(it)) }
        put(
            "segments",
            buildJsonArray {
                record.segments.forEach { segment ->
                    add(
                        buildJsonObject {
                            put("start", JsonPrimitive(segment.startSeconds))
                            put("end", JsonPrimitive(segment.endSeconds))
                            put("text", JsonPrimitive(segment.text))
                            segment.speaker?.let { put("speaker", JsonPrimitive(it)) }
                            if (segment.words.isNotEmpty()) {
                                put(
                                    "words",
                                    buildJsonArray {
                                        segment.words.forEach { word ->
                                            add(
                                                buildJsonObject {
                                                    put("startMs", JsonPrimitive(word.startMs))
                                                    put("endMs", JsonPrimitive(word.endMs))
                                                    put("fromUtf16", JsonPrimitive(word.fromUtf16))
                                                    put("toUtf16", JsonPrimitive(word.toUtf16))
                                                    put("origin", JsonPrimitive(word.origin.wireValue))
                                                },
                                            )
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
            },
        )
    }.toString()

    private fun parse(content: String, includeWords: Boolean): HistoryRecord {
        val root = json.parseToJsonElement(content).jsonObject
        val formatVersion = (root["formatVersion"] as? JsonPrimitive)?.intOrNull
            ?: HistoryRecord.LEGACY_FORMAT_VERSION
        val segments = root["segments"]?.jsonArray?.map { element ->
            val segment = element.jsonObject
            val startSeconds = segment.getValue("start").jsonPrimitive.content.toDouble()
            val endSeconds = segment.getValue("end").jsonPrimitive.content.toDouble()
            val text = segment.getValue("text").jsonPrimitive.content
            val speaker = (segment["speaker"] as? JsonPrimitive)?.content
            val words = if (includeWords) {
                parseWordsSafely(segment, text, startSeconds, endSeconds)
            } else {
                emptyList()
            }
            TranscriptSegment(
                startSeconds = startSeconds,
                endSeconds = endSeconds,
                text = text,
                speaker = speaker,
                words = words,
            )
        }.orEmpty()

        return HistoryRecord(
            id = root.getValue("id").jsonPrimitive.content,
            fileName = root.getValue("fileName").jsonPrimitive.content,
            createdAtMillis = root.getValue("createdAt").jsonPrimitive.longOrNull
                ?: error("createdAt должен быть числом"),
            durationSeconds = root.getValue("durationSeconds").jsonPrimitive.content.toDouble(),
            segments = segments,
            modelLabel = (root["modelLabel"] as? JsonPrimitive)?.content,
            formatVersion = formatVersion,
        )
    }

    private fun parseWordsSafely(
        segment: JsonObject,
        text: String,
        startSeconds: Double,
        endSeconds: Double,
    ): List<TimedWord> {
        val raw = segment["words"] ?: return emptyList()
        if (raw is JsonNull) return emptyList()
        return runCatching {
            val array = raw as? JsonArray ?: return emptyList()
            val parsed = array.map { item ->
                val obj = item.jsonObject
                TimedWord(
                    startMs = obj["startMs"]?.jsonPrimitive?.longOrNull
                        ?: error("startMs отсутствует"),
                    endMs = obj["endMs"]?.jsonPrimitive?.longOrNull
                        ?: error("endMs отсутствует"),
                    fromUtf16 = obj["fromUtf16"]?.jsonPrimitive?.intOrNull
                        ?: error("fromUtf16 отсутствует"),
                    toUtf16 = obj["toUtf16"]?.jsonPrimitive?.intOrNull
                        ?: error("toUtf16 отсутствует"),
                    origin = WordOrigin.fromWire((obj["origin"] as? JsonPrimitive)?.content),
                )
            }
            val startMs = (startSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
            val endMs = maxOf(startMs, (endSeconds * 1000.0).roundToLong())
            PlaybackTimeline.validateWords(text, parsed, startMs, endMs)
        }.getOrElse { emptyList() }
    }

    private fun JsonObject.getValue(key: String): JsonPrimitive = when (val value = this[key]) {
        is JsonPrimitive -> value
        JsonNull -> error("поле $key пустое")
        null -> error("в записи нет поля $key")
        else -> error("поле $key имеет неверный тип")
    }

    private companion object {
        const val EXTENSION = ".json"
        const val TEMP_SUFFIX = ".tmp"
    }
}
