package dev.dubr1k.gigaam.notes

import dev.dubr1k.gigaam.ui.textShareChooser
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import dev.dubr1k.gigaam.ui.AppIcons
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.ai.NoteProcess
import dev.dubr1k.gigaam.ai.AiProcess
import dev.dubr1k.gigaam.ai.AiSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberNotebook(): Notebook {
    val context = LocalContext.current.applicationContext
    return viewModel(factory = remember { viewModelFactory { initializer { Notebook(context) } } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotesScreen(book: Notebook) {
    var replyQuery by remember(book.page) { mutableStateOf<String?>(null) }
    BackHandler { if (replyQuery != null) replyQuery = null else book.back() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (book.dirty) book.flush() }
    val page = book.page
    if (page == Page.SETTINGS) {
        AiSettings(onBack = book::back)
        return
    }
    if (page == Page.AI) {
        val id = book.draft?.id
        if (id == null) AiProcess(book.input, book::back) { book.saveResult(it) }
        else NoteProcess(book.input, id, book::back) { book.saveResult(it) }
        return
    }
    val draft = book.draft
    var value by remember(draft?.id) { mutableStateOf(TextFieldValue(draft?.body.orEmpty())) }
    fun changeBody(next: TextFieldValue) {
        if (book.leaving) return
        val current = checkNotNull(book.draft)
        if (current.body != next.text) book.edit(current.copy(body = next.text))
        value = next
    }
    val title = when (page) {
        Page.PICK -> R.string.note_select
        Page.APPEND -> R.string.note_append
        else -> R.string.note_notes
    }
    Scaffold(modifier = Modifier.imePadding(), topBar = {
        TopAppBar(title = {
            if (replyQuery == null) {
                Text(stringResource(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                val focus = remember { FocusRequester() }
                TextField(replyQuery.orEmpty(), { replyQuery = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.note_find_reply), maxLines = 1) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("reply-query"))
                LaunchedEffect(focus) { focus.requestFocus() }
            }
        }, navigationIcon = {
            IconButton(onClick = { if (replyQuery != null) replyQuery = null else book.back() },
                modifier = Modifier.testTag("notes-back"), enabled = !book.busy) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
            }
        }, actions = {
            if (page == Page.PICK) {
                val searching = replyQuery != null
                IconButton(onClick = { replyQuery = if (searching) null else "" },
                    modifier = Modifier.testTag("reply-find")) {
                    Icon(if (searching) Icons.Default.Close else Icons.Default.Search,
                        stringResource(if (searching) R.string.find_close else R.string.note_find_reply))
                }
            }
            if (page == Page.LIST) TextButton(onClick = book::settings, enabled = !book.busy) {
                Text(stringResource(R.string.note_ai))
            }
            if (page == Page.EDIT) NoteMenu(book, checkNotNull(draft)) {
                changeBody(TextFieldValue(numberParagraphs(value.text)))
            }
        })
    }) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize()) {
            if (book.error) {
                Text(stringResource(if (page == Page.EDIT) R.string.note_error else R.string.note_read),
                    color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { if (page == Page.EDIT) book.flush() else book.list(page == Page.APPEND) }) {
                    Text(stringResource(R.string.note_retry))
                }
            }
            when (page) {
                Page.EDIT -> NoteEditor(book, checkNotNull(draft), value, ::changeBody)
                Page.LIST, Page.APPEND -> NoteList(book, page == Page.APPEND)
                Page.PICK -> ReplyPicker(book, replyQuery.orEmpty().trim())
                else -> Unit
            }
        }
    }
}

@Composable
private fun ColumnScope.NoteList(book: Notebook, append: Boolean) {
    var query by remember { mutableStateOf("") }
    OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.note_search)) },
        modifier = Modifier.fillMaxWidth())
    Button(onClick = { book.open(Note()) }, enabled = !book.busy,
        modifier = Modifier.fillMaxWidth().testTag("notes-new")) { Text(stringResource(R.string.note_new)) }
    if (book.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val items = book.items ?: return
    if (book.damaged) Text(stringResource(R.string.note_damaged), color = MaterialTheme.colorScheme.error)
    else if (items.isEmpty()) Text(stringResource(R.string.note_empty))
    LazyColumn(Modifier.weight(1f)) {
        items(items.filter { it.title.contains(query, true) || it.body.contains(query, true) }, key = { it.id }) { note ->
            ListItem(modifier = Modifier.clickable { book.open(note) }, headlineContent = {
                Text(note.title.ifBlank { note.body.take(80) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }, supportingContent = if (note.title.isBlank()) null else ({
                Text(note.body.take(180), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }), trailingContent = { if (append) Text("+") else if (note.pinned) Text("★") })
            HorizontalDivider()
        }
    }
}

@Composable
private fun ColumnScope.ReplyPicker(book: Notebook, query: String) {
    val lines = book.lines
    var chosen by remember(lines) { mutableStateOf(emptySet<Int>()) }
    val visible = remember(lines, query) {
        if (query.isEmpty()) null else lines.indices.filter { lines[it].contains(query, ignoreCase = true) }
    }
    val count = visible?.size ?: lines.size
    val all = count > 0 && (visible?.all { it in chosen } ?: (chosen.size == lines.size))
    val list = rememberLazyListState()
    LaunchedEffect(query) { list.scrollToItem(0) }
    val copy = rememberCopyText()
    fun selectedLines() = chosen.sorted().map(lines::get)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = count > 0, onClick = {
            chosen = when {
                visible == null -> if (all) emptySet() else lines.indices.toSet()
                all -> chosen - visible.toSet()
                else -> chosen + visible
            }
        }) {
            Text(stringResource(when {
                visible != null && all -> R.string.note_clear_found
                visible != null -> R.string.note_all_found
                all -> R.string.note_clear
                else -> R.string.note_all
            }))
        }
        Text(stringResource(R.string.note_chosen_count, chosen.size), Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium)
        IconButton(onClick = { copy(selectedLines().joinToString("\n")) }, enabled = chosen.isNotEmpty(),
            modifier = Modifier.testTag("reply-copy")) {
            Icon(AppIcons.ContentCopy, stringResource(R.string.action_copy_short))
        }
    }
    LazyColumn(Modifier.weight(1f), state = list) {
        if (count == 0) item { Text(stringResource(R.string.note_no_replies)) }
        items(count, key = { visible?.get(it) ?: it }) { row ->
            val index = visible?.get(row) ?: row
            ListItem(headlineContent = { Text(lines[index]) }, leadingContent = { Checkbox(index in chosen, null) },
                modifier = Modifier.testTag("reply-$index").toggleable(index in chosen) {
                    chosen = if (it) chosen + index else chosen - index
                })
        }
    }
    NoteAction.entries.filterNot { it == NoteAction.SELECT }.forEach { action ->
        TextButton(onClick = { book.choose(action, selectedLines()) },
            enabled = chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(action.label)) }
    }
}

