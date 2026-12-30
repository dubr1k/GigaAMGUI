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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.util.UUID

@Composable
internal fun Page(title: Int, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text(stringResource(S.ai_back)) }
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            }
            content()
        }
    }
}

@Composable
internal fun Action(label: Int, enabled: Boolean = true, run: () -> Unit) {
    Button(onClick = run, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(stringResource(label)) }
}

@Composable
internal fun Toggle(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, null)
    }
}

internal fun money(value: Double) = String.format(Locale.US, "%.6g", value)
internal fun stamp(time: Long): String = DateFormat.getDateTimeInstance().format(Date(time))
internal fun android.content.Context.failure(error: Throwable) = when (error) {
    is HttpFailure -> getString(S.ai_http, error.status)
    is IncompleteResponse -> getString(S.ai_short)
    else -> getString(S.ai_failed)
}

@Composable
internal fun Ask(title: Int, cancel: () -> Unit, yes: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text(stringResource(title)) },
        confirmButton = { TextButton(onClick = yes) { Text(stringResource(S.ai_delete)) } },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(S.ai_cancel)) } })
}

@Composable
fun AiSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { AiStore(context) }
    var library by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(store.enabled) }
    var timeout by remember { mutableStateOf(store.timeoutSeconds.toString()) }
    var provider by remember { mutableStateOf(store.active.takeIf { it == ROUTER || it == OPEN_AI }.orEmpty()) }
    var custom by remember { mutableStateOf(if (provider.isEmpty()) store.active else "") }
    if (library) {
        Library(store) { library = false }
        return
    }
    Page(S.ai_settings, onBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Toggle(S.ai_enable, enabled) { enabled = it; store.enabled = it }
                Text(stringResource(S.ai_privacy))
                OutlinedButton(onClick = { library = true }) { Text(stringResource(S.ai_prompts)) }
            }
            if (enabled) {
                item {
                    val valid = timeout.toIntOrNull()?.let { it in 1..Int.MAX_VALUE / 1000 } == true
                    OutlinedTextField(
                        value = timeout,
                        onValueChange = { value ->
                            timeout = value
                            value.toIntOrNull()?.takeIf { it in 1..Int.MAX_VALUE / 1000 }?.let { store.timeoutSeconds = it }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        label = { Text(stringResource(S.ai_timeout)) },
                        isError = !valid,
                        supportingText = { Text(stringResource(if (valid) S.ai_timeout_hint else S.ai_timeout_error)) },
                    )
                    Text(stringResource(S.ai_provider), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(ROUTER to "OpenRouter", OPEN_AI to "OpenAI", "" to stringResource(S.ai_custom)).forEach { (id, name) ->
                            FilterChip(provider == id, { provider = id; if (id.isNotEmpty()) store.active = id }, { Text(name) })
                        }
                    }
                    if (provider.isEmpty()) OutlinedTextField(custom, { custom = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(stringResource(S.ai_url)) })
                }
                val url = runCatching { endpoint(provider.ifEmpty { custom }) }.getOrNull()
                if (url == null) item { Text(stringResource(S.ai_invalid)) }
                else item(key = url) { ProviderPanel(store, url) }
            }
        }
    }
}

