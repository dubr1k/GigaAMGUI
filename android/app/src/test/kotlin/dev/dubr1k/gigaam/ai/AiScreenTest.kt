package dev.dubr1k.gigaam.ai

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import dev.dubr1k.gigaam.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AiScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editLocalResultAndExportANewVersionWhenDisabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = AiStore(context)
        val draft = Draft(ROUTER, AiModel("example"), "Summary", "Task", false)
        store.finish(store.begin("Original", draft), "First")
        var saved: String? = null
        compose.setContent { AiProcess("Original", {}, { saved = it }) }
        val result = context.getString(R.string.ai_result)
        compose.waitUntil(5000) { compose.onAllNodes(hasText(result)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(result).performClick()
        compose.waitUntil(5000) { compose.onAllNodes(hasText("First")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("First").performTextReplacement("Edited")
        compose.onNodeWithText(context.getString(R.string.ai_note)).performClick()
        compose.waitUntil(5000) { saved != null }
        compose.runOnIdle {
            check(saved == "Edited")
            check(store.entries("Original").map { store.result(it.id) }.toSet() == setOf("First", "Edited"))
        }
    }

    @Test fun noSendUntilConfirmed() {
        val context = RuntimeEnvironment.getApplication()
        val store = AiStore(context)
        store.enabled = true
        store.select(ROUTER, AiModel("test-model"))
        context.getSharedPreferences("ai-v1", 0).edit().putString("key:" + java.util.Base64.getUrlEncoder()
            .withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(ROUTER.toByteArray())), "invalid").apply()
        compose.setContent { AiProcess("Test source", {}, { error("Unexpected save") }) }
        fun button(id: Int) = compose.onNodeWithText(context.getString(id))
        button(R.string.ai_review).performClick()
        compose.waitUntil(5000) { compose.onAllNodes(hasText(context.getString(R.string.ai_send))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Test source") and hasAnyAncestor(isDialog())).assertExists()
        button(R.string.ai_cancel).performClick()
        compose.runOnIdle { check(store.entries("Test source").isEmpty()) }
        button(R.string.ai_settings).performClick()
        button(R.string.ai_enable).performClick()
        compose.runOnIdle { check(!store.enabled) }
    }
}