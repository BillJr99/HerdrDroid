package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.16 Addendum 4: tall Claude AskUserQuestion dialogs whose header/top scrolled off the visible
 * viewport automatically reconstruct the full question from scrollback (`--source recent`) with
 * zero "above what the app can see/read" notice, and when scrollback lacks the top while options
 * `1..N` are visible, render the tail with `"Question text continues above."` and stay answerable
 * in Chat view.
 */
class TallAskScrollback2216Test {
    private fun res(path: String): String =
        checkNotNull(javaClass.getResource(path)) { path }.readText().replace("\r", "")

    private val capturedIpForwardingQuestion = listOf(
        "On Oct 25 you turned off IP forwarding on devbox1 (90-host-no-forwarding.conf) so it can",
        "never route between the home LAN Wi-Fi and the NAS Wi-Fi. But Docker turns forwarding",
        "back on whenever it starts, and every build container needs it for downloads, so in",
        "practice it has been on whenever Docker runs. Tonight's reload put your setting back in",
        "force and cut builds off until I restored Docker's runtime setting. How should devbox1",
        "handle this for good?",
    )

    private fun wrappedTallAskWithHeader(useTabHeader: Boolean, includeScrollHint: Boolean): Pair<String, String> {
        val w = 88
        val full = buildList {
            add("─".repeat(w))
            if (useTabHeader) add("☐ Networking")
            capturedIpForwardingQuestion.forEach { add("│ $it") }
            add("❯ 1. Forward, but block Wi-Fi bridging (Recommended)")
            add("     Keep forwarding on for build containers and block traffic between the Wi-Fi LANs.")
            add("  2. Keep IP forwarding off at boot")
            add("     Preserve strict isolation even if container builds require manual toggle.")
            add("  3. Type something.")
            add("─".repeat(w))
            add("  4. Chat about this")
            if (includeScrollHint) add("↑ 4 more lines")
            add("Enter to select · ↑/↓ to navigate · Esc to cancel")
        }.joinToString("\n")

        val visible = buildList {
            add("│ force and cut builds off until I restored Docker's runtime setting. How should devbox1")
            add("│ handle this for good?")
            add("❯ 1. Forward, but block Wi-Fi bridging (Recommended)")
            add("     Keep forwarding on for build containers and block traffic between the Wi-Fi LANs.")
            add("  2. Keep IP forwarding off at boot")
            add("     Preserve strict isolation even if container builds require manual toggle.")
            add("  3. Type something.")
            add("─".repeat(w))
            add("  4. Chat about this")
            if (includeScrollHint) add("↑ 4 more lines")
            add("Enter to select · ↑/↓ to navigate · Esc to cancel")
        }.joinToString("\n")
        return full to visible
    }

    @Test
    fun tallAskWithScrolledHeaderRecoversFullQuestionFromScrollbackWithoutLog() = runBlocking {
        for ((useTab, showScroll) in listOf(true to true, true to false, false to true, false to false)) {
            val (full, visible) = wrappedTallAskWithHeader(useTabHeader = useTab, includeScrollHint = showScroll)
            val base = checkNotNull(detectPrompt(visible, blocked = true, agent = "claude"))
            assertTrue("visible clipped Ask must trigger missing header or topOffScreen (tab=$useTab, scroll=$showScroll)",
                base.topOffScreen || (base.claudeAsk && claudeAskMissingHeader(visible)))

            val history = "  Earlier assistant output above the question.\n\n$full"
            val rebuilt = checkNotNull(
                completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = null) { n ->
                    history.lines().takeLast(n).joinToString("\n")
                },
            )
            assertTrue(isVerifiedTallAsk(rebuilt.plain))

            val card = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()
            assertFalse(card.terminalReview)
            assertFalse(card.topOffScreen)
            assertTrue(card.claudeAsk)
            assertTrue(card.question.contains("On Oct 25 you turned off IP forwarding on devbox1 (90-host-no-forwarding.conf)"))
            assertTrue(card.question.contains("How should devbox1 handle this for good?"))
            assertEquals(
                listOf(
                    "Forward, but block Wi-Fi bridging (Recommended)",
                    "Keep IP forwarding off at boot",
                    "Type something.",
                    "Chat about this",
                ),
                card.choices.map { it.label },
            )
            assertEquals("1", card.selected)
            assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
            assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
            assertTrue(questionRead(rebuilt.plain, card, "claude", null, blocked = true).complete)
            val tailLiveCard = checkNotNull(withLoggedAskReview(base, visible, ask = null)).forCard()
            assertTrue(cardAnswerStillFits(card, tailLiveCard))
            val body = card.shownParts().blocks.joinToString("\n") { it.text }
            assertFalse(body.contains("above what the app can see", ignoreCase = true))
            assertFalse(body.contains("above what the app can read", ignoreCase = true))
            assertFalse(body.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        }
    }

