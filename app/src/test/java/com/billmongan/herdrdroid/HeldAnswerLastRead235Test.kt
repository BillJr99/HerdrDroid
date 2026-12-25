package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.TextQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.5: a tapped answer that waited behind a draft is read for once more right before it is written, on an agent whose
 * screen is checked there (OpenCode). That last read decides, not the one before it.
 */
@RunWith(AndroidJUnit4::class)
class HeldAnswerLastRead235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun screen(first: String, second: String, draft: String = "") = listOf("     The beds are dug.", "", "     Which one next?", "", "     1. $first", "     2. $second", "",
        "     Build · made-up model · 41s · 48.2 tok/s", "", "  ┃", "  ┃  $draft".trimEnd(), "  ┃", "  ┃  Build · made-up model", "  ╹" + "▀".repeat(90), "  [home]        ctrl+p commands").joinToString("\n")

    private fun waiting(test: SuccessiveCardAnswerTest.Fixture.(AppViewModel.BoundSend) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("opencode", screen("Review", "Publish", draft = "half typed"))
        try {
            f.reconnected()
            f.foreground(true)
            f.status(Status.IDLE)
            f.vm.holdReconnectForTest()
            val pane = checkNotNull(f.vm.pane("p1"))
            val q = checkNotNull(TextQuestion.onScreen(f.frame, "opencode"))
            assertEquals(listOf("Review", "Publish"), q.choices.map { it.label })
            val bound = AppViewModel.BoundSend(pane, "1. Review", atScreen = { screen, p -> answerNow(q, q.choices[0], "1. Review", false, p, screen, null).first })
            f.vm.sendMessage(pane, "1. Review", bound = bound)
            runCatching { f.drainWithTime { f.vm.pendingSends.any { it.waiting } } }.onFailure { throw AssertionError("PROBE pending=${f.vm.pendingSends.toList()} sent=${f.sent} notice=${f.vm.notice} error=${f.vm.error} status=${f.vm.shownStatus(checkNotNull(f.vm.pane("p1")))}", it) }
            f.test(bound)
        } finally { f.vm.clearForTest() }
    }

    @Test fun theLastReadBeforeTheWriteDecides() = waiting {
        // The next read has the list as it was, and the one after it has the other order.
        afterGuardedVisibleRead = { afterGuardedVisibleRead = { frame = screen("Publish", "Review") } }
        frame = screen("Review", "Publish")
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("text:2. Review", "enter"), sent)
        drainWithTime { vm.pendingSends.none { it.waiting } }
        assertEquals("the chat says what went", listOf("2. Review"), vm.pendingSends.map { it.text })
    }

    @Test fun anAnswerThatIsGoneAtTheLastReadGoesNowhere() = waiting { bound ->
        afterGuardedVisibleRead = { afterGuardedVisibleRead = { frame = screen("Delete", "Publish") } }
        frame = screen("Review", "Publish")
        drainWithTime { vm.pendingSends.none { it.waiting } }
        assertTrue(bound.state.over)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aLastReadThatFailsKeepsTheAnswerWaiting() = waiting {
        afterGuardedVisibleRead = { readFails = true }
        frame = screen("Review", "Publish")
        drainWithTime { sent.isNotEmpty() || vm.pendingSends.single().held == "its screen couldn't be read first" }
        assertEquals("nothing goes by the read before", emptyList<String>(), sent)
        frame = screen("Publish", "Review")
        readFails = false
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("text:2. Review", "enter"), sent)
    }
}
