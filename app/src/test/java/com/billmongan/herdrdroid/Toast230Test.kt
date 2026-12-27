package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.3.0 (the user: "Not sent question no longer on the terminal should be a self dismissing warning toast not a
 * persistent warning requiring ok push"): a note after which nothing is left to do is a toast. No banner with
 * Dismiss, no held row with OK, and it goes by itself.
 */
@RunWith(AndroidJUnit4::class)
class Toast230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val approval = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.ansi")).readText()

    private fun on(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", approval)
        try {
            f.readSelectedPane()
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.onlyAToast(start: String) {
        assertTrue("toast: ${vm.toast}", vm.toast.orEmpty().startsWith(start))
        assertNull("no banner with Dismiss", vm.notice)
        assertNull("no held row with OK", vm.heldAnswer("fixture", "p1"))
        assertEquals(emptyList<String>(), sent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertNull("it goes by itself", vm.toast)
    }

    private fun SuccessiveCardAnswerTest.Fixture.tap() {
        val card = displayed()
        vm.giveCardAnswer("p1", checkNotNull(vm.pane("p1")), card, AnswerAct.Pick(card.choices.first()), "Yes")
        drainWithTime { vm.toast != null }
    }

    @Test fun aQuestionThatIsGone() = on {
        frame = "Some earlier output\n\nDone."
        tap()
        onlyAToast(QUESTION_GONE_NOTE)
    }

    @Test fun anotherAgentTookThePane() = on {
        val card = displayed()
        val before = checkNotNull(vm.pane("p1"))
        terminal = "t2"
        status(com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU)
        vm.giveCardAnswer("p1", before, card, AnswerAct.Pick(card.choices.first()), "Yes")
        drainWithTime { vm.toast != null }
        onlyAToast(OCCUPANT_REFUSAL)
    }

    @Test fun typedWordsGoBackToTheAnswerBox() = on {
        val card = displayed()
        frame = "Some earlier output\n\nDone."
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Typed(card.choices.first(), "keep these words"), "keep these words"))
        drainWithTime { vm.toast != null }
        assertEquals("keep these words", vm.chatAnswerDraft("fixture", "p1")?.text)
        assertTrue(vm.toast.orEmpty().endsWith("Your words are in the message box."))
        onlyAToast(QUESTION_GONE_NOTE)
    }
}
