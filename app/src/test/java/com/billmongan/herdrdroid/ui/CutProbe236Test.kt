package com.billmongan.herdrdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Throwaway probe: does a clip hide text from semantics, and does a zero-alpha copy keep it? */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class CutProbe236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val q = (1..40).joinToString("\n") { "probe line $it" }

    @Composable
    private fun Clipped() {
        MaterialTheme {
            androidx.compose.foundation.layout.Column(Modifier.testTag("clip-box").heightIn(max = 120.dp).clipToBounds()) {
                androidx.compose.material3.Text(q, fontSize = 15.sp)
            }
        }
    }

    @Composable
    private fun ClippedWithHiddenCopy() {
        MaterialTheme {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().height(120.dp).drawWithContent {
                        clipRect(0f, 0f, size.width, size.height) { this@drawWithContent.drawContent() }
                    },
                ) {
                    androidx.compose.material3.Text(q, fontSize = 15.sp)
                }
                // The same words, laid out whole and invisible, so a screen reader reaches them.
                androidx.compose.material3.Text(q, fontSize = 15.sp, modifier = Modifier.alpha(0f).testTag("cut-copy"))
            }
        }
    }

    @Test
    fun aClipHidesTheTextFromSemantics() {
        rule.setContent { Clipped() }
        rule.waitForIdle()
        val n = rule.onAllNodesWithText("probe line 1", useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue("clipped node count $n", n == 0)
    }

    @Test
    fun aZeroAlphaCopyKeepsTheText() {
        rule.setContent { ClippedWithHiddenCopy() }
        rule.waitForIdle()
        rule.onNodeWithTag("cut-copy").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("probe line 40", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }
}
