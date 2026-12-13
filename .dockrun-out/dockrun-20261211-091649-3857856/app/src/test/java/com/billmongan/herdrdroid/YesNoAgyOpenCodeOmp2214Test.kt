package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** The Chat card's explicit allow-once and reject actions, from screen through write and readback. */
@RunWith(AndroidJUnit4::class)
class YesNoAgyOpenCodeOmp2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun antigravityYesAllowsOnlyThisFileRead() = checkAction(
        agent = "agy",
        approval = agyApproval,
        statusBefore = Status.NEEDS_YOU,
        choiceLabel = "Yes, allow access",
        expectedKeys = "1",
        after = agyResult("● Explored 1 file (readme-probe.txt) (ctrl+o to expand)"),
        receipt = "Explored 1 file (readme-probe.txt)",
    )

    @Test fun antigravityNoDeniesTheFileRead() = checkAction(
        agent = "agy",
        approval = agyApproval,
        statusBefore = Status.NEEDS_YOU,
        choiceLabel = "No, deny access",
        expectedKeys = "3",
        after = agyResult("File access\n  ⎿  User declined the tool call"),
        receipt = "User declined the tool call",
    )

    @Test fun openCodeYesMovesOffStandingPermissionAndAllowsOnce() = checkAction(
        agent = "opencode",
        approval = openCodeApproval("Always allow"),
        statusBefore = Status.WORKING,
        choiceLabel = "Allow once",
        expectedKeys = "left enter",
        after = screen("opencode/derived-2.2.11/after-enter-running-command.txt"),
        receipt = "Running command",
        statusAfter = Status.WORKING,
    )

    @Test fun openCodeNoRejectsEvenWithAllowOnceHighlighted() = checkAction(
        agent = "opencode",
        approval = openCodeApproval("Allow once"),
        statusBefore = Status.WORKING,
        choiceLabel = "Reject",
        expectedKeys = "esc",
        after = screen("opencode/derived-2.2.11/after-answer-session-composer.txt")
            .replace("The sample request is ready. Run the two steps below.", "Permission rejected."),
        receipt = "Permission rejected.",
    )

    @Test fun ohMyPiYesApprovesOnlyTheSelectedToolCall() = checkAction(
        agent = "omp",
        approval = ompApproval,
        statusBefore = Status.WORKING,
        choiceLabel = "Approve",
        expectedKeys = "enter",
        after = ompResult("Created lab-omp-marker.txt (0 bytes)."),
        receipt = "Created lab-omp-marker.txt (0 bytes).",
    )

    @Test fun ohMyPiNoSkipsTheSessionGrantAndDeniesTheToolCall() = checkAction(
        agent = "omp",
        approval = ompApproval,
        statusBefore = Status.WORKING,
        choiceLabel = "Deny",
        expectedKeys = "down down enter",
        after = ompResult("Tool call denied. The marker was not created."),
        receipt = "Tool call denied.",
    )

    private fun checkAction(
        agent: String,
        approval: String,
        statusBefore: Status,
        choiceLabel: String,
        expectedKeys: String,
        after: String,
        receipt: String,
        statusAfter: Status = Status.IDLE,
    ) {
        val fixture = SuccessiveCardAnswerTest.Fixture(agent, approval)
        try {
            with(fixture) {
                status(statusBefore)
                repeat(3) { readSelectedPane() }
                val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), agent))
                assertFalse(card.terminalReview)
                val target = checkNotNull(vm.paneTextTarget)
                val choice = card.choices.single { it.label == choiceLabel }
                val readsBeforeTap = guardedVisibleReads
                afterKeys = { keys ->
                    assertEquals(expectedKeys, keys)
                    status(statusAfter)
                    after
                }
                var delivered = 0
                vm.answerChoice("p1", card, choice, target = target, onDelivered = { delivered++ })
                drainWithTime { !vm.answerInFlight("p1") }

                assertEquals(listOf(expectedKeys), sent)
                assertEquals(1, delivered)
                assertTrue("read the live approval before writing", guardedVisibleReads > readsBeforeTap)
                assertTrue("Chat read back the outcome: ${vm.paneText}", vm.paneText.contains(receipt))
                assertNull(vm.cardParse("p1", vm.paneText))

                vm.answerChoice("p1", card, choice, target = target, onDelivered = { delivered++ })
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals("a tap on the old card cannot repeat the input", listOf(expectedKeys), sent)
                assertEquals(1, delivered)
            }
        } finally {
            fixture.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val agyApproval = screen("agy/captured-2.2.13-live/file-access.txt")
    private val ompApproval = screen("omp/live-2026-11-28-approval/lab-bash-approval.ansi")

    private fun openCodeApproval(selected: String): String {
        val capture = screen("opencode/live-2026-11-21/permission-shell-2.3.2.txt")
        // The stored capture is plain. OpenCode shows focus by background color.
        return listOf("Allow once", "Always allow", "Reject").fold(capture) { text, label ->
            val background = if (label == selected) 44 else 49
            text.replace("   $label", "   \u001B[${background}m$label\u001B[0m")
        }
    }

    // Simulated outcomes where a matching post-action capture is unavailable. Keep the native
    // composer and use the Antigravity activity layout from captured-2.2.12-ci/cmd-approval-134.txt.
    private fun agyResult(activity: String) =
        "$activity\n\n" + screen("agy/captured-2214-cross-harness/ordinary.ansi")
            .lines().takeLast(5).joinToString("\n")

    private fun ompResult(activity: String) =
        "$activity\n\n" + screen("omp/live-2026-11-28-approval/lab-bash-approval.recent.txt")
            .lines().takeLast(2).joinToString("\n").replace("⠧ 3s >", " π >")

    private fun screen(path: String): String =
        checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()
            .replace("\r", "").trimEnd()
}
