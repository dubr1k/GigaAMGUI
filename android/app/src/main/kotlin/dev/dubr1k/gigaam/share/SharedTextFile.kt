package dev.dubr1k.gigaam.share

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/** Каталог кэша, открытый наружу через `share_paths.xml`. */
internal const val SHARED_TEXT_DIRECTORY = "shared_transcripts"

private const val SHARED_FILE_TTL_HOURS = 24L

/**
 * Кладёт текст во временный UTF-8-файл с уникальным именем: перезаписывать уже
 * выданный получателю URI нельзя, даже если имена записей совпали. Старые
 * файлы вычищаются по времени жизни, чтобы каталог не рос бесконечно.
 */
internal fun stagedTextFile(context: Context, text: String): File {
    val directory = File(context.cacheDir, SHARED_TEXT_DIRECTORY)
    directory.mkdirs()
    val expiresBefore = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(SHARED_FILE_TTL_HOURS)
    directory.listFiles()?.forEach { if (it.lastModified() < expiresBefore) it.delete() }
    val file = File.createTempFile("transcript-", ".txt", directory)
    try {
        file.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
    return file
}
