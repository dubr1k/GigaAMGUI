package dev.dubr1k.gigaam.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.dubr1k.gigaam.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.node.Text as MarkdownText
import org.commonmark.parser.Parser
import java.net.URI
import java.net.URISyntaxException

private val parser = Parser.builder()
    .maxOpenBlockParsers(8)
    .maxInlineNesting(20)
    .extensions(listOf(TablesExtension.builder().maxCells(512).build()))
    .build()
private val bidiControls = Regex("[\u202A-\u202E\u2066-\u2069]")
private val Node.children get() = generateSequence(firstChild) { it.next }

// Каждая строка таблицы и каждый пункт списка — отдельный элемент прокрутки.
private data class NoteBlock(
    val node: Node,
    val marker: String? = null,
    val depth: Int = 0,
    val quoted: Boolean = false,
    val headers: List<Node>? = null,
)

private fun MutableList<NoteBlock>.blocks(parent: Node, depth: Int = 0, quoted: Boolean = false, marker: String? = null) {
    parent.children.forEachIndexed { index, node ->
        val prefix = marker.takeIf { index == 0 }
        when (node) {
            is ListBlock -> {
                val start = (node as? OrderedList)?.markerStartNumber
                node.children.forEachIndexed { i, item ->
                    blocks(item, depth + 1, quoted, if (start == null) "•" else "${start + i}.")
                }
            }
            is BlockQuote -> blocks(node, depth, true, prefix)
            is TableBlock -> {
                val header = node.firstChild.firstChild
                val body = node.lastChild
                if (body === node.firstChild) {
                    add(NoteBlock(header))
                } else {
                    val labels = header.children.toList()
                    body.children.forEach { add(NoteBlock(it, headers = labels)) }
                }
            }
            is LinkReferenceDefinition -> Unit
            else -> add(NoteBlock(node, prefix, depth, quoted))
        }
    }
}

private fun parseNotes(source: String): List<NoteBlock> {
    val document = try {
        parser.parse(source)
    } catch (_: IllegalArgumentException) {
        // В GFM короткая строка расширяется до ширины заголовка. При превышении
        // лимита ячеек лучше показать исходный текст, чем сорвать обновление.
        return listOf(NoteBlock(MarkdownText(source)))
    }
    return buildList { blocks(document) }.ifEmpty { listOf(NoteBlock(MarkdownText(source))) }
}

@Composable
internal fun rememberUpdateNotes(source: String): UpdateNotes {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    return remember(source, list, scope) { UpdateNotes(source, list, scope) }
}

internal class UpdateNotes(source: String, private val list: LazyListState, private val scope: CoroutineScope) {
    private val blocks = parseNotes(source)
    private val anchors = buildMap {
        blocks.forEachIndexed { index, block ->
            val node = block.node
            if (node is Heading) {
                val name = (node.firstChild as? MarkdownText)?.literal ?: return@forEachIndexed
                // Первый элемент — настройки и действия обновления.
                putIfAbsent("#" + name.trim().lowercase().replace(' ', '-'), index + 1)
            }
        }
    }

    private fun jump(index: Int) {
        scope.launch { list.scrollToItem(index) }
    }

