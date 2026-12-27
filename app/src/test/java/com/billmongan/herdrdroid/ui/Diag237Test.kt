package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.KindDollars
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.UseDollars
import com.billmongan.herdrdroid.herdr.amountText
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Diag237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun dollars(total: Double) =
        UseDollars(total, KindDollars(0.0, 0.0, 0.0, 0.0), estimated = true, known = true, missing = false, unpriced = emptyList())

    private fun broken(r: TextLayoutResult, text: String): List<Pair<String, Float>> {
        val out = mutableListOf<Pair<String, Float>>()
        for (line in 0 until r.lineCount - 1) {
            val end = r.getLineEnd(line, true)
            val next = r.getLineStart(line + 1)
            if (end in 1 until text.length && next < text.length &&
                !text[end - 1].isWhitespace() && !text[next].isWhitespace()
            ) {
                var start = end - 1
                while (start > 0 && !text[start - 1].isWhitespace()) start--
                var stop = next
                while (stop < text.length && !text[stop].isWhitespace()) stop++
                var w = 0f
                for (i in start until stop) w += r.getBoundingBox(i).width
                out += text.substring(start, stop) to w
            }
        }
        return out
    }

    private fun dump(label: String, fontScale: Float, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                HerdrTheme(dark = false) { Box(Modifier.width(320.dp).fillMaxHeight().testTag("phone")) { content() } }
            }
        }
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val parts = mutableListOf<String>()
        fun walk(n: SemanticsNode) {
            val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (get != null) {
                val out = mutableListOf<TextLayoutResult>()
                get(out)
                out.forEach { r ->
                    val text = r.layoutInput.text.text
                    if (text.isNotBlank()) {
                        val parentW = n.parent?.size?.width
                        val br = broken(r, text).joinToString(";") { p -> p.first + ":" + p.second.toInt().toString() }
                        parts.add("\"" + text.take(18) + "\" n=" + n.size.width + " p=" + parentW +
                            " lc=" + r.lineCount + " mi=" + r.multiParagraph.minIntrinsicWidth.toInt() +
                            " pw=" + r.size.width + " br=" + br)
                    }
                }
            }
            if (n.config.getOrNull(SemanticsActions.OnClick) != null) {
                val b = n.boundsInRoot
                val t = n.touchBoundsInRoot
                val d = n.config.getOrNull(SemanticsProperties.ContentDescription)
                parts.add("CLICK desc=" + d + " id=" + n.id + " box=" + b.left.toInt() + ".." + b.right.toInt() +
                    " x" + b.top.toInt() + ".." + b.bottom.toInt() + " touch=" + t.left.toInt() + ".." + t.right.toInt() +
                    " x" + t.top.toInt() + ".." + t.bottom.toInt())
            }
            n.children.forEach { walk(it) }
        }
        walk(root)
        val faults = NarrowLargeFit237.check(root, label, rule.density.density)
        val fl = faults.joinToString(";") { f -> f.rule + ":" + f.detail.take(70) }
        fail("DIAG " + label + " || FAULTS " + fl + " || " + parts.joinToString(" || "))
    }

    @Composable
    private fun OldRow(summary: AgentUseSummary) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tokens today " + amountText(summary.today.toDouble(), LimitUnit.TOKENS) +
                    " · 7 days " + amountText(summary.week.toDouble(), LimitUnit.TOKENS),
                color = Palette.Muted, fontSize = 12.sp,
            )
            Text(
                " · " + amountText(summary.dollars!!.total, LimitUnit.DOLLARS) +
                    if (summary.dollars!!.estimated) " estimated" else "",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
    }

    private fun summary(count: Long) =
        AgentUseSummary(count, 9_876_543_210, dollars(12_345.67), counting = false, read = true)

    @Test fun oldRow2() = dump("oldRow2", 2f) { OldRow(summary(1_234_567_890)) }

    @Test fun oldRow13() = dump("oldRow13", 1.3f) { OldRow(summary(1_234_567_890)) }

    @Test fun probeEdge() = dump("probeEdge", 1f) {
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            Box(
                Modifier.align(Alignment.CenterEnd).width(10.dp).height(48.dp)
                    .clickable { }.semantics { contentDescription = "edge" },
            ) {}
        }
    }

    @Test fun probeShort() = dump("probeShort", 1f) {
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            Box(
                Modifier.align(Alignment.CenterEnd).width(60.dp).height(20.dp)
                    .clickable { }.semantics { contentDescription = "short" },
            ) {}
        }
    }

    @Test fun probeH2() = dump("probeH2", 1f) {
        Box(Modifier.width(180.dp)) {
            Text("B".repeat(70) + " " + "m".repeat(45), color = Palette.Ink, fontSize = 12.sp)
        }
    }

    @Test fun probeH2ii() = dump("probeH2ii", 1f) {
        Box(Modifier.width(180.dp)) {
            Text("a".repeat(25) + " " + "b".repeat(25), color = Palette.Ink, fontSize = 12.sp)
        }
    }

    @Test fun probeH2iii() = dump("probeH2iii", 1f) {
        Box(Modifier.width(300.dp)) {
            Text("a".repeat(23) + " " + "b".repeat(23), color = Palette.Ink, fontSize = 12.sp)
        }
    }

    @Test fun probeH2iv() = dump("probeH2iv", 1f) {
        Box(Modifier.width(150.dp)) {
            Text("a".repeat(20) + " " + "b".repeat(20), color = Palette.Ink, fontSize = 12.sp)
        }
    }

    @Test fun probeH3Plain() = dump("probeH3Plain", 1f) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.clickable { }.semantics { contentDescription = "card" }) {
                Text(
                    "A very long line of text that cannot fit on one line and is clipped without any ellipsis at all",
                    color = Palette.Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Clip,
                )
            }
        }
    }

    @Test fun probeH3Open() = dump("probeH3Open", 1f) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.clickable { }.semantics { contentDescription = "Show raw" }) {
                Text(
                    "A very long line of text that cannot fit on one line and is clipped without any ellipsis at all",
                    color = Palette.Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Clip,
                )
            }
        }
    }

    @Test fun probeL1() = dump("probeL1", 1f) {
        Box(Modifier.fillMaxWidth()) {
            repeat(2) {
                Box(
                    Modifier.height(20.dp).clickable { }
                        .semantics { contentDescription = "the same rather long label for two different controls" },
                ) {}
            }
        }
    }

    @Test fun probeL1three() = dump("probeL1three", 1f) {
        val label = "the same rather long label for three different controls"
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            repeat(3) {
                Box(
                    Modifier.align(Alignment.TopStart).width(100.dp).height(60.dp)
                        .clickable { }.semantics { contentDescription = label },
                ) {}
            }
        }
    }
}
