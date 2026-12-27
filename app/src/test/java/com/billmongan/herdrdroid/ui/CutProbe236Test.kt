package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Throwaway probe: which nodes the cut body puts in the tree, and where they sit. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class CutProbe236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val q = (1..60).joinToString("\n") { "question line $it" }

    @Composable
    private fun Card(parts: QuestionParts) {
        MaterialTheme { CardBody(parts, null) }
    }

    @Test
    fun printTheTree() {
        rule.setContent { Card(QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, q)))) }
        rule.waitForIdle()
        rule.onNodeWithTag("card-body").printToLog("CUTPROBE")
        rule.onNodeWithText("question line 1").printToLog("CUTPROBE")
        rule.onNodeWithText("question line 60").printToLog("CUTPROBE")
        rule.onNodeWithText("Show the whole question").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("question line 1").printToLog("CUTPROBE")
        rule.onNodeWithText("Show less").printToLog("CUTPROBE")
    }
}
