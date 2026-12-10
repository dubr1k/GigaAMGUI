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

        override fun start(target: File) {
            failOnStart?.let { throw IllegalStateException(it) }
            started += 1
            this.target = target
            isRecording = true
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
                null
            }
        }

        override fun cancel() {
            cancelled += 1
            isRecording = false
            target?.delete()
        }
    }

    private fun viewModel(recorder: Recorder, onRecorded: (File, String) -> Unit = { _, _ -> }) =
        RecordingViewModel(
            recorder = recorder,
            onRecorded = onRecorded,
            dispatcher = dispatcher,
            nameFor = { "record.wav" },
            now = { 0L },
        )

    @Test
    fun startMovesToRecordingWithTimerTicking() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        val model = viewModel(recorder)

        model.start(directory)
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

        val model = viewModel(recorder) { file, name ->
            handedFile = file
            handedName = name
        }

        model.start(directory)
        model.stop()
        advanceUntilIdle()

        assertEquals("имя записи", "record.wav", handedName)
        assertTrue("файл записи должен существовать", handedFile?.isFile == true)
        assertEquals(RecordingState.Idle, model.state.value)
        assertEquals(1, recorder.stopped)
    }

    @Test
    fun cancelDeletesRecordingAndStaysIdle() = runTest(dispatcher) {
        val recorder = FakeRecorder()
        var called = false
        val model = viewModel(recorder) { _, _ -> called = true }

        model.start(directory)
        model.cancel()
        advanceUntilIdle()

        assertEquals(1, recorder.cancelled)
        assertFalse("отмена не должна запускать распознавание", called)
        assertEquals(RecordingState.Idle, model.state.value)
    }

    @Test
    fun unavailableMicrophoneShowsReadableError() = runTest(dispatcher) {
        val recorder = FakeRecorder().apply { failOnStart = "нет разрешения" }
        val model = viewModel(recorder)

        model.start(directory)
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
        val model = viewModel(recorder) { _, _ -> called = true }

        model.start(directory)
        model.stop()
        advanceUntilIdle()

        val state = model.state.value
        assertTrue("пустая запись — это ошибка, получено $state", state is RecordingState.Failed)
        assertFalse("файл не должен передаваться дальше", called)
    }

    @Test
    fun nameCarriesDateTime() {
        val name = RecordingViewModel.defaultName(0L)
        assertTrue("в имени есть дата: $name", name.startsWith("Запись "))
        assertTrue("расширение wav: $name", name.endsWith(".wav"))
    }
}