    @Test
    fun unrecoverableTopWithVisibleOptionsShowsContinuesAboveNoteAndStaysAnswerable() {
        val (_, visible) = wrappedTallAskWithHeader(useTabHeader = true, includeScrollHint = true)
        val initial = detectPrompt(visible, blocked = true, agent = "claude")
        val card = checkNotNull(withLoggedAskReview(initial, visible, ask = null)).forCard()

        assertFalse(card.terminalReview)
        assertTrue(card.topOffScreen)
        assertTrue(card.claudeAsk)
        assertEquals(
            listOf(
                "Forward, but block Wi-Fi bridging (Recommended)",
                "Keep IP forwarding off at boot",
                "Type something.",
                "Chat about this",
            ),
            card.choices.map { it.label },
        )
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val details = card.shownParts().blocks.joinToString("\n") { it.text }
        assertTrue(details.contains(QUESTION_CONTINUES_ABOVE_NOTE))
        assertTrue(details.contains("How should devbox1 handle this for good?"))
        assertFalse(details.contains("above what the app can see", ignoreCase = true))
        assertFalse(details.contains("above what the app can read", ignoreCase = true))
        assertFalse(details.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertTrue(questionRead(visible, card, "claude", null, blocked = true).complete)
        assertTrue(cardAnswerStillFits(card, checkNotNull(withLoggedAskReview(initial, visible, ask = null)).forCard()))
    }

    @Test
    fun midQuestionSyntheticClipWithoutScrollbackOrLogStaysAnswerable() {
        val syntheticVisible = listOf(
            "│ clause continues cleanly across several wrapped sentences for the operator to inspect.",
            "❯ 1. Apply firewall rule",
            "     Add the permanent forward-drop rule between both wireless interfaces.",
            "  2. Leave temporary rule only",
            "     Revert on next daemon reload.",
            "  3. Type something.",
            "─".repeat(76),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val card = checkNotNull(withLoggedAskReview(detectPrompt(syntheticVisible, true, "claude"), syntheticVisible, null)).forCard()
        assertFalse(card.terminalReview)
        assertEquals(listOf("Apply firewall rule", "Leave temporary rule only", "Type something.", "Chat about this"),
            card.choices.map { it.label })
        assertTrue(card.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertTrue(questionRead(syntheticVisible, card, "claude", null, blocked = true).complete)
    }

    @Test
    fun sanitizedPostAnswerFixturesDoNotTriggerFalseQuestionAndNegativeGuardsHold() {
        val postVisible = res("/fixtures/claude-askuserquestion-tall-visible.txt")
        val postRecent = res("/fixtures/claude-askuserquestion-tall-recent.txt")
        assertNull(detectPrompt(postVisible, blocked = false, agent = "claude"))
        assertNull(detectPrompt(postRecent, blocked = false, agent = "claude"))

        val (full, visible) = wrappedTallAskWithHeader(useTabHeader = true, includeScrollHint = true)
        // Redraw duplicate directly above visible must be refused.
        val redrawHistory = full + "\n" + visible.lines().take(3).joinToString("\n") + "\n" + visible
        assertNull(extendTallClaudeAskFromScrollback(visible, redrawHistory))

        // Prior answered footer between a rule and visible must stop recovery.
        val staleBorder = "─".repeat(80) + "\n● Answered Claude's questions:\n" + visible
        assertNull(extendTallClaudeAskFromScrollback(visible, staleBorder))

        // Bare echoed user prompt above clipped options must refuse answerable tail fallback.
        val echoedTail = "❯ Wait don't answer this\n$visible"
        assertNull(claudeTailAskWithVisibleOptions(echoedTail))

        // Screen missing option 1 (starts at option 2) must never become answerable tail choices.
        val option1Missing = listOf(
            "  2. Gold",
            "❯ 3. Silver",
            "  4. Type something.",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        assertNull(claudeTailAskWithVisibleOptions(option1Missing))
    }

    @Test
    fun olderMatchingAskFollowedByNewerNonChromeOutputDoesNotAttachStaleText() {
        val (full, visible) = wrappedTallAskWithHeader(useTabHeader = true, includeScrollHint = true)
        val chrome = "  ⏵⏵ accept edits on (shift+tab to cycle)"
        val visibleWithChrome = "$visible\n$chrome"
        assertEquals(visible, withoutClaudeChromeUnderDialog(visibleWithChrome))

        val historyWithNewerOutput = "$full\n\nSome newer turn output appeared after that old question"
        assertFalse(historyWithNewerOutput.endsWith(visibleWithChrome))
        val visibleRows = visible.lines()
        val histRows = historyWithNewerOutput.lines()
        assertTrue(
            "older matching slice must sit strictly above newer non-chrome output",
            (0 until histRows.size - visibleRows.size).any { i -> histRows.subList(i, i + visibleRows.size) == visibleRows },
        )
        assertNull(extendTallClaudeAskFromScrollback(visibleWithChrome, historyWithNewerOutput))
        assertNotNull(extendTallClaudeAskFromScrollback(visibleWithChrome, "$full\n  ● helper running"))
    }

    @Test
    fun clippedCheckboxMultiSelectRecoversFromScrollbackAndFallsBackWithActionIntact() {
        val visibleCheckbox = listOf(
            "│ Choose which hardening checks must block release before tagging.",
            "  1. [ ] Unit regression suite",
            "  2. [x] Refusal registry parity",
            "  3. Type something.",
            "❯ Next",
            "─".repeat(76),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val fullCheckboxHistory = listOf(
            "─".repeat(76),
            "☐ Checks",
            "",
            "Which release gates should block shipping 2.2.16?",
            visibleCheckbox,
        ).joinToString("\n")

        // Fallback without scrollback stays multi-select answerable in Chat with QUESTION_CONTINUES_ABOVE_NOTE and Next action.
        val tail = checkNotNull(claudeTailAskWithVisibleOptions(visibleCheckbox, visibleCheckbox)).forCard()
        assertTrue(tail.multi)
        assertFalse(tail.terminalReview)
        assertEquals("Next", tail.claudeCheckboxAction?.label)
        assertEquals(CLAUDE_CHECKBOX_ACTION, tail.selected)
        assertTrue(tail.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertEquals(
            listOf("[ ] Unit regression suite", "[x] Refusal registry parity", "Type something.", "Chat about this"),
            tail.choices.map { it.label },
        )

        // With scrollback header, recovers full question + tab and preserves multi-select checkbox action.
        val rebuilt = checkNotNull(extendTallClaudeAskFromScrollback(visibleCheckbox, fullCheckboxHistory))
        val recovered = checkNotNull(parseFullScrollbackAsk(rebuilt.plain, rebuilt.styled)).forCard()
        assertTrue(recovered.multi)
        assertTrue(recovered.question.contains("Which release gates should block shipping 2.2.16?"))
        assertEquals(listOf("Checks"), recovered.shownParts().tabs.map { it.title })
        assertEquals("Next", recovered.claudeCheckboxAction?.label)
        assertEquals(CLAUDE_CHECKBOX_ACTION, recovered.selected)
    }

    @Test
    fun clippedSingleSelectMissingHeaderReceivesContinuesAboveNoteWhenRecoveryUnavailable() {
        val clippedPlainSingle = listOf(
            "  Option A description continues here.",
            "❯ 1. Keep current config",
            "  2. Rotate keys now",
            "  3. Type something.",
            "─".repeat(76),
            "  4. Chat about this",
            "↑ 1 more line",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val native = detectPrompt(clippedPlainSingle, blocked = true, agent = "claude")
        val card = checkNotNull(withLoggedAskReview(native, clippedPlainSingle, null)).forCard()
        assertFalse(card.terminalReview)
        assertTrue(
            "missing-header single select must include QUESTION_CONTINUES_ABOVE_NOTE",
            card.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE },
        )
    }

    @Test
    fun matchingPendingMultiSelectLogPreservesVisibleCheckboxChoicesAndNextWhenHistoryUnavailable() {
        val visibleCheckbox = listOf(
            "│ Choose which hardening checks must block release before tagging.",
            "  1. [ ] Unit regression suite",
            "  2. [x] Refusal registry parity",
            "  3. Type something.",
            "❯ Next",
            "─".repeat(76),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val matchingMultiAsk = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Checks",
                    question = "Which release gates should block shipping 2.2.16? Choose which hardening checks must block release before tagging.",
                    multi = true,
                    labels = listOf("Unit regression suite", "Refusal registry parity"),
                    descriptions = listOf("Run JVM suite first", "Verify refusal messages"),
                ),
            ),
        )
        val native = detectPrompt(visibleCheckbox, blocked = true, agent = "claude")
        val card = checkNotNull(withLoggedAskReview(native, visibleCheckbox, matchingMultiAsk)).forCard()
        assertFalse("matching pending multi-select log must keep visible checkbox choices answerable", card.terminalReview)
        assertTrue(card.multi)
        assertEquals(
            listOf("[ ] Unit regression suite", "[x] Refusal registry parity", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals("Run JVM suite first", card.choices[0].description)
        assertEquals("Verify refusal messages", card.choices[1].description)
        assertEquals("Next", card.claudeCheckboxAction?.label)
        assertEquals(CLAUDE_CHECKBOX_ACTION, card.selected)
        assertTrue(card.question.contains("Which release gates should block shipping 2.2.16?"))
        assertTrue(cardAnswerStillFits(card, card))

        // Option 1 off-screen must still stay read-only even with a matching log.
        val missingOption1 = listOf(
            "  2. [x] Refusal registry parity",
            "  3. Type something.",
            "❯ Next",
            "─".repeat(76),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val missingCard = checkNotNull(withLoggedAskReview(detectPrompt(missingOption1, blocked = true, agent = "claude"), missingOption1, matchingMultiAsk)).forCard()
        assertTrue("clipped multi-select missing option 1 must remain terminalReview", missingCard.terminalReview)
        assertTrue(missingCard.choices.isEmpty())
    }

    @Test
    fun staleLogWithSharedLabelsAndContradictingQuestionTextNeverSuppliesTitleOrDescriptions() {
        val clippedCheckbox = listOf(
            "│ Choose which deployment targets to enable now.",
            "  1. [ ] Alpha",
            "  2. [x] Beta",
            "❯ Next",
            "─".repeat(52),
            "  3. Chat about this",
            "",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val staleMultiAsk = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Legacy",
                    question = "Earlier stale rollout? Pick which legacy environments to keep offline.",
                    multi = true,
                    labels = listOf("Alpha", "Beta"),
                    descriptions = listOf("Stale primary", "Stale canary"),
                ),
            ),
        )
        assertNull("contradicting question suffix must prevent label-only log review match", claudeAskLogReview(clippedCheckbox, staleMultiAsk))
        val multiCard = checkNotNull(withLoggedAskReview(detectPrompt(clippedCheckbox, blocked = true, agent = "claude"), clippedCheckbox, staleMultiAsk)).forCard()
        assertFalse(multiCard.terminalReview)
        assertTrue(multiCard.multi)
        assertEquals("Next", multiCard.claudeCheckboxAction?.label)
        assertFalse("stale logged title must never appear on live card", multiCard.question.contains("Earlier stale rollout"))
        assertTrue(multiCard.question.contains("Choose which deployment targets to enable now."))
        assertTrue(multiCard.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertNull(multiCard.choices[0].description)
        assertNull(multiCard.choices[1].description)

        // Single-select clipped card with shared options and contradicting question suffix must refuse stale log too.
        val clippedSingle = listOf(
            "│ Choose which deployment targets to enable now.",
            "❯ 1. Alpha",
            "  2. Beta",
            "  3. Type something.",
            "─".repeat(52),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val staleSingleAsk = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Legacy",
                    question = "Earlier stale rollout? Pick which legacy environments to keep offline.",
                    multi = false,
                    labels = listOf("Alpha", "Beta"),
                    descriptions = listOf("Stale primary", "Stale canary"),
                ),
            ),
        )
        assertNull(claudeAskLogReview(clippedSingle, staleSingleAsk))
        val singleCard = checkNotNull(withLoggedAskReview(detectPrompt(clippedSingle, blocked = true, agent = "claude"), clippedSingle, staleSingleAsk)).forCard()
        assertFalse(singleCard.terminalReview)
        assertFalse(singleCard.question.contains("Earlier stale rollout"))
        assertTrue(singleCard.question.contains("Choose which deployment targets to enable now."))
        assertTrue(singleCard.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertNull(singleCard.choices[0].description)
        assertNull(singleCard.choices[1].description)

        // Reordered option labels even with matching question suffix must refuse logged title substitution.
        val reorderedAsk = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Targets",
                    question = "Deploy rollout plan? Choose which deployment targets to enable now.",
                    multi = true,
                    labels = listOf("Beta", "Alpha"),
                    descriptions = listOf("Canary node", "Primary node"),
                ),
            ),
        )
        val reorderedCard = checkNotNull(withLoggedAskReview(detectPrompt(clippedCheckbox, blocked = true, agent = "claude"), clippedCheckbox, reorderedAsk)).forCard()
        assertFalse(reorderedCard.terminalReview)
        assertFalse(reorderedCard.question.contains("Deploy rollout plan?"))
        assertTrue(reorderedCard.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertNull(reorderedCard.choices[0].description)
    }

    @Test
    fun completeLiveLabelsKeepDeleteDoNotMatchExpandedLoggedLabels() {
        val clippedSingle = listOf(
            "│ Which backup policy should run on the staging node?",
            "❯ 1. Keep",
            "  2. Delete",
            "  3. Type something.",
            "─".repeat(60),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val staleSingle = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Backup",
                    question = "Backup cleanup? Which backup policy should run on the staging node?",
                    multi = false,
                    labels = listOf("Keep the old backup", "Delete the old backup"),
                    descriptions = listOf("Retain prior snapshot", "Remove prior snapshot"),
                ),
            ),
        )
        assertNull(
            "complete unmarked labels Keep/Delete must not match Keep/Delete the old backup",
            claudeAskLogReview(clippedSingle, staleSingle),
        )
        val singleCard = checkNotNull(withLoggedAskReview(detectPrompt(clippedSingle, blocked = true, agent = "claude"), clippedSingle, staleSingle)).forCard()
        assertFalse(singleCard.terminalReview)
        assertEquals(listOf("Keep", "Delete", "Type something.", "Chat about this"), singleCard.choices.map { it.label })
        assertFalse(singleCard.question.contains("Backup cleanup?"))
        assertNull(singleCard.choices[0].description)
        assertNull(singleCard.choices[1].description)

        val clippedCheckbox = listOf(
            "│ Which backup policy should run on the staging node?",
            "  1. [ ] Keep",
            "  2. [x] Delete",
            "  3. Type something.",
            "❯ Next",
            "─".repeat(60),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val staleMulti = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Backup",
                    question = "Backup cleanup? Which backup policy should run on the staging node?",
                    multi = true,
                    labels = listOf("Keep the old backup", "Delete the old backup"),
                    descriptions = listOf("Retain prior snapshot", "Remove prior snapshot"),
                ),
            ),
        )
        assertNull(
            "complete unmarked checkbox labels Keep/Delete must not corroborate Keep/Delete the old backup",
            claudeAskLogReview(clippedCheckbox, staleMulti),
        )
        val multiCard = checkNotNull(withLoggedAskReview(detectPrompt(clippedCheckbox, blocked = true, agent = "claude"), clippedCheckbox, staleMulti)).forCard()
        assertFalse(multiCard.terminalReview)
        assertFalse("stale logged title must never replace live checkbox title", multiCard.question.contains("Backup cleanup?"))
        assertTrue(multiCard.question.contains("Which backup policy should run on the staging node?"))
        assertTrue(multiCard.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
        assertNull(multiCard.choices[0].description)
        assertNull(multiCard.choices[1].description)
    }

