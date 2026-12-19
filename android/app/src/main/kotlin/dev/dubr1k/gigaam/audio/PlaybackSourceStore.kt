package dev.dubr1k.gigaam.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Локальные сведения об исходнике аудио для записи журнала.
 *
 * Хранятся только на устройстве в `noBackupFilesDir`, не попадают в экспорт,
 * `JournalArchive` и логи.
 */
data class PlaybackSourceEntry(
    val recordId: String,
    /** Имя WAV внутри приватного каталога записей диктофона (проверяется при чтении). */
    val localRecordingName: String? = null,
    /** SAF `content://` URI выбранного документа. */
    val contentUri: String? = null,
    /** Фактический 1-индекс аудиодорожки, с которой делалась расшифровка. */
    val audioTrackIndex: Int = 1,
    val durationMs: Long = 0L,
    val displayName: String = "",
    val sizeBytes: Long? = null,
    val lastModifiedMs: Long? = null,
) {
    val uri: Uri? get() = contentUri?.let(Uri::parse)
}

sealed interface ResolvedPlaybackSource {
    val entry: PlaybackSourceEntry

    data class LocalFile(override val entry: PlaybackSourceEntry, val file: File) : ResolvedPlaybackSource
    data class ContentDocument(override val entry: PlaybackSourceEntry, val uri: Uri) : ResolvedPlaybackSource
    data class Unavailable(
        override val entry: PlaybackSourceEntry,
        val reason: UnavailableReason,
    ) : ResolvedPlaybackSource
}

enum class UnavailableReason {
    NO_LINK,
    FILE_MISSING,
    PERMISSION_REVOKED,
    INVALID_PATH,
}

data class RemovalOutcome(
    val removed: Boolean,
    val permissionReleased: Boolean,
)

sealed interface RelinkOutcome {
    data class Linked(val entry: PlaybackSourceEntry) : RelinkOutcome
    data class NeedsConfirmation(
        val expectedName: String,
        val actualName: String,
        val expectedDurationMs: Long,
        val actualDurationMs: Long?,
    ) : RelinkOutcome
    data class Rejected(val reason: String) : RelinkOutcome
}

/**
 * Хранилище связи «ID расшифровки → исходник звука + выбранная дорожка + доступ к URI».
 *
 * Согласует владение постоянным разрешением на чтение `content://` URI с очередью
 * (`QueueStore`): разрешение освобождается только после удаления последнего
 * владельца, а сам исходник никогда не удаляется при удалении расшифровки.
 */
