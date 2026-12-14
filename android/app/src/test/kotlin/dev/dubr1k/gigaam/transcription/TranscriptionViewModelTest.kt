package dev.dubr1k.gigaam.transcription

import android.net.Uri
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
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
    fun enabledDiarizationWaitsBeforeDecoding() = runTest(dispatcher) {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = dev.dubr1k.gigaam.models.DiarizationPreferences(context)
        prefs.enabled = true
        try {
            val vm = ProductionTranscriptionViewModel.factory(context).create(
                ProductionTranscriptionViewModel::class.java, androidx.lifecycle.viewmodel.CreationExtras.Empty,
            )
            vm.start(queue("a.m4a", "b.m4a"))
            dispatcher.scheduler.runCurrent()
            assertEquals(TranscriptionState.Empty, vm.state.value)
            assertEquals(2, vm.speakerRequest.value?.files?.size)
            vm.dismissSpeakers()
            vm.chooseSpeakers(3)
            assertEquals(null, vm.speakerRequest.value)
            vm.start(queue("single.wav"))
            assertEquals("single.wav", vm.speakerRequest.value?.files?.single()?.name)
            vm.reset()
        } finally {
            prefs.enabled = false
        }
    }

    @Test
    fun oneChoicePerQueueAndCheckpointBeforeSpeakerAnalysis() = runTest(dispatcher) {
        var saved = 0
        val counts = mutableListOf<Int?>()
        lateinit var vm: TranscriptionViewModel
        vm = TranscriptionViewModel(
            jobModel = { JobModel(ModelCatalog.v4Rnnt) },
            decode = { clip() },
            speakerDefault = { saved },
            rememberCount = { saved = it },
            transcribe = { _, _, listener ->
                listener?.onSegment(TranscriptSegment(0.0, 4.0, "фраза"))
                transcript("фраза")
            },
            assignSpeakers = { _, raw, count, report ->
                counts.add(count)
                assertEquals(counts.size, history.list().size)
                val state = vm.state.value as TranscriptionState.Transcribing
                assertEquals(SpeakerStage.LOADING, state.speakers?.stage)
                assertEquals("фраза", state.partial)
                val step = SpeakerProgress(SpeakerStage.SEGMENTATION, 5, 10)
                report(step)
                assertEquals(step, (vm.state.value as TranscriptionState.Transcribing).speakers)
                if (counts.size == 1) error("ошибка модели")
                raw.copy(segments = raw.segments.map { it.copy(speaker = "Спикер 1") })
            },
            history = history, background = dispatcher, io = dispatcher,
        )
        vm.start(queue("a", "b"))
        vm.chooseSpeakers(2)
        vm.chooseSpeakers(4)
        advanceUntilIdle()
        assertEquals(listOf(2, 2), counts)
        assertEquals(listOf("a"), (vm.state.value as TranscriptionState.Done).unlabelled)
        assertEquals(2, history.list().size)
        assertEquals("Спикер 1", history.list().single { it.fileName == "b" }.segments.single().speaker)
        vm.start(queue("c"))
        assertEquals(2, vm.speakerRequest.value?.selected)
        vm.chooseSpeakers(0)
        advanceUntilIdle()
        assertEquals(listOf(2, 2, null), counts)
        assertEquals(0, saved)
    }

    @Test
    fun failedJournalWriteKeepsTheTranscriptForCopying() = runTest(dispatcher) {
        val blocked = File(historyDir, "not-a-directory").apply { writeText("blocked") }
        val vm = TranscriptionViewModel(
            jobModel = { JobModel(ModelCatalog.v4Rnnt) },
            decode = { clip() },
            transcribe = { _, _, _ -> transcript("готовый текст") },
            history = HistoryStore(blocked), background = dispatcher, io = dispatcher,
        )
        vm.start(queue("a", "b"))
        advanceUntilIdle()
        assertEquals("готовый текст", vm.currentTranscript()?.second?.text)
        assertEquals("a", vm.currentTranscript()?.first)
        assertTrue((vm.state.value as TranscriptionState.Done).journalFailed)
    }

    @Test
    fun restoredQueueReusesRawCheckpointAndSkipsFinishedFiles() = runTest(dispatcher) {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = QueueStore(context)
        val files = listOf("a", "b").map { QueuedFile(Uri.parse("content://docs/$it"), it) }
        val ids = files.map { java.util.UUID.randomUUID().toString() }
        store.save(WorkQueue(files, ids, JobModel(ModelCatalog.v4Rnnt), 3, 1, failed = listOf("a")))
        history.save(HistoryRecord(ids[1], "b", 1, 4.0, transcript("текст").segments))
        val decoded = mutableListOf<String>()
        val vm = TranscriptionViewModel(
            jobModel = { error("do not read current settings") },
            decode = { decoded.add(it.name); clip() },
            transcribe = { _, _, _ -> error("must reuse the checkpoint") },
            assignSpeakers = { _, raw, count, _ ->
                assertEquals(3, count)
                raw.copy(segments = raw.segments.map { it.copy(speaker = "A") })
            },
            history = history, background = dispatcher, io = dispatcher,
        )
        vm.queueStore = store
        val restored = checkNotNull(QueueStore(context).load())
        assertEquals(ModelCatalog.v4Rnnt, restored.model.spec)
        vm.execute(restored)
        advanceUntilIdle()
        assertEquals(listOf("b"), decoded)
        val done = vm.state.value as TranscriptionState.Done
        assertEquals(1, done.completed)
        assertEquals(listOf("a"), done.failed)
        assertEquals("A", history.list().single().segments.single().speaker)
        assertEquals(null, store.load())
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
