package dev.dubr1k.gigaam.recording

import dev.dubr1k.gigaam.audio.Recorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Диктофон проверяется на фейковом рекордере: настоящий микрофон на хосте
 * недоступен, а поведение — переходы состояния и передача файла — от него не
 * зависит.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var directory: File
    private val savedDir get() = File(directory, "recordings")
    private val store get() = RecordingStore(savedDir, directory)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        directory = Files.createTempDirectory("records").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        directory.deleteRecursively()
    }

    /** Пишет файл в тот адрес, который дал ViewModel, — как настоящий рекордер. */
    private class FakeRecorder : Recorder {
        var started = 0
        var stopped = 0
        var cancelled = 0
        var failOnStart: String? = null
        var writesBytes = 100

        private var target: File? = null

        override var seconds: Double = 0.0
        override var level: Float = 0f
        override var isRecording: Boolean = false
        var activePcmListener: dev.dubr1k.gigaam.audio.PcmListener? = null
        override fun setPcmListener(listener: dev.dubr1k.gigaam.audio.PcmListener?) {
            activePcmListener = listener
        }

        override fun startPreview() { isRecording = true }

        override fun start(target: File) {
            failOnStart?.let { throw IllegalStateException(it) }
            started += 1
            this.target = target
            isRecording = true
            target.writeBytes(ByteArray(writesBytes))
        }

        override fun stop(): File? {
            stopped += 1
            isRecording = false
            val file = target ?: return null
            return if (writesBytes > 0) {
                file.parentFile?.mkdirs()
                file.writeBytes(ByteArray(writesBytes))
                file
            } else {
                file.delete()
                null
            }
        }

        override fun cancel() {
            cancelled += 1
            isRecording = false
            target?.delete()
        }
    }

    @Test
    fun micTestDoesNotPublishRecordingsAndReleasesInputForNormalCapture() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val vm = viewModel(recorder)
        vm.startMicTest(withRecognition = false)
        assertTrue(recorder.isRecording)
        assertEquals(RecordingState.Idle, vm.state.value)
        recorder.activePcmListener!!.onPcm(0L, ShortArray(1600) { 130 }, 1600)
        assertTrue(vm.meter.value!!.speech)
        vm.stopMicTest()
        advanceUntilIdle()
        assertFalse(recorder.isRecording)
        assertTrue(store.list().isEmpty())
        vm.start()
        vm.pause(true)
        assertEquals(null, vm.meter.value)
        vm.pause(false)
        vm.cancel()
        advanceUntilIdle()
        assertEquals(RecordingState.Idle, vm.state.value)
    }

    @Test
    fun previewRecognizesQuietSpeechButDoesNotSaveIt() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val recognized = java.util.concurrent.CountDownLatch(2)
        val vm = RecordingViewModel(
            recorder, store, dispatcher,
            liveRecognizerFactory = {
                LiveWindowRecognizer { _, _ ->
                    recognized.countDown()
                    LiveWindowOutput("preview")
                }
            },
            onLiveCompleted = { _, _ -> error("preview must not be published") },
        )
        vm.startMicTest(withRecognition = true)
        try {
            // Вход во второй вызов гарантирует публикацию первого черновика.
            repeat(14) { i -> recorder.activePcmListener!!.onPcm(i * 1600L, ShortArray(1600) { 140 }, 1600) }
            assertTrue(recognized.await(2, java.util.concurrent.TimeUnit.SECONDS))
            advanceTimeBy(110)
            assertEquals("preview", vm.liveSnapshot.value.draft?.text)
        } finally {
            vm.stopMicTest()
        }
        advanceUntilIdle()
        assertTrue(vm.liveSnapshot.value.allPhrases.isEmpty())
        assertTrue(store.list().isEmpty())
    }

    private fun viewModel(recorder: Recorder) =
        RecordingViewModel(
            recorder = recorder,
            store = store,
            dispatcher = dispatcher,
            nameFor = { "record.wav" },
            now = { 0L },
        )

    @Test
    fun deletesOnlySelectedWavsAndLeavesOtherFilesAlone() = runTest(dispatcher) {
        val model = viewModel(FakeRecorder())
        val names = listOf("first.wav", "second.wav", "keep.wav")
        for (name in names) store.save(store.newDraft().apply { writeBytes(ByteArray(128)) }, name)
        val outside = File(directory, "private.wav").apply { writeText("keep") }
        val chosen = store.list().filter { it.file.name != "keep.wav" }
        var failures = 0
        model.deleteRecordings(chosen + SavedRecording(outside, outside.lastModified())) { failures = it }
        advanceUntilIdle()
        assertEquals(1, failures)
        assertEquals(listOf("keep.wav"), model.recordings.value.map { it.file.name })
        assertEquals("keep", outside.readText())
    }

    @Test
    fun pausedRecordingCanResumeAndSave() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val vm = viewModel(recorder)
        vm.start()
        vm.pause(true)
        assertTrue((vm.state.value as RecordingState.Recording).paused)
        vm.pause(false)
        assertTrue(!(vm.state.value as RecordingState.Recording).paused)
        vm.stop()
        advanceUntilIdle()
        assertEquals(1, store.list().size)
    }

    @Test
    fun recoversInterruptedWavOnlyOnce() {
        val draft = store.newDraft()
        dev.dubr1k.gigaam.core.media.WavFileWriter(draft).use { it.append(ShortArray(16000)) }
        java.io.RandomAccessFile(draft, "rw").use {
            it.seek(4); it.writeInt(0); it.seek(40); it.writeInt(0)
        }
        store.recoverDrafts()
        store.recoverDrafts()
        val file = store.list().single().file
        val clip = dev.dubr1k.gigaam.core.media.WavDecoder().decode(file.readBytes())
        assertEquals(16000, clip.samples.size)
    }

    @Test
    fun startMovesToRecordingWithTimerTicking() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val model = viewModel(recorder)

        model.start()
        val started = model.state.value
        assertTrue("ожидалась запись, получено $started", started is RecordingState.Recording)
        assertEquals(1, recorder.started)

        recorder.seconds = 1.5
        recorder.level = 0.4f
        // Только advanceTimeBy: тикер работает, пока идёт запись, и
        // advanceUntilIdle на нём висит — он ждёт конца бесконечного цикла.
        advanceTimeBy(3 * RecordingViewModel.TICK_MILLIS)

        val ticking = model.state.value
        assertTrue("таймер должен идти, получено $ticking", ticking is RecordingState.Recording)
        ticking as RecordingState.Recording
        assertEquals(1.5, ticking.seconds, 1e-6)
        assertEquals(0.4f, ticking.level, 1e-6f)

        // Гасим запись: runTest сам продвигает время и на живом тикере
        // крутился бы бесконечно.
        model.cancel()
    }

    @Test
    fun stopHandsFileToTranscription() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        var handedName: String? = null
        var handedFile: File? = null

        val model = viewModel(recorder)

        model.start()
        model.stop { file ->
            handedFile = file
            handedName = file.name
        }
        advanceUntilIdle()

        assertEquals("имя записи", "record.wav", handedName)
        assertTrue("файл записи должен существовать", handedFile?.isFile == true)
        assertEquals(handedFile, store.list().single().file)
        assertEquals(RecordingState.Idle, model.state.value)
        assertEquals(1, recorder.stopped)
    }

    @Test
    fun cancelDeletesRecordingAndStaysIdle() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val model = viewModel(recorder)

        model.start()
        assertTrue("черновик не должен попасть в журнал", store.list().isEmpty())
        model.cancel()
        advanceUntilIdle()

        assertEquals(1, recorder.cancelled)
        assertTrue("отменённой записи не должно остаться", directory.listFiles().orEmpty().isEmpty())
        assertTrue(store.list().isEmpty())
        assertEquals(RecordingState.Idle, model.state.value)
    }

    @Test
    fun unavailableMicrophoneShowsReadableError() = runTest(dispatcher) {
        val recorder = FakeRecorder().apply { failOnStart = "нет разрешения" }
        val model = viewModel(recorder)

        model.start()
        advanceUntilIdle()

        val state = model.state.value
        assertTrue("ожидалась ошибка, получено $state", state is RecordingState.Failed)
        assertEquals("нет разрешения", (state as RecordingState.Failed).message)

        model.dismissError()
        assertEquals(RecordingState.Idle, model.state.value)
    }

    @Test
    fun emptyRecordingIsReportedInsteadOfSilence() = runTest(dispatcher) {
        val recorder = FakeRecorder().apply { writesBytes = 0 }
        var called = false
        val model = viewModel(recorder)

        model.start()
        model.stop { called = true }
        advanceUntilIdle()

        val state = model.state.value
        assertTrue("пустая запись — это ошибка, получено $state", state is RecordingState.Failed)
        assertFalse("файл не должен передаваться дальше", called)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun stopOnlyPreservesBothSameNamedRecordingsAlongsideLegacyAudioAfterRestart() = runTest(dispatcher) {
        savedDir.mkdirs()
        val old = File(savedDir, "Запись 2025-01-01 10-00-00.wav").apply { writeBytes(ByteArray(120)) }
        File(savedDir, "empty.wav").writeBytes(ByteArray(44)) // older versions could leave a header on cancel
        val recorder = FakeRecorder()
        val model = viewModel(recorder)
        model.start()
        model.stop()
        advanceUntilIdle()
        recorder.writesBytes = 200
        model.start()
        model.stop()
        advanceUntilIdle()

        val reopened = viewModel(FakeRecorder())
        advanceUntilIdle()
        val files = reopened.recordings.value.map { it.file }
        assertTrue(old in files)
        assertEquals(listOf(100L, 120L, 200L), files.map { it.length() }.sorted())
    }

    @Test
    fun nameCarriesDateTime() {
        val name = RecordingViewModel.defaultName(0L, "Запись")
        assertTrue("в имени есть дата: $name", name.startsWith("Запись "))
        assertTrue("расширение wav: $name", name.endsWith(".wav"))
    }

    @Test
    fun liveModeSavesWavFirstAndCompletesWithSingleTranscript() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        var completedFile: File? = null
        var completedText: String? = null
        val vm = RecordingViewModel(
            recorder = recorder,
            store = store,
            dispatcher = dispatcher,
            nameFor = { "live-rec.wav" },
            now = { 0L },
            liveRecognizerFactory = {
                LiveWindowRecognizer { _, _ -> LiveWindowOutput("добрый день") }
            },
            onLiveCompleted = { wav, transcript ->
                completedFile = wav
                completedText = transcript.text
            },
        )

        vm.start(liveMode = true)
        val rec = vm.state.value as RecordingState.Recording
        assertTrue(rec.liveMode)

        val speech = ShortArray(3200) { i -> (10_000.0 * kotlin.math.sin(i / 8.0)).toInt().toShort() }
        recorder.activePcmListener?.onPcm(0L, speech, speech.size)
        recorder.seconds = 0.2

        vm.stop()
        advanceUntilIdle()

        assertTrue("WAV сохранён в каталоге записей", completedFile?.isFile == true)
        assertEquals("добрый день", completedText)
        assertEquals(RecordingState.Idle, vm.state.value)
    }
}
