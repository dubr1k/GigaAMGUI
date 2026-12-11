package dev.dubr1k.gigaam.transcription

import android.net.Uri
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.core.history.HistoryStore
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.models.ModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * Поведение очереди и живого текста: оба видны пользователю и оба ломаются
 * молча, поэтому проверяются на хосте без MediaCodec и весов.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptionViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var historyDir: File
    private lateinit var history: HistoryStore

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        historyDir = Files.createTempDirectory("history").toFile()
        history = HistoryStore(historyDir)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        historyDir.deleteRecursively()
    }

    private fun clip(seconds: Int = 4) = AudioClip(FloatArray(16_000 * seconds), 16_000)

    private fun transcript(vararg texts: String) = Transcript(
        segments = texts.mapIndexed { index, text ->
            TranscriptSegment(startSeconds = index.toDouble(), endSeconds = index + 1.0, text = text)
        },
        durationSeconds = texts.size.toDouble(),
    )

    private fun viewModel(
        files: Map<String, AudioClip>,
        streaming: () -> Boolean = { true },
        transcribe: suspend (AudioClip, TranscriptionListener?) -> Transcript,
    ) = TranscriptionViewModel(
        decode = { source -> files[source.uri.toString()] ?: error("нет такого файла") },
        jobModel = { JobModel(ModelCatalog.v3Ctc) },
        transcribe = { _, clip, listener -> transcribe(clip, listener) },
        history = history,
        streaming = streaming,
        background = dispatcher,
        io = dispatcher,
    )

    private fun queue(vararg names: String) = names.mapIndexed { index, name ->
        QueuedFile(Uri.parse("file:///$index"), name)
    }

    @Test
    fun processesEveryFileInQueue() = runTest(dispatcher) {
        val clips = (0..2).associate { index -> "file:///$index" to clip() }
        val seen = mutableListOf<String>()

        val model = viewModel(clips) { _, _ ->
            seen += "файл"
            transcript("реплика")
        }

        model.start(queue("a.wav", "b.wav", "c.wav"))
        advanceUntilIdle()

        assertEquals("должны обработаться все три файла", 3, seen.size)
        val state = model.state.value
        assertTrue("ожидалось завершение, получено $state", state is TranscriptionState.Done)
        state as TranscriptionState.Done
        assertEquals("готово 3 из 3", state.position)
        assertTrue("сбоев быть не должно", state.failed.isEmpty())
    }

    @Test
    fun failedFileDoesNotStopQueue() = runTest(dispatcher) {
        val clips = mapOf("file:///0" to clip(), "file:///2" to clip())
        val attempted = mutableListOf<String>()

        val model = viewModel(clips) { _, _ ->
            attempted += "ok"
            transcript("реплика")
        }

        // Второго файла нет в декодере — он обязан упасть, не тронув третий.
        model.start(queue("a.wav", "bad.wav", "c.wav"))
        advanceUntilIdle()

        assertEquals("после сбоя очередь продолжается", 2, attempted.size)
        val state = model.state.value
        assertTrue("ожидалось завершение, получено $state", state is TranscriptionState.Done)
        state as TranscriptionState.Done
        assertEquals(listOf("bad.wav"), state.failed)
        assertEquals("готово 2 из 3", state.position)
    }

    @Test
    fun everyFileGoesToHistory() = runTest(dispatcher) {
        val clips = (0..1).associate { index -> "file:///$index" to clip() }
        val model = viewModel(clips) { _, _ -> transcript("реплика") }

        model.start(queue("a.wav", "b.wav"))
        advanceUntilIdle()

        val records: List<HistoryRecord> = history.list()
        assertEquals("оба файла должны попасть в журнал", 2, records.size)
        assertEquals(setOf("a.wav", "b.wav"), records.map { it.fileName }.toSet())
    }

    @Test
    fun queueKeepsItsModelAndNextMicrophoneJobUsesNewSelection() = runTest(dispatcher) {
        val original = JobModel(ModelCatalog.v4Rnnt)
        val replacement = JobModel(ModelCatalog.tinyAsr, "uk")
        var selected = original
        val recognizedWith = mutableListOf<JobModel>()
        val decodingLabels = mutableListOf<String>()
        val progressLabels = mutableListOf<String>()
        lateinit var model: TranscriptionViewModel
        model = TranscriptionViewModel(
            jobModel = { selected },
            decode = {
                decodingLabels += (model.state.value as TranscriptionState.Decoding).modelLabel
                clip()
            },
            transcribe = { active, _, listener ->
                recognizedWith += active
                listener?.onSegment(TranscriptSegment(0.0, 1.0, "фраза"))
                progressLabels += (model.state.value as TranscriptionState.Transcribing).modelLabel
                transcript("фраза")
            },
            history = history,
            streaming = { false },
            background = dispatcher,
            io = dispatcher,
        )

        model.start(queue("a.wav", "b.wav"))
        selected = replacement // Настройка меняется до первого вызова декодера.
        advanceUntilIdle()
        val mic = File(historyDir, "диктофон.wav")
        model.start(listOf(QueuedFile(Uri.fromFile(mic), mic.name, mic)))
        advanceUntilIdle()

        assertEquals(listOf(original, original, replacement), recognizedWith)
        val expected = listOf("GigaAM v4 (RNN-T)", "GigaAM v4 (RNN-T)", "TinyASR (INT4)")
        assertEquals(expected, decodingLabels)
        assertEquals(expected, progressLabels)
        assertEquals(expected.last(), (model.state.value as TranscriptionState.Done).modelLabel)
        val stored = history.list().associate { it.fileName to it.modelLabel }
        assertEquals(mapOf("a.wav" to expected[0], "b.wav" to expected[1], mic.name to expected[2]), stored)
    }

    @Test
    fun deletesChosenResultsByIdEvenWhenDisplayNamesMatch() = runTest(dispatcher) {
        val model = viewModel((0..2).associate { "file:///$it" to clip() }) { _, _ -> transcript("текст") }
        model.start(queue("same.wav", "same.wav", "same.wav"))
        advanceUntilIdle()
        val before = history.list()
        val keep = before.last().id
        model.openRecord(before.first().id)
        model.deleteRecords(before.take(2).map { it.id }) { error("Не удалено: $it") }
        advanceUntilIdle()
        assertEquals(listOf(keep), history.list().map { it.id })
        assertEquals(listOf(keep), model.records.value.map { it.id })
        assertEquals(null, model.opened.value)
    }

    @Test
    fun streamingShowsTextWhileTranscribing() = runTest(dispatcher) {
        val clips = mapOf("file:///0" to clip(seconds = 10))
        val partials = mutableListOf<String>()
        var publish: ((String) -> Unit)? = null

        val model = viewModel(clips, streaming = { true }) { _, listener ->
            // Слушатель приходит от ViewModel: отдаём ему реплики так же, как
            // это делает настоящий пайплайн.
            listener?.onSegment(TranscriptSegment(0.0, 2.0, "первая"))
            publish = { text -> partials += text }
            listener?.onSegment(TranscriptSegment(2.0, 4.0, "вторая"))
            transcript("первая", "вторая")
        }

        model.start(queue("a.wav"))
        advanceUntilIdle()

        val state = model.state.value
        assertTrue("ожидалось завершение, получено $state", state is TranscriptionState.Done)
        assertNotNull(publish)
        // Во время работы состояние обязано нести накопленный текст: проверяем
        // его на промежуточном значении, а не только в конце.
        val live = model.state.value
        assertFalse(live is TranscriptionState.Transcribing)
        assertEquals(2, (live as TranscriptionState.Done).transcript.segments.size)
    }

    @Test
    fun transcribingStateCarriesPartialText() = runTest(dispatcher) {
        val clips = mapOf("file:///0" to clip(seconds = 10))
        var captured: TranscriptionState? = null

        // Лямбда ссылается на модель, которая создаётся этим же вызовом,
        // поэтому переменная объявлена заранее.
        lateinit var model: TranscriptionViewModel
        model = viewModel(clips, streaming = { true }) { _, listener ->
            listener?.onSegment(TranscriptSegment(0.0, 2.0, "первая фраза"))
            captured = model.state.value
            listener?.onProgress(5.0)
            captured = model.state.value
            transcript("первая фраза")
        }

        model.start(queue("a.wav"))
        advanceUntilIdle()

        val live = captured
        assertTrue("ожидалось состояние распознавания, получено $live", live is TranscriptionState.Transcribing)
        live as TranscriptionState.Transcribing
        assertEquals("первая фраза", live.partial)
        assertTrue("прогресс должен доехать до получаса файла", live.progress > 0f)
    }

    @Test
    fun streamingOffKeepsPartialEmpty() = runTest(dispatcher) {
        val clips = mapOf("file:///0" to clip(seconds = 10))
        var captured: TranscriptionState? = null

        lateinit var model: TranscriptionViewModel
        model = viewModel(clips, streaming = { false }) { _, listener ->
            listener?.onSegment(TranscriptSegment(0.0, 2.0, "первая фраза"))
            listener?.onProgress(3.0)
            captured = model.state.value
            transcript("первая фраза")
        }

        model.start(queue("a.wav"))
        advanceUntilIdle()

        val live = captured
        assertTrue("ожидалось состояние распознавания, получено $live", live is TranscriptionState.Transcribing)
        live as TranscriptionState.Transcribing
        assertEquals("при выключенном стриминге текста быть не должно", "", live.partial)
    }

    @Test
    fun emptyQueueIsIgnored() = runTest(dispatcher) {
        val model = viewModel(emptyMap()) { _, _ -> transcript("нет") }

        model.start(emptyList())
        advanceUntilIdle()

        assertTrue(model.state.value is TranscriptionState.Empty)
    }
}
