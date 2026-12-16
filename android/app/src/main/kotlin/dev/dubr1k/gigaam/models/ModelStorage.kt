package dev.dubr1k.gigaam.models

import android.content.Context
import androidx.core.content.edit
import java.io.File

/** Нативные движки читают обычные файлы по пути. Доступ ко всему диску не нужен. */
class ModelStorage(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("model-storage", Context.MODE_PRIVATE)
    val internalDir = File(app.filesDir, "models")

    fun locations(): List<File> = (listOf(internalDir) +
        app.getExternalFilesDirs(null).filterNotNull().map { File(it, "models") }).distinct()

    fun selected(): File {
        val path = prefs.getString("directory", null) ?: return internalDir
        if (path == internalDir.absolutePath) return internalDir
        // Не подставляем неизвестный путь из перенесённых настроек.
        return locations().find { it.absolutePath == path } ?: internalDir
    }

    fun select(directory: File) {
        require(directory in locations())
        check(directory.isDirectory || directory.mkdirs())
        val probe = File.createTempFile("gigaam-", ".probe", directory)
        check(probe.delete())
        prefs.edit(commit = true) { putString("directory", directory.absolutePath) }
    }
}