@Composable
private fun ProviderPanel(store: AiStore, url: String) {
    val scope = rememberCoroutineScope()
    val okText = stringResource(S.ai_ok)
    val context = LocalContext.current
    var showKey by remember(url) { mutableStateOf(false) }
    var key by remember(url) { mutableStateOf("") }
    var stored by remember(url) { mutableStateOf(store.hasKey(url)) }
    var active by remember(url) { mutableStateOf(store.active == url) }
    var selected by remember(url) { mutableStateOf(store.selected(url)) }
    var models by remember(url) { mutableStateOf(emptyList<AiModel>()) }
    var updated by remember(url) { mutableLongStateOf(0) }
    var stars by remember(url) { mutableStateOf(store.favorites(url)) }
    var query by remember(url) { mutableStateOf("") }
    var manual by remember(url) { mutableStateOf("") }
    var favorites by remember { mutableStateOf(false) }
    var free by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(url) {
        val cached = withContext(Dispatchers.IO) { store.cached(url) to store.cacheTime(url) }
        if (updated == 0L) { models = cached.first; updated = cached.second }
    }
    fun choose(value: AiModel) {
        store.active = url
        active = true
        store.select(url, value)
        selected = value
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(url)
        if (!active) OutlinedButton(onClick = { store.active = url; active = true }) {
            Text(stringResource(S.ai_choose))
        }
        if (stored) Text(stringResource(S.ai_stored))
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            label = { Text(stringResource(S.ai_key)) })
        if (key.isNotEmpty()) Toggle(S.ai_show_key, showKey) { showKey = it }
        Action(if (key.isBlank()) S.ai_refresh else S.ai_check, !busy && (stored || key.isNotBlank())) {
            if (!busy) {
                busy = true
                status = ""
                store.active = url
                active = true
                showKey = false
                val secret = key.trim()
                key = ""
                scope.launch {
                    try {
                        val list = withContext(Dispatchers.IO) {
                            store.connect(url, secret).catalog().also { store.cache(url, it) }
                        }
                        models = list
                        selected = store.selected(url)
                        updated = store.cacheTime(url)
                        status = okText
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = context.failure(e) }
                    finally { stored = store.hasKey(url); busy = false }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status)
        if (stored) TextButton(enabled = !busy, onClick = {
            store.forget(url); showKey = false; stored = false; status = ""; key = ""
        }) { Text(stringResource(S.ai_forget)) }
        Text(stringResource(S.ai_models), style = MaterialTheme.typography.titleMedium)
        selected?.let { Text(stringResource(S.ai_selected, it.id)) }
        if (updated > 0) Text(stringResource(S.ai_cached, stamp(updated)))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(S.ai_search)) })
        Toggle(S.ai_stars, favorites) { favorites = it }
        Toggle(S.ai_free, free) { free = it }
        val filtered = remember(query, favorites, free, stars, models) {
            models.filter { (!favorites || it.id in stars) && (!free || it.free) &&
                (it.id.contains(query, true) || it.name.contains(query, true)) }
        }
        if (filtered.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
            items(filtered, key = { it.id }) { model ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { choose(model) }, modifier = Modifier.weight(1f)) {
                        Text((if (model.id == selected?.id) "✓ " else "") + model.name)
                    }
                    IconToggleButton(model.id in stars, { add ->
                        stars = if (add) stars + model.id else stars - model.id
                        store.star(url, stars)
                    }) {
                        val label = stringResource(S.ai_favorite, model.id)
                        androidx.compose.foundation.text.BasicText(if (model.id in stars) "★" else "☆",
                            Modifier.semantics { contentDescription = label },
                            style = MaterialTheme.typography.headlineSmall.copy(color = MaterialTheme.colorScheme.primary))
                    }
                }
                if (model.name != model.id) Text(model.id)
                Text(model.context?.let { stringResource(S.ai_context, it.toString()) } ?: stringResource(S.ai_fallback))
                Text(if (model.input != null && model.output != null)
                    stringResource(S.ai_price, money(model.input * 1e6), money(model.output * 1e6)) else stringResource(S.ai_unknown))
            }
        }
        OutlinedTextField(manual, { manual = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(S.ai_manual)) })
        Action(S.ai_choose, manual.isNotBlank()) {
            choose(models.find { it.id == manual.trim() } ?: AiModel(manual.trim()))
            manual = ""
        }
    }
}

@Composable
private fun Library(store: AiStore, back: () -> Unit) {
    var prompts by remember { mutableStateOf(store.prompts) }
    var primary by remember { mutableStateOf(store.primary) }
    var edit by remember { mutableStateOf<Prompt?>(null) }
    var remove by remember { mutableStateOf<Prompt?>(null) }
    fun update(list: List<Prompt>) { store.prompts = list; prompts = list; primary = store.primary }
    edit?.let { p ->
        Page(S.ai_edit, { edit = null }) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(p.title, { edit = p.copy(title = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(S.ai_title)) })
                OutlinedTextField(p.body, { edit = p.copy(body = it) }, Modifier.fillMaxWidth(), minLines = 5,
                    label = { Text(stringResource(S.ai_body)) })
                Toggle(S.ai_merge, p.merge) { edit = p.copy(merge = it) }
                Action(S.ai_save, p.title.isNotBlank() && p.body.isNotBlank()) {
                    update(if (prompts.any { it.id == p.id }) prompts.map { if (it.id == p.id) p else it } else listOf(p) + prompts)
                    edit = null
                }
            }
        }
        return
    }
    remove?.let { target -> Ask(S.ai_remove, { remove = null }) { update(prompts - target); remove = null } }
    Page(S.ai_prompts, back) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Action(S.ai_new) { edit = Prompt(UUID.randomUUID().toString(), "", "", false) }
                TextButton(onClick = { update(store.defaults() + prompts.filter { it.id.toIntOrNull() == null }) }) {
                    Text(stringResource(S.ai_reset))
                }
            }
            items(prompts, key = { it.id }) { p ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text((if (primary == p.id) "✓ " else "") + p.title, style = MaterialTheme.typography.titleMedium)
                        Text(p.body)
                        FlowRow {
                            TextButton(onClick = { store.primary = p.id; primary = p.id }, enabled = primary != p.id) { Text(stringResource(S.ai_choose)) }
                            TextButton(onClick = { edit = p }) { Text(stringResource(S.ai_edit)) }
                            TextButton(onClick = { edit = p.copy(id = UUID.randomUUID().toString(), title = p.title + " (2)") }) { Text(stringResource(S.ai_duplicate)) }
                            TextButton(onClick = { remove = p }, enabled = prompts.size > 1) { Text(stringResource(S.ai_delete)) }
                        }
                    }
                }
            }
        }
    }
}