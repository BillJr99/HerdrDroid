package com.billmongan.herdrdroid.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import java.util.ArrayDeque
import java.util.HashMap
import java.util.HashSet
import java.util.Locale

/**
 * 2.3.7 (the user, 2026-12-26: a price in Usage was squeezed into a sliver, letters under each other, and
 * no test saw it): one shared narrow-and-large-text fit checker for the UI tests.
 *
 * It walks the whole semantics tree of one screen and reports, with the screen's name, every place
 * where the layout breaks the reader at 320 dp with large text:
 *
 * - a: a line breaks inside a word that would have fit on a full line of its parent;
 * - b: a text node is narrower than its longest word while its parent has room for it;
 * - c: a clickable node is under 48 dp of touch height, lies outside the window with no scroll
 *   parent to reach it, or overlaps another clickable;
 * - d: text is cut without an ellipsis or a way to open the whole of it.
 *
 * The checks are geometric. [TextLayoutResult.hasVisualOverflow] and
 * [TextLayoutResult.didOverflowHeight] are deliberately NOT read: under Robolectric they read true
 * for text that fits (CardRender2215UiTest found this), so a line running past its own box is looked
 * for instead, along with an ellipsis and a cut last line.
 */
object NarrowLargeFit237 {
    /** One thing the checker found. [rule] is a, b, c or d from the brief. */
    data class Fault(val screen: String, val rule: String, val detail: String) {
        override fun toString() = "$screen [$rule] $detail"
    }

    /** Every fault in [root] (the screen's unmerged semantics root), at [density] (px per dp). */
    fun check(root: SemanticsNode, screen: String, density: Float): List<Fault> {
        val nodes = mutableListOf<SemanticsNode>()
        walk(root, nodes)
        val rootWidth = root.size.width.toFloat()
        val faults = mutableListOf<Fault>()
        for (n in nodes) textFaults(n, screen, rootWidth, faults)
        val clicks = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.distinctBy { it.id }
        for (n in clicks) targetFaults(n, screen, density, rootWidth, faults)
        overlapFaults(clicks, screen, faults)
        return faults
    }

