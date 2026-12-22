package com.billmongan.herdrdroid.ui

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.32 ("Agent list shows questions as red"): an answer that was not sent, or may not have been, put a red "!" over an
 * agent that still asks its question. While the agent asks, its card and drawer row are orange like the question card;
 * red is for a failure with no question left to answer. The pictures land in build/reports/tests/question-yellow.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuestionYellow2232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "fixture-q", name = "Lab", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private var status by mutableStateOf(Status.NEEDS_YOU)
    private var dark by mutableStateOf(false)
    private fun pane() = Pane("p1", "t1", "w1", "claude", status, "", "/fixture/sample", tabLabel = "claude", sessionId = "s1", terminalId = "t1")
    private fun dropped(gone: Boolean) = HeldAnswer(server.id, pane(), Prompt("Continue?", emptyList()), AnswerAct.Key("esc"), "Esc")
        .apply { phase = AnswerPhase.DROPPED; mayHaveGone = gone }

    /** Which of the two colours the drawn [name] has. */
    private fun colours(name: String): Set<String> {
        rule.waitForIdle()
        val path = "build/reports/tests/question-yellow/$name-${status.name}${if (dark) "-dark" else ""}.png"
        rule.onNodeWithTag("phone").captureRoboImage(path, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        val b = checkNotNull(BitmapFactory.decodeFile(path)) { path }
        val pixels = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        // The mark is a disc 30 pixels wide, so its colour is there many times over.
        return mapOf("red" to Palette.Red, "orange" to Palette.Orange).filterValues { c -> pixels.count { it == c.toArgb() } > 50 }.keys
    }

    private fun check(name: String, onStatus: () -> Unit = {}, content: @Composable () -> Unit) {
        rule.setContent { HerdrTheme(dark = dark) { Box(Modifier.width(360.dp).height(800.dp).testTag("phone")) { content() } } }
        for (d in listOf(false, true)) {
            rule.runOnIdle { dark = d; status = Status.NEEDS_YOU; onStatus() }
            assertEquals("$name asks, dark $d", setOf("orange"), colours(name))
            rule.runOnIdle { status = Status.WORKING; onStatus() }
            assertEquals("$name no longer asks, dark $d", setOf("red"), colours(name))
        }
    }

    @Test fun aCardWhoseQuestionIsStillOpenIsNeverRed() = check("card") { PaneCard(pane(), "", null, null, checking = false, answer = dropped(false)) {} }

    @Test fun norWhenTheAnswerMayHaveGone() = check("card-unsure") { PaneCard(pane(), "", null, null, checking = false, answer = dropped(true)) {} }

    @Test fun aDrawerRowWhoseQuestionIsStillOpenIsNeverRed() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            fun state(name: String, value: Any?) {
                @Suppress("UNCHECKED_CAST")
                (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
            }
            state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED)
            vm.heldAnswers[server.id to "p1"] = dropped(false)
            check("drawer", { state("panes", listOf(pane())) }) { SessionDrawer(vm) }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
