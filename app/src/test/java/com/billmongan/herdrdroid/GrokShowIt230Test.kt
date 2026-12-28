package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.GROK_SCREEN_CHECK
import com.billmongan.herdrdroid.herdr.GrokDashboard
import com.billmongan.herdrdroid.herdr.GrokStep
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.0: Grok's question in another of its sessions, reached through its dashboard. */
@RunWith(AndroidJUnit4::class)
class GrokShowIt230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    @get:Rule val tmp = TemporaryFolder()
    @Before fun fresh() = PromptMemo.clear()

    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd230-grok/$n.ansi")) { n }.readText()
    private val working = cap("working")
    private val question = cap("question")

    /** Grok's dashboard with row [at] selected: 0 "+ New Agent", 1 the Awaiting header, 2 the waiting session, 3 the Working header, 4 its session. A header has no mark. */
    private fun board(at: Int, inBox: Boolean = false): String {
        fun m(row: Int) = if (at == row) "▏" else " "
        val footer = when {
            inBox -> "Enter:create  │  Tab:list  │  Shift+Tab:mode"
            at == 0 -> "Enter:create  │  Tab:input  │  Esc:back"
            at == 1 || at == 3 -> "Enter:collapse  │  Tab:input"
            else -> "Enter:open  │  Tab:input  │  Ctrl+x:archive"
        }
        return """
            | ${m(0)}+ New Agent                                  Resume Session /resume
            |  ▾ Awaiting 1 ─────────────────────────────────────────────
            | ${m(2)} ◆ A review · grok                              3m
            | ${m(2)}   Pending: Find a file
            |  ▾ Working 1 ──────────────────────────────────────────────
            | ${m(4)} ⸬ Another job · grok                           12m
            | ${m(4)}   Thinking
            |  $footer
        """.trimMargin()
    }

    private fun press(screen: String) = (GrokDashboard.next(screen) as GrokStep.Press).press.key

    /** 2.3.2: a number too big to be a count threw. */
    @Test fun aCountTooBigToBeOneIsNotCounted() = assertEquals(1, GrokDashboard.sessions(board(0).replace("Awaiting 1 ", "Awaiting 99999999999 ")))

    @Test fun oneKeyForEachScreen() {
        assertEquals("""ctrl+\""", press(stripAnsi(working)))
        assertEquals("down", press(stripAnsi(cap("dashboard"))))
        assertEquals("down", press(board(0)))
        assertEquals("down", press(board(1)))
        assertEquals("enter", press(board(2)))
        assertEquals("tab", press(board(2, inBox = true)))
        assertEquals("up", press(board(4)))
        assertTrue(GrokDashboard.rising(board(3), true))
        assertFalse(GrokDashboard.rising(board(1), false))
        assertEquals(2, GrokDashboard.sessions(board(0)))
        assertEquals(GrokStep.Asking, GrokDashboard.next(stripAnsi(question)))
        assertTrue(GrokDashboard.next("$ ls\n") is GrokStep.Stop)
        assertTrue(GrokDashboard.next(board(0).replace("Awaiting", "Idle")) is GrokStep.Stop)
    }

    private fun on(frame: String, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("grok", frame)
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            f.readSelectedPane()
            f.sent.clear()
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.showIt() {
        vm.showGrokQuestion(checkNotNull(vm.cardTarget("p1")), settle = 1)
        drainWithTime { vm.grokWalking.isEmpty() }
    }

    @Test fun showItWalksToTheWaitingSessionAndBack() = on(working) {
        var at = 0
        afterKeys = { key ->
            when (key) {
                """ctrl+\""" -> board(0)
                "down" -> board(++at)
                "enter" -> question
                else -> working
            }
        }
        showIt()
        assertEquals(listOf("""ctrl+\""", "down", "down", "enter"), sent)
        assertEquals(listOf(true), vm.grokBack.values.toList())
        sent.clear()
        vm.grokOtherSession(checkNotNull(vm.cardTarget("p1")))
        drainWithTime { vm.grokWalking.isEmpty() }
        assertEquals(listOf("ctrl+]"), sent)
        assertTrue(vm.grokBack.isEmpty())
    }

    /** As the real Grok 1.0.116 did: the dashboard opens on the session that was on screen, below the waiting one. */
    @Test fun showItGoesUpPastTheHeaderThatHasNoMark() = on(working) {
        var at = 4
        var box = true
        afterKeys = { key ->
            when (key) {
                """ctrl+\""" -> board(at, box)
                "tab" -> { box = !box; board(at, box) }
                // A session takes the keys in its reply box when the selection comes from above, as Grok does.
                "down" -> board(++at)
                "up" -> board(if (at == 4) 3.also { at = 3 } else 2.also { at = 2 })
                "enter" -> question
                else -> working
            }
        }
        showIt()
        assertEquals(listOf("""ctrl+\""", "tab", "up", "up", "enter"), sent)
        assertNull(vm.error)
    }

    @Test fun anUnexpectedScreenStopsItWithoutAnotherKey() = on(working) {
        afterKeys = { "$ a shell\n" }
        showIt()
        assertEquals(listOf("""ctrl+\"""), sent)
        assertTrue(vm.error.orEmpty(), "Nothing was approved" in vm.error.orEmpty())
        assertTrue(vm.grokBack.isEmpty())
    }

    @Test fun aKeyThatChangesNothingIsNotRepeatedForEver() = on(working) {
        showIt()
        assertEquals(listOf("""ctrl+\""", """ctrl+\"""), sent)
        assertNotNull(vm.error)
    }

    /** 2.3.0 audit: a second Enter would land on the marked "Yes, proceed" of a session that was slow to open. */
    @Test fun aSlowGrokGetsOneEnterAndNothingElse() = on(board(2)) {
        afterKeys = { board(2) }
        showIt()
        assertEquals(listOf("enter"), sent)
        assertFalse(vm.error.orEmpty(), "Nothing was approved" in vm.error.orEmpty())
        assertTrue(vm.error.orEmpty(), "Look in Terminal" in vm.error.orEmpty())
    }

    @Test fun aQuestionUnderTextThatLooksLikeTheDashboardTakesNoKey() {
        assertEquals(GrokStep.Asking, GrokDashboard.next(board(2) + "\n" + stripAnsi(question)))
    }

    /** The check the computer runs before each key, against a stand-in herdr. */
    @Test fun theComputerTypesOnlyOnTheExpectedScreen() {
        val herdr = tmp.newFile("herdr")
        val shown = tmp.newFile("screen")
        val scroll = tmp.newFile("record")
        herdr.writeText("#!/bin/sh\nif [ \"\$2\" = get ]; then cat '${scroll.path}'; else cat '${shown.path}'; fi\n")
        herdr.setExecutable(true)
        fun run(screen: String, key: GrokStep.Press, offset: Int = 0): Int {
            shown.writeText(screen)
            scroll.writeText(JSONObject().put("result", JSONObject().put("pane",
                JSONObject().put("scroll", JSONObject().put("offset_from_bottom", offset)))).toString())
            val rules = JSONObject().put("need", JSONArray(key.press.need)).put("not", JSONArray(key.press.not)).toString()
            return ProcessBuilder("python3", "-I", "-c", GROK_SCREEN_CHECK, herdr.path, "p1", rules).inheritIO().start().waitFor()
        }
        val enter = GrokDashboard.next(board(2)) as GrokStep.Press
        assertEquals(0, run(board(2), enter))
        assertNotEquals(0, run(board(1), enter))
        assertNotEquals(0, run(board(0), enter))
        assertNotEquals(0, run(board(2) + "\n" + stripAnsi(question), enter))
        assertNotEquals(0, run(board(2), enter, offset = 4))
        val open = GrokDashboard.next(stripAnsi(working)) as GrokStep.Press
        assertEquals(0, run(stripAnsi(working), open))
        assertNotEquals(0, run(stripAnsi(question), open))
    }
}
