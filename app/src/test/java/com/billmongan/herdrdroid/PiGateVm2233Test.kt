package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: pi's permission prompt taller than its pane, answered from the chat. The pane and the log are simulated; the screens are captures. */
@RunWith(AndroidJUnit4::class)
class PiGateVm2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    @Before fun fresh() = PromptMemo.clear()

    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2233-tall/pi/$n")) { n }.readText()
    private val command = cap("confirm-1.command")
    private val screen = cap("confirm-1.txt")
    private val closed = "\n Going on.\n\n${"─".repeat(94)}\n\n${"─".repeat(94)}\n~/work/app (feature/meter)\n↑1k ↓1k 1.0%/1.0M (auto)\n"
    private fun input(c: String) = JSONObject().put("command", c).toString(1)

    /** The log on the computer: the open command, and what became of it. */
    private var logged = command
    private var state = "run"
    private var out: String? = null
    private var logId = "c1"
    private fun log() = JSONObject().put("ok", true).put("cur", JSONObject().put("off", 1)).put("reset", true).put("items", JSONArray().put(
        JSONObject().put("k", logId).put("t", "tool").put("id", logId).put("name", "bash").put("title", "bash").put("kind", "execute")
            .put("input", input(logged)).put("state", state).put("out", out))).toString()

    private fun on(read: Boolean = true, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("pi", screen)
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            f.logRead = { log() }
            f.vm.transcriptPane = "p1"
            f.items(if (read) listOf(ToolItem("c1", "c1", "bash", "bash", "execute", input(command), null, null, null, ToolState.RUNNING)) else emptyList())
            repeat(3) { f.readSelectedPane() }
            f.sent.clear()
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
    @Suppress("UNCHECKED_CAST")
    private fun SuccessiveCardAnswerTest.Fixture.items(log: List<Item>) {
        (AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(vm)
            as androidx.compose.runtime.MutableState<Any?>).value = log
    }
    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "pi"))
    private fun SuccessiveCardAnswerTest.Fixture.tap(p: Prompt, label: String): List<String> {
        val said = mutableListOf<String>()
        vm.answerChoice("p1", p, p.choices.single { it.label == label }, target = checkNotNull(vm.cardTarget("p1")), feedback = { said += it })
        drainWithTime { !vm.answerInFlight("p1") }
        return said
    }

    @Test fun yesGoesAsUpAndEnterAfterTheLogWasReadAgain() = on {
        val p = card()
        assertEquals(command, p.parts!!.command)
        afterKeys = { state = "ok"; out = "written"; closed }
        assertEquals(emptyList<String>(), tap(p, "Yes"))
        assertEquals(listOf("up enter"), sent)
    }

    @Test fun noGoesAsEscape() = on {
        afterKeys = { state = "err"; out = "Ask first."; closed }
        assertEquals(emptyList<String>(), tap(card(), "No"))
        assertEquals(listOf("esc"), sent)
    }

    /** The same rows on the screen, but the log now holds a command that ends in another way. */
    @Test fun anotherCommandWithTheSameStartIsNotApproved() = on {
        val p = card()
        logged = "$command\necho and more"; logId = "c2"
        tap(p, "Yes")
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aLogThatCannotBeReadAtTheTapSendsNothing() = on {
        val p = card()
        logRead = { """{"ok":false,"why":"no log"}""" }
        tap(p, "Yes")
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aScreenThatChangedAfterTheReadSendsNothing() = on {
        val p = card()
        beforeCheck = { frame = screen.replace("tray 24", "tray 25") }
        tap(p, "Yes")
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anAnswerThatPiTookTheOtherWayIsSaid() = on {
        val p = card()
        afterKeys = { state = "err"; out = "Ask first."; closed }
        assertTrue(tap(p, "Yes").any { "did not run" in it })
    }

    @Test fun aPromptThatStaysIsNotCalledAnswered() = on {
        val said = tap(card(), "Yes")
        assertEquals(listOf("up enter"), sent)
        assertTrue(said.toString(), said.isNotEmpty())
    }

    @Test fun withoutTheLogItCanOnlyBeDenied() = on(read = false) {
        val p = card()
        assertEquals(listOf("Deny (Esc)"), p.choices.map { it.label })
        afterKeys = { closed }
        tap(p, "Deny (Esc)")
        assertEquals(listOf("esc"), sent)
    }
}
