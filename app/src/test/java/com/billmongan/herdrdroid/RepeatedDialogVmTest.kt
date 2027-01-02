package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class RepeatedDialogVmTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(name: String) = checkNotNull(
        javaClass.getResource("/screens/claude/captured-2214-robust/album-$name.ansi")
    ).readText()

    private fun fixture(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", capture("question"))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.question() = run {
        frame = capture("question")
        readSelectedPane()
        readSelectedPane()
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
        vm.fileCardDialog("p1", card.question, System.currentTimeMillis())
        card
    }

    @Test fun sameDialogAfterReceiptAndWithdrawalAcceptsANewTap() = fixture {
        val key = cardLineKey("fixture", "p1")
        val feed = vm.waiting.cardLine
        val first = question()
        val old = checkNotNull(feed.line(key).shown())
        afterSend = capture("receipt")
        var delivered = 0
        vm.answerChoice("p1", first, first.choices.first(), target = vm.paneTextTarget, onDelivered = { delivered++ })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(1, delivered)
        assertNull(vm.cardParse("p1", vm.paneText))
        vm.fileCardDialog("p1", null, System.currentTimeMillis())
        feed.line(key).item(old.identity)?.let { feed.retire(key, it, true) }
        val second = question()
        val fresh = checkNotNull(feed.line(key).shown())
        assertTrue(vm.confirmCardTap("fixture", "p1", fresh.identity, fresh.generation))
        vm.answerChoice("p1", second, second.choices.first(), target = vm.paneTextTarget, onDelivered = { delivered++ })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(vm.notice, 2, delivered)
        assertFalse(vm.confirmCardTap("fixture", "p1", old.identity, old.generation))
    }

    @Test fun aReceiptStillNeedsALiveComposerBeforeWithdrawal() = fixture {
        val key = cardLineKey("fixture", "p1")
        val feed = vm.waiting.cardLine
        val card = question()
        val drawn = checkNotNull(feed.line(key).shown())
        var released = 0
        feed.dialogSent(key, drawn.identity) { released++ }
        vm.recordPaneRead(capture("receipt"), "p1")
        vm.paneReadProblem = "Read timed out"
        assertFalse(vm.fileCardDialog("p1", null, 1))
        vm.paneReadProblem = null
        for (partial in listOf("", "Preparing a reply", capture("question").lines().take(4).joinToString("\n"))) {
            vm.recordPaneRead(partial, "p1")
            assertFalse(vm.fileCardDialog("p1", null, 2))
        }
        vm.recordPaneRead(capture("question"), "p1")
        vm.fileCardDialog("p1", card.question, System.currentTimeMillis())
        assertEquals(0, released)
        assertEquals(drawn, feed.line(key).shown())

        vm.recordPaneRead(capture("receipt"), "p1")
        assertTrue(vm.fileCardDialog("p1", null, 3))
        assertEquals(1, released)
        assertNull(feed.line(key).shown())
    }

    @Test fun aGapWithoutAReceiptDoesNotSendAgain() = fixture {
        val first = question()
        failAfterSend = true
        answer(first)
        vm.fileCardDialog("p1", null, System.currentTimeMillis())
        failAfterSend = false
        answer(question())
        assertEquals(listOf("enter"), sent)
    }
}
