package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** Card hd2213-agy-blocked: the agy "Create file" dialog, and the file access dialog, as a question card. */
class AgyCreateFile2213Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/agy/captured-2.2.13-live/$name")).readText()

    private val create = res("create-file.txt")
    private val access = res("file-access.txt")

    private fun pane(status: Status) = Pane("p1", "tab", "w1", "agy", status, "", "/fixture", tabLabel = "agy")

    private fun assertTerminalFileReview(screen: String) {
        val prompt = checkNotNull(detectPrompt(screen, true, "agy")) { screen }
        assertTrue(prompt.question, prompt.agyFileAccess)
        assertTrue(prompt.question, prompt.terminalReview)
        assertTrue(prompt.choices.toString(), prompt.choices.isEmpty())
    }

    @Test fun tasksChipCanStandAloneOrPrecedeNeedsYou() {
        val footer = "esc to cancel   Gemini Neon · high · 1 task(s) · /tasks"
        for (screen in listOf(create, access)) {
            val body = screen.substringBeforeLast("esc to cancel").replace("/home/user/scratch/probe-other", "/work/example")
            for (tail in listOf("", " · ⚑ 1 needs you · alt+[ agents")) {
                val p = checkNotNull(detectPrompt(body + footer + tail, true, "agy"))
                assertEquals(listOf("1", "2", "3", "esc"), p.choices.map { it.keys })
                assertFalse(p.terminalReview)
            }
            assertTerminalFileReview(body + footer.dropLast(1))
            assertTerminalFileReview(body + footer + " from a quoted dialog")
        }
    }

    @Test fun orchestratorFooterWithOrWithoutSubagentsNamesTheModel() {
        assertEquals("Orchestrator · Gemini 4 Neon · high",
            footerModel("agy", "esc to cancel   Orchestrator · Gemini 4 Neon · high"))
        assertEquals("Orchestrator · Gemini 4 Neon · high",
            footerModel("agy", "? for shortcuts   Orchestrator · Gemini 4 Neon · high · 1 subagent(s)"))
    }

    @Test fun anUnknownOrchestratorShapeIsNotReadAsAModel() {
        assertNull(footerModel("agy", "esc to cancel   Orchestrator · mystery"))
        assertNull(footerModel("agy", "esc to cancel   Orchestrator · a · b · c · d"))
        assertNull(footerModel("agy", "esc to cancel   Orchestrator · Gemini 4 Neon · high · extra"))
    }

    @Test fun createFileDialogHasThreeOptionsAndKeys() {
        val prompt = checkNotNull(detectPrompt(create, true, "agy"))
        assertEquals("Allow creation of this file?", prompt.question)
        assertEquals(listOf("Yes, allow creation", "Yes, and always allow non-workspace access",
            "No, deny creation", "Cancel"), prompt.choices.map { it.label })
        assertEquals(listOf("1", "2", "3", "esc"), prompt.choices.map { it.keys })
        assertEquals(listOf(listOf("1"), listOf("2"), listOf("3"), listOf("esc")),
            prompt.choices.map { menuKeys(prompt, it) })
        assertEquals("1", prompt.selected)
        assertFalse(prompt.terminalReview)
        val text = prompt.parts!!.blocks.joinToString("\n") { it.text }
        assertTrue(text, "/home/user/scratch/probe-other/created-probe.txt" in text)
        assertTrue(text, "Reason: policy: no objection; agy rules decide" in text)
        assertTrue(text, "1  +  hello" in text)
    }

    @Test fun fileAccessLiveCaptureStillHasThreeOptionsAndKeys() {
        val prompt = checkNotNull(detectPrompt(access, true, "agy"))
        assertEquals("Allow access to this file?", prompt.question)
        assertEquals(listOf("1", "2", "3", "esc"), prompt.choices.map { it.keys })
        assertEquals(listOf(listOf("1"), listOf("2"), listOf("3"), listOf("esc")),
            prompt.choices.map { menuKeys(prompt, it) })
        assertFalse(prompt.terminalReview)
    }

    @Test fun detectPromptUsesTheCreateCardForAgy() {
        val prompt = checkNotNull(detectPrompt(create, true, "agy"))
        assertEquals("Allow creation of this file?", prompt.question)
        assertEquals(4, prompt.choices.size)
    }

    @Test fun createDialogShowsNeedsYouWhateverHerdrSays() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) {
            val shown = markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to create)).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(s, shown.sendStatus)
        }
    }

    @Test fun createDialogWithBareNavigateHintAlsoParses() {
        val bare = create.replace("↑/↓ Navigate · f full diff", "↑/↓ Navigate")
        assertFalse(checkNotNull(agyFileAccess(bare)).terminalReview)
    }

    @Test fun createDialogWithChangedChoiceLabelFallsBackToTerminalReview() {
        assertTerminalFileReview(create.replace("3. No, deny creation", "3. No, deny the creation"))
    }

    @Test fun changedOrMissingTitleCannotReachTheGenericNumberedMenu() {
        for (title in listOf("New file", "")) assertTerminalFileReview(create.replace("Create file", title))
        assertTerminalFileReview(access.replace("File access", "Read request"))
    }

    @Test fun changedRuleCannotReachTheGenericNumberedMenu() {
        assertTerminalFileReview(create.lineSequence().filterNot { it.startsWith("──") }.joinToString("\n"))
    }

    @Test fun changedHintOrFooterCannotReachTheGenericNumberedMenu() {
        assertTerminalFileReview(create.replace("↑/↓ Navigate · f full diff", "↑/↓ Move · f full diff"))
        assertTerminalFileReview(create.replace("esc to cancel", "press Esc to back out"))
        assertTerminalFileReview(create.substringBefore("esc to cancel"))
    }

    @Test fun displacedOrChangedQuestionCannotReachTheGenericNumberedMenu() {
        assertTerminalFileReview(create.replace("Allow creation of this file?", "Allow creation of this file?\nChoose one:"))
        assertTerminalFileReview(access.replace("Allow access to this file?", "Allow the requested read?"))
    }

    @Test fun malformedChoiceRunCannotReachTheGenericNumberedMenu() {
        assertTerminalFileReview(create.replace("> 1. Yes, allow creation", "> 1) Yes, allow creation"))
        assertTerminalFileReview(create.lineSequence().filterNot { "3. No, deny creation" in it }.joinToString("\n"))
    }

    private fun twoRowCreateScreen() = """
        Create file
        ────────────────────────────────

        Reason: sample policy text
        /data/demo/work/notes/sample.json  +1
          1  +  {"a": 1, "b":
                "wrapped row"}

        Allow creation of this file?
        > 1. Yes, allow creation
          2. No, deny creation

          ↑/↓ Navigate · f full diff
        esc to cancel                    Gemini Neon · high · ⚑ 1 needs you · alt+[ agents
    """.trimIndent()

    /**
     * hd236-agy-file cause 1: the two-row form (first and last label only) is a real card,
     * with the digits from its rows: No is 2 here, 3 there.
     */
    @Test fun twoRowCreateDialogIsACardWithDigitKeys() {
        val card = checkNotNull(agyFileAccess(twoRowCreateScreen()))
        assertFalse(card.terminalReview)
        assertEquals("Allow creation of this file?", card.question)
        assertEquals(listOf("Yes, allow creation", "No, deny creation", "Cancel"), card.choices.map { it.label })
        assertEquals(listOf("1", "2", "esc"), card.choices.map { it.keys })
        assertEquals("1", card.selected)
        assertEquals(listOf("1"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("2"), menuKeys(card, card.choices[1]))
        assertEquals(listOf("esc"), menuKeys(card, card.choices[2]))
    }

    /**
     * hd236-agy-file cause 3: herdr may report agy as done or idle while the two-row box
     * waits (title says 1 needs you). The card shows then, with working buttons.
     */
    @Test fun twoRowCreateDialogShowsNeedsYouWhateverHerdrSays() {
        for (st in listOf(Status.DONE, Status.IDLE, Status.WORKING)) {
            val shown = markScreenNeedsYou(listOf(pane(st)), mapOf("p1" to twoRowCreateScreen())).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(st, shown.sendStatus)
            assertTrue(checkNotNull(detectPrompt(twoRowCreateScreen(), true, "agy")).choices.isNotEmpty())
        }
    }

    @Test fun allThreeChoiceLabelsClippedStillStaysInTerminalReview() {
        val clippedCreate = create.replace("Yes, allow creation", "Yes, al")
            .replace("Yes, and always allow non-workspace access", "Yes, and al")
            .replace("No, deny creation", "No, de")
        assertTerminalFileReview(clippedCreate)
        val clippedAccess = access.replace("Yes, allow access", "Yes, al")
            .replace("Yes, and always allow non-workspace access", "Yes, and al")
            .replace("No, deny access", "No, de")
        assertTerminalFileReview(clippedAccess)
        // Never the generic numbered menu: no generic choices, and the file marker is set.
        val prompt = checkNotNull(detectPrompt(clippedCreate, true, "agy"))
        assertTrue(prompt.agyFileAccess)
        assertTrue(prompt.choices.isEmpty())
    }

    /**
     * hd236-agy-file cause 4: after No, agy prints the declined screen. That is NOT a
     * question: no card, no recommendation request.
     */
    @Test fun declinedCreateScreenIsNotAQuestion() {
        val declined = """
            Create file
              ⎿  User declined the tool call

              ⎿  Interrupted · What should Antigravity CLI do instead?
            ────────────────────────────────────────────────────────────────────────────────
            >
            ────────────────────────────────────────────────────────────────────────────────
            ? for shortcuts   Gemini Neon · high
        """.trimIndent()
        assertNull(agyFileAccess(declined))
        assertNull(detectPrompt(declined, true, "agy"))
    }

    @Test fun captureWithoutTheLiveStatusChipOrFocusRowHasNoAnswerButtons() {
        // A trimmed or quoted copy of a complete dialog lacks the right-aligned status chip or the focus row.
        assertTerminalFileReview(create.replace(Regex("esc to cancel\\s{2,}\\S.*"), "esc to cancel"))
        assertTerminalFileReview(access.replace(Regex("esc to cancel\\s{2,}\\S.*"), "esc to cancel"))
        assertTerminalFileReview(create.replace("> 1. Yes, allow creation", "  1. Yes, allow creation"))
        assertTerminalFileReview(create.replace("  2. Yes, and always", "> 2. Yes, and always"))
    }

    @Test fun anArbitraryFooterSuffixOrASecondFocusMarkerHasNoAnswerButtons() {
        // codex REREVIEW2213AGYB 047ae50c BLOCK 1: only the exact "Orchestrator · model · effort" chip and exactly one focus count.
        val chip = Regex("esc to cancel\\s{2,}\\S.*")
        for (dialog in listOf(create, access)) {
            for (suffix in listOf("annotation: copied from an old log", "Orchestrator", "Orchestrator · Gemini 4 Neon",
                "Orchestrator · Gemini 4 Neon · high · extra", "a · b · c · d")) {
                assertTerminalFileReview(dialog.replace(chip, "esc to cancel   $suffix"))
            }
        }
        assertTerminalFileReview(create.replace("  2. Yes, and always", "> 2. Yes, and always"))
        assertTerminalFileReview(access.replace(Regex("(?m)^ {2}3\\. "), "> 3. "))
        // The exact chip with one focus still gets buttons.
        assertEquals(4, checkNotNull(detectPrompt(create, true, "agy")).choices.size)
    }

    @Test fun clippedCreateDestinationIsTerminalReviewWithOrWithoutChangeCounts() {
        for (marker in listOf("…", "...")) {
            for (count in listOf("", "  +1", "  +1 -2")) {
                assertTerminalFileReview(create.replace(Regex("/home/user\\S+\\s+\\+1"), "/work/fixture$marker$count"))
            }
        }
    }

    @Test fun clippedAccessDestinationIsTerminalReview() {
        for (marker in listOf("…", "...")) {
            assertTerminalFileReview(access.replace(Regex("Read: /home/user\\S+"), "Read: /work/$marker/fixture"))
        }
    }

    @Test fun createDialogWithoutPathIsTerminalReview() {
        val odd = create.replace(Regex("/home/user\\S+\\s+\\+1"), "created-probe.txt")
        assertTerminalFileReview(odd)
    }

    @Test fun answeredCreateDialogScrolledAboveNewOutputIsNotAQuestion() {
        val later = create + "\n  Created the file.\n> \n\nesc to cancel   Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(later))
        assertNull(detectPrompt(later, true, "agy"))
        assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to later)).single().status)
    }

    @Test fun staleFileQuestionDoesNotClaimANewerMenu() {
        val later = create + "\nChoose a response:\n> 1. Continue\n  2. Wait\n  3. Stop\n"
        val prompt = detectPrompt(later, true, "agy")
        assertFalse(prompt?.agyFileAccess == true)
        assertFalse(prompt?.choices.orEmpty().any { it.label.contains("allow", ignoreCase = true) })
    }

    @Test fun declinedCreateDialogIsNotAQuestion() {
        val declined = "Create file\n  ⎿  User declined the tool call\n\n  ⎿  Interrupted · What should Antigravity CLI do instead?\n" +
            "─".repeat(80) + "\n>\n" + "─".repeat(80) + "\n? for shortcuts   Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(declined))
    }

    @Test fun workingScreenIsNotAQuestion() {
        val working = "Thinking about the change\n" + "─".repeat(80) + "\n>\n" + "─".repeat(80) +
            "\nesc to cancel" + " ".repeat(40) + "Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(working))
        assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to working)).single().status)
    }

    @Test fun wakeRegexCoversTheCreateQuestion() {
        val rx = WakePattern("agy")
        assertTrue(rx.containsMatchIn("Allow creation of this file?"))
        assertTrue(rx.containsMatchIn("Allow access to this file?"))
        assertEquals("a file access or create approval is open", extraScreenNeedsYouReason(create, "agy"))
        assertEquals("a file access or create approval is open", extraScreenNeedsYouReason(twoRowCreateScreen(), "agy"))
    }
}
