package dev.dubr1k.gigaam.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R.string as S
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import dev.dubr1k.gigaam.ui.textShareChooser
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class Review(val draft: Draft, val plan: Plan, val resume: Version?)
private data class Output(val draft: Draft, val original: String, val partial: Boolean = false)

@Composable
fun AiProcess(text: String, onBack: () -> Unit, onSave: (String) -> Unit) {
    key(text) { ProcessPage(text, onBack, onSave, null) }
}

@Composable
internal fun NoteProcess(text: String, id: String, onBack: () -> Unit, onSave: (String) -> Unit) {
    key(id, text) { ProcessPage(text, onBack, onSave, id) }
}

@Composable
private fun ProcessPage(text: String, onBack: () -> Unit, onSave: (String) -> Unit, noteId: String?) {
    val wrongText = stringResource(S.ai_wrong)
    val budgetText = stringResource(S.ai_budget)
    val pausedText = stringResource(S.ai_paused)
    val localText = stringResource(S.ai_local)
    val context = LocalContext.current
    val store = remember(context, noteId) { AiStore(context, noteId) }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var versions by remember { mutableStateOf(emptyList<Version>()) }
    var review by remember { mutableStateOf<Review?>(null) }
    var output by remember { mutableStateOf<Output?>(null) }
    var remove by remember { mutableStateOf<Version?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val prompts = remember(revision) { store.prompts }
    var prompt by remember(revision) { mutableStateOf(prompts.find { it.id == store.primary } ?: prompts.first()) }
    val english = stringResource(S.ai_english)
    var language by remember { mutableStateOf(english) }
    val url = store.active
    val model = remember(revision, url) { store.selected(url) }
    val ready = store.enabled && store.hasKey(url) && model != null
    LaunchedEffect(revision) { versions = withContext(Dispatchers.IO) { store.entries(text) } }

    fun prepare(draft: Draft, previous: Version? = null) {
        if (running != null || review != null) return
        if (!store.enabled || store.active != draft.url || !store.hasKey(draft.url)) {
            message = wrongText
            return
        }
        message = ""
        total = 0
        running = scope.launch {
            try {
                val original = if (previous == null) text else withContext(Dispatchers.IO) {
                    store.resumeSource(previous.id, text)
                }
                val plan = withContext(Dispatchers.Default) { draft.plan(original) }
                review = Review(draft, plan, previous)
                output = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = budgetText }
            finally { running = null }
        }
    }

    fun start(approved: Review) {
        if (review !== approved || running != null) return
        review = null
        val (draft, plan, previous) = approved
        total = plan.steps
        count = previous?.count ?: 0
        running = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    check(store.active == draft.url)
                    val client = store.connect(draft.url)
                    val id = previous?.id ?: store.begin(text, draft)
                    val saved = store.readParts(id)
                    check(saved.size == count)
                    var index = saved.size
                    plan.execute(saved, { answer ->
                        store.append(id, answer, index++)
                        count = index
                    }) { system, input, limit ->
                        check(store.enabled && store.active == draft.url && store.hasKey(draft.url))
                        client.complete(draft.model.id, system, input, limit)
                    }.also { store.finish(id, it) }
                }
                output = Output(draft, result)
            } catch (e: CancellationException) {
                message = pausedText
                throw e
            } catch (e: Exception) { message = context.failure(e) }
            finally { running = null; revision++ }
        }
    }

    if (settings) {
        AiSettings { settings = false; revision++; message = "" }
        return
    }
    output?.let { current ->
        ResultPage(current, { output = null; message = "" }, onSave, { prepare(current.draft) },
            message, running != null) { value, done ->
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.finish(store.begin(text, current.draft), value) }
                    revision++
                    output = Output(current.draft, value)
                    done(true)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message = localText; done(false) }
            }
        }
        return
    }
    remove?.let { target -> Ask(S.ai_remove, { remove = null }) {
        remove = null
        scope.launch {
            try { withContext(Dispatchers.IO) { store.delete(target.id) }; revision++ }
            catch (e: Exception) { message = localText }
        }
    } }
    review?.let { approved -> Confirmation(approved, { review = null }) { start(approved) } }
    Page(S.ai_process, { running?.let { it.cancel() } ?: onBack() }) {
        if (running != null) {
            if (total > 0) Text(stringResource(S.ai_progress, count, total))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Action(S.ai_cancel) { running?.cancel() }
            return@Page
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                OutlinedButton(onClick = { settings = true }) { Text(stringResource(S.ai_settings)) }
                if (!ready) Text(stringResource(S.ai_setup))
                else {
                    Text(url)
                    Text(stringResource(S.ai_selected, requireNotNull(model).id))
                }
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
            }
            if (ready) item {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }) { Text(prompt.title + " ▾") }
                    DropdownMenu(expanded, { expanded = false }) {
                        prompts.forEach { p -> DropdownMenuItem({ Text(p.title) }, { prompt = p; expanded = false }) }
                    }
                }
                val translate = "{language}" in prompt.body
                if (translate) {
                    OutlinedTextField(language, { language = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(stringResource(S.ai_language)) })
                    FlowRow {
                        listOf(english, stringResource(S.ai_russian)).forEach { lang ->
                            TextButton(onClick = { language = lang }) { Text(lang) }
                        }
                    }
                }
                Action(S.ai_review, text.isNotBlank() && (!translate || language.isNotBlank())) {
                    prepare(Draft(url, model, prompt.title, prompt.body.replace("{language}", language.trim()), prompt.merge))
                }
            }
            if (versions.isNotEmpty()) item { Text(stringResource(S.ai_history), style = MaterialTheme.typography.titleMedium) }
            items(versions, key = { it.id }) { v ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(v.draft.title, style = MaterialTheme.typography.titleMedium)
                        Text(stamp(v.time) + " · " + v.draft.model.id)
                        Text(v.draft.url)
                        if (!v.complete) {
                            Text(stringResource(S.ai_partial, v.count))
                            Text(stringResource(S.ai_retry_notice))
                        }
                        FlowRow {
                            if (v.complete || v.count > 0) TextButton(onClick = {
                                message = ""
                                scope.launch {
                                    try {
                                        val value = withContext(Dispatchers.IO) {
                                            if (v.complete) store.result(v.id) else store.readParts(v.id).joinToString("\n\n")
                                        }
                                        output = Output(v.draft, value, !v.complete)
                                    } catch (e: Exception) { message = localText }
                                }
                            }) { Text(stringResource(S.ai_result)) }
                            if (!v.complete) TextButton(onClick = { prepare(v.draft, v) }) { Text(stringResource(S.ai_resume)) }
                            TextButton(onClick = { remove = v }) { Text(stringResource(S.ai_delete)) }
                        }
                    }
                }
            }
            item {
                Text(stringResource(S.ai_source), style = MaterialTheme.typography.titleMedium)
                Text(text.take(500), maxLines = 6)
            }
        }
    }
}

