package dev.dubr1k.gigaam.core.export

/**
 * Форматы выгрузки — те же ключи, что в desktop-ядре (`src/config.py`), чтобы
 * файлы одного проекта назывались одинаково на всех платформах.
 */
enum class ExportFormat(
    val key: String,
    val suffix: String,
    val extension: String,
    val needsSpeakers: Boolean,
) {
    TXT("txt", "", "txt", needsSpeakers = false),
    TXT_TIMECODES("txt_timecodes", "_timecodes", "txt", needsSpeakers = false),
    TXT_DIARIZE("txt_diarize", "_diarize", "txt", needsSpeakers = true),
    TXT_DIARIZE_TIMECODES("txt_diarize_timecodes", "_diarize_timecodes", "txt", needsSpeakers = true),
    MARKDOWN("md", "", "md", needsSpeakers = false),
    SRT("srt", "", "srt", needsSpeakers = false),
    VTT("vtt", "", "vtt", needsSpeakers = false),
    ;

    /** Имя файла для основы `stem`: `<stem><суффикс>.<расширение>`. */
    fun fileName(stem: String): String = "$stem$suffix.$extension"

    companion object {
        fun fromKey(key: String): ExportFormat? = entries.firstOrNull { it.key == key }
    }
}
