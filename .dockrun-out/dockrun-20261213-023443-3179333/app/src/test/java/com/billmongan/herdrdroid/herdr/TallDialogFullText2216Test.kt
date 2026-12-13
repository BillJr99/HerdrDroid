package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TallDialogFullText2216Test {
    private fun claudeClippedBashScreen(cmdLines: List<String>, description: String? = null, includeTitleAndDesc: Boolean = false): Pair<String, String> {
        val w = 72
        val full = buildList {
            add("─".repeat(w))
            add("Bash command")
            if (description != null) add(description)
            add("╌".repeat(w))
            cmdLines.forEach { add(" │ $it") }
            add("╌".repeat(w))
            add("Do you want to proceed?")
            add("❯ 1. Yes")
            add("  2. Yes, and allow running this script from /tmp")
            add("  3. No")
            add("Esc to cancel · Tab to amend")
        }.joinToString("\n")

        val visible = buildList {
            if (includeTitleAndDesc) {
                if (description != null) add(description)
                add("╌".repeat(w))
            }
            cmdLines.takeLast(12).forEach { add(" │ $it") }
            add("╌".repeat(w))
            add("Do you want to proceed?")
            add("❯ 1. Yes")
            add("  2. Yes, and allow running this script from /tmp")
            add("  3. No")
            add("Esc to cancel · Tab to amend")
        }.joinToString("\n")
        return full to visible
    }

    @Test
    fun longClaudeBashCommandRecoversFullTextFromSessionLogWithoutForcingTerminal() = runBlocking {
        val cmdLines = (1..210).map { i -> "echo 'line-$i-payload'" }
        val (expectedFull, visible) = claudeClippedBashScreen(cmdLines, description = "Run the 210-line diagnostic script")
        val partial = checkNotNull(detectPrompt(visible, blocked = true, agent = "claude"))
        assertTrue(partial.topOffScreen)
        assertFalse(partial.terminalReview)
        assertEquals(listOf("Yes", "Yes, and allow running this script from /tmp", "No"), partial.choices.map { it.label })
        assertTrue(partial.shownParts().details.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertFalse(partial.shownParts().blocks.any { "above what the app can read" in it.text })

        val toolJson = """{"command":${org.json.JSONObject.quote(cmdLines.joinToString("\n"))},"description":"Run the 210-line diagnostic script"}"""
        val tool = checkNotNull(LoggedToolUse.fromToolItem("Bash", toolJson, null, null, null))

        val rebuilt = checkNotNull(
            completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = tool) { visible },
        )
        val restored = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()
        assertFalse(restored.topOffScreen)
        assertFalse(restored.terminalReview)
        assertFalse(restored.historyReviewOnly)
        assertEquals(partial.choices.map { it.label }, restored.choices.map { it.label })
        val fullCommandText = restored.shownParts().command.orEmpty()
        assertTrue(fullCommandText.contains("line-1-payload"))
        assertTrue(fullCommandText.contains("line-210-payload"))
        assertFalse(restored.shownParts().details.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertTrue(cardAnswerStillFits(restored, partial))
        assertTrue(expectedFull.contains("line-1-payload"))
    }

    @Test
    fun titleOnlyClippedClaudeBashRecoversFromSessionLog() = runBlocking {
        val cmdLines = (1..8).map { i -> "echo 'step-$i'" }
        val (_, visible) = claudeClippedBashScreen(cmdLines, description = "Short script", includeTitleAndDesc = true)
        val partial = checkNotNull(detectPrompt(visible, blocked = true, agent = "claude"))
        assertTrue(partial.topOffScreen)
        assertFalse(partial.terminalReview)

        val toolJson = """{"command":${org.json.JSONObject.quote(cmdLines.joinToString("\n"))},"description":"Short script"}"""
        val tool = checkNotNull(LoggedToolUse.fromToolItem("Bash", toolJson, null, null, null))
        val rebuilt = checkNotNull(
            completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = tool) { visible },
        )
        val restored = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()
        assertFalse(restored.topOffScreen)
        assertFalse(restored.terminalReview)
        assertTrue(rebuilt.plain.contains("Bash command"))
        assertFalse(restored.shownParts().details.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertTrue(restored.shownParts().blocks.any { it.text.contains("Short script") })
        assertTrue(restored.shownParts().command.orEmpty().contains("step-1"))
        assertTrue(restored.shownParts().command.orEmpty().contains("step-8"))
        assertTrue(cardAnswerStillFits(restored, partial))
    }

    @Test
    fun mismatchedToolLogIsRejectedAndFallbackKeepsChatButtons() = runBlocking {
        val cmdLines = (1..60).map { i -> "echo 'actual-$i'" }
        val (_, visible) = claudeClippedBashScreen(cmdLines)
        val staleTool = checkNotNull(
            LoggedToolUse.fromToolItem("Bash", """{"command":"echo 'different command'"}""", null, null, null),
        )
        assertNull(completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = staleTool) { visible })

        val wrongKindTool = checkNotNull(
            LoggedToolUse.fromToolItem("Edit", """{"command":${org.json.JSONObject.quote(cmdLines.joinToString("\n"))}}""", null, null, null),
        )
        assertNull(completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = wrongKindTool) { visible })

        val fallback = checkNotNull(detectPrompt(visible, blocked = true, agent = "claude")).forCard()
        assertTrue(fallback.topOffScreen)
        assertFalse(fallback.terminalReview)
        assertTrue(fallback.shownParts().details.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertEquals(3, fallback.choices.size)
        assertFalse(fallback.shownParts().blocks.any { "above what the app can read" in it.text })
        assertTrue(cardAnswerStillFits(fallback, detectPrompt(visible, blocked = true, agent = "claude")))
    }

    @Test
    fun clippedClaudeAskWithLoggedAskRecoversFullQuestionAndKeepsChoices() {
        val screen = listOf(
            "│ line tail of the long architecture question",
            "❯ 1. Keep modular layout",
            "  2. Merge into single module",
            "  3. Type something.",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val askJson = """{"questions":[{"question":"First paragraph explaining context.\n\nSecond paragraph ending with line tail of the long architecture question","header":"Layout","multiSelect":false,"options":[{"label":"Keep modular layout","description":"Matches current separation"},{"label":"Merge into single module","description":"Fewer files"}]}]}"""
        val ask = checkNotNull(LoggedAsk.parse(askJson))
        val reviewed = checkNotNull(withLoggedAskReview(detectPrompt(screen, blocked = true, agent = "claude"), screen, ask)).forCard()
        assertFalse(reviewed.terminalReview)
        assertEquals(listOf("Keep modular layout", "Merge into single module", "Type something."), reviewed.choices.map { it.label })
        val allText = reviewed.shownParts().blocks.joinToString("\n") { it.text }
        assertTrue(allText.contains("First paragraph explaining context."))
        assertTrue(allText.contains("Second paragraph ending with line tail"))
        assertFalse(allText.contains("above what the app can read"))
    }

    @Test
    fun scrollbackFallbackForOtherAgentsKeepsUnavailableNoteAndChatButtons() {
        val agyVisible = listOf(
            "  sample-record-205",
            "  sample-record-206",
            "  1. Yes, run command",
            "  2. No",
            "  ↑/↓ Navigate",
            "esc to cancel              Plan · Example",
        ).joinToString("\n")
        val fallback = checkNotNull(clippedDialogReview(agyVisible, "agy")).forCard()
        assertFalse(fallback.terminalReview)
        assertTrue(fallback.topOffScreen)
        assertEquals(listOf("Yes, run command", "No"), fallback.choices.map { it.label })
        val blocks = fallback.shownParts().blocks.joinToString("\n") { it.text }
        assertTrue(blocks.contains(CLIPPED_TOP_UNAVAILABLE_NOTE))
        assertFalse(blocks.contains("above what the app can read"))
        assertTrue(cardAnswerStillFits(fallback, clippedDialogReview(agyVisible, "agy")))
    }

    @Test
    fun realTallSingleAskFixtureRecoversQuestionAndDescriptionsAndAnswersInChat() = runBlocking {
        val rawJson = checkNotNull(javaClass.getResource("/fixtures/askuserquestion-tall.json")).readText()
        val inputJson = org.json.JSONObject(rawJson).getJSONObject("tool_use").getJSONObject("input").toString()
        val ask = checkNotNull(LoggedAsk.parse(inputJson))
        val q = ask.questions.single()

        val withIndicator = listOf(
            "│ How should this kind of command be handled for all agents?",
            "❯ 1. Keep ask; redirect (Rec.)",
            "     Keep asking for any piped downloaded script. I tell opencode to build",
            "     through host-dockrun instead, and add a line to the rules saying never",
            "     install toolchains on devbox2.",
            "  2. Allow official installers only",
            "     Allow just an exact list of official HTTPS installers (rustup, uv, nvm",
            "     and the like) for all agents; anything else piped to sh still asks.",
            "     Vault update, push, X pull.",
            "  3. Allow all curl | sh",
            "     Allow any downloaded script piped to a shell, for all agents. Not",
            "     recommended: it runs whatever the server sends.",
            "  4. Type something.",
            "─".repeat(72),
            "  5. Chat about this",
            "↑ 6 more lines",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")

        val rebuilt = checkNotNull(completeTallDialogStyled(withIndicator, blocked = true, version = null, ask = ask) { withIndicator })
        assertTrue(isVerifiedTallAsk(rebuilt.plain))
        val card = checkNotNull(detectPrompt(rebuilt.styled ?: rebuilt.plain, blocked = true, agent = "claude")).forCard()
        assertFalse(card.terminalReview)
        assertFalse(card.topOffScreen)
        assertTrue(card.claudeAsk)
        assertTrue(card.question.contains("opencode asked to download and run the Rust installer"))
        assertTrue(card.question.contains("How should this kind of command be handled for all agents?"))
        assertEquals(listOf("curl | sh"), card.shownParts().tabs.filter { !it.submit }.map { it.title })
        assertEquals(
            listOf("Keep ask; redirect (Rec.)", "Allow official installers only", "Allow all curl | sh", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals(q.descriptions[0], card.choices[0].description)
        assertEquals(q.descriptions[1], card.choices[1].description)
        assertEquals(q.descriptions[2], card.choices[2].description)
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        assertEquals(listOf("down", "down", "enter"), menuKeys(card, card.choices[2]))
        assertTrue(card.isClaudeWriteInChoice(card.choices[3]))

        // Also cover viewport clip with NO "↑ N more lines" row above the footer.
        val withoutIndicator = withIndicator.lines().filterNot { it == "↑ 6 more lines" }.joinToString("\n")
        val rebuiltNoInd = checkNotNull(completeTallDialogStyled(withoutIndicator, blocked = true, version = null, ask = ask) { withoutIndicator })
        val cardNoInd = checkNotNull(detectPrompt(rebuiltNoInd.styled ?: rebuiltNoInd.plain, blocked = true, agent = "claude")).forCard()
        assertFalse(cardNoInd.terminalReview)
        assertTrue(cardNoInd.question.contains("opencode asked to download and run the Rust installer"))
        assertEquals(q.labels, cardNoInd.choices.take(3).map { it.label })
        assertEquals(q.descriptions, cardNoInd.choices.take(3).map { it.description })

        // And when log review is evaluated directly without history reconstruction, full choices + descriptions stay live.
        val directReview = checkNotNull(withLoggedAskReview(detectPrompt(withoutIndicator, blocked = true, agent = "claude"), withoutIndicator, ask)).forCard()
        assertFalse(directReview.terminalReview)
        assertTrue(directReview.question.contains("opencode asked to download and run the Rust installer"))
        assertEquals(q.labels, directReview.choices.take(3).map { it.label })
        assertEquals(q.descriptions, directReview.choices.take(3).map { it.description })
        assertTrue(directReview.isClaudeWriteInChoice(directReview.choices[3]))
    }

    @Test
    fun tallFourQuestionClaudeMenuRecoversActiveStepAndDescriptionsInChat() = runBlocking {
        val qs = (1..4).map { idx ->
            val longQ = "Step $idx detailed rationale spanning multiple wrapped sentences so the dialog exceeds phone viewport height cleanly while preserving unique context for section $idx. How should step $idx proceed?"
            val o1Desc = "Primary path for step $idx preserving full guardrails and container checks across builds."
            val o2Desc = "Secondary fallback for step $idx queuing non-blocking work behind approval."
            val o3Desc = "Strict abort for step $idx requiring explicit operator sign-off."
            """{"header":"Step$idx","question":${org.json.JSONObject.quote(longQ)},"multiSelect":false,"options":[{"label":"Proceed S$idx","description":${org.json.JSONObject.quote(o1Desc)}},{"label":"Defer S$idx","description":${org.json.JSONObject.quote(o2Desc)}},{"label":"Hold S$idx","description":${org.json.JSONObject.quote(o3Desc)}}]}"""
        }
        val multiJson = """{"questions":[${qs.joinToString(",")}]}"""
        val ask = checkNotNull(LoggedAsk.parse(multiJson))

        for (step in listOf(1, 2, 3)) {
            val clippedStepScreen = listOf(
                "│ unique context for section $step. How should step $step proceed?",
                "  1. Proceed S$step",
                "     Primary path for step $step preserving full guardrails and container",
                "     checks across builds.",
                "❯ 2. Defer S$step",
                "     Secondary fallback for step $step queuing non-blocking work behind",
                "     approval.",
                "  3. Hold S$step",
                "     Strict abort for step $step requiring explicit operator sign-off.",
                "  4. Type something.",
                "─".repeat(72),
                "  5. Chat about this",
                "↑ 8 more lines",
                "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
            ).joinToString("\n")
            val rebuilt = checkNotNull(completeTallDialogStyled(clippedStepScreen, blocked = true, version = null, ask = ask) { clippedStepScreen })
            val card = checkNotNull(detectPrompt(rebuilt.styled ?: rebuilt.plain, blocked = true, agent = "claude")).forCard()
            assertFalse("step $step", card.terminalReview)
            assertTrue("step $step", card.question.contains("Step $step detailed rationale"))
            assertEquals("step $step", listOf("Step1", "Step2", "Step3", "Step4", "Submit"), card.shownParts().tabs.map { it.title })
            assertEquals("step $step", "Step$step", card.shownParts().tabs.single { it.current }.title)
            assertEquals("step $step", ask.questions[step - 1].labels, card.choices.take(3).map { it.label })
            assertEquals("step $step", ask.questions[step - 1].descriptions, card.choices.take(3).map { it.description })
            assertEquals("step $step", "2", card.selected)
            assertEquals("step $step", listOf("up", "enter"), menuKeys(card, card.choices[0]))
            assertEquals("step $step", listOf("enter"), menuKeys(card, card.choices[1]))
        }
    }
}