@Composable
private fun Confirmation(review: Review, cancel: () -> Unit, submit: () -> Unit) {
    val (draft, plan, previous) = review
    val done = previous?.count ?: 0
    val preview = remember(plan) { splitTurns(plan.text, 4096) }
    val characters = remember(plan) { plan.text.codePointCount(0, plan.text.length) }
    val estimate = remember(plan, done) { plan.cost(done) }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                Text(stringResource(S.ai_confirm), style = MaterialTheme.typography.titleLarge)
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(when (draft.url) { ROUTER -> "OpenRouter"; OPEN_AI -> "OpenAI"; else -> stringResource(S.ai_custom) })
                        Text(draft.url)
                        Text(draft.model.id, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(S.ai_volume, characters, plan.parts.size, plan.steps - done))
                        Text(if (estimate == null) stringResource(S.ai_unknown) else stringResource(S.ai_estimate, money(estimate)))
                        if (previous != null) Text(stringResource(S.ai_retry_notice))
                        Text(stringResource(S.ai_privacy))
                        if (plan.merge && plan.parts.size > 1) Text(stringResource(S.ai_merge))
                        Text(draft.title, style = MaterialTheme.typography.titleMedium)
                        Text(draft.instruction)
                        HorizontalDivider()
                    }
                    items(preview) { Text(it) }
                }
                Row {
                    TextButton(onClick = cancel, modifier = Modifier.weight(1f)) { Text(stringResource(S.ai_cancel)) }
                    Button(onClick = submit, modifier = Modifier.weight(1f)) { Text(stringResource(S.ai_send)) }
                }
            }
        }
    }
}

@Composable
private fun ResultPage(
    output: Output, back: () -> Unit, onSave: (String) -> Unit, repeat: () -> Unit,
    message: String, busy: Boolean, persist: (String, (Boolean) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    var value by remember(output) { mutableStateOf(output.original) }
    var saving by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val shareScope = rememberCoroutineScope()
    var shareError by remember { mutableStateOf(false) }
    val changed = value != output.original
    if (discard) Ask(S.ai_discard, { discard = false }, back)
    Page(S.ai_result, { if (!saving && !busy) { if (changed) discard = true else back() } }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(output.draft.title + " · " + output.draft.model.id)
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), enabled = !saving && !busy,
                minLines = 4, maxLines = 14, label = { Text(stringResource(S.ai_result)) })
            Action(S.ai_note, value.isNotBlank() && !saving && !busy) {
                if (changed || output.partial) {
                    saving = true
                    persist(value) { saved -> saving = false; if (saved) onSave(value) }
                } else onSave(value)
            }
            if (changed || output.partial) Action(S.ai_version, value.isNotBlank() && !saving && !busy) {
                saving = true
                persist(value) { saving = false }
            }
            FlowRow {
                TextButton(enabled = !busy && !saving && !changed, onClick = repeat) { Text(stringResource(S.ai_repeat)) }
                TextButton(enabled = value.isNotBlank(), onClick = {
                    val snapshot = value
                    shareScope.launch {
                        try {
                            val chooser = withContext(Dispatchers.IO) {
                                textShareChooser(context, output.draft.title, snapshot)
                            }
                            context.startActivity(chooser)
                            shareError = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) { shareError = true }
                    }
                }) { Text(stringResource(S.ai_share)) }
            }
            if (shareError) Text(stringResource(S.ai_local))
        }
    }
}