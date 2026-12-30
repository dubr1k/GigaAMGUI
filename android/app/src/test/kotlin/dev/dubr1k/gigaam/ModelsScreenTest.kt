package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.transcription.WorkQueue
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.HomeSetup
import androidx.compose.ui.test.assertIsNotEnabled
import dev.dubr1k.gigaam.transcription.JobModel
import dev.dubr1k.gigaam.transcription.QueuedFile
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.SetupRequest
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
import dev.dubr1k.gigaam.ui.ProcessingSetup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.models.DownloadTitle
import dev.dubr1k.gigaam.models.ModelsState
import dev.dubr1k.gigaam.ui.MODELS_LIST_TAG
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.formatSize
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import dev.dubr1k.gigaam.models.AsrModelPreferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ModelsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setState(
        state: ModelsState,
        onSelect: (String) -> Unit = {},
        onDownload: () -> Unit = {},
        onDownloadDiarization: () -> Unit = {},
        onDiarizationChange: (Boolean) -> Unit = {},
        onBack: (() -> Unit)? = null,
        tinyLanguage: dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
        onTinyLanguageChange: (dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage) -> Unit = {},
    ) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = state,
                    onDownload = onDownload,
                    onRetry = {},
                    onSelect = onSelect,
                    onDownloadDiarization = onDownloadDiarization,
                    onDiarizationChange = onDiarizationChange,
                    onBack = onBack,
                    tinyLanguage = tinyLanguage,
                    onTinyLanguageChange = onTinyLanguageChange,
                )
            }
        }
    }

    private fun options(selected: String = "v3_ctc", installed: Set<String> = emptySet()) =
        ModelCatalog.models.map { spec ->
            ModelOption(spec, installed = spec.key in installed, selected = spec.key == selected)
        }

    @Test
    @Config(sdk = [34], qualifiers = "ru-w411dp-h891dp")
    fun listShowsEveryModelWithNotes() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"))

        compose.onNodeWithText(context.getString(R.string.models_title)).assertIsDisplayed()

        // Список прокручиваемый: до последней строки доходим прокруткой,
        // иначе тест проверяет только то, что влезло на экран.
        ModelCatalog.models.forEach { spec ->
            compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(spec.title))
            compose.onNodeWithText(spec.title).assertIsDisplayed()
            compose.onNode(hasText(spec.title) and hasText(spec.note)).assertIsDisplayed()
        }
    }

    @Test
    fun selectedModelCanBeDownloadedWithoutScrollingPastOtherSettings() {
        var started = false
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onDownload = { started = true })
        compose.onNodeWithText(context.getString(R.string.models_download)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(true, started) }
    }

    @Test
    fun notInstalledSelectionShowsDownloadButton() {
        setState(ModelsState.Ready(options(selected = "v4_rnnt"), selectedKey = "v4_rnnt"))

        // Перематываем к выбранной модели.
        compose.onNodeWithTag(MODELS_LIST_TAG)
            .performScrollToNode(hasText(context.getString(R.string.models_download)))
        compose.onNodeWithText(context.getString(R.string.models_download)).assertIsDisplayed()
    }

    @Test
    fun installedSelectionShowsStatusWithoutRepeatingTitle() {
        setState(
            ModelsState.Ready(
                options(selected = "v4_rnnt", installed = setOf("v4_rnnt")),
                selectedKey = "v4_rnnt",
            ),
        )

        val spec = ModelCatalog.v4Rnnt
        val status = context.getString(R.string.models_installed, spec.kindLabel,
            formatSize(spec.files.sumOf { it.sizeBytes }, context.resources))
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(spec.title))
        compose.onNode(hasText(spec.title) and hasText(status)).assertIsDisplayed()
        compose.onAllNodesWithText(spec.title, substring = true).assertCountEquals(1)
        compose.onNodeWithText(context.getString(R.string.models_download)).assertDoesNotExist()
    }

    @Test
    fun tappingModelAsksToSelectIt() {
        var chosen: String? = null
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onSelect = { chosen = it })

        val multilingual = ModelCatalog.multilingualV2Rnnt.title
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(multilingual))
        compose.onNodeWithText(multilingual).performClick()

        assertEquals("multilingual_v2_rnnt", chosen)
    }

    @Test
    fun downloadingStateShowsPercent() {
        setState(ModelsState.Downloading(DownloadTitle.Model("GigaAM v4"), 113_073_143L, 226_146_286L))

        compose.onNodeWithText(
            context.getString(
                R.string.models_downloading,
                formatSize(113_073_143L, context.resources),
                formatSize(226_146_286L, context.resources),
            ),
        ).assertIsDisplayed()
    }

    @Test
    fun failedStateShowsMessageAndRetry() {
        setState(ModelsState.Failed("Нет сети"))

        compose.onNodeWithText("Нет сети").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.models_retry)).assertIsDisplayed()
    }

    @Test
    fun speakerModelsOfferDownloadWhenMissing() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc", diarizationInstalled = false))

        // Блок спикеров живёт под списком моделей: до него доходим прокруткой.
        val title = context.getString(R.string.diarization_title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(title))
        compose.onNodeWithText(title).assertIsDisplayed()

        val download = context.getString(R.string.diarization_download)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(download))
        compose.onNodeWithText(download).assertIsDisplayed()
    }

    @Test
    fun v3RnntIsSelectableNextToV3Ctc() {
        var chosen: String? = null
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onSelect = { chosen = it })

        val rnnt = ModelCatalog.v3E2eRnnt.title
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(rnnt))
        compose.onNodeWithText(rnnt).performClick()

        assertEquals("строка новой модели должна выбирать свой ключ", "v3_e2e_rnnt", chosen)
    }

    @Test
    fun audioImportSelectsAndPersistsTrack() {
        val prefs = AsrModelPreferences(context)
        prefs.audioMode = -1
        val mode = androidx.compose.runtime.mutableIntStateOf(-1)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = ModelsState.Ready(options(), "v3_ctc"),
                    onDownload = {}, onRetry = {}, onSelect = {},
                    audioMode = mode.intValue,
                    onAudioModeChange = { prefs.audioMode = it; mode.intValue = it },
                )
            }
        }
        val auto = context.getString(R.string.ff_auto)
        fun choose(label: String, option: String, expected: Int) {
            val button = context.getString(R.string.ff_setting, label)
            compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(button))
            compose.onNodeWithText(button).performClick()
            compose.onNodeWithTag("choice-list").performScrollToNode(hasText(option))
            compose.onNodeWithText(option).performClick()
            assertEquals(expected, AsrModelPreferences(context).audioMode)
        }
        val last = context.getString(R.string.ff_track, 16)
        choose(auto, "FFmpeg", 0)
        choose("FFmpeg", last, 16)
        choose(last, auto, -1)
    }

    @Test
    fun queueDialogOffersAutoAndManualCountOrCancel() {
        val selected = mutableListOf<Pair<Int?, TinyAsrLanguage?>>()
        var cancelled = false
        val request = SetupRequest(listOf("first.m4a", "second.wav", "third.mp3").map { QueuedFile(android.net.Uri.EMPTY, it) }, JobModel(ModelCatalog.tinyAsr), null)
        val models = ModelsState.Ready(options(selected = "tinyasr", installed = setOf("tinyasr")), "tinyasr", true)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ProcessingSetup(request, models, {}, { cancelled = true }) { n, lang, _ -> selected.add(n to lang) }
            }
        }
        val auto = context.getString(R.string.speakers_auto)
        val title = context.getString(R.string.speakers_title)
        val language = context.getString(R.string.models_tiny_language)
        val start = context.getString(R.string.setup_start)
        compose.onNodeWithText(context.getString(R.string.speakers_queue, 3)).assertIsDisplayed()
        compose.onNodeWithText("first.m4a").assertIsDisplayed()
        compose.onNodeWithText("$title: $auto").assertDoesNotExist()
        compose.onNodeWithText("$language: $auto").performClick()
        compose.onNodeWithTag("language-search").performTextInput("Deutsch")
        compose.onNodeWithText(" · de", substring = true).performClick()
        compose.onNodeWithText("$language: ", substring = true).performClick()
        compose.onNodeWithTag("language-search").performTextInput("Engl")
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithTag("setup-speakers").performClick()
        compose.onNodeWithText("$title: $auto").performClick()
        compose.onNodeWithTag("choice-list").performScrollToNode(hasText("20"))
        compose.onNodeWithText("20").performClick()
        assertEquals(0, selected.size)
        compose.onNodeWithText(start).performClick()
        compose.onNodeWithText("$title: 20").performClick()
        compose.onNodeWithText(auto).performClick()
        compose.onNodeWithText(start).performClick()
        compose.onNodeWithTag("setup-speakers").performClick()
        compose.onNodeWithText(start).performClick()
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        assertEquals(listOf(20, 0, null).map { it to TinyAsrLanguage.ENGLISH }, selected)
        assertEquals(true, cancelled)
    }

    @Test fun homeChoicesReachQueueAndCanBeEditedBeforeStart() {
        val models = ModelsState.Ready(options(selected = "tinyasr", installed = setOf("tinyasr", "v4_rnnt")), "tinyasr", true)
        val vm = TranscriptionViewModel(jobModel = { JobModel(ModelCatalog.tinyAsr, "ru") },
            decode = { _, _ -> error("unexpected decode") }, transcribe = { _, _, _ -> error("unexpected ASR") })
        val sent = mutableListOf<WorkQueue>()
        vm.dispatch = { sent.add(it) }
        val files = List(50) { QueuedFile(android.net.Uri.EMPTY, "voice-$it.wav") }
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                val request = vm.setupRequest.collectAsState().value
                if (request == null) {
                    GigaAmApp(TranscriptionState.Empty, emptyList(), null, { vm.start(files) }, {}, {}, {}, {}, {},
                        setupPanel = {
                            HomeSetup(models, TinyAsrLanguage.RUSSIAN, vm.preset.collectAsState().value, 0, vm::setPreset)
                        })
                } else ProcessingSetup(request, models, {}, vm::dismissSetup) { n, lang, chosen -> vm.confirmSetup(request, n, lang, chosen) }
            }
        }
        val auto = context.getString(R.string.speakers_auto)
        val language = context.getString(R.string.home_language)
        val speakers = context.getString(R.string.diarization_title)
        val pick = context.getString(R.string.action_pick_files)
        val count = context.getString(R.string.speakers_title)
        compose.onNodeWithTag("home-speakers").performClick()
        compose.onNodeWithText("$speakers: $auto").performClick()
        compose.onNodeWithText("3").performClick()
        compose.onNodeWithText("$language: Русский").performClick()
        compose.onNodeWithText(auto).performClick()
        compose.onNodeWithContentDescription(pick).performClick()
        compose.onNodeWithText(context.getString(R.string.models_tiny_language) + ": $auto").assertIsDisplayed()
        compose.onNodeWithText("$count: 3").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        compose.onNodeWithText("$speakers: 3").assertIsDisplayed()
        compose.onNodeWithContentDescription(pick).performClick()
        compose.onNodeWithText("$count: 3").performClick()
        compose.onNodeWithTag("choice-list").performScrollToNode(hasText("5"))
        compose.onNodeWithText("5").performClick()
        compose.onNodeWithTag("setup-model").performClick()
        compose.onNodeWithText(JobModel(ModelCatalog.v4Rnnt).label).performClick()
        compose.onNodeWithText(context.getString(R.string.models_tiny_language), substring = true).assertDoesNotExist()
        compose.onNodeWithTag("setup-page").performScrollToNode(hasText("voice-49.wav"))
        assertEquals(0, sent.size)
        compose.onNodeWithText(context.getString(R.string.setup_start)).performClick()
        compose.waitForIdle()
        assertEquals(files, sent.single().files)
        assertEquals(5, sent.single().speakers)
        assertEquals(ModelCatalog.v4Rnnt, sent.single().model.spec)
        assertEquals(null, sent.single().model.tinyLanguage)
        assertEquals(TranscriptionViewModel.Preset(), vm.preset.value)
    }

    @Test fun editQueueBeforeStart() {
        val models = ModelsState.Ready(options("v4_rnnt", setOf("v4_rnnt")), "v4_rnnt", true, true)
        val vm = TranscriptionViewModel(jobModel = { JobModel(ModelCatalog.v4Rnnt) },
            decode = { _, _ -> error("unexpected decode") }, transcribe = { _, _, _ -> error("unexpected ASR") })
        val sent = mutableListOf<WorkQueue>()
        vm.dispatch = { sent.add(it) }
        fun file(id: Int) = QueuedFile(android.net.Uri.parse("content://test/$id"), "voice.m4a")
        vm.start(listOf(file(1)))
        var picked = listOf(file(1), file(2), file(3), file(2))
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                vm.setupRequest.collectAsState().value?.let { request ->
                    ProcessingSetup(request, models, {}, vm::dismissSetup,
                        onAdd = { vm.appendFiles(request.id, picked) },
                        onRemove = { vm.removeFile(request, it) }) { n, lang, chosen ->
                        vm.confirmSetup(request, n, lang, chosen)
                    }
                }
            }
        }
        val start = compose.onNodeWithText(context.getString(R.string.setup_start))
        val add = compose.onNodeWithTag("queue-add")
        compose.onNodeWithTag("setup-speakers").performClick()
        add.performClick()
        compose.runOnIdle { assertEquals(listOf(file(1), file(2), file(3)), vm.setupRequest.value?.files) }
        compose.onNodeWithTag("queue-remove-1").performClick()
        compose.runOnIdle { assertEquals(listOf(file(1), file(3)), vm.setupRequest.value?.files) }
        repeat(2) { compose.onNodeWithTag("queue-remove-0").performClick() }
        start.assertIsNotEnabled()
        picked = listOf(file(4))
        add.performClick()
        picked = emptyList()
        add.performClick()
        compose.runOnIdle { assertEquals(0, sent.size) }
        start.performClick()
        compose.runOnIdle {
            assertEquals(listOf(file(4)), sent.single().files)
            assertEquals(0, sent.single().speakers)
        }
    }

    @Test fun homePickerListsOnlyDownloadedModels() {
        var picked = ""
        val models = ModelsState.Ready(options(selected = "v4_rnnt", installed = setOf("v4_rnnt", "tinyasr")), "v4_rnnt", true)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                HomeSetup(models, TinyAsrLanguage.AUTO, TranscriptionViewModel.Preset(), 0, {}) { picked = it }
            }
        }
        compose.onNodeWithTag("home-model").performClick()
        compose.onNodeWithText(JobModel(ModelCatalog.v3Ctc).label).assertDoesNotExist()
        compose.onNodeWithText(JobModel(ModelCatalog.tinyAsr).label).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("tinyasr", picked) }
    }

    // Контрастная заливка вместо зависящего от времени системного ripple.
    private object SolidFeedback : IndicationNodeFactory {
        override fun equals(other: Any?) = this === other
        override fun hashCode() = 17
        override fun create(interactionSource: InteractionSource): Modifier.Node = object : Modifier.Node(), DrawModifierNode {
            override fun ContentDrawScope.draw() {
                drawContent()
                drawRect(androidx.compose.ui.graphics.Color.Magenta)
            }
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun speakerFeedbackHasRoundedCorners() {
        val models = ModelsState.Ready(options("v4_rnnt", setOf("v4_rnnt")), "v4_rnnt", true)
        lateinit var view: android.view.View
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                view = androidx.compose.ui.platform.LocalView.current
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides SolidFeedback) {
                    HomeSetup(models, TinyAsrLanguage.AUTO, TranscriptionViewModel.Preset(), 0, {})
                }
            }
        }
        val row = compose.onNodeWithTag("home-speakers")
        val bounds = row.fetchSemanticsNode().boundsInRoot
        row.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        row.performTouchInput { cancel() }
        compose.runOnIdle {
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            val ink = android.graphics.Color.MAGENTA
            assertEquals(ink, bitmap.getPixel(bounds.center.x.toInt(), bounds.center.y.toInt()))
            for (x in listOf(bounds.left.toInt() + 1, bounds.right.toInt() - 2)) {
                for (y in listOf(bounds.top.toInt() + 1, bounds.bottom.toInt() - 2)) {
                    org.junit.Assert.assertNotEquals(ink, bitmap.getPixel(x, y))
                }
            }
        }
    }

    @Test fun homeCanDisableDefaultDiarizationAndHideTinyLanguage() {
        val models = ModelsState.Ready(options(selected = "v4_rnnt", installed = setOf("v4_rnnt")), "v4_rnnt", true, true)
        val vm = TranscriptionViewModel(jobModel = { JobModel(ModelCatalog.v4Rnnt) }, speakerDefault = { 4 },
            decode = { _, _ -> error("unexpected decode") }, transcribe = { _, _, _ -> error("unexpected ASR") })
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                HomeSetup(models, TinyAsrLanguage.ENGLISH, vm.preset.collectAsState().value, vm.defaultSpeakerCount(), vm::setPreset)
            }
        }
        val speakers = context.getString(R.string.diarization_title)
        compose.onNodeWithText("$speakers: 4").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.home_language) + ":", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("home-speakers").performClick()
        compose.onNodeWithText("$speakers: 4").assertDoesNotExist()
        compose.runOnIdle { vm.start(android.net.Uri.EMPTY, "voice.m4a") }
        val request = checkNotNull(vm.setupRequest.value)
        assertEquals(null, request.selected)
        assertEquals(null, request.language)
        assertEquals(4, request.initialCount)
    }

    @Test fun singleGigaFileCanDownloadSpeakersOrSkipThem() {
        val request = SetupRequest(listOf(QueuedFile(android.net.Uri.EMPTY, "meeting.m4a")), JobModel(ModelCatalog.v4Rnnt), 2)
        val models = ModelsState.Ready(options(selected = "v4_rnnt", installed = setOf("v4_rnnt")), "v4_rnnt")
        val current = androidx.compose.runtime.mutableStateOf(models)
        var downloads = 0
        var starts = 0
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ProcessingSetup(request, current.value, {
                    downloads++
                    current.value = models.speakerFailure("offline")
                }, {}) { n, lang, _ ->
                    assertEquals(null, n)
                    assertEquals(null, lang)
                    starts++
                }
            }
        }
        compose.onNodeWithText("meeting.m4a").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.models_tiny_language), substring = true).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.setup_start)).assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.diarization_download)).performClick()
        assertEquals(1, downloads)
        compose.onNodeWithText("offline").assertIsDisplayed()
        assertEquals(true, current.value.usable)
        assertEquals(0, starts)
        compose.onNodeWithTag("setup-speakers").performClick()
        compose.onNodeWithText(context.getString(R.string.setup_start)).performClick()
        assertEquals(1, starts)
    }

    @Test
    fun installedSpeakerModelsEnableTheSwitch() {
        var enabled: Boolean? = null
        setState(
            ModelsState.Ready(
                options(selected = "v3_ctc", installed = setOf("v3_ctc")),
                selectedKey = "v3_ctc",
                diarizationInstalled = true,
                diarizationEnabled = false,
            ),
            onDiarizationChange = { enabled = it },
        )

        val diarization = context.getString(R.string.diarization_title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(diarization))
        compose.onNodeWithText(diarization).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.diarization_download)).assertDoesNotExist()

        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(ModelCatalog.v3Ctc.title))
        compose.onNodeWithText(ModelCatalog.v3Ctc.title).assertIsDisplayed()
    }

    @Test
    fun formatSizeSwitchesToGigabytes() {
        assertEquals(
            context.getString(R.string.size_megabytes, "216"),
            formatSize(226_146_286L, context.resources),
        )
        assertEquals(
            context.getString(R.string.size_gigabytes, "1.5"),
            formatSize(1_610_612_736L, context.resources),
        )
    }

    @Test
    fun backArrowReturnsToFiles() {
        var backs = 0
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onBack = { backs += 1 })

        val arrow = context.getString(R.string.action_back_to_files)
        compose.onNodeWithContentDescription(arrow).assertIsDisplayed()
        compose.onNodeWithContentDescription(arrow).performClick()

        assertEquals("стрелка должна возвращать к файлам", 1, backs)
    }

    @Test
    fun mandatoryScreenHasNoBackArrow() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onBack = null)

        compose.onNodeWithContentDescription(context.getString(R.string.action_back_to_files))
            .assertDoesNotExist()
    }

    @Test
    fun tinyLanguageIsChosenByChips() {
        var chosen: dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage? = null
        setState(
            ModelsState.Ready(options(), selectedKey = "v3_ctc"),
            tinyLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
            onTinyLanguageChange = { chosen = it },
        )

        // Карточка TinyASR может быть за пределами экрана.
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText("Русский"))
        compose.onNodeWithText("Русский").performClick()

        assertEquals(
            "чип должен выбирать русский язык",
            dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.RUSSIAN,
            chosen,
        )
    }

    @Test
    fun autoLanguageIsDefaultChoiceDirectlyBelowTinyAsr() {
        val tiny = ModelCatalog.tinyAsr
        setState(
            ModelsState.Ready(listOf(
                ModelOption(tiny, installed = true, selected = true),
                ModelOption(ModelCatalog.v3Ctc, installed = false, selected = false),
            ), selectedKey = tiny.key),
            tinyLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
        )

        val language = compose.onNodeWithText("Авто").assertIsDisplayed().getUnclippedBoundsInRoot()
        val model = compose.onNodeWithText(tiny.title).getUnclippedBoundsInRoot()
        val next = compose.onNodeWithText(ModelCatalog.v3Ctc.title).getUnclippedBoundsInRoot()
        assertEquals(true, model.bottom <= language.top && language.bottom <= next.top)
    }
}