class PlaybackSourceStore(
    private val storeFile: File,
    private val recordingsDir: File,
    private val canReadUri: (Uri) -> Boolean,
    private val takeUriPermission: (Uri) -> Unit = {},
    private val releaseUriPermission: (Uri) -> Unit = {},
) {
    constructor(context: Context) : this(
        storeFile = File(context.noBackupFilesDir, STORE_FILE_NAME),
        recordingsDir = File(context.filesDir, "recordings"),
        canReadUri = { uri ->
            runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        },
        takeUriPermission = { uri ->
            if (uri.scheme == "content") {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        },
        releaseUriPermission = { uri ->
            if (uri.scheme == "content") {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        },
    )

    private val atomic = AtomicFile(storeFile)
    private val canonicalRecordingsDir: File get() = recordingsDir.canonicalFile

    @Synchronized
    fun get(recordId: String): PlaybackSourceEntry? = readAll()[recordId]

    @Synchronized
    fun register(entry: PlaybackSourceEntry) {
        val sanitized = sanitizeEntry(entry)
        // Закрепляем разрешение за журналом до очистки очереди.
        sanitized.uri?.let(takeUriPermission)
        val map = readAll().toMutableMap()
        map[sanitized.recordId] = sanitized
        writeAll(map)
    }

    @Synchronized
    fun hasOwnerForUri(uri: Uri): Boolean {
        val key = uri.toString()
        return readAll().values.any { it.contentUri == key }
    }

    /**
     * Удалить связь для [recordId]. Оригинальный файл не удаляется.
     * Разрешение на `content://` URI освобождается только если не осталось
     * ни одной другой записи журнала и ни одного владельца в [hasExternalOwner].
     */
    @Synchronized
    fun removeRecord(
        recordId: String,
        hasExternalOwner: (Uri) -> Boolean = { false },
    ): RemovalOutcome {
        val map = readAll().toMutableMap()
        val removed = map.remove(recordId) ?: return RemovalOutcome(removed = false, permissionReleased = false)
        writeAll(map)
        val uri = removed.uri ?: return RemovalOutcome(removed = true, permissionReleased = false)
        if (uri.scheme != "content") return RemovalOutcome(removed = true, permissionReleased = false)
        val stillReferenced = map.values.any { it.contentUri == removed.contentUri } || hasExternalOwner(uri)
        if (stillReferenced) {
            return RemovalOutcome(removed = true, permissionReleased = false)
        }
        releaseUriPermission(uri)
        return RemovalOutcome(removed = true, permissionReleased = true)
    }

    /** Проверить доступность исходника для [recordId]. При сбое текст остаётся доступен. */
    @Synchronized
    fun resolve(recordId: String): ResolvedPlaybackSource {
        val entry = readAll()[recordId]
            ?: return ResolvedPlaybackSource.Unavailable(
                PlaybackSourceEntry(recordId = recordId),
                UnavailableReason.NO_LINK,
            )

        val localName = entry.localRecordingName
        if (!localName.isNullOrBlank()) {
            val candidate = File(recordingsDir, localName).canonicalFile
            if (candidate.parentFile != canonicalRecordingsDir) {
                return ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.INVALID_PATH)
            }
            return if (candidate.isFile && candidate.length() > 0L) {
                ResolvedPlaybackSource.LocalFile(entry, candidate)
            } else {
                ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.FILE_MISSING)
            }
        }

        val uri = entry.uri
            ?: return ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.NO_LINK)

        if (uri.scheme == "file") {
            val f = uri.path?.let(::File)?.canonicalFile
            if (f == null || f.parentFile != canonicalRecordingsDir) {
                return ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.INVALID_PATH)
            }
            return if (f.isFile && f.length() > 0L) {
                ResolvedPlaybackSource.LocalFile(entry, f)
            } else {
                ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.FILE_MISSING)
            }
        }

        return if (canReadUri(uri)) {
            ResolvedPlaybackSource.ContentDocument(entry, uri)
        } else {
            ResolvedPlaybackSource.Unavailable(entry, UnavailableReason.PERMISSION_REVOKED)
        }
    }

    /**
     * Восстановить связь для старой записи или после отзыва разрешения через «Выбрать исходник».
     * Проверяет имя и длительность; при неоднозначности просит подтверждение ([RelinkOutcome.NeedsConfirmation]).
     */
    @Synchronized
    fun relink(
        recordId: String,
        uri: Uri,
        expectedDisplayName: String,
        expectedDurationMs: Long,
        actualDisplayName: String,
        actualDurationMs: Long?,
        actualSizeBytes: Long? = null,
        audioTrackIndex: Int? = null,
        confirmed: Boolean = false,
    ): RelinkOutcome {
        if (!canReadUri(uri)) {
            return RelinkOutcome.Rejected("Нет доступа к выбранному файлу")
        }
        val existing = get(recordId)
        val sameName = expectedDisplayName.isNotBlank() &&
            expectedDisplayName.equals(actualDisplayName, ignoreCase = true)
        val durationMismatch = actualDurationMs != null && expectedDurationMs > 0L &&
            abs(actualDurationMs - expectedDurationMs) > maxOf(2_000L, expectedDurationMs / 20L)
        val sizeMismatch = existing?.sizeBytes != null && actualSizeBytes != null &&
            existing.sizeBytes != actualSizeBytes
        val ambiguous = durationMismatch || (!sameName && expectedDisplayName.isNotBlank()) || sizeMismatch

        if (ambiguous && !confirmed) {
            return RelinkOutcome.NeedsConfirmation(
                expectedName = expectedDisplayName,
                actualName = actualDisplayName,
                expectedDurationMs = expectedDurationMs,
                actualDurationMs = actualDurationMs,
            )
        }

        val updated = PlaybackSourceEntry(
            recordId = recordId,
            localRecordingName = null,
            contentUri = uri.toString(),
            audioTrackIndex = audioTrackIndex ?: existing?.audioTrackIndex ?: 1,
            durationMs = actualDurationMs ?: expectedDurationMs,
            displayName = actualDisplayName.ifBlank { expectedDisplayName },
            sizeBytes = actualSizeBytes,
            lastModifiedMs = System.currentTimeMillis(),
        )
        register(updated)
        return RelinkOutcome.Linked(updated)
    }

    private fun sanitizeEntry(entry: PlaybackSourceEntry): PlaybackSourceEntry {
        val safeLocal = entry.localRecordingName?.let { raw ->
            val name = File(raw).name
            val resolved = File(recordingsDir, name).canonicalFile
            if (resolved.parentFile == canonicalRecordingsDir) name else null
        }
        return entry.copy(
            localRecordingName = safeLocal,
            audioTrackIndex = entry.audioTrackIndex.coerceAtLeast(1),
            durationMs = entry.durationMs.coerceAtLeast(0L),
        )
    }

    private fun readAll(): Map<String, PlaybackSourceEntry> {
        if (!storeFile.isFile) return emptyMap()
        return runCatching {
            val root = JSONObject(String(atomic.readFully(), Charsets.UTF_8))
            val entriesObj = root.optJSONObject("entries") ?: return emptyMap()
            val out = LinkedHashMap<String, PlaybackSourceEntry>()
            val keys = entriesObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = entriesObj.optJSONObject(id) ?: continue
                out[id] = PlaybackSourceEntry(
                    recordId = id,
                    localRecordingName = item.optString("localRecordingName").ifBlank { null },
                    contentUri = item.optString("contentUri").ifBlank { null },
                    audioTrackIndex = item.optInt("audioTrackIndex", 1).coerceAtLeast(1),
                    durationMs = item.optLong("durationMs", 0L).coerceAtLeast(0L),
                    displayName = item.optString("displayName", ""),
                    sizeBytes = if (item.has("sizeBytes") && !item.isNull("sizeBytes")) item.optLong("sizeBytes") else null,
                    lastModifiedMs = if (item.has("lastModifiedMs") && !item.isNull("lastModifiedMs")) item.optLong("lastModifiedMs") else null,
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun writeAll(entries: Map<String, PlaybackSourceEntry>) {
        storeFile.parentFile?.mkdirs()
        val entriesObj = JSONObject()
        for ((id, entry) in entries) {
            val item = JSONObject()
                .put("audioTrackIndex", entry.audioTrackIndex)
                .put("durationMs", entry.durationMs)
                .put("displayName", entry.displayName)
            entry.localRecordingName?.let { item.put("localRecordingName", it) }
            entry.contentUri?.let { item.put("contentUri", it) }
            entry.sizeBytes?.let { item.put("sizeBytes", it) }
            entry.lastModifiedMs?.let { item.put("lastModifiedMs", it) }
            entriesObj.put(id, item)
        }
        val root = JSONObject()
            .put("schema", 1)
            .put("entries", entriesObj)
        val out = atomic.startWrite()
        try {
            out.write(root.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    companion object {
        const val STORE_FILE_NAME = "playback_sources.json"

        fun queryDocumentMeta(context: Context, uri: Uri): Pair<String, Long?> {
            var name = uri.lastPathSegment.orEmpty()
            var size: Long? = null
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) cursor.getString(nameIdx)?.let { if (it.isNotBlank()) name = it }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                    }
                }
            }
            return name to size
        }
    }
}
