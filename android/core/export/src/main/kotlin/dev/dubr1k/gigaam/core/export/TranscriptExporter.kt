package dev.dubr1k.gigaam.core.export

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import kotlin.math.roundToLong

/**
 * Рендер расшифровки в текст выбранного формата.
 *
 * Правила повторяют desktop-ядро (`src/core/formatters.py`): таймкоды без
 * часов, пока запись короче часа; в SRT запятая и миллисекунды, в VTT —
 * точка и миллисекунды, спикер в SRT пишется как `Имя: `, а в VTT — голосовой
 * разметкой `<v Имя>`.
 *
 * Отличие от desktop одно и намеренное: cue в SRT/VTT — это целый сегмент, без
 * дополнительной разбивки на две строки по 64 символа. Разбивка нужна для
 * просмотра в плеере; на телефоне она даёт больше вреда, чем пользы.
 */
object TranscriptExporter {

    private const val PARAGRAPH_PAUSE_SECONDS = 2.0
    private const val PARAGRAPH_MAX_CHARS = 700

    fun render(
        transcript: Transcript,
        format: ExportFormat,
        title: String,
    ): String = when (format) {
        ExportFormat.TXT -> plainText(transcript, withTimecodes = false, withSpeakers = false)
        ExportFormat.TXT_TIMECODES -> plainText(transcript, withTimecodes = true, withSpeakers = false)
        ExportFormat.TXT_DIARIZE -> plainText(transcript, withTimecodes = false, withSpeakers = true)
        ExportFormat.TXT_DIARIZE_TIMECODES -> plainText(transcript, withTimecodes = true, withSpeakers = true)
        ExportFormat.MARKDOWN -> markdown(transcript, title)
        ExportFormat.SRT -> srt(transcript)
        ExportFormat.VTT -> vtt(transcript)
    }

    private fun plainText(transcript: Transcript, withTimecodes: Boolean, withSpeakers: Boolean): String {
        val rows = if (withSpeakers) transcript.replies() else transcript.segments
        if (!withTimecodes) return paragraphs(rows, withSpeakers)
        return rows.asSequence().filter { it.text.isNotBlank() }.joinToString("\n") { segment ->
            val speaker = segment.speaker
            val label = if (withSpeakers && !speaker.isNullOrBlank()) "$speaker: " else ""
            "[${timestamp(segment.startSeconds)} - ${timestamp(segment.endSeconds)}] $label${segment.text}"
        }
    }

    /** Абзацы как в desktop: разрыв на паузе ≥ 2 с и на длине ≥ 700 символов. */
    private fun paragraphs(segments: List<TranscriptSegment>, withSpeakers: Boolean): String = buildString {
        var paragraphStart = 0
        var previousEnd = Double.NEGATIVE_INFINITY
        var previousSpeaker: String? = null
        for (segment in segments) {
            val text = segment.text.trim()
            if (text.isEmpty()) continue
            val speaker = segment.speaker?.takeIf { it.isNotBlank() }
            val newParagraph = isEmpty() || speaker != previousSpeaker ||
                segment.startSeconds - previousEnd >= PARAGRAPH_PAUSE_SECONDS ||
                length - paragraphStart >= PARAGRAPH_MAX_CHARS
            if (newParagraph) {
                if (isNotEmpty()) append("\n\n")
                paragraphStart = length
                if (withSpeakers && speaker != null) append(speaker).append(": ")
            } else {
                append(' ')
            }
            append(text)
            previousSpeaker = speaker
            previousEnd = segment.endSeconds
        }
    }

    private fun markdown(transcript: Transcript, title: String): String {
        val lines = mutableListOf(
            "# Транскрипция: $title",
            "",
            "*Создано с помощью GigaAM GUI для Android*",
            "",
            "---",
            "",
        )
        var currentSpeaker: String? = null
        for (segment in transcript.replies()) {
            val speaker = segment.speaker
            if (speaker != null && speaker != currentSpeaker) {
                lines += ""
                lines += "### $speaker"
                lines += ""
            }
            currentSpeaker = speaker
            val time = "`${timestamp(segment.startSeconds)} - ${timestamp(segment.endSeconds)}`"
            lines += "- $time ${segment.text.trim()}"
        }
        return lines.joinToString("\n")
    }

    // Пустая строка завершает блок SRT/VTT даже внутри отредактированной реплики.
    private fun cueText(text: String) = text.trim().lineSequence().filterNot { it.isBlank() }.joinToString("\n")

    private fun srt(transcript: Transcript): String {
        val lines = mutableListOf<String>()
        var index = 1
        var currentSpeaker: String? = null
        for (segment in transcript.segments) {
            if (segment.text.isBlank()) continue
            lines += index.toString()
            lines += "${subtitleTimestamp(segment.startSeconds, ',')} --> ${subtitleTimestamp(segment.endSeconds, ',')}"
            val label = if (segment.speaker != null && segment.speaker != currentSpeaker) {
                "${segment.speaker}: "
            } else {
                ""
            }
            currentSpeaker = segment.speaker
            lines += "$label${cueText(segment.text)}"
            lines += ""
            index++
        }
        return lines.joinToString("\n")
    }

    private fun vtt(transcript: Transcript): String {
        val lines = mutableListOf("WEBVTT", "")
        for (segment in transcript.segments) {
            if (segment.text.isBlank()) continue
            lines += "${subtitleTimestamp(segment.startSeconds, '.')} --> ${subtitleTimestamp(segment.endSeconds, '.')}"
            val text = cueText(segment.text)
            lines += if (segment.speaker != null) "<v ${segment.speaker}>$text" else text
            lines += ""
        }
        return lines.joinToString("\n")
    }

    /** `HH:MM:SS`, а до часа — `MM:SS`: так же, как таймкоды в desktop-выгрузках. */
    fun timestamp(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            "%02d:%02d:%02d".format(hours, minutes, secs)
        } else {
            "%02d:%02d".format(minutes, secs)
        }
    }

    /** `HH:MM:SS,mmm` для SRT и `HH:MM:SS.mmm` для VTT. */
    fun subtitleTimestamp(seconds: Double, millisecondsSeparator: Char): String {
        val millis = (seconds * 1000).roundToLong().coerceAtLeast(0)
        val hours = millis / 3_600_000
        val minutes = (millis % 3_600_000) / 60_000
        val secs = (millis % 60_000) / 1000
        val ms = millis % 1000
        return "%02d:%02d:%02d%c%03d".format(hours, minutes, secs, millisecondsSeparator, ms)
    }
}
