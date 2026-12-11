package dev.dubr1k.gigaam.core.tinyasr

/**
 * JNI-мост к TinyASR (Rust, INT4).
 *
 * Указатели моделей и файла живут как `Long` — это handle на стороне Rust.
 * Освобождать обязательно: веса занимают около 46 МБ в памяти, и до
 * перезапуска процесса их никто не уберёт.
 */
object TinyAsrNative {

    /** Есть ли библиотека: на JVM-тестах путь передаётся свойством. */
    val available: Boolean = runCatching {
        val custom = System.getProperty("gigaam.tinyasrLibrary").orEmpty()
        if (custom.isNotBlank()) System.load(custom) else System.loadLibrary("tinyasr_jni")
    }.isSuccess

    /** Версия библиотеки и формата весов: веса другой версии не загрузятся. */
    external fun version(): Int

    external fun lastError(): String

    /** Загрузить `.tzf` и Silero VAD; 0 — ошибка, причина в [lastError]. */
    external fun load(asr: ByteArray, vad: ByteArray): Long

    external fun setThreads(models: Long, threads: Int)

    /** Начать разбор: `languages` — «ru», «en,ru» или null для всех языков модели. */
    external fun fileNew(models: Long, pcm: FloatArray, languages: String?, beam: Int): Long

    /** Следующий кусок: JSON со словами или null, когда файл закончился. */
    external fun fileNext(file: Long): String?

    external fun fileProgress(file: Long): Float

    external fun fileLang(file: Long): String?

    external fun fileFree(file: Long)

    external fun free(models: Long)
}