@Composable
private fun ColumnScope.NoteEditor(book: Notebook, note: Note, value: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    OutlinedTextField(note.title, { book.edit(checkNotNull(book.draft).copy(title = it)) }, readOnly = book.leaving,
        label = { Text(stringResource(R.string.note_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value, onChange, readOnly = book.leaving, label = { Text(stringResource(R.string.note_body)) },
        modifier = Modifier.fillMaxWidth().weight(1f).testTag("note-body"))
    if (!book.error) Text(stringResource(if (book.dirty) R.string.note_saving else R.string.note_saved),
        style = MaterialTheme.typography.labelSmall)
    val selection = value.selection
    Button(onClick = {
        val text = if (selection.collapsed) value.text else value.text.substring(selection.min, selection.max)
        book.process(text)
    }, enabled = !book.busy && note.body.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (selection.collapsed) R.string.note_process else R.string.note_selected))
    }
}

@Suppress("DEPRECATION")
@Composable
private fun rememberCopyText(): (String) -> Unit {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    return remember(context, clipboard) {
        { text: String ->
            try {
                clipboard.setText(AnnotatedString(text))
                if (android.os.Build.VERSION.SDK_INT < 33) {
                    Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                }
            } catch (_: RuntimeException) {
                Toast.makeText(context, R.string.note_copy_error, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun NoteMenu(book: Notebook, note: Note, onNumber: () -> Unit) {
    val context = LocalContext.current
    val copy = rememberCopyText()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    IconButton(onClick = { menu = true }, enabled = !book.busy) {
        Icon(Icons.Default.MoreVert, stringResource(R.string.note_more))
    }
    val launchers = NoteFormat.entries.map { format ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
            if (uri != null) scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { format.write(note, it) } }
                }
                Toast.makeText(context, if (result.isSuccess) R.string.note_export_ok else R.string.note_export_error,
                    Toast.LENGTH_SHORT).show()
            }
        }
    }
    DropdownMenu(menu, { menu = false }) {
        DropdownMenuItem(text = { Text(stringResource(if (note.pinned) R.string.note_unpin else R.string.note_pin)) },
            onClick = { menu = false; book.edit(note.copy(pinned = !note.pinned)) })
        DropdownMenuItem(text = { Text(stringResource(R.string.note_number_paragraphs)) },
            enabled = !book.leaving && note.body.isNotBlank(), onClick = { menu = false; onNumber() })
        DropdownMenuItem(text = { Text(stringResource(R.string.action_copy_short)) }, onClick = {
            menu = false
            copy(note.body)
        })
        DropdownMenuItem(text = { Text(stringResource(R.string.note_share)) }, onClick = {
            menu = false
            scope.launch {
                try {
                    val chooser = withContext(Dispatchers.IO) {
                        textShareChooser(context, note.title.ifBlank { "Note" }, note.body)
                    }
                    context.startActivity(chooser)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.share_transcript_file_error, Toast.LENGTH_SHORT).show()
                }
            }
        })
        NoteFormat.entries.forEachIndexed { index, format ->
            DropdownMenuItem(text = { Text("${stringResource(R.string.action_export)} · ${format.name}") }, onClick = {
                menu = false
                val name = note.title.take(80).replace('/', '-').ifBlank { "Note" }
                launchers[index].launch("$name.${format.extension}")
            })
        }
        DropdownMenuItem(text = { Text(stringResource(R.string.note_delete)) }, onClick = { menu = false; confirm = true })
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, text = { Text(stringResource(R.string.note_confirm)) },
        confirmButton = { TextButton(onClick = { confirm = false; book.remove() }) { Text(stringResource(R.string.note_delete)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.note_cancel)) } })
}