    @Test
    fun visiblyTruncatedLabelsWithEllipsisOrWrapWidthStillMatchLog() {
        val ellipsizedSingle = listOf(
            "│ Which backup policy should run on the staging node?",
            "❯ 1. Keep the old…",
            "  2. Delete the old...",
            "  3. Type something.",
            "─".repeat(60),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val singleAsk = LoggedAsk(
            listOf(
                LoggedQuestion(
                    header = "Backup",
                    question = "Backup cleanup? Which backup policy should run on the staging node?",
                    multi = false,
                    labels = listOf("Keep the old backup", "Delete the old backup"),
                    descriptions = listOf("Retain prior snapshot", "Remove prior snapshot"),
                ),
            ),
        )
        val recoveredSingle = checkNotNull(withLoggedAskReview(detectPrompt(ellipsizedSingle, blocked = true, agent = "claude"), ellipsizedSingle, singleAsk)).forCard()
        assertFalse(recoveredSingle.terminalReview)
        assertEquals(listOf("Keep the old backup", "Delete the old backup", "Type something.", "Chat about this"), recoveredSingle.choices.map { it.label })
        assertEquals("Retain prior snapshot", recoveredSingle.choices[0].description)
        assertEquals("Remove prior snapshot", recoveredSingle.choices[1].description)

        val ellipsizedCheckbox = listOf(
            "│ Which backup policy should run on the staging node?",
            "  1. [ ] Keep the old…",
            "  2. [x] Delete the old...",
            "  3. Type something.",
            "❯ Next",
            "─".repeat(60),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val multiAsk = singleAsk.copy(questions = singleAsk.questions.map { it.copy(multi = true) })
        val recoveredMulti = checkNotNull(withLoggedAskReview(detectPrompt(ellipsizedCheckbox, blocked = true, agent = "claude"), ellipsizedCheckbox, multiAsk)).forCard()
        assertFalse(recoveredMulti.terminalReview)
        assertTrue(recoveredMulti.question.contains("Backup cleanup?"))
        assertEquals("Retain prior snapshot", recoveredMulti.choices[0].description)

        // Exact wrap-width clipping without ellipsis also corroborates.
        val row1 = "❯ 1. Keep the old"
        val row2 = "  2. Delete the old"
        val ruleWidth = maxOf(row1.length, row2.length) + 2
        val widthClipped = listOf(
            "│ Which backup policy should run on the staging node?",
            row1,
            row2,
            "  3. Type something.",
            "─".repeat(ruleWidth),
            "  4. Chat about this",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val widthRecovered = checkNotNull(claudeAskLogReview(widthClipped, singleAsk))
        assertFalse(widthRecovered.terminalReview)
        assertEquals("Keep the old backup", widthRecovered.choices[0].label)
    }
}