    @Composable
    fun Title() {
        val ru = anchors["#русский"]
        val en = anchors["#english"]
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.updates_notes_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (ru != null && en != null) {
                TextButton(onClick = { jump(ru) }) { Text(stringResource(R.string.updates_notes_ru)) }
                TextButton(onClick = { jump(en) }) { Text(stringResource(R.string.updates_notes_en)) }
            }
        }
    }

    @Composable
    fun Content(controls: @Composable () -> Unit) {
        val context = LocalContext.current
        val handler = LocalUriHandler.current
        val colors = MaterialTheme.colorScheme
        val inline = remember(this, colors, context, handler) {
            NoteInline(colors, anchors) { target ->
                val index = anchors[target]
                if (index != null) {
                    jump(index)
                } else {
                    try {
                        handler.openUri(target)
                    } catch (_: IllegalArgumentException) {
                        Toast.makeText(context, R.string.updates_link_error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column {
                    controls()
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                }
            }
            items(blocks) { block ->
                SelectionContainer { NoteRow(block, inline) }
            }
        }
    }
}

@Composable
private fun NoteRow(block: NoteBlock, inline: NoteInline) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val node = block.node
    var modifier = Modifier.fillMaxWidth().padding(start = (12 * (block.depth - 1).coerceAtLeast(0)).dp)
    if (block.quoted) {
        modifier = modifier.background(colors.secondaryContainer, MaterialTheme.shapes.medium).padding(12.dp)
    }
    Row(modifier) {
        if (block.depth > 0) {
            Text(block.marker.orEmpty(), Modifier.widthIn(min = 20.dp).padding(end = 4.dp),
                color = colors.primary, fontWeight = FontWeight.Bold)
        }
        when (node) {
            is ThematicBreak -> HorizontalDivider()
            is TableRow -> Column(
                Modifier.fillMaxWidth().background(colors.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                node.children.forEachIndexed { i, cell ->
                    block.headers?.get(i)?.let { label ->
                        Text(inline.text(label), Modifier.padding(top = if (i > 0) 4.dp else 0.dp),
                            color = colors.primary, style = type.labelMedium)
                    }
                    Text(inline.text(cell), color = colors.onSurface, style = type.bodyMedium.copy(lineBreak = LineBreak.Heading),
                        fontWeight = if (i == 0) FontWeight.SemiBold else null)
                }
            }
            is Heading -> Text(
                inline.text(node), Modifier.padding(top = 4.dp).semantics { heading() },
                style = when (node.level) {
                    1 -> type.titleLarge
                    2 -> type.titleMedium
                    else -> type.titleSmall
                }.copy(lineBreak = LineBreak.Heading),
                color = if (node.level == 2) colors.primary else colors.onSurface,
                fontWeight = FontWeight.Bold,
            )
            is FencedCodeBlock, is IndentedCodeBlock, is HtmlBlock -> Text(
                inline.text(node),
                Modifier.fillMaxWidth().background(colors.surfaceContainerHighest, MaterialTheme.shapes.small).padding(10.dp),
                color = colors.onSurface, fontFamily = FontFamily.Monospace, style = type.bodySmall,
            )
            else -> Text(inline.text(node), color = if (block.quoted) colors.onSecondaryContainer else colors.onSurface,
                style = type.bodyMedium, fontStyle = if (block.quoted) FontStyle.Italic else null)
        }
    }
}

private fun String.isWebLink(): Boolean {
    if (!startsWith("https://", ignoreCase = true) || bidiControls.containsMatchIn(this)) return false
    return try {
        val uri = URI(this)
        uri.host != null && uri.userInfo == null
    } catch (_: URISyntaxException) {
        false
    }
}

// Только текст и стили Compose. Изображения дают alt-текст, HTML остаётся текстом.
private class NoteInline(colors: ColorScheme, private val anchors: Map<String, Int>, private val open: (String) -> Unit) {
    private val code = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.94.em, letterSpacing = 0.em,
        background = colors.secondaryContainer, color = colors.onSecondaryContainer)
    private val link = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))

    @Composable
    fun text(node: Node) = remember(this, node) { buildAnnotatedString { render(node) } }

    private fun AnnotatedString.Builder.render(node: Node, links: Boolean = true) {
        fun children(allowLinks: Boolean = links) = node.children.forEach { render(it, allowLinks) }
        fun literal(value: String) = append(value.replace(bidiControls, ""))
        when (node) {
            is MarkdownText -> literal(node.literal)
            is SoftLineBreak, is HardLineBreak -> append('\n')
            is HtmlInline -> literal(node.literal)
            is HtmlBlock -> literal(node.literal.trimEnd('\n'))
            is FencedCodeBlock -> literal(node.literal.trimEnd('\n'))
            is IndentedCodeBlock -> literal(node.literal.trimEnd('\n'))
            is Code -> withStyle(code) { literal(node.literal) }
            is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { children() }
            is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { children() }
            is Image -> children(false)
            is Link -> {
                val target = if (node.destination.startsWith('#')) node.destination.lowercase() else node.destination
                val start = length
                children(false)
                if (links && length > start && (target in anchors || target.isWebLink())) {
                    addLink(LinkAnnotation.Clickable(target, link) { open(target) }, start, length)
                }
            }
            else -> children()
        }
    }
}
