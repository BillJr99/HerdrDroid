package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.voice.voiceCardKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.20, first review H2: an answer to Junie or Freehand moves the focus, reads the screen again, and presses Enter only
 * when the chosen row is focused. The pane here is SIMULATED; what Junie does with the keys was seen live on 26.12.2.
 */
@RunWith(AndroidJUnit4::class)
class DialogSend2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** Junie's permission dialog with the focus on row [on] (1 to 3 the options, 4 the reason row). */
    private fun junie(on: Int, command: String = "ls docs") = """
   ! Trying to run $command

   ────────────────────────────────────────────────────────

     Allow running this command?

   ${if (on == 1) "→" else " "} Allow once
   ${if (on == 2) "→" else " "} Always allow ("ls *")
   ${if (on == 3) "→" else " "} Deny
   ${if (on == 4) ">  " else "> "} Or reject with a reason
"""

    private fun freehand(on: Int, file: String = "note.txt") = """ › /undo
  Restore the files to how they were before “tidy up”:
    restore           $file

 Undo these changes?

 ${if (on == 1) "❯" else " "} No, keep them
 ${if (on == 2) "❯" else " "} Yes, restore these files

 ↑↓ move · enter select · esc cancel"""

    private fun SuccessiveCardAnswerTest.Fixture.tap(card: Prompt, index: Int, confirmed: Boolean = false) {
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        vm.answerChoice("p1", card, card.choices[index], target = target, confirmed = confirmed)
        drainWithTime { !vm.answerInFlight("p1") }
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt { readSelectedPane(); return displayed() }

    @Test fun enterGoesOnlyAfterTheChosenRowIsFocused() {
        fixture("junie", junie(4)) {
            afterKeys = { if (it == "up up up") junie(1) else "\n   ⠇ Thinking... esc to stop\n" }
            tap(card(), 0)
            assertEquals(listOf("up up up", "enter"), sent)
        }
        fixture("freehand", freehand(1)) {
            afterKeys = { if (it == "down") freehand(2) else "\n  Undone: 1 file restored.\n" }
            tap(card(), 1, confirmed = true)
            assertEquals(listOf("down", "enter"), sent)
        }
    }

    @Test fun aLostArrowPressesNoEnter() {
        fixture("junie", junie(4)) {
            afterKeys = { junie(2) }
            tap(card(), 0)
            assertEquals(listOf("up up up"), sent)
        }
        fixture("freehand", freehand(1)) {
            afterKeys = { freehand(1) }
            tap(card(), 1, confirmed = true)
            assertEquals(listOf("down"), sent)
        }
    }

    @Test fun anotherCommandAfterTheMovePressesNoEnter() {
        fixture("junie", junie(4)) {
            afterKeys = { junie(1, "git push --force origin main") }
            tap(card(), 0)
            assertEquals(listOf("up up up"), sent)
        }
        fixture("freehand", freehand(1)) {
            afterKeys = { freehand(2, "main.py") }
            tap(card(), 1, confirmed = true)
            assertEquals(listOf("down"), sent)
        }
    }

    @Test fun aCardForOneCommandSendsNothingToAnother() = fixture("junie", junie(1)) {
        val card = card()
        frame = junie(1, "git push --force origin main")
        tap(card, 0)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun denyIsEscWithNoMoving() = fixture("junie", junie(1)) {
        afterKeys = { "\n   ⠇ Thinking... esc to stop\n" }
        tap(card(), 2)
        assertEquals(listOf("esc"), sent)
    }

    @Test fun aTypedReasonGoesInOnlyOnItsOwnRow() {
        fixture("junie", junie(1)) {
            afterKeys = { if (it == "down down down") junie(4) else null }
            val card = card()
            vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, card.choices.last(), "use the docs folder") {}
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down", "text:use the docs folder", "enter"), sent)
        }
        fixture("junie", junie(1)) {
            afterKeys = { junie(3) }
            val card = card()
            vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, card.choices.last(), "use the docs folder") {}
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down"), sent)
        }
    }

    @Test fun anAlertAlsoMovesThenLooksThenPressesEnter() {
        for ((after, want) in listOf(junie(1) to listOf("up up up", "enter"), junie(2) to listOf("up up up"))) fixture("junie", junie(4)) {
            readSelectedPane()
            afterKeys = { if (it == "up up up") after else "\n   ⠇ Thinking... esc to stop\n" }
            alert(shown(), moves = true)
            assertEquals(want, sent)
        }
    }

    @Test fun voiceNeverMovesTheFocus() = fixture("junie", junie(4)) {
        val p = shown()
        assertNull(voiceCardKeys(p, p.choices[0]))
        assertEquals(listOf("esc"), voiceCardKeys(p, p.choices[2]))
    }

    /** The screen after an answer: Junie's row for what it did, then [rest]. */
    private fun replied(rest: String, command: String = "ls docs") = """
   > List the docs

     Ran $command

$rest

      >   Type your prompt...

     ~ proj   Brave off ctrl + b   Junie Lite
"""

    private val rejected = replied("""   ✓ TASK RESULT  in 0:14 · Dec 18 14:15
     ───────────

     The requested command could not be run because execution was
     rejected.""")

    /** The app sends the answer and does not guess afterwards what Junie's reply means: the reply stands in the chat. */
    @Test fun nothingIsReadIntoJuniesReply() = fixture("junie", junie(1)) {
        afterKeys = { rejected }
        tap(card(), 0)
        var told = false
        repeat(200) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(1); told = told || vm.notice.orEmpty().contains("did not count") }
        assertFalse(told)
        assertEquals(listOf("enter"), sent)
    }

    /** An answer that changes files waits for the second tap, and then goes as usual. */
    @Test fun restoringFilesNeedsASecondTap() = fixture("freehand", freehand(2)) {
        afterKeys = { "\n  Undone: 1 file restored.\n" }
        val card = card()
        vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget ?: vm.cardTarget("p1"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), sent)
        assertEquals("Yes, restore these files", vm.approveAllPending?.ask?.label)
        vm.cancelApproveAll()
        assertNull(vm.approveAllPending)
        tap(card, 1, confirmed = true)
        assertEquals(listOf("enter"), sent)
    }

    /** "Continue" here agrees to keep a sign-in in a plain file. */
    @Test fun voiceNeverAgreesToAPlainSignIn() = fixture("freehand", """ Keep the GitHub sign-in in a file?

 ❯ Continue  shows a GitHub device code next
   Cancel    nothing is saved

 ↑↓ move · enter select · esc cancel""") {
        val card = card()
        vm.answerChoice("p1", card, card.choices[0], voiceAllowed = { true }, target = vm.paneTextTarget ?: vm.cardTarget("p1"))
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(1) }
        assertEquals(emptyList<String>(), sent)
    }

    /** M1: the options left for the app are named in the alert, and a cut one ends with "…". */
    @Test fun anAlertCutsNoPathWithoutASign() = fixture("junie", junie(1)) {
        val app = vm.getApplication<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        com.billmongan.herdrdroid.notify.Notify.channels(app)
        val text = checkNotNull(javaClass.getResource("/screens/junie/captured-2.2.20/edit.ansi")).readText()
        val edit = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(text, true, "junie"))
        com.billmongan.herdrdroid.notify.Notify.needsYou(app, "fixture", "Fixture", "p1", "Junie", edit.question, edit.choices, "junie", prompt = edit)
        val shown = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications
            .single { it.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT)?.contains("Allow changes") == true }
        val body = shown.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT).toString()
        assertTrue(body, body.contains("Allow for session (\"/home/user/junie-ch…"))
        assertFalse(shown.actions.joinToString { it.title }, shown.actions.any { it.title.contains("session") })
    }

    private fun fixture(agent: String, screen: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, screen)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
