package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2: an answer typed into a question's box and not sent is still there after the app is ended. */
@RunWith(AndroidJUnit4::class)
class KeptAnswer232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val seal = DraftSeal.seal
    private val open = DraftSeal.open
    private val ask = capture("question.txt")
    private val empty = capture("ordinary-after-cancel.txt")

    @Before fun plainSeal() { DraftSeal.seal = { it.reversedArray() }; DraftSeal.open = { it.reversedArray() } }
    @After fun restore() { DraftSeal.seal = seal; DraftSeal.open = open }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/$name")).readText().trimEnd()

    private fun run(frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The first run of the app: words typed for the question on screen, then the app ends. */
    private fun typeAndEnd() = run(ask) {
        readSelectedPane()
        vm.setChatAnswerDraft("fixture", "p1", AppViewModel.ChatAnswerDraft(vm.cardTarget("p1"), shown(), null, "my own words"))
        vm.saveDrafts(immediate = true)
        val kept = ApplicationProvider.getApplicationContext<Application>()
            .getSharedPreferences("composer-drafts", Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse("sealed", "my own words" in kept)
    }

    private fun SuccessiveCardAnswerTest.Fixture.restart() {
        vm.panesComplete = true
        readSelectedPane()
        vm.restoreKeptAnswer("fixture", "p1")
    }

    @Test fun itGoesBackToTheSameQuestionAndIsNotSent() {
        typeAndEnd()
        run(ask) {
            restart()
            assertEquals("my own words", vm.chatAnswerDraft("fixture", "p1")?.text)
            assertEquals("", vm.composerDraft("p1"))
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun withTheQuestionGoneTheWordsAreInTheMessageBox() {
        typeAndEnd()
        run(empty) {
            status(Status.IDLE)
            restart()
            assertNull(vm.chatAnswerDraft("fixture", "p1"))
            assertEquals("status ${vm.pane("p1")?.status}, read ${vm.paneTextPane} ${vm.paneReadProblem} ${vm.paneText.length}, listed ${vm.panesComplete}, link ${vm.link}, notice ${vm.sendNoticeFor("p1")}",
                "my own words", vm.composerDraft("p1"))
            assertEquals("Your words are in the message box.", vm.sendNoticeFor("p1"))
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun anotherAgentInThePaneGetsNoAnswer() {
        typeAndEnd()
        run(ask) {
            terminal = "t2"
            status(Status.NEEDS_YOU)
            restart()
            assertNull(vm.chatAnswerDraft("fixture", "p1"))
            assertEquals("my own words", vm.composerDraft("p1"))
        }
    }
}