    /** Depth-first over the whole tree with an explicit stack, so a deep tree cannot overflow it. */
    private fun walk(root: SemanticsNode, out: MutableList<SemanticsNode>) {
        val stack = ArrayDeque<SemanticsNode>()
        stack += root
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            out += n
            for (i in n.children.indices.reversed()) stack += n.children[i]
        }
    }

    private fun textFaults(n: SemanticsNode, screen: String, rootWidth: Float, out: MutableList<Fault>) {
        val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return
        val results = mutableListOf<TextLayoutResult>()
        get(results)
        val r = results.firstOrNull() ?: return
        val text = r.layoutInput.text.text
        if (text.isBlank()) return
        // One width measure for the whole checker: the node's box. A line past it is cut, and a node
        // narrower than its own word is squeezed.
        val width = n.size.width.toFloat()
        val parentW = n.parent?.size?.width?.toFloat() ?: rootWidth
        // The widest word of the text: the least width a single line of it can take.
        val longestWord = r.multiParagraph.minIntrinsicWidth
        val name = "\"${text.take(60)}\""

        // b) the box is narrower than its own longest word, and the parent could have given it more.
        if (parentW > width + 1f && longestWord > width + 1f) {
            out += Fault(screen, "b", "$name is drawn ${width.toInt()}px wide, its longest word needs " +
                "${longestWord.toInt()}px, and its parent is ${parentW.toInt()}px wide")
        }

        // a) a line ends inside a word, yet that word would fit on a full line of the parent. The
        // broken word itself is measured (its glyph advances), not the widest word of the text.
        var widest = 0f
        for ((start, end) in brokenWords(r, text)) widest = maxOf(widest, wordWidth(r, start, end))
        if (widest > 0f && widest <= parentW + 1f) {
            out += Fault(screen, "a", "$name breaks inside a word (${r.lineCount} lines, ${width.toInt()}px) " +
                "although the broken word is ${widest.toInt()}px of a ${parentW.toInt()}px parent")
        }

        // d) the text does not all fit, has no ellipsis, and nothing opens the whole of it.
        val ellipsized = (0 until r.lineCount).any { r.isLineEllipsized(it) }
        val pastTheBox = (0 until r.lineCount).any { r.getLineRight(it) > width + 1f }
        // A visible line end excludes trailing spaces even when every glyph fits.
        val omitted = r.getLineEnd(r.lineCount - 1, true) < text.trimEnd().length
        if ((pastTheBox || omitted) && !ellipsized && !opensWhole(n)) {
            out += Fault(screen, "d", "$name is cut (box ${width.toInt()}px, last line ends at " +
                "${r.getLineEnd(r.lineCount - 1, true)} of ${text.length}) with no ellipsis and nothing to open it")
        }
    }

    /** The [start, end) range of every word the layout breaks across two lines. */
    private fun brokenWords(r: TextLayoutResult, text: String): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        for (line in 0 until r.lineCount - 1) {
            val end = r.getLineEnd(line, true)
            val next = r.getLineStart(line + 1)
            // A normal wrap leaves the space between the two lines, so the next line starts after it
            // (next > end). Only a break with no such gap is a word split across two lines.
            if (end in 1 until text.length && next == end &&
                !text[end - 1].isWhitespace() && !text[end].isWhitespace()
            ) {
                var start = end - 1
                while (start > 0 && !text[start - 1].isWhitespace()) start--
                var stop = next
                while (stop < text.length && !text[stop].isWhitespace()) stop++
                out += start to stop
            }
        }
        return out
    }

    /** The width the layout gave a word, summed from its glyph advances over however many lines. */
    private fun wordWidth(r: TextLayoutResult, start: Int, end: Int): Float {
        var width = 0f
        for (i in start until end) width += r.getBoundingBox(i).width
        return width
    }

    /** A tap target that is too short, off the window with no scroll parent, or over another tap target. */
    private fun targetFaults(
        n: SemanticsNode,
        screen: String,
        density: Float,
        rootWidth: Float,
        out: MutableList<Fault>,
    ) {
        // Material expands a small drawing to its touch target. A scroll viewport can clip that
        // target at either edge. The clipped fragment and the drawing can both be smaller
        // than the full touch area. Only judge height when visible. Zero height still fails.
        val touch = n.touchBoundsInRoot
        val name = nameOf(n)
        val height = when {
            n.size.height == 0 -> 0f
            touch.isEmpty || n.boundsInRoot.isEmpty -> null
            n.boundsInRoot.height < n.size.height && scrollParent(n) -> null
            else -> touch.height
        }
        if (height != null && height < 48f * density) {
            out += Fault(screen, "c", "$name is ${String.format(Locale.US, "%.1f", height / density)}dp high " +
                "(${height.toInt()}px), under 48dp")
        }
        if ((touch.left < -1f || touch.right > rootWidth + 1f) && !scrollParent(n) && !inClosedDrawer(n, rootWidth)) {
            out += Fault(screen, "c", "$name lies outside the window (${touch.left.toInt()}..${touch.right.toInt()} of " +
                "${rootWidth.toInt()}px) and no scroll parent reaches it")
        }
    }

    private fun overlapFaults(clicks: List<SemanticsNode>, screen: String, out: MutableList<Fault>) {
        // One ancestor set per node, and a sweep by top edge: a node sorted later whose top is below
        // this node's bottom cannot overlap it, so the inner loop stops there.
        val ancestors = HashMap<Int, HashSet<Int>>()
        fun ancestry(n: SemanticsNode): Set<Int> = ancestors.getOrPut(n.id) {
            val set = HashSet<Int>()
            var at = n.parent
            while (at != null) { set += at.id; at = at.parent }
            set
        }
        val sorted = clicks.sortedBy { it.boundsInRoot.top }
        for (i in sorted.indices) {
            val a = sorted[i]
            val ra = a.boundsInRoot
            val aa = ancestry(a)
            for (j in i + 1 until sorted.size) {
                val b = sorted[j]
                val rb = b.boundsInRoot
                if (rb.top > ra.bottom) break
                if (aa.contains(b.id) || ancestry(b).contains(a.id)) continue
                val w = minOf(ra.right, rb.right) - maxOf(ra.left, rb.left)
                val h = minOf(ra.bottom, rb.bottom) - maxOf(ra.top, rb.top)
                if (w > 1f && h > 1f) {
                    out += Fault(screen, "c", "${nameOf(a)} overlaps ${nameOf(b)} by ${w.toInt()}x${h.toInt()}px")
                }
            }
        }
    }

    // ModalNavigationDrawer keeps the closed sheet composed just outside the window.
    // Only the fully hidden drawer is exempt from the window edge check. Its open state
    // is measured separately, including the same buttons and search field.
    private fun inClosedDrawer(n: SemanticsNode, rootWidth: Float): Boolean {
        var at = n.parent
        while (at != null) {
            if (at.config.getOrNull(SemanticsProperties.TestTag) == "session-drawer") {
                val x = at.positionInRoot.x
                return x + at.size.width <= 0f || x >= rootWidth
            }
            at = at.parent
        }
        return false
    }

    /** An ancestor with a scroll action, which can bring an off-window target into view. */
    private fun scrollParent(n: SemanticsNode): Boolean {
        var at = n.parent
        while (at != null) {
            if (at.config.getOrNull(SemanticsActions.ScrollBy) != null) return true
            at = at.parent
        }
        return false
    }

    /**
     * Whether something up the tree opens the whole text. A click is not enough: nearly every card
     * and drawer row is clickable, so only a click whose own label says it opens the whole of the
     * text (a card's Show raw or Show terminal) counts. A box that scrolls sideways also reaches the
     * whole of a long line, which is how the app shows a one-line command or path: it is cut on
     * purpose and there is a way to read all of it.
     */
    private fun opensWhole(n: SemanticsNode): Boolean {
        var at: SemanticsNode? = n
        var up = 0
        while (at != null && up < 6) {
            if ((at.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f) return true
            val click = at.config.getOrNull(SemanticsActions.OnClick) != null ||
                at.config.getOrNull(SemanticsActions.OnLongClick) != null
            if (click && opensWholeLabel(at)) return true
            at = at.parent; up++
        }
        return false
    }

    private fun opensWholeLabel(n: SemanticsNode): Boolean {
        val label = (labelOf(n)).lowercase(Locale.US)
        return OPEN_WHOLE.any { it in label }
    }

    /** The labels the app's own controls use to open the whole of a cut text. */
    private val OPEN_WHOLE = listOf(
        "show raw",
        "show terminal",
        "show the whole command",
        "show the whole reason",
        "show it",
        "show all",
        "read more",
    )

    /** The node's content description and text, for a fault message. */
    private fun labelOf(n: SemanticsNode): String {
        val described = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        val written = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        return (described + " " + written).trim()
    }

    private fun nameOf(n: SemanticsNode): String {
        val label = labelOf(n).ifBlank { n.config.getOrNull(SemanticsProperties.TestTag)?.takeIf { it.isNotBlank() } ?: "an unnamed control" }
        // The id keeps two controls with the same long label from reading alike.
        return "${label.take(50)} #${n.id}"
    }
}
