package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Choice tap through the guarded pane write and receipt read. The fake performs no command or live pane write. */
@RunWith(AndroidJUnit4::class)
class YesNoClaudeCodexGrok2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    // The probe denied Claude's and Grok's requests. Their success receipts below are simulated.
    @Test fun claudeYesConfirmsOnceAndReadsTheRunReceipt() = answerAndRead(
        "claude", "/captures/approval-receipts-2214/claude-approval.ansi", "Yes", "enter",
        """
        ● Bash(sudo -n true)
          ⎿  Done

        ● The access check completed.
        ────────────────────────────────────────────────
        ❯
        ────────────────────────────────────────────────
          ⏸ manual mode on
        """.trimIndent(),
        "The access check completed.",
    )

    @Test fun claudeNoRejectsOnceAndReadsTheNativeDenial() = answerAndRead(
        "claude", "/captures/approval-receipts-2214/claude-approval.ansi", "No", "down enter",
        screen("/captures/approval-receipts-2214/claude-denied.ansi"), "Did not run 1 call",
    )

    // Codex's 2.2.14 probe auto-reviewed tool requests, so use a genuine stored manual approval
    // and simulated post-approval receipts for both outcomes.
    @Test fun codexYesSendsTheProceedShortcutOnceAndReadsTheRunReceipt() = answerAndRead(
        "codex", "/screens/codex/captured-2026-11-13/run-command.txt", "Yes, proceed (y)", "y",
        """
        • Ran tool-pane-send.py --list | head -2
          └ The setup check completed.

        › Ask Codex to do anything

          GPT-6.2-Sol medium · ~/fixture
        """.trimIndent(),
        "Ran tool-pane-send.py --list | head -2",
    )

    @Test fun codexNoSendsEscapeOnceAndReadsTheCancellationReceipt() = answerAndRead(
        "codex", "/screens/codex/captured-2026-11-13/run-command.txt",
        "No, and tell Codex what to do differently (esc)", "esc",
        """
        ■ Conversation interrupted - use /feedback if something went wrong

        › Ask Codex to do anything

          GPT-6.2-Sol medium · ~/fixture
        """.trimIndent(),
        "Conversation interrupted",
    )

    @Test fun grokYesConfirmsTheFocusedOneTimeGrantAndReadsTheRunReceipt() = answerAndRead(
        "grok", "/screens/grok/captured-2214-cross-harness/approval.ansi", "Yes, proceed", "enter",
        """
             ◆ POST to example.com and show first 100 bytes
             The command exited successfully.
             Worked for 1.6s
          ╭──────────────────────────────────────────────────────────────╮
          │ ❯                                                            │
          ╰────────────────────────── Grok 4.7 (high) · auto-review ─╯
          Shift+Tab:mode  │  Ctrl+.:shortcuts
        """.trimIndent(),
        "The command exited successfully.",
    )

    @Test fun grokNoRejectsTheSparseNumberedRowAndReadsTheNativeDenial() = answerAndRead(
        "grok", "/screens/grok/captured-2214-cross-harness/approval.ansi",
        "No, reject (type to add feedback)", "down enter",
        screen("/captures/approval-receipts-2214/grok-denied.ansi"), "Turn cancelled because a permission was denied",
    )

    private fun answerAndRead(agent: String, approval: String, label: String, keys: String, receipt: String, marker: String) {
        val fixture = SuccessiveCardAnswerTest.Fixture(agent, screen(approval))
        try {
            with(fixture) {
                readSelectedPane()
                val card = displayed()
                val choice = card.choices.indexOfFirst { it.label == label }
                assertTrue("missing $label in ${card.choices.map { it.label }}", choice >= 0)
                val readCount = recentReads
                afterKeys = { received -> receipt.takeIf { received == keys } }
                answer(card, index = choice)
                assertEquals(listOf(keys), sent)
                assertEquals(0, cardChecksRefused)
                assertTrue("the receipt required a fresh read", recentReads > readCount)
                assertTrue("missing receipt marker $marker", stripAnsi(vm.paneText).contains(marker))
                assertNull(detectPrompt(vm.paneText, blocked = false, agent = agent))
            }
        } finally {
            fixture.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun screen(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText().trimEnd()
}
