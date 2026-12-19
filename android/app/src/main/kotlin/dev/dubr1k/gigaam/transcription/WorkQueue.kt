package dev.dubr1k.gigaam.transcription

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import dev.dubr1k.gigaam.core.models.ModelCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stable IDs make replay safe even if the process died between two atomic writes. */
data class WorkQueue(
    val files: List<QueuedFile>, val ids: List<String>, val model: JobModel,
    val speakers: Int?, val next: Int = 0,
    val failed: List<String> = emptyList(), val unlabelled: List<String> = emptyList(),
    val lastId: String? = null,
)

class QueueStore(
    private val context: Context,
    /** Проверка внешнего владельца URI (например, журнала воспроизведения), чтобы не отозвать доступ раньше времени. */
    private val isUriRetainedExternally: (Uri) -> Boolean = { false },
) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "processing.json"))
    private val resolver get() = context.contentResolver
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION

    @Synchronized fun save(queue: WorkQueue) {
        val entries = JSONArray()
        queue.files.forEachIndexed { index, item ->
            entries.put(JSONObject().put("uri", item.uri.toString()).put("name", item.name)
                .put("local", item.file != null).put("id", queue.ids[index]))
        }
        val json = JSONObject().put("files", entries).put("next", queue.next)
            .put("failed", JSONArray(queue.failed)).put("unlabelled", JSONArray(queue.unlabelled))
            .put("last", queue.lastId)
            .put("model", queue.model.spec.key).put("language", queue.model.tinyLanguage)
            .put("speakers", queue.speakers ?: -1)
        val out = file.startWrite()
        try {
            out.write(json.toString().toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    fun retain(queue: WorkQueue) {
        queue.files.map { it.uri }.distinct().filter { it.scheme == "content" }.forEach {
            // Some document providers only grant temporary access.
            runCatching { resolver.takePersistableUriPermission(it, read) }
        }
    }

    @Synchronized fun load(): WorkQueue? = runCatching {
        val json = JSONObject(String(file.readFully()))
        val entries = json.getJSONArray("files")
        val ids = mutableListOf<String>()
        val files = List(entries.length()) { index ->
            val row = entries.getJSONObject(index)
            val id = row.getString("id")
            require(java.util.UUID.fromString(id).toString() == id)
            ids.add(id)
            val uri = Uri.parse(row.getString("uri"))
            val local = if (row.getBoolean("local")) {
                val audio = File(requireNotNull(uri.path)).canonicalFile
                require(audio.parentFile == File(context.filesDir, "recordings").canonicalFile)
                audio
            } else {
                require(uri.scheme == "content")
                null
            }
            QueuedFile(uri, row.getString("name"), local)
        }
        val model = ModelCatalog.models.first { it.key == json.getString("model") }
        val next = json.getInt("next")
        require(next in files.indices)
        fun names(key: String): List<String> {
            val values = json.optJSONArray(key) ?: return emptyList()
            return List(values.length()) { values.getString(it) }
        }
        WorkQueue(files, ids, JobModel(model, json.optString("language").ifBlank { null }),
            json.getInt("speakers").takeIf { it in 0..20 }, next, names("failed"), names("unlabelled"),
            json.optString("last").takeIf { it in ids.take(next) })
    }.getOrNull()

    @Synchronized fun clear() {
        val queue = load()
        file.delete()
        queue?.files?.map { it.uri }?.distinct()?.filter { it.scheme == "content" }?.forEach { uri ->
            if (!isUriRetainedExternally(uri)) {
                runCatching { resolver.releasePersistableUriPermission(uri, read) }
            }
        }
    }

    @Synchronized fun hasUri(uri: Uri): Boolean {
        val target = uri.toString()
        return load()?.files?.any { it.uri.toString() == target } == true
    }
}
