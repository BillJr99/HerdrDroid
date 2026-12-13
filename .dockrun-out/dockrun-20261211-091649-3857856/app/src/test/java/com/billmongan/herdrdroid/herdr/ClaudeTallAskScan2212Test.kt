package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClaudeTallAskScan2212Test {
    private val root: File = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())

    private fun readAnsi(capture: String): String {
        val base = File(root, capture).path
        val ansi = File("$base.visible.ansi")
        return if (ansi.isFile) ansi.readText() else File("$base.visible.txt").readText()
    }

    private fun setLineFocus(row: String, on: Boolean): String {
        val clear = Regex("""^((?:\u001B\[[0-9;]*m)*)[❯›](?=(?:\u001B\[[0-9;]*m)*\s)""").replaceFirst(row, "$1 ")
        if (!on) return clear
        val ansiPrefix = Regex("""^((?:\u001B\[[0-9;]*m)*)""").find(clear)?.value.orEmpty()
        val tail = clear.substring(ansiPrefix.length)
        return if (tail.startsWith(" ")) "$ansiPrefix❯${tail.substring(1)}" else "$ansiPrefix❯ $tail"
    }

    /** Build a realistic 19-row 60x21 sliding simulator backed by the real 60-col dialog capture. */
    private class Tall60x21Simulator(
        fullAnsi: String,
        initialClippedAnsi: String,
        initialFocus: Int,
        private val wrapUpFromFirst: Boolean = false,
        private val reanchorOnDown: Boolean = false,
    ) {
        private val footer: List<String>
        private val dialogBody: List<String>
        private val optionIndices: List<Pair<String, Int>>
        private val viewportBodyCap: Int
        var focusPos: Int = -1
        private var viewTop: Int = 0
        val currentRaw: String get() = render()

        init {
            val fullLines = fullAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }
            val fullPlain = fullLines.map { stripAnsi(it).trimEnd() }
            val fStart = claudeAskFooterStart(fullPlain)
            require(fStart > 0)
            footer = fullLines.subList(fStart, fullLines.size)
            val tabIdx = (fStart - 1 downTo 0).first { claudeAskTab(fullPlain[it]) }
            dialogBody = fullLines.subList(tabIdx, fStart).dropLastWhile { stripAnsi(it).isBlank() }
            val clipLines = initialClippedAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }
            val clipPlain = clipLines.map { stripAnsi(it).trimEnd() }
            val clipFooter = claudeAskFooterStart(clipPlain)
            viewportBodyCap = clipFooter - 1

            optionIndices = dialogBody.indices.mapNotNull { idx ->
                val p = stripAnsi(dialogBody[idx]).trimEnd()
                Regex("""^\s*[❯›]?\s*(\d{1,2})\.\s+\S.*$""").matchEntire(p)?.let { it.groupValues[1] to idx }
                    ?: CLAUDE_CLIPPED_ACTION.matchEntire(p)?.let { CLAUDE_CHECKBOX_ACTION to idx }
            }
            focusPos = optionIndices.indexOfFirst { it.first == initialFocus.toString() }.coerceAtLeast(0)
            val clipFirstNonBlankIdx = clipPlain.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0)
            val clipFirstNonBlank = clipPlain[clipFirstNonBlankIdx]
            viewTop = (dialogBody.indexOfFirst { stripAnsi(it).trimEnd() == clipFirstNonBlank } - clipFirstNonBlankIdx).coerceAtLeast(0)
            // Adjust initial viewTop when exact match hits a wrapped line earlier; prefer matching end of body.
            if (viewTop + viewportBodyCap < dialogBody.size && initialFocus == 1) {
                viewTop = (dialogBody.size - viewportBodyCap).coerceAtLeast(0)
            }
        }

        private fun ensureFocusVisible() {
            val rowIdx = optionIndices[focusPos].second
            if (rowIdx < viewTop) {
                viewTop = if (rowIdx <= 2) 0 else rowIdx
            } else if (rowIdx >= viewTop + viewportBodyCap) {
                viewTop = (rowIdx - viewportBodyCap + 1).coerceAtLeast(0)
            }
            if (focusPos == 0 && !wrapUpFromFirst) viewTop = 0
        }

        fun send(arrow: ScanArrow): Boolean {
            when (arrow) {
                ScanArrow.UP -> {
                    if (focusPos > 0) {
                        focusPos--
                        ensureFocusVisible()
                    } else if (wrapUpFromFirst) {
                        focusPos = optionIndices.lastIndex
                        viewTop = (dialogBody.size - viewportBodyCap).coerceAtLeast(0)
                    }
                }
                ScanArrow.DOWN -> {
                    if (focusPos < optionIndices.lastIndex) {
                        focusPos++
                        ensureFocusVisible()
                        if (reanchorOnDown && viewTop > 0 && optionIndices[focusPos].second < (viewTop - 1) + viewportBodyCap) {
                            viewTop -= 1
                        }
                    } else if (wrapUpFromFirst) {
                        focusPos = 0
                        if (optionIndices[focusPos].second !in viewTop until (viewTop + viewportBodyCap)) {
                            viewTop = 0
                        }
                    }
                }
            }
            return true
        }

        fun render(): String {
            val sliceEnd = minOf(dialogBody.size, viewTop + viewportBodyCap)
            val focusedRow = optionIndices[focusPos].second
            val visible = (viewTop until sliceEnd).map { i ->
                val raw = dialogBody[i]
                val isOption = optionIndices.any { it.second == i }
                if (isOption) {
                    Regex("""^((?:\u001B\[[0-9;]*m)*)[❯›](?=(?:\u001B\[[0-9;]*m)*\s)""").replaceFirst(raw, "$1 ").let { cleared ->
                        if (i == focusedRow) {
                            val prefix = Regex("""^((?:\u001B\[[0-9;]*m)*)""").find(cleared)?.value.orEmpty()
                            val rest = cleared.substring(prefix.length)
                            if (rest.startsWith(" ")) "$prefix❯${rest.substring(1)}" else "$prefix❯ $rest"
                        } else cleared
                    }
                } else raw
            }
            val hiddenAbove = viewTop
            val hiddenBelow = dialogBody.size - sliceEnd
            val scrollLine = when {
                hiddenAbove > 0 && hiddenBelow > 0 -> listOf(" ↑ $hiddenAbove more lines · ↓ $hiddenBelow more lines")
                hiddenAbove > 0 -> listOf(" ↑ $hiddenAbove more lines")
                hiddenBelow > 0 -> listOf(" ↓ $hiddenBelow more lines")
                else -> emptyList()
            }
            return (visible + scrollLine + footer).joinToString("\n")
        }
    }

    @Test fun singleClipped60x21CapturesRemainReviewUntilRecoveredByHistoryOrArrowScan() = runBlocking {
        val cases = listOf(
            Triple("q1-4opt-longlabels/t1", false, 6),
            Triple("q1-longq/t1", false, 5),
            Triple("q1-multi-longq-longlabels/t1", true, 5),
            Triple("q3-longdesc/t1", false, 5),
            Triple("q3-longdesc/t2", false, 4),
            Triple("q3-longdesc/t3", true, 5),
        )
        for ((prefix, expectedMulti, expectedCount) in cases) {
            val clipped = readAnsi("$prefix-60x21")
            val singleRead = detectPrompt(clipped, true, "claude")!!.forCard()
            assertTrue("$prefix-60x21 isolated read must stay review-only", singleRead.terminalReview)
            assertTrue("$prefix-60x21 isolated read must have no choices", singleRead.choices.isEmpty())

            // 1) History recovery (when scrollback above 60x21 holds the full top)
            val full60 = readAnsi("$prefix-60")
            val fullLines = full60.lines().dropLastWhile { stripAnsi(it).isBlank() }
            val fullPlain = fullLines.map { stripAnsi(it).trimEnd() }
            val tabIdx = fullPlain.indexOfLast { claudeAskTab(it) }
            val clipLines = clipped.lines().dropLastWhile { stripAnsi(it).isBlank() }
            val firstClipPlain = stripAnsi(clipLines.first()).trimEnd()
            val secondClipPlain = clipLines.getOrNull(1)?.let { stripAnsi(it).trimEnd() }
            val matchInFull = (tabIdx + 1 until fullPlain.size).lastOrNull { i ->
                fullPlain[i] == firstClipPlain &&
                    (secondClipPlain == null || fullPlain.getOrNull(i + 1) == secondClipPlain)
            } ?: -1
            assertTrue("$prefix: locate clip start in full 60", matchInFull > tabIdx)
            val history = (fullLines.subList(tabIdx, matchInFull) + clipLines).joinToString("\n")
            val rebuilt = completeTallDialog(clipped, true, "2.1.332") { history }
            if (prefix == "q1-multi-longq-longlabels/t1") {
                // Focus in q1-multi-longq-longlabels/t1-60x21 is on off-top option 2; history alone must not authorize it.
                assertFalse("$prefix: off-top focus 2 must require arrow scan, not history alone", isVerifiedTallAsk(rebuilt))
            } else {
                assertTrue("$prefix: history recovery should verify tall ask", isVerifiedTallAsk(rebuilt))
                val histCard = detectPrompt(rebuilt, true, "claude")!!.forCard()
                assertFalse("$prefix history card should be answerable", histCard.terminalReview)
                assertTrue(histCard.recoveredClaudeAsk)
                assertEquals(expectedMulti, histCard.multi)
                assertEquals(expectedCount, histCard.choices.size)
                assertNotNull(histCard.choices.first().description)
            }

            // 2) Arrow-key frame scan when focus is inside the bottom frame (restoring exact initial frame)
            if (prefix == "q1-multi-longq-longlabels/t1") {
                // Disjoint jump of >17 lines between top question+option1 and option 2 fails closed on continuity.
                val simDisjoint = Tall60x21Simulator(full60, clipped, initialFocus = 5)
                val disjointRes = scanTallClaudeAsk(
                    initialRaw = simDisjoint.currentRaw,
                    blocked = true,
                    version = "2.1.332",
                    readFrame = { TallAskScanFrame(simDisjoint.currentRaw, occupantOk = true, scrollOffset = 0) },
                    sendArrow = { arrow, _ -> simDisjoint.send(arrow) },
                    pause = {},
                )
                assertNull("$prefix disjoint jump must fail closed", disjointRes.verifiedText)
                assertFalse(disjointRes.record.restoredVerified)
                assertEquals("aborted", disjointRes.record.outcome)
                continue
            }
            val initialFocus = expectedCount
            val sim = Tall60x21Simulator(full60, clipped, initialFocus = initialFocus)
            val startRaw = sim.currentRaw
            val expectedPos = sim.focusPos
            val res = scanTallClaudeAsk(
                initialRaw = startRaw,
                blocked = true,
                version = "2.1.332",
                readFrame = { TallAskScanFrame(sim.currentRaw, occupantOk = true, scrollOffset = 0) },
                sendArrow = { arrow, _ -> sim.send(arrow) },
                pause = {},
            )
            assertTrue("$prefix scan outcome=${res.record.outcome} reason=${res.record.reason}", res.record.restoredVerified)
            assertEquals("$prefix scan should recover", "recovered", res.record.outcome)
            assertTrue("scan may only send up/down arrows", res.record.steps.all { it == "up" || it == "down" })
            assertEquals(expectedPos, sim.focusPos)
            assertEquals(stripAnsi(startRaw), stripAnsi(sim.currentRaw))
            val scanCard = detectPrompt(res.verifiedText!!, true, "claude")!!.forCard()
            assertFalse(scanCard.terminalReview)
            assertTrue(scanCard.recoveredClaudeAsk)
            assertEquals(expectedMulti, scanCard.multi)
            assertEquals(expectedCount, scanCard.choices.size)
            assertEquals(initialFocus.toString(), scanCard.selected)
            assertTrue(scanCard.choices.first().description!!.isNotBlank())
            val pickTwo = menuKeys(scanCard, scanCard.choices[1])
            assertNotNull(pickTwo)
        }
    }

    @Test fun scanFailsClosedOnOccupantMismatchScrollOffsetGuardFailureWrapNonOverlapOrForgedMark() = runBlocking {
        val full60 = readAnsi("q3-longdesc/t1-60")
        val clipped = readAnsi("q3-longdesc/t1-60x21")

        // Occupant change mid-scan aborts and falls back to review-only
        val simOcc = Tall60x21Simulator(full60, clipped, initialFocus = 1)
        val occRes = scanTallClaudeAsk(
            initialRaw = simOcc.currentRaw,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(simOcc.currentRaw, occupantOk = false, scrollOffset = 0) },
            sendArrow = { arrow, _ -> simOcc.send(arrow) },
            pause = {},
        )
        assertNull(occRes.verifiedText)
        assertFalse(occRes.record.restoredVerified)

        // Non-zero scrollOffset aborts
        val simScroll = Tall60x21Simulator(full60, clipped, initialFocus = 1)
        val scrollRes = scanTallClaudeAsk(
            initialRaw = simScroll.currentRaw,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(simScroll.currentRaw, occupantOk = true, scrollOffset = 3) },
            sendArrow = { arrow, _ -> simScroll.send(arrow) },
            pause = {},
        )
        assertNull(scrollRes.verifiedText)
        assertFalse(scrollRes.record.restoredVerified)

        // Send guard failure aborts immediately with 0 keys
        val guardRes = scanTallClaudeAsk(
            initialRaw = clipped,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(clipped, occupantOk = true, scrollOffset = 0) },
            sendArrow = { _, _ -> false },
            pause = {},
        )
        assertNull(guardRes.verifiedText)
        assertTrue(guardRes.record.steps.isEmpty())

        // Upward wrap from option 1 restores focus cleanly and stays review-only
        val simWrap = Tall60x21Simulator(readAnsi("q1-longq/t1-60"), readAnsi("q1-longq/t1-60x21"), initialFocus = 1, wrapUpFromFirst = true)
        val wrapStart = simWrap.currentRaw
        val wrapRes = scanTallClaudeAsk(
            initialRaw = wrapStart,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(simWrap.currentRaw, occupantOk = true, scrollOffset = 0) },
            sendArrow = { arrow, _ -> simWrap.send(arrow) },
            pause = {},
        )
        assertNull(wrapRes.verifiedText)
        assertTrue(wrapRes.record.restoredVerified)
        assertEquals("wrapped", wrapRes.record.outcome)
        assertEquals(0, simWrap.focusPos)
        assertEquals("1", visibleClaudeFocusKey(stripAnsi(simWrap.currentRaw).lines()))

        // Static non-scrolling frame stops after 1 step
        val staticRes = scanTallClaudeAsk(
            initialRaw = clipped,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(clipped, occupantOk = true, scrollOffset = 0) },
            sendArrow = { _, _ -> true },
            pause = {},
        )
        assertNull(staticRes.verifiedText)
        assertEquals("no-scroll", staticRes.record.outcome)
        assertEquals(1, staticRes.record.steps.size)

        // Non-overlapping frames cannot stitch
        assertNull(stitchClaudeAskFrames(listOf(readAnsi("q1-longq/t1-60x21"), clipped), "1", clipped))

        // Forged TAB_CURRENT_MARK without ANSI highlight stays review-only
        val plainMulti = full60.replace(Regex("\u001B\\[[0-9;]*m"), "").replaceFirst("☐ Layout", "$TAB_CURRENT_MARK☐ Layout")
        assertNull(stitchClaudeAskFrames(listOf(plainMulti, clipped.replace(Regex("\u001B\\[[0-9;]*m"), "")), "1", clipped))
    }

    @Test fun replacementAskWithSameFooterAndOptionNumbersAbortsImmediatelyWithoutExtraArrows() = runBlocking {
        val simOrig = Tall60x21Simulator(readAnsi("q1-4opt-longlabels/t1-60"), readAnsi("q1-4opt-longlabels/t1-60x21"), initialFocus = 6)
        val simOther = Tall60x21Simulator(readAnsi("q1-longq/t1-60"), readAnsi("q1-longq/t1-60x21"), initialFocus = 4)
        var replaced = false
        var sendsAfterReplace = 0
        val res = scanTallClaudeAsk(
            initialRaw = simOrig.currentRaw,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(if (replaced) simOther.currentRaw else simOrig.currentRaw, occupantOk = true, scrollOffset = 0) },
            sendArrow = { arrow, _ ->
                if (!replaced) {
                    replaced = true
                    true
                } else {
                    sendsAfterReplace++
                    simOther.send(arrow)
                }
            },
            pause = {},
        )
        assertNull(res.verifiedText)
        assertFalse(res.record.restoredVerified)
        assertEquals("aborted", res.record.outcome)
        assertEquals(listOf("up"), res.record.steps)
        assertEquals(0, sendsAfterReplace)
    }

    @Test fun focusOnlyRestorationWithDifferentFrameOrPromptIsRejected() = runBlocking {
        val full60 = readAnsi("q1-4opt-longlabels/t1-60")
        val clipped = readAnsi("q1-4opt-longlabels/t1-60x21")
        val sim = Tall60x21Simulator(full60, clipped, initialFocus = 2)
        val startRaw = sim.currentRaw
        val upFrames = ArrayDeque<String>()
        var returningDown = false
        sim.send(ScanArrow.UP)
        val topFrame = sim.currentRaw
        upFrames += topFrame
        // Restored frame keeps focus on option "2" but has a shifted viewport (top rows still from viewTop=0
        // rather than initial viewTop=3), which a focus-only check would wrongly accept.
        sim.send(ScanArrow.DOWN)
        val mismatchedRestored = sim.currentRaw
        // Verify precondition: focus IS "2" yet the viewport differs from startRaw
        assertEquals("2", visibleClaudeFocusKey(stripAnsi(mismatchedRestored).lines()))
        assertFalse(stripAnsi(mismatchedRestored) == stripAnsi(startRaw))
        val res = scanTallClaudeAsk(
            initialRaw = startRaw,
            blocked = true,
            version = "2.1.332",
            readFrame = {
                TallAskScanFrame(
                    raw = if (returningDown) mismatchedRestored else upFrames.removeFirst(),
                    occupantOk = true,
                    scrollOffset = 0,
                )
            },
            sendArrow = { arrow, _ ->
                if (arrow != ScanArrow.UP) returningDown = true
                true
            },
            pause = {},
        )
        assertNull(res.verifiedText)
        assertFalse(res.record.restoredVerified)
        assertEquals("restore-mismatch", res.record.outcome)
        assertEquals("restored-focus, frame-mismatch", res.record.reason)
        assertEquals(listOf("up", "down"), res.record.steps)
    }

    @Test fun reanchoredViewportStopsAtActualUpsWithoutExtraDownsAndStaysReviewOnly() = runBlocking {
        val sim = Tall60x21Simulator(
            readAnsi("q3-longdesc/t1-60"),
            readAnsi("q3-longdesc/t1-60x21"),
            initialFocus = 4,
            reanchorOnDown = true,
        )
        val initialRaw = sim.currentRaw
        val expectedFocusPos = sim.focusPos
        var upCount = 0
        var downCount = 0
        val res = scanTallClaudeAsk(
            initialRaw = initialRaw,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(sim.currentRaw, occupantOk = true, scrollOffset = 0) },
            sendArrow = { arrow, _ ->
                if (arrow == ScanArrow.UP) upCount++ else downCount++
                sim.send(arrow)
            },
            pause = {},
        )
        assertNull(res.verifiedText)
        assertFalse(res.record.restoredVerified)
        assertEquals("restore-mismatch", res.record.outcome)
        assertEquals("restored-focus, frame-mismatch", res.record.reason)
        assertTrue(upCount > 0)
        assertEquals(upCount, downCount)
        assertEquals(expectedFocusPos, sim.focusPos)
        assertFalse(stripAnsi(sim.currentRaw) == stripAnsi(initialRaw))
        assertEquals("4", res.record.finalFocus)
    }

    @Test fun wrapOnLaterUpStopsRestoresExactFrameAndReturnsWrapped() = runBlocking {
        val footer = listOf("Enter to select · Tab/Arrow keys to navigate · Esc to cancel")
        val f1 = listOf(
            "❯ 1. First option",
            "     First desc.",
            "  2. Second option",
            "     Second desc.",
            "  3. Third option",
            " ↑ 2 more lines",
        ) + footer
        val f2 = listOf(
            "  1. First option",
            "     First desc.",
            "❯ 2. Second option",
            "     Second desc.",
            "  3. Third option",
            " ↑ 2 more lines",
        ) + footer
        val fWrap = listOf(
            "  2. Second option",
            "     Second desc.",
            "  3. Third option",
            "  4. Fourth option",
            "❯ 5. Chat about this",
            " ↑ 4 more lines",
        ) + footer
        var pos = 1 // 0 -> f1, 1 -> f2, 2 -> fWrap
        val frames = listOf(f1.joinToString("\n"), f2.joinToString("\n"), fWrap.joinToString("\n"))
        val res = scanTallClaudeAsk(
            initialRaw = frames[pos],
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(frames[pos], occupantOk = true, scrollOffset = 0) },
            sendArrow = { arrow, _ ->
                pos = when (arrow) {
                    ScanArrow.UP -> when (pos) {
                        1 -> 0
                        0 -> 2 // second Up wraps from option 1 to bottom
                        else -> pos - 1
                    }
                    ScanArrow.DOWN -> when (pos) {
                        2 -> 0
                        0 -> 1
                        else -> pos + 1
                    }
                }
                true
            },
            pause = {},
        )
        assertNull(res.verifiedText)
        assertTrue(res.record.restoredVerified)
        assertEquals("wrapped", res.record.outcome)
        assertEquals("2", res.record.finalFocus)
        assertEquals(listOf("up", "up", "up"), res.record.steps)
        assertEquals(frames[1], res.restoredLiveRaw)
    }

    @Test fun cardAnswerStillFitsChecksPreviewAndClaudePlanEditFooterIsClaudeOnly() {
        val base = Prompt(
            "Which retry helper?",
            listOf(Choice("Loop", "1", false), Choice("Flow", "2", false)),
            selected = "1",
            preview = "while (ok) {}",
            claudeAsk = true,
        )
        assertTrue(cardAnswerStillFits(base, base))
        assertFalse(cardAnswerStillFits(base, base.copy(preview = "flow {}")))
        assertFalse(cardAnswerStillFits(base, base.copy(selected = "2")))

        assertTrue(isDialogFooterRow("ctrl+g to edit in Vim", "claude"))
        assertFalse(isDialogFooterRow("ctrl+g to edit in Vim", "codex"))
        assertFalse(isDialogFooterRow("ctrl+g to edit in Vim"))

        val dirty = "\u001B[90m\u2060\u2060\u001B[39m\n\u2060←  ☐ A\u2060  \u001B[48;5;153m☐ B\u001B[49m  ✔ Submit  →\u2060"
        val cleaned = sanitizeStyledLivePaneText(dirty)
        assertEquals("←  ☐ A  \u001B[48;5;153m☐ B\u001B[49m  ✔ Submit  →", cleaned)
    }

    @Test fun sanitizeStyledLivePaneTextPreservesEmojiZwjAndZwnjIdenticallyToPlain() {
        val zwjLabel = "Ship 👩\u200D💻 team\u200Cbuild\uFEFF"
        val raw = listOf(
            "─".repeat(58),
            "\u001B[90m\u2060\u200D\u001B[39m",
            "←  \u001B[48;5;153m☐ Mode\u001B[49m  \u2060☐ Submit  →",
            "",
            "Which build mode?",
            "",
            "❯ 1. $zwjLabel",
            "     \u001B[90mUses emoji ZWJ.\u001B[39m",
            "  2. Keep current",
            "  3. Chat about this",
            "",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        ).joinToString("\n")

        val styled = sanitizeStyledLivePaneText(raw)
        val plain = sanitizeLivePaneText(stripUntrustedAnsi(raw))
        val styledPrompt = detectPrompt(styled, blocked = true, agent = "claude")!!.forCard()
        val plainPrompt = detectPrompt(plain, blocked = true, agent = "claude")!!.forCard()
        assertEquals(zwjLabel, styledPrompt.choices[0].label)
        assertEquals(plainPrompt.choices[0].label, styledPrompt.choices[0].label)
        assertTrue(cardAnswerStillFits(plainPrompt, styledPrompt))
    }

    @Test fun styledScanAndHistoryRebuildPreserveNearEdgeLabelAndGreyDescription() = runBlocking {
        val nearEdgeLabel = "Configure profile behavior without extra prompts."
        val fullLines = listOf(
            "←  \u001B[48;5;153m ☐ Ask \u001B[49m  ✔ Submit  →",
            "",
            "Pick an option:",
            "",
            "❯ 1. $nearEdgeLabel",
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
        // Bottom clipped frame omits tab bar and option 1, focuses option 4 (scroll indicator sits above footer)
        val bottomLines = fullLines.drop(6).dropLast(1).map { line ->
            if (line.startsWith("  4. ")) "❯ 4. Type something." else line
        }
        val bottomFrame = (bottomLines + listOf(" ↑ 6 more lines", fullLines.last())).joinToString("\n")

        // 1) History recovery carries styledVerified into rebuiltClaudeAsk
        val historyFull = (fullLines.take(6).map { it.replace("❯ 1.", "  1.") } + bottomFrame.lines()).joinToString("\n")
        val historyRebuilt = completeTallDialogStyled(bottomFrame, blocked = true, version = "2.1.332") { historyFull }!!
        val histCard = detectPrompt(historyRebuilt.styled!!, blocked = true, agent = "claude")!!.forCard()
        assertFalse(histCard.terminalReview)
        assertEquals(nearEdgeLabel, histCard.choices[0].label)
        assertEquals("Lazy.", histCard.choices[0].description)

        // 2) Arrow scan carries styledVerifiedText through stitchClaudeAskFramesStyled
        var atTop = false
        val scanRes = scanTallClaudeAsk(
            initialRaw = bottomFrame,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(if (atTop) topFrame else bottomFrame, occupantOk = true, scrollOffset = 0) },
            sendArrow = { arrow, _ ->
                atTop = (arrow == ScanArrow.UP)
                true
            },
            pause = {},
        )
        assertEquals("recovered", scanRes.record.outcome)
        val styledOut = checkNotNull(scanRes.styledVerifiedText)
        assertFalse(scanRes.verifiedText!!.contains("\u001B["))
        val scanCard = detectPrompt(styledOut, blocked = true, agent = "claude")!!.forCard()
        assertFalse(scanCard.terminalReview)
        assertEquals(nearEdgeLabel, scanCard.choices[0].label)
        assertEquals("Lazy.", scanCard.choices[0].description)
    }
}
