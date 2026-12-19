package dev.dubr1k.gigaam.core.export

import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Форматы проверяются посимвольно: их читают внешние инструменты, и «почти
 * такой же» SRT с точкой вместо запятой ломается молча.
 */
class TranscriptExporterTest {
    @Test fun editedParagraphsStayInOneCue() {
        val t = Transcript(listOf(TranscriptSegment(0.0, 3.0, "Раз.\r\n  \r\nДва.\n\nТри.", "Иван")), 3.0)
        for (format in listOf(ExportFormat.SRT, ExportFormat.VTT)) {
            val cue = TranscriptExporter.render(t, format, "test").substringAfter("-->").trim()
            assertTrue(cue.endsWith("Раз.\nДва.\nТри."))
        }
        assertTrue(TranscriptExporter.render(t, ExportFormat.TXT, "test").contains("\n\nТри."))
    }

    @Test fun consecutiveVoiceIsOneReplyButSubtitlesKeepCues() {
        val t = Transcript(listOf(
            TranscriptSegment(0.0, 1.0, "Один.", "A"),
            TranscriptSegment(5.0, 6.0, "Два.", "A"),
            TranscriptSegment(6.0, 7.0, "Три.", "A"),
            TranscriptSegment(7.0, 8.0, "Да.", "B"),
            TranscriptSegment(8.0, 9.0, "Снова.", "A"),
            TranscriptSegment(9.0, 10.0, "Кто?"),
            TranscriptSegment(10.0, 11.0, "Я.", "A"),
        ), 11.0)
        fun render(format: ExportFormat) = TranscriptExporter.render(t, format, "test")
        assertEquals("A: Один. Два. Три.\n\nB: Да.\n\nA: Снова.\n\nКто?\n\nA: Я.", render(ExportFormat.TXT_DIARIZE))
        assertEquals("[00:00 - 00:07] A: Один. Два. Три.", render(ExportFormat.TXT_DIARIZE_TIMECODES).lines().first())
        assertTrue(render(ExportFormat.MARKDOWN).contains("Один. Два. Три."))
        for (format in listOf(ExportFormat.SRT, ExportFormat.VTT)) assertEquals(7, render(format).lines().count { "-->" in it })
        assertTrue(render(ExportFormat.SRT).contains("A: Я."))
    }


    private val transcript = Transcript(
        segments = listOf(
            TranscriptSegment(0.0, 4.5, "Добрый день."),
            TranscriptSegment(4.5, 9.25, "Начнём встречу."),
            TranscriptSegment(75.5, 80.0, "Последний пункт."),
        ),
        durationSeconds = 80.0,
    )

    private val diarized = Transcript(
        segments = listOf(
            TranscriptSegment(0.0, 4.0, "Первый говорит.", speaker = "Спикер 1"),
            TranscriptSegment(4.5, 8.0, "Второй отвечает.", speaker = "Спикер 2"),
            TranscriptSegment(8.5, 12.0, "Снова первый.", speaker = "Спикер 1"),
        ),
        durationSeconds = 12.0,
    )

    @Test
    fun plainTextJoinsSegmentsIntoOneParagraph() {
        // Между второй и третьей репликой 66 секунд — это новый абзац.
        assertEquals(
            "Добрый день. Начнём встречу.\n\nПоследний пункт.",
            TranscriptExporter.render(transcript, ExportFormat.TXT, "встреча"),
        )
    }

    @Test
    fun plainTextBreaksParagraphsOnLongPauses() {
        val withPause = Transcript(
            segments = listOf(
                TranscriptSegment(0.0, 2.0, "Первая часть."),
                TranscriptSegment(10.0, 12.0, "Вторая часть."),
            ),
            durationSeconds = 12.0,
        )
        assertEquals(
            "Первая часть.\n\nВторая часть.",
            TranscriptExporter.render(withPause, ExportFormat.TXT, "файл"),
        )
    }

    @Test
    fun timecodeTextUsesShortTimestamps() {
        assertEquals(
            "[00:00 - 00:04] Добрый день.\n" +
                "[00:04 - 00:09] Начнём встречу.\n" +
                "[01:15 - 01:20] Последний пункт.",
            TranscriptExporter.render(transcript, ExportFormat.TXT_TIMECODES, "встреча"),
        )
    }

    @Test
    fun diarizedTextAddsSpeakerNames() {
        assertEquals(
            "[00:00 - 00:04] Спикер 1: Первый говорит.\n" +
                "[00:04 - 00:08] Спикер 2: Второй отвечает.\n" +
                "[00:08 - 00:12] Спикер 1: Снова первый.",
            TranscriptExporter.render(diarized, ExportFormat.TXT_DIARIZE_TIMECODES, "встреча"),
        )
    }

    @Test
    fun diarizedParagraphsGroupByVoiceAndKeepUnlabelledSpeechSeparate() {
        val result = Transcript(
            listOf(
                TranscriptSegment(0.0, 1.0, "One.", "A"),
                TranscriptSegment(1.0, 2.0, "Two.", "A"),
                TranscriptSegment(2.0, 3.0, "Unassigned."),
                TranscriptSegment(3.0, 4.0, "Three.", "B"),
            ),
            4.0,
        )
        assertEquals(
            "A: One. Two.\n\nUnassigned.\n\nB: Three.",
            TranscriptExporter.render(result, ExportFormat.TXT_DIARIZE, "chat"),
        )
        assertEquals(
            "One. Two.\n\nUnassigned.\n\nThree.",
            TranscriptExporter.render(result, ExportFormat.TXT, "chat"),
        )
    }

