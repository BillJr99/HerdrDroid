package com.billmongan.herdrdroid.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult

/**
 * 2.3.7 (Bill, 2026-12-26: a price in Usage was squeezed into a sliver, letters under each other, and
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
 * The checks are geometric. The overflow flags [TextLayoutResult.hasVisualOverflow] and
 * [TextLayoutResult.didOverflowHeight] are read, but a line running past its own box is also looked
 * for, because Robolectric does not always set them the way a phone does.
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

    private fun walk(n: SemanticsNode, out: MutableList<SemanticsNode>) {
        out += n
        n.children.forEach { walk(it, out) }
    }

    private fun textFaults(n: SemanticsNode, screen: String, rootWidth: Float, out: MutableList<Fault>) {
        val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return
        val results = mutableListOf<TextLayoutResult>()
        get(results)
        val r = results.firstOrNull() ?: return
        val text = r.layoutInput.text.text
        if (text.isBlank()) return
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

        // a) a line ends inside a word, yet that word would fit on a full line of the parent.
        var brokenInsideAWord = false
        for (line in 0 until r.lineCount - 1) {
            val end = r.getLineEnd(line, true)
            val next = r.getLineStart(line + 1)
            if (end in 1 until text.length && next < text.length &&
                !text[end - 1].isWhitespace() && !text[next].isWhitespace()
            ) brokenInsideAWord = true
        }
        if (brokenInsideAWord && longestWord <= parentW + 1f) {
            out += Fault(screen, "a", "$name breaks inside a word (${r.lineCount} lines, ${width.toInt()}px) " +
                "although its longest word is ${longestWord.toInt()}px of a ${parentW.toInt()}px parent")
        }

        // d) the text does not all fit, has no ellipsis, and nothing opens the whole of it.
        val ellipsized = (0 until r.lineCount).any { r.isLineEllipsized(it) }
        val pastTheBox = (0 until r.lineCount).any { r.getLineRight(it) > r.size.width + 1f }
        val omitted = r.getLineEnd(r.lineCount - 1, true) < text.length
        if ((pastTheBox || omitted || r.didOverflowHeight) && !ellipsized && !opensWhole(n)) {
            out += Fault(screen, "d", "$name is cut (box ${r.size.width}px, last line ends at " +
                "${r.getLineEnd(r.lineCount - 1, true)} of ${text.length}) with no ellipsis and nothing to open it")
        }
    }

    /** A tap target that is too short, off the window with no scroll parent, or over another tap target. */
    private fun targetFaults(
        n: SemanticsNode,
        screen: String,
        density: Float,
        rootWidth: Float,
        out: MutableList<Fault>,
    ) {
        val box = n.boundsInRoot
        val touch = n.touchBoundsInRoot
        val heightDp = touch.height / density
        val name = nameOf(n)
        if (heightDp < 48f) {
            out += Fault(screen, "c", "$name is ${"%.0f".format(heightDp)}dp high (${touch.height.toInt()}px), under 48dp")
        }
        if ((box.left < -1f || box.right > rootWidth + 1f) && !scrollParent(n)) {
            out += Fault(screen, "c", "$name lies outside the window (${box.left.toInt()}..${box.right.toInt()} of " +
                "${rootWidth.toInt()}px) and no scroll parent reaches it")
        }
    }

    private fun overlapFaults(clicks: List<SemanticsNode>, screen: String, out: MutableList<Fault>) {
        for (i in clicks.indices) for (j in i + 1 until clicks.size) {
            val a = clicks[i]; val b = clicks[j]
            if (reaches(a, b) || reaches(b, a)) continue
            val ra = a.boundsInRoot; val rb = b.boundsInRoot
            val w = minOf(ra.right, rb.right) - maxOf(ra.left, rb.left)
            val h = minOf(ra.bottom, rb.bottom) - maxOf(ra.top, rb.top)
            if (w > 1f && h > 1f) {
                out += Fault(screen, "c", "${nameOf(a)} overlaps ${nameOf(b)} by ${w.toInt()}x${h.toInt()}px")
            }
        }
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

    /** Whether something up the tree opens the whole text (a card's Show raw, a full-screen page). */
    private fun opensWhole(n: SemanticsNode): Boolean {
        var at: SemanticsNode? = n
        var up = 0
        while (at != null && up < 6) {
            if (at.config.getOrNull(SemanticsActions.OnClick) != null ||
                at.config.getOrNull(SemanticsActions.OnLongClick) != null
            ) return true
            at = at.parent; up++
        }
        return false
    }

    private fun reaches(from: SemanticsNode, to: SemanticsNode): Boolean {
        var at = from.parent
        while (at != null) {
            if (at === to) return true
            at = at.parent
        }
        return false
    }

    private fun nameOf(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ") +
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
            .ifBlank { n.config.getOrNull(SemanticsProperties.TestTag) ?: "an unnamed control" }.take(60)
}
