package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.diarization.ReadingBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class TextHit(val block: Int, val start: Int, val end: Int)

internal class TranscriptMatches(val hits: List<TextHit>) {
    val byBlock by lazy { hits.groupBy { it.block } }
    var index by mutableIntStateOf(0)
        private set
    val current get() = hits.getOrNull(index)

    fun move(step: Int) {
        if (hits.isNotEmpty()) index = (index + step).mod(hits.size)
    }
}

@Composable
internal fun rememberMatches(blocks: List<ReadingBlock>, query: String?, continuous: String?): TranscriptMatches? {
    val needle = query?.trim().orEmpty()
    var matches by remember(blocks, needle, continuous) { mutableStateOf<TranscriptMatches?>(null) }
    LaunchedEffect(blocks, needle, continuous) {
        if (needle.isEmpty()) return@LaunchedEffect
        delay(150)
        matches = withContext(Dispatchers.Default) {
            val hits = mutableListOf<TextHit>()
            val count = if (continuous != null) 1 else blocks.size
            for (index in 0 until count) {
                val text = continuous ?: blocks[index].text
                var offset = 0
                while (true) {
                    ensureActive()
                    val start = text.indexOf(needle, offset, ignoreCase = true)
                    if (start < 0) break
                    offset = start + needle.length
                    hits.add(TextHit(index, start, offset))
                }
            }
            TranscriptMatches(hits)
        }
    }
    return matches
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptSearchBar(query: String, onChange: (String) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    TopAppBar(
        title = {
            TextField(
                value = query, onValueChange = onChange, singleLine = true,
                placeholder = { Text(stringResource(R.string.find_transcript), maxLines = 1) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("find-query"),
            )
        },
        actions = {
            IconButton(onClick = close, modifier = Modifier.testTag("find-close")) {
                Icon(Icons.Default.Close, stringResource(R.string.find_close))
            }
        },
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}

@Composable
internal fun MatchNavigation(matches: TranscriptMatches?) {
    val total = matches?.hits?.size ?: 0
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                matches == null -> "…"
                total == 0 -> "0 / 0"
                else -> "${matches.index + 1} / $total"
            },
            Modifier.weight(1f).testTag("find-count"),
        )
        IconButton(onClick = { matches?.move(-1) }, enabled = total > 1, modifier = Modifier.testTag("find-prev")) {
            Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.find_previous))
        }
        IconButton(onClick = { matches?.move(1) }, enabled = total > 1, modifier = Modifier.testTag("find-next")) {
            Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.find_next))
        }
    }
}
