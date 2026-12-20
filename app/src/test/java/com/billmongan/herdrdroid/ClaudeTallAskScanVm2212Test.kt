package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.ScanArrow
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TallAskScanSource
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.claudeAskFooterStart
import com.billmongan.herdrdroid.herdr.claudeAskTab
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class ClaudeTallAskScanVm2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun corpus(path: String): String =
        checkNotNull(javaClass.getResource("/claudecorpus/$path")) { path }.readText()

    internal class SlidingDialog(fullAnsi: String, initialClippedAnsi: String, initialFocus: Int) {
        private val fullLines = fullAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }
        private val fullPlain = fullLines.map { stripAnsi(it).trimEnd() }
        private val footerStart = claudeAskFooterStart(fullPlain)
        private val footer = fullLines.subList(footerStart, fullLines.size)
        private val tabIdx = (footerStart - 1 downTo 0).first { claudeAskTab(fullPlain[it]) }
        private val body = fullLines.subList(tabIdx, footerStart).dropLastWhile { stripAnsi(it).isBlank() }
        private val cap = claudeAskFooterStart(initialClippedAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }.map { stripAnsi(it).trimEnd() }) - 1
        private val optIndices = body.indices.mapNotNull { idx ->
            val p = stripAnsi(body[idx]).trimEnd()
            Regex("""^\s*[❯›]?\s*(\d{1,2})\.\s+\S.*$""").matchEntire(p)?.let { it.groupValues[1] to idx }
                ?: Regex("""^\s*[❯›]?\s*(Next|Submit)\s*$""").matchEntire(p)?.let { CLAUDE_CHECKBOX_ACTION to idx }
        }
        var focusPos: Int = optIndices.indexOfFirst { it.first == initialFocus.toString() }.coerceAtLeast(0)
        private var viewTop: Int = (body.size - cap).coerceAtLeast(0)

        fun render(): String {
            val sliceEnd = minOf(body.size, viewTop + cap)
            val focusedRow = optIndices[focusPos].second
            val visible = (viewTop until sliceEnd).map { i ->
                val raw = body[i]
                if (optIndices.any { it.second == i }) {
                    val cleared = Regex("""^((?:\u001B\[[0-9;]*m)*)[❯›](?=(?:\u001B\[[0-9;]*m)*\s)""").replaceFirst(raw, "$1 ")
                    if (i == focusedRow) {
                        val prefix = Regex("""^((?:\u001B\[[0-9;]*m)*)""").find(cleared)?.value.orEmpty()
                        val rest = cleared.substring(prefix.length)
                        if (rest.startsWith(" ")) "$prefix❯${rest.substring(1)}" else "$prefix❯ $rest"
                    } else cleared
                } else raw
            }
            val up = viewTop
            val down = body.size - sliceEnd
            val ind = when {
                up > 0 && down > 0 -> listOf(" ↑ $up more lines · ↓ $down more lines")
                up > 0 -> listOf(" ↑ $up more lines")
                down > 0 -> listOf(" ↓ $down more lines")
                else -> emptyList()
            }
            return (visible + ind + footer).joinToString("\n")
        }

        fun sendKey(key: String) {
            when (key) {
                "up" -> if (focusPos > 0) focusPos--
                "down" -> if (focusPos < optIndices.lastIndex) focusPos++
                else -> return
            }
            val rowIdx = optIndices[focusPos].second
            if (focusPos == 0) viewTop = 0
            else if (rowIdx < viewTop) viewTop = if (rowIdx <= 2) 0 else rowIdx
            else if (rowIdx >= viewTop + cap) viewTop = (rowIdx - cap + 1).coerceAtLeast(0)
        }
    }

    @Test fun readPaneScansMultiSelect60x21OnceCachesResultAndAnswersThroughCardGuard() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        // Open foreground idle pane auto-scans once (when history cannot complete it), restores focus, and caches.
        val scanRec = checkNotNull(vm.lastTallAskScan("p1"))
        assertEquals(TallAskScanSource.ARROW_SCAN, scanRec.source)
        assertTrue(scanRec.restoredVerified)
        assertEquals("recovered", scanRec.outcome)
        assertTrue("scan only used up/down arrows: ${scanRec.steps}", scanRec.steps.all { it == "up" || it == "down" })
        assertEquals(5, dialog.focusPos)

        val scanCountAfterAuto = sent.size
        assertTrue(scanCountAfterAuto > 0)
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertEquals(scanCountAfterAuto, sent.size)

        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertTrue(card.multi)
        assertEquals("Which extra details should a card carry?", card.question)
        assertEquals(5, card.choices.size)
        assertEquals("5", card.selected)
        assertTrue(card.choices[0].description!!.contains("Agent. This option is described at length"))

        sent.clear()
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerChoice("p1", card, card.choices[1], target = target)
        settle()
        assertEquals(listOf("up up up up space"), sent)
    }

    @Test fun backgroundedPaneRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }

        vm.onBackground()
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue("backgrounded readPane must send zero arrows: $sent", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("backgrounded manual scan must send zero arrows: $sent", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))

        vm.onForeground()
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue(sent.isNotEmpty())
        assertEquals("recovered", vm.lastTallAskScan("p1")?.outcome)
    }

    @Test fun workingPaneRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }
        setPaneStatus(Status.WORKING, "working")

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue("working pane readPane must send zero arrows: $sent", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("working pane manual scan must send zero arrows: $sent", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
    }

    @Test fun manualRetryButtonRetriesAfterFailedAutoScan() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        var allowMove = false
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> if (allowMove) dialog.sendKey(key) }

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertEquals("no-scroll", vm.lastTallAskScan("p1")?.outcome)
        val countAfterFailure = sent.size
        assertEquals(1, countAfterFailure)

        // Repeat auto reads must not loop after a failed scan.
        runBlocking { vm.readPane("p1") }
        assertEquals(countAfterFailure, sent.size)

        // Explicit retry via the Read the whole question button retries and recovers.
        allowMove = true
        assertTrue(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertEquals("recovered", vm.lastTallAskScan("p1")?.outcome)
        assertEquals(QUESTION_RESCAN_OK, vm.questionRescanNote("fixture-g8", "p1"))
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
    }

    @Test fun nonClaudeRescanReReadsPaneAndHistoryWithoutSendingKeysAndReportsResult() = fixture {
        val clipped = """
            Choose an option.

              1. Option 1  First choice.
            › 2. Option 2  Second choice.
              3. Option 3  Third choice.

            tab to add notes | enter to submit answer
            ←/→ to navigate questions | esc to interrupt
        """.trimIndent()
        val fullCodex = "Question 1/2 (2 unanswered)\n$clipped"
        var recentText = clipped
        var liveText = fullCodex
        recentScreen = { recentText }
        dynamicScreen = { liveText }
        setPaneState(agentName = "codex", status = Status.NEEDS_YOU, wireStatus = "blocked")

        // 1) Chat view: rescan re-reads live + history, rebuilds the full Codex card, sends 0 keys, reports ok.
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("non-Claude rescan must send zero keys: $sent", sent.isEmpty())
        assertEquals(QUESTION_RESCAN_OK, vm.questionRescanNote("fixture-g8", "p1"))
        val rebuilt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Codex", vm.paneText))
        assertEquals("Choose an option.", rebuilt.question)
        assertEquals(3, rebuilt.choices.size)

        // 2) Unreadable screen on rescan reports failure without sending keys.
        recentText = "Idle"
        liveText = "Idle"
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue(sent.isEmpty())
        assertEquals(QUESTION_RESCAN_FAILED, vm.questionRescanNote("fixture-g8", "p1"))

        // 3) Questions view: non-Claude rescan refreshes the entry and sets its short note.
        recentText = fullCodex
        liveText = fullCodex
        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue(sent.isEmpty())
        val entry = vm.questionsFeed.entries.single()
        assertEquals(QUESTION_RESCAN_OK, entry.note)
    }

    @Test fun styledScanRebuildKeepsNearEdgeLabelConsistentAcrossChatQuestionsAndGuard() = fixture {
        val label1 = "Configure profile behavior without extra prompts."
        val fullLines = listOf(
            "←  \u001B[48;5;153m ☐ Ask \u001B[49m  ✔ Submit  →",
            "",
            "Pick an option:",
            "",
            "❯ 1. $label1",
            "     \u001B[90mLazy.\u001B[39m",
            "  2. Second option",
            "     \u001B[90mMore details line one\u001B[39m",
            "     \u001B[90mMore details line two\u001B[39m",
            "  3. Third option",
            "  4. Type something.",
            "─".repeat(58),
            "  5. Chat about this",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        )
        val topFrame = (fullLines.take(9) + listOf(" ↓ 4 more lines", fullLines.last())).joinToString("\n")
        val bottomLines = fullLines.drop(6).dropLast(1).map { line ->
            if (line.startsWith("  4. ")) "❯ 4. Type something." else line
        }
        val bottomFrame = (bottomLines + listOf(" ↑ 6 more lines", fullLines.last())).joinToString("\n")
        var atTop = false
        dynamicScreen = { if (atTop) topFrame else bottomFrame }
        onKeySent = { key -> atTop = (key == "up") }

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse("paneText must stay plain without ANSI escapes", vm.paneText.contains('\u001B'))
        val chatCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(chatCard.terminalReview)
        assertTrue(chatCard.recoveredClaudeAsk)
        assertEquals(label1, chatCard.choices[0].label)
        assertEquals("Lazy.", chatCard.choices[0].description)

        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        val qPrompt = checkNotNull(entry.prompt)
        assertEquals(label1, qPrompt.choices[0].label)
        assertEquals("Lazy.", qPrompt.choices[0].description)

        sent.clear()
        answer(entry, choiceIndex = 1)
        assertEquals(listOf("up up enter"), sent)
    }

    @Test fun codexNoneOfTheAboveSendsTabBeforeTypedTextAndVerifiesFocusFirst() = fixture {
        val codexScreen = """
            Question 1/1 (1 unanswered)
            Which color should the lab use?

            › 1. Red (Recommended)  A warm color for the lab.
              2. Blue               A cool color for the lab.
              3. None of the above  Optionally, add details in notes
                                    (tab)

            tab to add notes | enter to submit answer
            esc to interrupt
        """.trimIndent()
        var currentFocus = 1
        var notesOpen = false
        fun renderCodex(): String {
            if (notesOpen) {
                return codexScreen
                    .replace("› 1.", "  1.")
                    .replace("tab to add notes | enter to submit answer", "› Add notes\n\ntab or esc to clear notes | enter to submit answer")
            }
            return codexScreen
                .replace("› 1.", if (currentFocus == 1) "› 1." else "  1.")
                .replace("  2.", if (currentFocus == 2) "› 2." else "  2.")
                .replace("  3.", if (currentFocus == 3) "› 3." else "  3.")
        }
        dynamicScreen = { renderCodex() }
        onKeySent = { key ->
            when (key) {
                "down" -> if (currentFocus < 3) currentFocus++
                "up" -> if (currentFocus > 1) currentFocus--
                "tab" -> if (currentFocus == 3) notesOpen = true
            }
        }
        setPaneState("codex", Status.NEEDS_YOU, "blocked")
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Codex", vm.paneText))
        val noneChoice = card.choices.single { it.label == "None of the above" }
        assertTrue(com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(noneChoice.label))

        sent.clear()
        val target = checkNotNull(vm.cardTarget("p1"))
        var delivered = false
        vm.answerTyped(target, card, noneChoice, "Purple") { delivered = true }
        settle()
        assertTrue(delivered)
        assertTrue(notesOpen)
        assertEquals(listOf("down down", "tab", "TEXT:Purple", "enter"), sent)
    }

    @Test fun questionsViewScansSingleSelectRestoresExactFrameAndRefusesIfOccupantChanges() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }

        // 2.2.13: the Read the whole question button is gone, so the Questions list runs the guarded scan itself.
        runBlocking { vm.questionsFeed.refreshNow() }
        val countAfterScan = sent.size
        assertTrue("the Questions list scans a clipped Ask by itself: $sent", countAfterScan > 0)
        assertTrue("scan used only up/down arrows: $sent", sent.all { it.split(' ').all { k -> k == "up" || k == "down" } })
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals("a recovered question is not scanned again", countAfterScan, sent.size)

        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val prompt = checkNotNull(entry.prompt)
        assertFalse(prompt.terminalReview)
        assertTrue(prompt.recoveredClaudeAsk)
        assertNotNull(entry.target)
        assertEquals("How should cards show long questions?", prompt.question)
        assertEquals("5", prompt.selected)
        assertEquals(4, dialog.focusPos)

        sent.clear()
        answer(entry, choiceIndex = 2)
        assertEquals(listOf("up up enter"), sent)

        // Occupant change during explicit scan aborts and falls back to review-only
        vm.questionsFeed.hide()
        vm.questionsFeed.show()
        sent.clear()
        val stuckDialog = SlidingDialog(corpus("q3-longdesc/t2-60.visible.ansi"), corpus("q3-longdesc/t2-60x21.visible.ansi"), initialFocus = 4)
        dynamicScreen = { stuckDialog.render() }
        onKeySent = { _ -> sessionId = "other-session" }
        runBlocking { vm.questionsFeed.refreshNow() }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        runBlocking { vm.questionsFeed.refreshNow() }
        val changedEntry = vm.questionsFeed.entries.singleOrNull()
        assertTrue("occupant change mid-scan must not expose an answerable target", changedEntry == null || changedEntry.target == null || changedEntry.prompt?.terminalReview == true)
    }

    @Test fun leavingQuestionsAfterTheFirstArrowStillRestoresTheOriginalFocus() = fixture {
        // codex REREVIEW2213TQ 853c1e9d BLOCK 1: back out (or open the terminal) after the first Up, same live Ask.
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        var left = false
        onKeySent = { key ->
            dialog.sendKey(key)
            if (!left) {
                left = true
                vm.questionsHidden()
                vm.screen = Screen.Agent("p1")
            }
        }
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("the scan started and the user left mid-scan", left)
        assertTrue("only up/down arrows: $sent", sent.all { it.split(' ').all { k -> k == "up" || k == "down" } })
        assertEquals("the original focus is restored after leaving Questions", 4, dialog.focusPos)
    }

    @Test fun terminalFramesFromAroundTheScanNeverCarryAnEnterToADifferentChoice() = fixture {
        // codex REREVIEW2213TQ 05454395 BLOCK 1: open the terminal after the first arrow and try Enter from the transient frame.
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readTerminalPane("p1") }
        val before = vm.terminalFrame("p1")
        assertNotNull("a frame read before the scan exists", before)
        vm.screen = Screen.Questions
        var transient: Any? = "unset"
        var midScan = false
        onKeySent = { key ->
            dialog.sendKey(key)
            if (!midScan) {
                midScan = true
                runBlocking { vm.readTerminalPane("p1") }
                transient = vm.terminalFrame("p1")
            }
        }
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("the scan started", midScan)
        assertNull("a frame read while the scan holds the lease is never published", transient)
        assertEquals("the original focus is restored", 4, dialog.focusPos)
        val enterBefore = sent.size
        vm.screen = Screen.Agent("p1")
        // 2.2.14 (the user: keys failed with "wait for a verified read" after a scan): a key pressed on a frame from
        // before the scan is no longer refused. It is never sent on that frame either: the terminal is read
        // again, and the key goes on the fresh frame only because it shows the same dialog with the same row
        // highlighted (the scan restored it). Exactly one Enter.
        vm.sendTerminalKeys("p1", before, "enter")
        drainUntil { sent.drop(enterBefore).any { it.contains("enter") } || vm.error != null }
        assertNull(vm.error)
        assertEquals("one Enter, on the restored row", 1, sent.drop(enterBefore).count { it.contains("enter") })
        assertEquals(4, dialog.focusPos)
        assertNotNull("a fresh read after the scan is published: ${vm.terminalReadProblem}", vm.terminalFrame("p1"))
    }

    @Test fun aKeyPressedDuringTheScanWaitsForItAndGoesOnceAfterIt() = fixture {
        // 2.2.14: Terminal keys during a tall-Ask scan used to fail at once; now they wait for the scan to end.
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readTerminalPane("p1") }
        val before = checkNotNull(vm.terminalFrame("p1"))
        vm.screen = Screen.Questions
        var pressed = false
        var focusAtEnter = -1
        onKeySent = { key ->
            if (key == "enter") focusAtEnter = dialog.focusPos else dialog.sendKey(key)
            if (!pressed) { pressed = true; vm.sendTerminalKeys("p1", before, "enter") }
        }
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("pressed mid-scan", pressed)
        assertNull("not refused while the scan ran", vm.error)
        assertTrue("no Enter during the scan: $sent", sent.none { it.contains("enter") })
        // the user is on the pane's Terminal view, where the KeyPad is.
        vm.screen = Screen.Agent("p1")
        drainUntil { sent.any { it.contains("enter") } || vm.error != null }
        assertNull(vm.error)
        assertEquals("one Enter", 1, sent.count { it.contains("enter") })
        assertTrue("the Enter is the last write, after every arrow: $sent", sent.last().contains("enter"))
        assertEquals("on the row the scan restored", 4, focusAtEnter)
    }

    @Test fun aKeyFromBeforeTheScanIsRefusedWhenTheDialogMovedMeanwhile() = fixture {
        // codex REREVIEW2213TQ BLOCK 1 still holds after 2.2.14: a key never lands on another highlighted row.
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readTerminalPane("p1") }
        val before = checkNotNull(vm.terminalFrame("p1"))
        onKeySent = { key -> dialog.sendKey(key) }
        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(4, dialog.focusPos)
        // Someone at the computer moves the highlight after the scan.
        dialog.sendKey("up")
        val enterBefore = sent.size
        vm.screen = Screen.Agent("p1")
        vm.sendTerminalKeys("p1", before, "enter")
        drainUntil { vm.sendNoticeFor("p1") != null || sent.drop(enterBefore).isNotEmpty() }
        assertTrue("nothing sent: ${sent.drop(enterBefore)}", sent.drop(enterBefore).isEmpty())
        assertEquals("Couldn't send terminal input: wait for a verified read and try again.", vm.sendNoticeFor("p1"))
    }

    @Test fun questionsListWithADraftInTheMessageBoxSendsZeroArrowsAndKeepsTheReview() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }
        vm.setComposerDraft("p1", "half a message")
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("a draft blocks the automatic scan: $sent", sent.isEmpty())
        assertTrue(checkNotNull(vm.questionsFeed.entries.single().prompt).topOffScreen)
    }

    @Test fun questionsListFailedAutomaticScanIsNotRepeated() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { }   // the dialog never moves: the scan finds no scroll
        runBlocking { vm.questionsFeed.refreshNow() }
        val after = sent.size
        assertTrue(after > 0)
        runBlocking { vm.questionsFeed.refreshNow(); vm.questionsFeed.refreshNow() }
        assertEquals("a failed scan is not repeated for the same occupant", after, sent.size)
        assertTrue(checkNotNull(vm.questionsFeed.entries.single().prompt).topOffScreen)
    }

    @Test fun presentAppDraftRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        vm.setComposerDraft("p1", "unfinished message")
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("app draft must refuse scan with zero sends", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
        assertEquals(QUESTION_RESCAN_FAILED, vm.questionRescanNote("fixture-g8", "p1"))

        vm.setComposerDraft("p1", "")
        vm.noteVoiceComposerDraft("fixture-g8", "p1", true)
        runBlocking { vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("voice composer draft must refuse scan with zero sends", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
    }

    @Test fun presentScreenDraftOrCompetingDialogRefusesAutoScanWithZeroSends() = fixture {
        val clipBase = corpus("q3-longdesc/t1-60x21.visible.txt")
        val withBoundedDraft = "────────────────────────\n❯ typed draft in box\n────────────────────────\n$clipBase"
        dynamicScreen = { withBoundedDraft }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("screen draft box must refuse scan with zero sends", sent.isEmpty())

        val withUnboxedDraft = "❯ typed draft\n$clipBase"
        dynamicScreen = { withUnboxedDraft }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("unboxed non-option draft row must refuse scan with zero sends", sent.isEmpty())

        val withCompetingDialog = "Do you want to proceed?\n$clipBase"
        dynamicScreen = { withCompetingDialog }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("competing dialog must refuse scan with zero sends", sent.isEmpty())
    }

    @Test fun missingRemoteGuardRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        assertNull(vm.tallAskCardGuard(null, dialog.render()))
        assertNull(vm.tallAskCardGuard("", dialog.render()))
        assertNull(vm.tallAskCardGuard("abcd", "bad\u0000screen"))

        // Remote pane_get omits scroll offset -> cardPaneGuarded returns null -> 0 sends
        omitScrollInPaneGet = true
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("missing remote scroll/guard must refuse scan with zero sends", sent.isEmpty())

        // Non-TUI / core backend without remote card guard must refuse scan with zero sends
        omitScrollInPaneGet = false
        setBackend(Backend.CORE)
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("core backend without remote guard must refuse scan with zero sends", sent.isEmpty())
    }

    @Test fun nearEdgeLabelMatchesAcrossChatQuestionsAndFreshAnswerGuarded() = fixture {
        val label1 = "Configure profile behavior without extra prompts."
        // Inject a spoofed U+2060 on tab 2 ("Notify"); live ANSI highlight is on tab 1 ("Choice").
        val rawScreen = listOf(
            "─".repeat(58),
            "←  \u001B[38;5;15m\u001B[48;5;153m ☐ Choice \u001B[39m\u001B[49m  \u2060☐ Notify  ☐ Submit  →",
            "",
            "Which mode should apply?",
            "",
            "\u001B[39m❯ 1. $label1\u001B[39m",
            "     \u001B[90mLazy.\u001B[39m",
            "  2. Keep existing settings",
            "     \u001B[90mStay put.\u001B[39m",
            "  3. Type something.",
            "  4. Chat about this",
            "",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        ).joinToString("\n")
        dynamicScreen = { rawScreen }

        // 1) Chat path uses styled sanitized text.
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val chatCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertEquals(label1, chatCard.choices[0].label)
        assertEquals("Lazy.", chatCard.choices[0].description)
        assertEquals("Choice", chatCard.shownParts().tabs.single { it.current }.title)

        // 2) Questions view path uses the same styled sanitized text (and strips spoofed U+2060).
        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val qPrompt = checkNotNull(entry.prompt)
        assertEquals(label1, qPrompt.choices[0].label)
        assertEquals("Lazy.", qPrompt.choices[0].description)
        assertEquals("Choice", qPrompt.shownParts().tabs.single { it.current }.title)

        // 3) Answer send (freshAnswerGuarded) matches the styled parse and sends instead of refusing "card updated".
        answer(entry, choiceIndex = 1)
        assertEquals(listOf("down enter"), sent)
    }

    @Test fun busyPaneDispatchLeaseRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")

        val release = paneDispatch().tryAcquire("fixture-g8" to "p1")
        assertNotNull(release)
        try {
            runBlocking { vm.readPane("p1"); vm.readPane("p1") }
            assertTrue("busy paneDispatch lease must refuse auto-scan with zero arrows: $sent", sent.isEmpty())
            val review = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
            assertTrue(review.terminalReview)
        } finally {
            release?.invoke()
        }

        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue(sent.isNotEmpty())
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(card.terminalReview)
    }

    @Test fun activeScanHoldsPaneDispatchLeaseExcludingConcurrentInput() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        var leaseBusyDuringScan = false
        onKeySent = { key ->
            if (paneDispatch().tryAcquire("fixture-g8" to "p1") == null) {
                leaseBusyDuringScan = true
            }
            dialog.sendKey(key)
        }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue(sent.isNotEmpty())
        assertTrue("paneDispatch must be held throughout arrow scan", leaseBusyDuringScan)
        val releasedAfter = paneDispatch().tryAcquire("fixture-g8" to "p1")
        assertNotNull("paneDispatch must be released once scan finishes", releasedAfter)
        releasedAfter?.invoke()
    }

    @Test fun draftStagedWhileCardPaneGuardedSuspendsAbortsScanWithZeroArrows() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")

        // Stage a draft while cardPaneGuarded suspends inside sendArrow before any key goes out.
        onPaneGet = {
            if (vm.isScanningTallAsk("fixture-g8", "p1")) {
                vm.setComposerDraft("p1", "draft during suspension")
            }
        }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertTrue("post-suspension draft check must abort before sending any arrow: $sent", sent.isEmpty())
    }

    @Test fun writePermitRefusesScanArrowWhenLocalStateChangesAtSendBoundary() {
        val mutations: List<Pair<String, Fixture.() -> Unit>> = listOf(
            "draft staged" to { vm.setComposerDraft("p1", "late draft") },
            "app backgrounded" to { vm.onBackground() },
            "pane closing" to { writeGate().beginClose(listOf("fixture-g8" to "p1")) },
            "focus changed" to { vm.screen = Screen.Home },
            "connection changed" to { connection = Any() },
        )
        for ((label, mutateAtSendBoundary) in mutations) {
            fixture {
                val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
                dynamicScreen = { dialog.render() }
                onKeySent = { key -> dialog.sendKey(key) }
                var admitCalls = 0
                onBeforeAdmit = {
                    admitCalls++
                    mutateAtSendBoundary()
                }
                vm.screen = Screen.Agent("p1")
                vm.openPane("p1")
                runBlocking { vm.readPane("p1"); vm.readPane("p1") }
                assertTrue("$label: expected at least one beforeAdmit callback", admitCalls > 0)
                assertTrue("$label: revoked WritePermit must send zero arrows: $sent", sent.isEmpty())
                val released = paneDispatch().tryAcquire("fixture-g8" to "p1")
                assertNotNull("$label: paneDispatch lease must be released after abort", released)
                released?.invoke()
            }
        }
    }

    @Test fun writePermitRefusesLaterAndFinalScanArrowsWhenStateChangesAtSendBoundary() {
        var totalArrows = 0
        fixture {
            val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
            dynamicScreen = { dialog.render() }
            onKeySent = { key -> dialog.sendKey(key) }
            vm.screen = Screen.Agent("p1")
            vm.openPane("p1")
            runBlocking { vm.readPane("p1"); vm.readPane("p1") }
            totalArrows = sent.size
            assertTrue("expected multi-step baseline scan, got $totalArrows arrows", totalArrows >= 3)
        }

        // Mid-scan revocation at the 2nd arrow's send boundary stops immediately with zero further keys.
        fixture {
            val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
            dynamicScreen = { dialog.render() }
            onKeySent = { key -> dialog.sendKey(key) }
            var admitCalls = 0
            onBeforeAdmit = {
                admitCalls++
                if (admitCalls == 2) vm.setComposerDraft("p1", "late draft mid-scan")
            }
            vm.screen = Screen.Agent("p1")
            vm.openPane("p1")
            runBlocking { vm.readPane("p1"); vm.readPane("p1") }
            assertEquals("mid-scan revocation must stop before 2nd arrow: $sent", 1, sent.size)
            assertEquals(false, vm.lastTallAskScan("p1")?.restoredVerified)
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
            assertTrue(card.terminalReview)
            val released = paneDispatch().tryAcquire("fixture-g8" to "p1")
            assertNotNull("paneDispatch must be released after mid-scan abort", released)
            released?.invoke()
        }

        // Revocation at the final restore arrow's send boundary refuses that arrow and leaves card review-only.
        fixture {
            val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
            dynamicScreen = { dialog.render() }
            onKeySent = { key -> dialog.sendKey(key) }
            var admitCalls = 0
            onBeforeAdmit = {
                admitCalls++
                if (admitCalls == totalArrows) vm.onBackground()
            }
            vm.screen = Screen.Agent("p1")
            vm.openPane("p1")
            runBlocking { vm.readPane("p1"); vm.readPane("p1") }
            assertEquals("final-arrow revocation must refuse the last arrow: $sent", totalArrows - 1, sent.size)
            assertEquals(false, vm.lastTallAskScan("p1")?.restoredVerified)
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
            assertTrue(card.terminalReview)
            val released = paneDispatch().tryAcquire("fixture-g8" to "p1")
            assertNotNull("paneDispatch must be released after final-arrow abort", released)
            released?.invoke()
        }
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    internal class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-g8", name = "FixtureG8", host = "127.0.0.1", port = 1, user = "fixg8", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var sessionId: String = "s1"
        var dynamicScreen: () -> String = { "Idle" }
        var recentScreen: (() -> String)? = null
        var onKeySent: ((String) -> Unit)? = null
        var onPaneGet: (() -> Unit)? = null
        var onBeforeAdmit: ((String) -> Unit)? = null
        /** 2.2.12 crash fix: a read this returns true for fails the way HerdrSsh.capped reports a timeout (exit -2). */
        var failImmediate: ((String, Long) -> Boolean)? = null
        val sent = mutableListOf<String>()
        var scrolled = 0
        var omitScrollInPaneGet = false
        var agent = "claude"
        var agentStatus = "blocked"

        fun setPaneStatus(status: Status, wireStatus: String) = setPaneState("claude", status, wireStatus)

        fun setPaneState(agentName: String, status: Status, wireStatus: String) {
            agent = agentName
            agentStatus = wireStatus
            state("panes", listOf(Pane("p1", "tab", "w1", agentName, status, "", "/fixture", tabLabel = agentName, scrollOffset = scrolled, terminalId = "t1", sessionId = sessionId)))
        }

        fun setBackend(backend: Backend) {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, backend, null, this))
        }

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = scrolled, terminalId = "t1", sessionId = sessionId)))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun answer(e: QuestionEntry, choiceIndex: Int) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            vm.answerChoice("p1", p, p.choices[choiceIndex], target = t, feedback = { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) })
            settle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun beforeAdmit(command: String, expectedConnection: Any?) {
            onBeforeAdmit?.invoke(command)
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (failImmediate?.invoke(command, timeoutSeconds) == true) return ExecResult(-2, "", "timed out after $timeoutSeconds s")
            val screenNow = dynamicScreen()
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                val occupantNow = cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !cardGuardScreenMatches(screenNow, m.groupValues[2], agent)) {
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
                }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> {
                    onPaneGet?.invoke()
                    ok("""{"result":{"pane":$pane}}""")
                }
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(recentScreen?.invoke() ?: dynamicScreen())
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(dynamicScreen())
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    val keys = command.substringAfter("'p1' ").replace("'", "").trim()
                    sent += keys
                    keys.split(' ').forEach { onKeySent?.invoke(it) }
                    ok("")
                }
                command.contains("'pane' 'send-text' 'p1' ") -> {
                    val typed = command.substringAfter("'pane' 'send-text' 'p1' ").substringBefore(" '")
                        .trim().trim('\'')
                    sent += "TEXT:$typed"
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() = if (omitScrollInPaneGet) {
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"$agentStatus","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"$agent","value":"$sessionId"}}"""
        } else {
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"$agentStatus","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"$agent","value":"$sessionId"},"scroll":{"offset_from_bottom":$scrolled}}"""
        }
        private fun ok(out: String) = ExecResult(0, out, "")
        fun paneDispatch(): com.billmongan.herdrdroid.herdr.PaneDispatch =
            field("paneDispatch").get(vm) as com.billmongan.herdrdroid.herdr.PaneDispatch
        fun writeGate(): com.billmongan.herdrdroid.herdr.WriteGate =
            field("writeGate").get(vm) as com.billmongan.herdrdroid.herdr.WriteGate
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
        private fun fail(msg: String): Nothing = throw AssertionError(msg)
    }
}
