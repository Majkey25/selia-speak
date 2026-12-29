package cz.localvoice.app

import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.min

/**
 * Collects the text a person can see in one window, for reading it aloud on their explicit request.
 * It reads the accessibility tree it is given and nothing else: it performs no actions and keeps nothing.
 */
internal object ScreenText {
    /**
     * Returns the visible text under [root] inside [viewport], one block per line, in the app's reading order.
     * With [start], reading begins at the word at that screen point. The result is empty when the point is
     * blank or protected, and when the window has no suitable text.
     */
    fun collect(root: AccessibilityNodeInfo, viewport: Rect, start: Point? = null): String =
        try {
            ScreenScan(root, viewport).read(start)
        } catch (_: RuntimeException) {
            // A window that closes during the walk leaves nodes that throw.
            ""
        }
}

private const val MAX_NODES = 2_000
private const val MAX_DEPTH = 64
private const val MAX_CHARS = 10_000
// A block whose character positions are unknown may continue below the screen, so only its beginning is read.
private const val MAX_UNLOCATED_CHARS = 2_000
private const val MAX_LOCATION_REQUESTS = 16
private const val LOCATION_WINDOW = 2_000
// Line breaks have no visible box. A longer hidden run means the visible part has ended.
private const val LOCATION_GAP = 64
// A shorter single line is read whole without asking the app where its characters are.
private const val LOCATED_TEXT_MIN_CHARS = 80
private const val DUPLICATE_CHECKS = 16
private const val WORD_BREAK_SEARCH = 32
private val IMAGE_CLASSES = setOf("android.widget.ImageView", "android.widget.ImageButton", "android.widget.Image")

private class ScreenBlock(
    val node: AccessibilityNodeInfo,
    val label: String,
    val isText: Boolean,
    /** The part of the node that is on screen. */
    val visible: Rect,
    /** The viewport narrowed by the window and by every scrolling ancestor. */
    val clip: Rect,
) {
    val cleaned by lazy(LazyThreadSafetyMode.NONE) { clean(label) }
}

private class ScreenScan(root: AccessibilityNodeInfo, private val viewport: Rect) {
    private val windowId = root.windowId
    private val packageName = root.packageName?.toString()
    private val blocks = ArrayList<ScreenBlock>()
    private val protectedAreas = ArrayList<Rect>()
    private var nodes = 0
    private var locationRequests = 0

    init {
        visit(root, viewport, 0)
    }

    fun read(start: Point?): String {
        var first = 0
        if (start != null) {
            if (!viewport.contains(start.x, start.y) || protectedAreas.any { it.contains(start.x, start.y) }) return ""
            first = blockAt(start)
            if (first < 0) return ""
        }
        val result = StringBuilder()
        for (index in first until blocks.size) {
            if (Thread.currentThread().isInterrupted) return ""
            val tapped = start != null && index == first
            val text = textOf(blocks[index], start.takeIf { tapped })?.let(::clean).orEmpty()
            if (text.none(Char::isLetterOrDigit)) {
                // The tap chose this block, so reading must not start at a later one.
                if (tapped) return ""
                continue
            }
            val separator = if (result.isEmpty()) 0 else 1
            val part = text.limit(MAX_CHARS - result.length - separator)
            if (part.isEmpty()) break
            if (separator > 0) result.append('\n')
            result.append(part)
            if (part.length < text.length) break
        }
        return result.toString()
    }

    private fun visit(node: AccessibilityNodeInfo, clip: Rect, depth: Int) {
        nodes++
        // Embedded content from another app, such as an autofill suggestion, is not this app's text.
        if (node.windowId != windowId || node.packageName?.toString() != packageName || !node.isVisibleToUser) return
        val visible = Rect().also(node::getBoundsInScreen)
        if (!visible.intersect(clip) || visible.isEmpty) return
        if (isProtected(node)) {
            protectedAreas += visible
            return
        }
        // Views report bounds already clipped by their parents. Web and Flutter content may not.
        val childClip = if (depth == 0 || node.isScrollable) visible else clip
        val firstDescendant = blocks.size
        val protectedBefore = protectedAreas.size
        if (depth < MAX_DEPTH) {
            for (index in 0 until min(node.childCount, MAX_NODES - nodes)) {
                if (nodes >= MAX_NODES || Thread.currentThread().isInterrupted) break
                node.getChild(index)?.let { visit(it, childClip, depth + 1) }
            }
        }
        // A container's own label can repeat the value of its protected child. Keep only the
        // individually inspected siblings, even when the parent reports a merged text node.
        if (protectedAreas.size != protectedBefore || Thread.currentThread().isInterrupted) return
        val own = ownBlock(node, visible, childClip) ?: return
        if (blocks.size == firstDescendant || !repeatsDescendants(own, firstDescendant)) blocks.add(firstDescendant, own)
    }