    @Test
    fun srtUsesCommaMillisecondsAndNumbers() {
        val expected = """
            1
            00:00:00,000 --> 00:00:04,500
            Добрый день.

            2
            00:00:04,500 --> 00:00:09,250
            Начнём встречу.

            3
            00:01:15,500 --> 00:01:20,000
            Последний пункт.

        """.trimIndent()
        assertEquals(expected, TranscriptExporter.render(transcript, ExportFormat.SRT, "встреча"))
    }

    @Test
    fun srtLabelsSpeakerOnlyOnFirstCueOfReply() {
        val content = TranscriptExporter.render(diarized, ExportFormat.SRT, "встреча")
        assertTrue(content.contains("Спикер 1: Первый говорит."))
        assertTrue(content.contains("0.0".let { "00:00:04,500 --> 00:00:08,000\nСпикер 2: Второй отвечает." }))
        assertTrue("возврат к первому спикеру снова подписан", content.contains("Спикер 1: Снова первый."))
    }

    @Test
    fun vttUsesDotMillisecondsAndVoiceMarkup() {
        val content = TranscriptExporter.render(diarized, ExportFormat.VTT, "встреча")
        assertTrue(content.startsWith("WEBVTT\n\n"))
        assertTrue(content.contains("00:00:00.000 --> 00:00:04.000"))
        assertTrue(content.contains("<v Спикер 1>Первый говорит."))
        assertTrue(content.contains("<v Спикер 2>Второй отвечает."))
    }

    @Test
    fun markdownHasTitleAndTimedList() {
        val content = TranscriptExporter.render(transcript, ExportFormat.MARKDOWN, "встреча.mp4")
        assertTrue(content.startsWith("# Транскрипция: встреча.mp4"))
        assertTrue(content.contains("- `00:00 - 00:04` Добрый день."))
        assertTrue(content.contains("- `01:15 - 01:20` Последний пункт."))
    }

    @Test
    fun fileNamesFollowDesktopSuffixes() {
        assertEquals("встреча.txt", ExportFormat.TXT.fileName("встреча"))
        assertEquals("встреча_timecodes.txt", ExportFormat.TXT_TIMECODES.fileName("встреча"))
        assertEquals("встреча_diarize.txt", ExportFormat.TXT_DIARIZE.fileName("встреча"))
        assertEquals("встреча_diarize_timecodes.txt", ExportFormat.TXT_DIARIZE_TIMECODES.fileName("встреча"))
        assertEquals("встреча.md", ExportFormat.MARKDOWN.fileName("встреча"))
        assertEquals("встреча.srt", ExportFormat.SRT.fileName("встреча"))
        assertEquals("встреча.vtt", ExportFormat.VTT.fileName("встреча"))
    }

    @Test
    fun emptySegmentsProduceEmptyFiles() {
        val empty = Transcript(emptyList(), 0.0)
        assertEquals("", TranscriptExporter.render(empty, ExportFormat.TXT, "пусто"))
        assertEquals(0, TranscriptExporter.render(empty, ExportFormat.SRT, "пусто").trim().length)
        assertTrue(TranscriptExporter.render(empty, ExportFormat.VTT, "пусто").startsWith("WEBVTT"))
    }

    @Test
    fun timestampsSwitchToHoursAfterAnHour() {
        assertEquals("00:00", TranscriptExporter.timestamp(0.9))
        assertEquals("01:15", TranscriptExporter.timestamp(75.5))
        assertEquals("01:02:03", TranscriptExporter.timestamp(3723.0))
        assertEquals("01:02:03,004", TranscriptExporter.subtitleTimestamp(3723.004, ','))
    }

    @Test
    fun subtitlesAndExportsAreByteIdenticalWithWordTimestampsAndReplies() {
        val base = Transcript(
            segments = listOf(
                TranscriptSegment(0.3, 2.55, "Да, да, в пять", speaker = "Спикер 1"),
                TranscriptSegment(3.0, 4.4, "Отлично, до встречи", speaker = "Спикер 1"),
            ),
            durationSeconds = 5.0,
        )
        val withWords = Transcript(
            segments = listOf(
                base.segments[0].copy(
                    words = listOf(
                        TimedWord(300L, 510L, 0, 2),
                        TimedWord(950L, 1150L, 4, 6),
                    ),
                ),
                base.segments[1].copy(
                    words = listOf(TimedWord(3000L, 3550L, 0, 7)),
                ),
            ),
            durationSeconds = 5.0,
        )
        for (format in ExportFormat.entries) {
            assertEquals(
                "формат $format не должен меняться от наличия words",
                TranscriptExporter.render(base, format, "встреча"),
                TranscriptExporter.render(withWords, format, "встреча"),
            )
        }
        // При правке текста субтитры меняют только текст, оставляя исходные границы времени.
        val edited = withWords.copy(
            segments = listOf(
                withWords.segments[0].copy(text = "Да, нет, в пять"),
                withWords.segments[1],
            ),
        )
        val srtBefore = TranscriptExporter.render(withWords, ExportFormat.SRT, "встреча")
        val srtAfter = TranscriptExporter.render(edited, ExportFormat.SRT, "встреча")
        assertEquals(
            srtBefore.lines().filter { "-->" in it },
            srtAfter.lines().filter { "-->" in it },
        )
        assertTrue(srtAfter.contains("Да, нет, в пять"))
    }
}
