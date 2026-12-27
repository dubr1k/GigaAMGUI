package dev.dubr1k.gigaam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.Selection
import android.text.Spannable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.withClip
import dev.dubr1k.gigaam.audio.TranscriptRange
import dev.dubr1k.gigaam.audio.selectedRange
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.diarization.ReadingBlock

/** Индексы в строке, Android Layout и метки слов используют одни и те же единицы UTF-16. */
internal class ContinuousDocument(val blocks: List<ReadingBlock>) {
    val starts = IntArray(blocks.size)
    val text = buildString {
        blocks.forEachIndexed { index, block ->
            if (index > 0) append(' ')
            starts[index] = length
            append(block.text)
        }
    }

    fun blockAt(offset: Int): Int {
        val index = starts.binarySearch(offset)
        return if (index >= 0) index else -index - 2
    }

    fun selectedRange(anchor: Int, focus: Int): TranscriptRange? {
        val left = minOf(anchor, focus).coerceAtLeast(0)
        val right = maxOf(anchor, focus).coerceAtMost(text.length)
        if (left >= right) return null
        val first = blockAt(left)
        val last = blockAt(right - 1)
        var start = Long.MAX_VALUE
        var end = 0L
        for (index in first..last) {
            val range = blocks[index].selectedRange(left - starts[index], right - starts[index]) ?: continue
            start = minOf(start, range.startMs)
            end = maxOf(end, range.endMs)
        }
        return if (start < end) TranscriptRange(start, end) else null
    }

    fun highlight(position: ActivePosition): IntRange? {
        val id = position.segmentId
        val index = blocks.binarySearch { block ->
            when {
                block.parts.last().segmentIndex < id -> -1
                block.parts.first().segmentIndex > id -> 1
                else -> 0
            }
        }
        if (index < 0) return null
        val parts = blocks[index].parts
        val part = parts.getOrNull(parts.binarySearchBy(id) { it.segmentIndex }) ?: return null
        val word = position.wordIndex?.let { part.words.getOrNull(it) }
        val start = starts[index] + (word?.fromUtf16 ?: part.textOffsetUtf16)
        val end = word?.let { starts[index] + it.toUtf16 } ?: (start + part.textLengthUtf16)
        return start until end
    }
}

@Composable
internal fun ContinuousTranscript(
    modifier: Modifier,
    document: ContinuousDocument,
    initialBlock: () -> Int,
    onAnchor: (Int) -> Unit,
    scalePercent: Int,
    matches: TranscriptMatches?,
    active: ActivePosition?,
    follow: Boolean,
    followNonce: Int,
    onManualScroll: (() -> Unit)?,
    onTap: ((ReadingBlock, Int) -> Unit)?,
    expanded: Boolean,
    onSelection: (TranscriptRange?) -> Unit,
) {
    val style = MaterialTheme.typography.bodyLarge.scaledBy(scalePercent)
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val size = with(density) { style.fontSize.toPx() }
    val lineHeight = with(density) { style.lineHeight.roundToPx() }
    val padding = with(density) { 16.dp.roundToPx() }
    key(document) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                TranscriptTextView(context).apply {
                    setPadding(padding, padding / 2, padding, padding / 2)
                    text = document.text
                    pending = document.starts[initialBlock().coerceIn(document.starts.indices)]
                }
            },
            update = { view ->
                view.onTap = { offset ->
                    val index = document.blockAt(offset)
                    onTap?.invoke(document.blocks[index], offset - document.starts[index])
                }
                view.onManualScroll = onManualScroll
                view.onSelection = { from, to -> onSelection(document.selectedRange(from, to)) }
                view.setVideoExpanded(expanded)
                view.onAnchor = { onAnchor(document.blockAt(it)) }
                if (view.currentTextColor != colors.onSurface.toArgb()) view.setTextColor(colors.onSurface.toArgb())
                view.highlightColor = colors.primary.copy(alpha = 0.35f).toArgb()
                view.playingColor = colors.primary.copy(alpha = 0.25f).toArgb()
                view.matchColor = colors.tertiary.copy(alpha = 0.19f).toArgb()
                view.currentColor = colors.tertiary.copy(alpha = 0.45f).toArgb()
                view.resize(size, lineHeight)
                view.show(matches, active?.let(document::highlight), follow, followNonce)
            },
        )
    }
}

