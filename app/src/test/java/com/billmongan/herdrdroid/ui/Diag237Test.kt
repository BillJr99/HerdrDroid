package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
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

    private fun dump(label: String, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HerdrTheme(dark = false) { Box(Modifier.width(320.dp).fillMaxHeight().testTag("phone")) { content() } }
            }
        }
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val lines = mutableListOf<String>()
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode, depth: Int) {
            val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (get != null) {
                val out = mutableListOf<TextLayoutResult>(); get(out)
                out.forEach { r ->
                    val text = r.layoutInput.text.text
                    if (text.isNotBlank()) {
                        val parentW = n.parent?.size?.width?.toFloat()
                        lines += "  d=$depth w=${n.size.width} parentW=$parentW lines=${r.lineCount} minIntr=${r.multiParagraph.minIntrinsicWidth} " +
                            "paraW=${r.size.width} text=\"${text.take(40)}\""
                        for (i in 0 until r.lineCount) {
                            lines += "    line $i start=${r.getLineStart(i)} end=${r.getLineEnd(i, true)} left=${r.getLineLeft(i)} right=${r.getLineRight(i)}"
                        }
                    }
                }
            }
            n.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        val faults = NarrowLargeFit237.check(root, label, rule.density.density)
        fail("DIAG $label\n${lines.joinToString("\n")}\nFAULTS:\n${faults.joinToString("\n")}")
    }

    @Composable
    private fun OldRow(summary: AgentUseSummary) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tokens today ${amountText(summary.today.toDouble(), LimitUnit.TOKENS)} · 7 days ${amountText(summary.week.toDouble(), LimitUnit.TOKENS)}",
                color = Palette.Muted, fontSize = 12.sp)
            Text(" · " + amountText(summary.dollars!!.total, LimitUnit.DOLLARS) + if (summary.dollars!!.estimated) " estimated" else "",
                color = Palette.Muted, fontSize = 12.sp)
        }
    }

    @Test fun oldRow() = dump("oldRow") {
        OldRow(AgentUseSummary(1_234_567_890, 9_876_543_210, dollars(12_345.67), counting = false, read = true))
    }

    @Test fun newRow() = dump("newRow") {
        AgentUseLine(AgentUseSummary(1_234_567_890, 9_876_543_210, dollars(12_345.67), counting = false, read = true))
    }

    @Test fun narrowText() = dump("narrowText") {
        Box(Modifier.width(30.dp)) { Text("overwhelmingly", color = Palette.Ink, fontSize = 12.sp) }
    }

    @Test fun longAndShortWords() = dump("longAndShortWords") {
        Box(Modifier.width(60.dp)) { Text("abc supercalifragilisticexpialidocious", color = Palette.Ink, fontSize = 12.sp) }
    }
}
