package dev.dubr1k.gigaam.core.history

import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * Журнал расшифровок: один JSON-файл на запись в каталоге приложения.
 *
 * Файл на запись, а не общая база: запись пишется атомарно (временный файл и
 * переименование), повреждённая или недописанная запись не ломает остальные —
 * она просто не попадает в список. Формат — обычный JSON, его можно прочитать
 * снаружи без приложения.
 */
class HistoryStore(private val directory: File) {

    private val json = Json { ignoreUnknownKeys = true }

    fun ensureDirectory(): File {
        if (!directory.exists()) directory.mkdirs()
        return directory
    }

    /** Записи от новых к старым; битые файлы пропускаются. */
    fun list(): List<HistoryRecord> {
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }
            .orEmpty()
            .mapNotNull { file -> runCatching { parse(file.readText()) }.getOrNull() }
            .sortedByDescending { it.createdAtMillis }
    }

    fun load(id: String): HistoryRecord? {
        val file = fileFor(id)
        if (!file.isFile) return null
        return runCatching { parse(file.readText()) }.getOrNull()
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
                        },
                    )
                }
            },
        )
    }.toString()

    private fun parse(content: String): HistoryRecord {
        val root = json.parseToJsonElement(content).jsonObject
        val segments = root["segments"]?.jsonArray?.map { element ->
            val segment = element.jsonObject
            TranscriptSegment(
                startSeconds = segment.getValue("start").jsonPrimitive.content.toDouble(),
                endSeconds = segment.getValue("end").jsonPrimitive.content.toDouble(),
                text = segment.getValue("text").jsonPrimitive.content,
                speaker = (segment["speaker"] as? JsonPrimitive)?.content,
            )
        }.orEmpty()

        return HistoryRecord(
            id = root.getValue("id").jsonPrimitive.content,
            fileName = root.getValue("fileName").jsonPrimitive.content,
            createdAtMillis = root.getValue("createdAt").jsonPrimitive.longOrNull
                ?: error("createdAt должен быть числом"),
            durationSeconds = root.getValue("durationSeconds").jsonPrimitive.content.toDouble(),
            segments = segments,
            modelLabel = root["modelLabel"]?.jsonPrimitive?.content,
        )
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