// Один нативный буфер даёт системные маркеры выделения и копирование через границы
// экранов. Подсветка рисуется отдельно: обновления плеера не меняют текст и выделение.
internal class TranscriptTextView(context: Context) : TextView(context) {
    var onTap: ((Int) -> Unit)? = null
    var onManualScroll: (() -> Unit)? = null
    var onSelection: ((Int, Int) -> Unit)? = null
    var onAnchor: ((Int) -> Unit)? = null
    var playingColor = 0
    var matchColor = 0
    var currentColor = 0
    private val marker = Paint()
    private val path = Path()
    private var playing: IntRange? = null
    private var hits = emptyList<TextHit>()
    private var current: TextHit? = null
    var pending: Int? = null
    private var following = false
    private var nonce = 0
    private var selecting = false
    private var savedSelection: IntRange? = null
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            selecting = hasSelection()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selecting || hasSelection()) return false
            val lines = layout ?: return false
            val y = e.y + scrollY - totalPaddingTop
            if (y < 0 || y >= lines.height) return false
            val offset = getOffsetForPosition(e.x, e.y)
            if (offset >= 0) onTap?.invoke(offset)
            return false
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (following) onManualScroll?.invoke()
            return false
        }
    })

    init {
        setTextIsSelectable(true)
        isVerticalScrollBarEnabled = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (selStart != selEnd && following) onManualScroll?.invoke()
        onSelection?.invoke(selStart, selEnd)
    }

    // Потеря фокуса скрывает системное меню над видео, но TextView при этом стирает выделение.
    fun setVideoExpanded(expanded: Boolean) {
        if (expanded) {
            if (hasSelection()) savedSelection = selectionStart..selectionEnd
        } else {
            val range = savedSelection ?: return
            savedSelection = null
            post {
                if (isAttachedToWindow) {
                    requestFocus()
                    Selection.setSelection(text as Spannable, range.first, range.last)
                }
            }
        }
    }

    fun resize(size: Float, heightPx: Int) {
        if (textSize == size && lineHeight == heightPx) return
        layout?.let { pending = it.getLineStart(it.getLineForVertical(scrollY)) }
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        setLineHeight(heightPx)
    }

    fun show(matches: TranscriptMatches?, range: IntRange?, follow: Boolean, followNonce: Int) {
        val hit = matches?.current
        val redraw = playing != range || hit != current || hits !== matches?.hits.orEmpty()
        if (hit != null && hit != current) pending = hit.start
        if (follow && range != null && (!following || range != playing || nonce != followNonce)) {
            pending = range.first
        }
        following = follow
        nonce = followNonce
        hits = matches?.hits.orEmpty()
        current = hit
        playing = range
        if (!isLayoutRequested) revealPending()
        if (redraw) invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed && pending == null) {
            pending = when {
                current != null -> current?.start
                following -> playing?.first
                hasSelection() -> selectionStart
                else -> null
            }
        }
        revealPending()
        updateAnchor(scrollY)
    }

    private fun revealPending() {
        val offset = pending ?: return
        val lines = layout ?: return
        val viewport = height - totalPaddingTop - totalPaddingBottom
        if (viewport <= 0) return
        pending = null
        val line = lines.getLineForOffset(offset)
        val top = lines.getLineTop(line)
        if (top < scrollY || lines.getLineBottom(line) > scrollY + viewport) {
            scrollTo(0, (top - viewport / 4).coerceIn(0, (lines.height - viewport).coerceAtLeast(0)))
        }
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        updateAnchor(y)
    }

    private fun updateAnchor(y: Int) {
        val lines = layout ?: return
        onAnchor?.invoke(lines.getLineStart(lines.getLineForVertical(y)))
    }

    override fun onDraw(canvas: Canvas) {
        val lines = layout
        if (lines != null && (playing != null || hits.isNotEmpty())) {
            val first = lines.getLineStart(lines.getLineForVertical(scrollY))
            val last = lines.getLineEnd(lines.getLineForVertical(scrollY + height))
            canvas.withClip(paddingLeft, scrollY + totalPaddingTop, width - paddingRight, scrollY + height - totalPaddingBottom) {
                translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
                fun mark(start: Int, end: Int, color: Int) {
                    if (start >= last || end <= first) return
                    lines.getSelectionPath(maxOf(start, first), minOf(end, last), path)
                    marker.color = color
                    drawPath(path, marker)
                }
                playing?.let { mark(it.first, it.last + 1, playingColor) }
                var index = hits.binarySearchBy(first) { it.start }.let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
                while (index < hits.size && hits[index].start < last) {
                    val hit = hits[index++]
                    mark(hit.start, hit.end, if (hit == current) currentColor else matchColor)
                }
            }
        }
        super.onDraw(canvas)
    }
}
