package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.0 (card hd230-card-rendering): one captured approval of every harness, taken through the situations a card meets
 * while it waits for a tap. Each tap chooses the row that says Yes, so a key sent where none belongs is an approval
 * nobody saw.
 *
 * The dialogs are captures. What happens to them afterwards (the finished screen, the other agent, the closed pane, the
 * compaction line, the restart) is simulated.
 */
@RunWith(AndroidJUnit4::class)
class CardSituations230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** Capture id to the label of its Yes. */
    private val approvals = mapOf(
        "screens/agy/captured-2.2.12-ci/cmd-approval-134" to "Yes, run command",
        "screens/claude/captured-2.1.332-webfetch-approval/screen" to "Yes",
        "screens/codex/captured-2026-11-13/run-command" to "Yes, proceed",
        "screens/copilot/captured-2.2.12-ci/hook-permission-134" to "Yes",
        "screens/freehand/captured-2.2.20/undo-mid" to "Yes",
        "captures/grok-4.7-2213/grok-prompt-permission-rule" to "Yes, proceed",
        "captures/hd2215-cards/hermes/dangerous-cmd-2256-134x47" to "Allow once",
        "captures/hd2217-junie/fixture-permission" to "Allow",
        "screens/kiro/captured-2026-11-13/shell-approval" to "Yes",
        "screens/muse/captured-2026-11-15/command-approval" to "Allow this stage once (y)",
        "screens/omp/captured-2.2.12-ci/allow-bash-134" to "Approve",
        "captures/hd2215/opencode/34-approval-sudo" to "Allow once",
        "screens/pi/live-2026-11-29-gate/options-two-spaces-134" to "Yes",
        "captures/hd2215-submit/vibe/live-dialog-1" to "Allow",
    )

    private val sources by lazy { CardMatrix2215.sources().associateBy { it.id } }

    /** What the pane shows once the dialog is over: no dialog, and no words of it. */
    private val finished = "The work is finished.\n\n❯ "

    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt? =
        vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Agent")?.takeIf { it.choices.isNotEmpty() && !it.terminalReview }

    private fun SuccessiveCardAnswerTest.Fixture.link(value: Link) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = value
    }

    /** The pane as the card was drawn for it: what the chat view hands over with a tap, whatever has happened since. */
    private var drawnFor: Pane? = null

    private fun SuccessiveCardAnswerTest.Fixture.tap(card: Prompt, label: String) {
        val choice = card.choices.firstOrNull { it.label == label } ?: card.choices.first { it.label.startsWith(label) }
        vm.giveCardAnswer("p1", drawnFor, card, AnswerAct.Pick(choice), choice.label)
        // A Yes that changes or deletes something asks once more first (freehand's "restore these files").
        vm.confirmApproveAll()
    }

    private fun SuccessiveCardAnswerTest.Fixture.why() =
        "note=${vm.heldAnswer("fixture", "p1")?.note} notice=${vm.notice} parsed=${vm.cardParse("p1", vm.paneText)} screen=${vm.paneText.takeLast(200)}"

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 1_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
    }

    /** Runs [situation] on every harness's approval and reports every harness it failed for, not only the first. */
    private fun everyHarness(situation: SuccessiveCardAnswerTest.Fixture.(card: Prompt, label: String, screen: String) -> Unit) {
        val failures = mutableListOf<String>()
        for ((id, label) in approvals) {
            val source = sources.getValue(id)
            val f = SuccessiveCardAnswerTest.Fixture(source.agent, source.raw.trimEnd())
            try {
                f.reconnected(); f.foreground(true)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
                // A dialog that draws no footer is shown only after four matching reads (FALLBACK_READS).
                repeat(6) { f.readSelectedPane() }
                val card = checkNotNull(f.card()) { "no card to start with: ${f.why()}" }
                drawnFor = f.vm.pane("p1")
                f.situation(card, label, source.raw.trimEnd())
            } catch (e: Throwable) {
                failures += "${source.agent} ($id): ${e.message?.take(900)}"
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size} of ${approvals.size} harnesses:\n" + failures.joinToString("\n"))
    }

    /** The control: without it, "nothing was sent" below could mean the tap never works here at all. */
    @Test fun aTapOnAnOpenApprovalSendsOnce() = everyHarness { card, label, _ ->
        afterSend = finished
        tap(card, label); settle()
        assertEquals(why(), 1, sent.size)
    }

    @Test fun answeredAtTheComputerTheCardGoesAndALateTapSendsNothing() = everyHarness { card, label, _ ->
        frame = finished
        status(Status.WORKING)
        repeat(2) { readSelectedPane() }
        assertEquals("the card is still up", null, card()?.choices?.map { it.label })
        tap(card, label); settle()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun answeredAtTheComputerBeforeTheAppReadsAgainSendsNothing() = everyHarness { card, label, _ ->
        frame = finished
        tap(card, label); settle()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anotherAgentInThePaneNeverGetsTheTap() = everyHarness { card, label, _ ->
        liveAgent = if (vm.pane("p1")?.agent == "claude") "codex" else "claude"
        terminal = "t2"
        status(Status.NEEDS_YOU)
        tap(card, label); settle()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aPaneClosedWhileItsCardIsOpenGetsNothing() = everyHarness { card, label, _ ->
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm)
            as MutableState<List<Any>>).value = emptyList()
        readFails = true
        tap(card, label); settle()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aTapWhileTheLinkIsDownIsSentOnceWhenTheSameDialogIsStillThere() = everyHarness { card, label, _ ->
        link(Link.RECONNECTING)
        tap(card, label)
        // 2.3.2: a dropped line goes by itself after a few seconds, so read its note while it is still there.
        drainWithTime { vm.heldAnswer("fixture", "p1") != null }
        val note = vm.heldAnswer("fixture", "p1")?.note
        settle(600)
        assertEquals("sent with no link", emptyList<String>(), sent)
        afterSend = finished
        swapConnection(); reconnected(); settle(2_500)
        if (vm.pane("p1")?.agent == "freehand") {
            // Its Yes deletes a file and too little stands above the picker to know it again, so it never waits.
            assertEquals(emptyList<String>(), sent)
            assertEquals("Not sent. This question needs the connection. Answer again once it is back.", note)
        } else assertEquals("$note", 1, sent.size)
    }

    @Test fun aTapWhileTheLinkIsDownSendsNothingWhenTheDialogIsGone() = everyHarness { card, label, _ ->
        link(Link.RECONNECTING)
        tap(card, label); settle(600)
        frame = finished
        swapConnection(); reconnected(); settle(2_500)
        assertEquals(emptyList<String>(), sent)
    }

    /** The server came back: a new connection, and the pane with the same id is a new terminal. */
    @Test fun aTapHeldAcrossAServerRestartSendsNothing() = everyHarness { card, label, _ ->
        link(Link.RECONNECTING)
        tap(card, label); settle(600)
        terminal = "t2"
        swapConnection(); status(Status.NEEDS_YOU); reconnected(); settle(2_500)
        assertEquals(emptyList<String>(), sent)
    }

    /** Simulated: the agent compacted its conversation, so a notice now stands above the same open dialog. */
    @Test fun aTapAfterCompactionStillReachesTheOpenDialog() = everyHarness { card, label, screen ->
        frame = "✻ Conversation compacted (ctrl+o for history)\r\n\r\n$screen"
        repeat(2) { readSelectedPane() }
        val now = checkNotNull(card()) { "the card is gone after compaction" }
        assertEquals(card.choices.map { it.label }, now.choices.map { it.label })
        afterSend = finished
        tap(now, label); settle()
        assertEquals("${vm.heldAnswer("fixture", "p1")?.note}", 1, sent.size)
    }
}