    private fun ownBlock(node: AccessibilityNodeInfo, visible: Rect, clip: Rect): ScreenBlock? {
        val text = node.text?.toString()
        if (!text.isNullOrBlank()) return ScreenBlock(node, text, true, visible, clip)
        // Flutter and custom views expose their visible text as a description. An image's description is not on screen.
        if (node.className?.toString() in IMAGE_CLASSES) return null
        val description = node.contentDescription?.toString()
        return if (description.isNullOrBlank()) null else ScreenBlock(node, description, false, visible, clip)
    }

    /** A row often repeats the text of its children as its own label. */
    private fun repeatsDescendants(own: ScreenBlock, firstDescendant: Int): Boolean {
        if (!own.isText) return true
        for (index in firstDescendant until min(blocks.size, firstDescendant + DUPLICATE_CHECKS)) {
            val descendant = blocks[index].cleaned
            if (descendant.isNotEmpty() && (descendant in own.cleaned || own.cleaned in descendant)) return true
        }
        return false
    }

    /** The innermost block at the point, and the later one when two are the same size. */
    private fun blockAt(point: Point): Int {
        var found = -1
        var foundArea = Long.MAX_VALUE
        for ((index, block) in blocks.withIndex()) {
            if (!block.visible.contains(point.x, point.y)) continue
            val area = block.visible.width().toLong() * block.visible.height()
            if (area <= foundArea) {
                found = index
                foundArea = area
            }
        }
        return found
    }

    /** Returns the part of the block to read, or null when none of it is readable. */
    private fun textOf(block: ScreenBlock, tap: Point?): String? {
        val label = block.label
        val node = block.node
        val located = block.isText && !node.isShowingHintText &&
            AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY in node.availableExtraData &&
            (tap != null || label.length > LOCATED_TEXT_MIN_CHARS || '\n' in label || node.isScrollable)
        if (!located || locationRequests >= MAX_LOCATION_REQUESTS) return label.limit(MAX_UNLOCATED_CHARS)

        val visible = java.util.BitSet()
        var joinedEnd = -1
        var first = -1
        var last = -1
        var tapped = -1
        var nearest = -1
        var nearestDistance = Float.MAX_VALUE
        var offset = 0
        while (offset < label.length && locationRequests < MAX_LOCATION_REQUESTS) {
            if (Thread.currentThread().isInterrupted) return null
            val length = min(LOCATION_WINDOW, label.length - offset)
            locationRequests++
            val arguments = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, offset)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, length)
            }
            // The request replaces the node's state with the app's current state, so check the node again.
            if (!node.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, arguments) ||
                isProtected(node) || !node.isVisibleToUser || node.text?.toString() != label
            ) return null
            @Suppress("DEPRECATION") // The typed getter needs Android 13.
            val boxes = node.extras.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
            if (boxes == null || boxes.size != length) {
                if (offset == 0) return label.limit(MAX_UNLOCATED_CHARS)
                break
            }
            for (i in 0 until length) {
                val box = boxes[i] as? RectF ?: continue
                val index = offset + i
                if (!block.clip.containsCenterOf(box)) continue
                // A font can give a whole cluster one box. Require a visible box after a run
                // of zero-width letters unless the last letter completes a known ligature.
                if (box.isEmpty) {
                    if (box.width() != 0f || box.height() <= 0f || index == 0) continue
                    if (!visible[index - 1] && joinedEnd != index) continue
                    val char = label[index]
                    val previous = label[index - 1]
                    if (char.isCombiningMark() || char.category == CharCategory.FORMAT) {
                        if (!visible[index - 1]) continue
                    } else if (char.isLetter() && (previous.isLetter() || previous.isCombiningMark())) {
                        joinedEnd = index + 1
                        val next = label.getOrNull(joinedEnd)
                        if (next != null && !next.isWhitespace() && !next.isCombiningMark() &&
                            next.category != CharCategory.FORMAT) continue
                        // Only a virama (Unicode combining class 9) joins the next consonant.
                        val virama = previous.isCombiningMark() && android.icu.lang.UCharacter.getCombiningClass(previous.code) == 9
                        val pair = visible[index - 1] && (virama ||
                            previous == 'f' && char in "fil" || label.formsLamAlef(index, visible))
                        val triple = index >= 2 && visible[index - 2] && label[index - 2] == 'f' &&
                            previous == 'f' && char in "il"
                        if (!pair && !triple) continue
                        joinedEnd = index
                    } else continue
                }
                if (joinedEnd == index) {
                    visible.set(visible.previousSetBit(index - 1) + 1, index)
                }
                visible.set(index)
                // Providers may supply a box for only one half of a supplementary character.
                if (label[index].isLowSurrogate() && index > 0 && label[index - 1].isHighSurrogate()) visible.set(index - 1)
                if (label[index].isHighSurrogate() && index + 1 < label.length && label[index + 1].isLowSurrogate()) visible.set(index + 1)
                if (first < 0) first = index
                last = index
                if (tap == null || tapped >= 0) continue
                if (box.contains(tap.x.toFloat(), tap.y.toFloat())) {
                    tapped = index
                } else if (tap.y >= box.top && tap.y < box.bottom) {
                    // Beside a short line, the tap means the nearest end of that line.
                    val distance = min(abs(tap.x - box.left), abs(tap.x - box.right))
                    if (distance < nearestDistance) {
                        nearest = index
                        nearestDistance = distance
                    }
                }
            }
            offset += length
            if (first >= 0 && offset - 1 - last >= LOCATION_GAP) break
        }
        if (first < 0) return null

        var from = first
        if (tap != null) {
            from = if (tapped >= 0) tapped else nearest
            if (from < 0) return null
            while (from > first && visible[from - 1] && !label[from - 1].isWhitespace()) from--
        }
        var to = last + 1
        if (from > 0 && label[from].isLowSurrogate() && label[from - 1].isHighSurrogate()) from--
        if (to < label.length && label[to - 1].isHighSurrogate() && label[to].isLowSurrogate()) to++
        // Do not speak a different word when the viewport clips part of a Latin word or number.
        // Scripts such as Chinese can be read one visible character at a time.
        var index = from
        while (index < to) {
            if (!label[index].isWordPart()) {
                index++
                continue
            }
            val start = index
            while (index < to && label[index].isWordPart()) index++
            if ((start == from && from > 0 && label[from - 1].isWordPart()) ||
                (index == to && to < label.length && label[to].isWordPart()) ||
                visible.nextClearBit(start) < index
            ) visible.clear(start, index)
        }
        if (visible.nextClearBit(from) >= to) return label.substring(from, to)
        // A horizontally scrolled block can hide words between two visible lines.
        // Preserve separators even when the provider gives whitespace no box.
        return buildString {
            var gap = false
            for (i in from until to) {
                if (visible[i] || label[i].isWhitespace()) {
                    if (gap) append(' ')
                    append(label[i])
                    gap = false
                } else gap = true
            }
        }
    }
}

private fun String.formsLamAlef(index: Int, visible: java.util.BitSet): Boolean {
    if (this[index] !in "اآأإ") return false
    // Vowel marks can sit between the two letters of the same visible glyph.
    var base = index - 1
    while (base > 0 && visible[base] && this[base].isCombiningMark()) base--
    return visible[base] && this[base] == 'ل'
}

private fun Char.isCombiningMark(): Boolean = when (category) {
    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
    else -> false
}

private fun Char.isWordPart(): Boolean = isDigit() || isCombiningMark() ||
    (isLetter() && Character.UnicodeScript.of(code) == Character.UnicodeScript.LATIN)

private fun isProtected(node: AccessibilityNodeInfo): Boolean {
    if (node.isPassword) return true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive) return true
    val variation = node.inputType and InputType.TYPE_MASK_VARIATION
    return when (node.inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

private fun Rect.containsCenterOf(box: RectF): Boolean {
    val x = box.centerX()
    val y = box.centerY()
    return x >= left && x < right && y >= top && y < bottom
}

/** Keeps line breaks, joins other whitespace into single spaces, and drops control and placeholder characters. */
private fun clean(text: String): String {
    val result = StringBuilder(text.length)
    var lineBreak = false
    var space = false
    for (char in text) {
        when {
            char == '\n' || char == '\r' || char == '\u2028' || char == '\u2029' -> lineBreak = true
            // U+FFFC stands for an inline image.
            char.isWhitespace() || char.isISOControl() || char == '\uFFFC' -> space = true
            else -> {
                if (result.isNotEmpty()) {
                    if (lineBreak) result.append('\n') else if (space) result.append(' ')
                }
                lineBreak = false
                space = false
                result.append(char)
            }
        }
    }
    return result.toString()
}

/** Shortens the text to [max] characters, ending between words where one ends nearby. */
private fun String.limit(max: Int): String {
    if (length <= max) return this
    if (max <= 0) return ""
    var end = max
    while (end > max - WORD_BREAK_SEARCH && end > 0 && !this[end].isWhitespace()) end--
    if (end <= 0 || !this[end].isWhitespace()) {
        end = max
        if (this[end - 1].isHighSurrogate()) end--
    }
    return substring(0, end).trimEnd()
}
