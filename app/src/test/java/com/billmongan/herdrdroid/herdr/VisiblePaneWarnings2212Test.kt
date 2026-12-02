package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test

private fun capture2212(name: String): String = checkNotNull(
    VisiblePaneWarnings2212Test::class.java.getResourceAsStream("/warnings-2212/$name.txt"),
) { "Missing fixture: $name" }.bufferedReader().use { it.readText() }

class VisiblePaneWarnings2212Test {
    @Test fun claudeLoginAndStartupHookAtBothWidths() {
        for (width in listOf("134", "60")) {
            val screen = capture2212("claude-warnings-$width")
            val warnings = visiblePaneWarnings("claude", screen)
            assertEquals(2, paneWarningCount("claude", screen))
            assertEquals("Renew login", paneWarningGuidance("claude", warnings[0])?.label)
            assertTrue(warnings[1].contains("The startup hook reported an error."))
            assertTrue(paneWarningGuidance("claude", warnings[1])?.instruction.orEmpty().contains("/hooks"))
        }
    }

    @Test fun realClaudeHookWarningKeepsItsNonBreakingSpace() {
        val screen = capture2212("claude-warnings-captured-134")
        assertTrue(screen.contains("⎿ \u00a0SessionStart:startup hook failed"))
        val warnings = visiblePaneWarnings("claude", screen)
        assertEquals(2, warnings.size)
        assertEquals("Review hooks", paneWarningGuidance("claude", warnings.last())?.label)
        assertEquals("/hooks", paneWarningCommand("claude", warnings.last()))
    }

    @Test fun claudeLoginSupportsMinutesAndThreeScreenRows() {
        for ((quantity, unit) in listOf(1 to "minute", 15 to "minutes")) {
            val warning = "⚠ Your login expires in $quantity $unit · run /login to renew"
            val screen = "⚠ Your login expires in\n $quantity $unit · run\n /login to renew"
            assertEquals(listOf(warning), visiblePaneWarnings("claude", screen))
            assertEquals("/login", paneWarningCommand("claude", warning))
            assertTrue(visiblePaneWarnings("claude", screen.replace(" · run\n", " · run\n\n")).isEmpty())
        }
    }

    @Test fun museUsageKeepsTheResetTimeAcrossThreeScreenRows() {
        val screen = "⚠ Usage exhausted (last reported) ·\n 5h: 0% left · resets\n 12:59 PM · /usage"
        val expected = "⚠ Usage exhausted (last reported) · 5h: 0% left · resets 12:59 PM · /usage"
        assertEquals(listOf(expected), visiblePaneWarnings("muse", screen))
        assertEquals("/usage", paneWarningCommand("muse", expected))
        assertTrue(visiblePaneWarnings("muse", screen.replace(" resets\n", " resets\n\n")).isEmpty())
    }

    @Test fun claudeLoginOnlyUsesItsCurrentWarningAndVerifiedEmptyComposer() {
        val screen = capture2212("claude-warnings-134")
        val warning = visiblePaneWarnings("claude", screen).first()
        val pane = Pane("p1", "tab", "workspace", "claude", Status.IDLE, "", "/work/fixture", scrollOffset = 0)
        assertEquals("/login", checkedWarningCommand(pane, screen, warning))
        val hook = visiblePaneWarnings("claude", screen)[1]
        assertEquals("/hooks", checkedWarningCommand(pane, screen, hook))
        assertNull(checkedWarningCommand(pane, screen.replace("❯", "❯ keep this draft"), hook))
        assertNull(checkedWarningCommand(pane.copy(status = Status.WORKING), screen, warning))
        assertNull(checkedWarningCommand(pane, screen.replace("❯", "❯ keep this draft"), warning))
        assertNull(checkedWarningCommand(pane, screen.replace("2 days", "1 day"), warning))
        assertNull(checkedWarningCommand(pane.copy(scrollOffset = 1), screen, warning))
    }

    @Test fun exhaustedMuseKeepsItsResetTimeAtBothWidths() {
        for (width in listOf("134", "60")) {
            val screen = capture2212("muse-usage-$width")
            val message = visiblePaneWarnings("muse", screen).single()
            assertEquals(1, paneWarningCount("muse", screen))
            assertTrue(message.contains("resets 12:59 PM"))
            assertEquals("Check usage", paneWarningGuidance("muse", message)?.label)
            val pane = Pane("p1", "tab", "workspace", "muse", Status.DONE, "", "/work/fixture", scrollOffset = 0)
            assertEquals("/usage", checkedWarningCommand(pane, screen, message))
            assertNull(checkedWarningCommand(pane, screen.replace("❯", "❯ unfinished text"), message))
            assertNull(checkedWarningCommand(pane, screen.replace("12:59", "1:59"), message))
            assertNull(checkedWarningCommand(pane.copy(status = Status.NEEDS_YOU), screen, message))
        }
    }

    @Test fun vibeOnlyBadgesNinetyFivePercentOrMoreOnTheActualFooter() {
        val screen = capture2212("vibe-usage-134")
        assertEquals(listOf("Vibe usage: 99%."), visiblePaneWarnings("vibe", screen))
        assertEquals(1, paneWarningCount("vibe", screen.replace("99%", "95%")))
        assertNull(paneWarningCount("vibe", screen.replace("99%", "94%")))
        assertNull(paneWarningCount("vibe", screen + "\n unrelated output"))
    }

    @Test fun vibeRecognizesItsFullStartupAtBothWidths() {
        for (width in listOf("134", "60")) {
            val screen = capture2212("vibe-startup-captured-$width")
            if (width == "134") assertTrue(screen.contains("Mistral Vibe v3.1.5"))
            assertTrue(screen.contains("Vibe Pro plan"))
            assertEquals(99.0, vibeFooterUsage(screen).single().usedPercent, 0.0)
            assertEquals(listOf("Vibe usage: 99%."), visiblePaneWarnings("vibe", screen))
            assertEquals(1, paneWarningCount("vibe", screen.replace("99%", "95%")))
            assertNull(paneWarningCount("vibe", screen.replace("99%", "94%")))
            assertNull(paneWarningCount("vibe", screen + "\nNew output"))
        }
    }

    @Test fun hermesUsesReadOnlyUpdateGuidanceAtThreeSizes() {
        for (width in listOf("134", "60", "60x21")) {
            val screen = capture2212("hermes-update-$width")
            val message = visiblePaneWarnings("hermes", screen).single()
            assertEquals(1, paneWarningCount("hermes", screen))
            assertTrue(paneWarningGuidance("hermes", message)?.instruction.orEmpty().contains("a separate shell"))
        }
    }

    @Test fun modelRetirementShowsOneWarningAtAllThreeSizes() {
        val pane = Pane("p1", "tab", "workspace", "claude", Status.IDLE, "", "/work/fixture", scrollOffset = 0)
        val expected = "⚠ Sonnet 4.5 retires on Feb 19. Use /model to switch."
        for (size in listOf("134x47", "60x21", "60x47")) {
            val screen = capture2212("claude-model-retirement-$size")
            assertEquals(size, listOf(expected), visiblePaneWarnings("claude", screen))
            assertEquals(size, 1, paneWarningCount("claude", screen))
            assertEquals(size, "Choose model", paneWarningGuidance("claude", expected)?.label)
            assertEquals(size, "/model", checkedWarningCommand(pane, screen, expected))
            assertEquals(size, "/model", checkedWarningCommand(pane.copy(status = Status.DONE), screen, expected))
        }
        assertNull(paneWarningCount("claude", expected.removePrefix("⚠ ")))
        assertNull(paneWarningCount("omp", expected))
    }

    @Test fun claudeRetirementWithAnImpossibleDateIsNotAWarningOrACommand() {
        // codex REVIEW2213LW bd37b2fd BLOCK 2: a marked lookalike with a made-up month or day.
        val pane = Pane("p1", "tab", "workspace", "claude", Status.IDLE, "", "/work/fixture", scrollOffset = 0)
        val screen = capture2212("claude-model-retirement-60x21")
        for (date in listOf("Zzz 19", "Foo 5", "Feb 30", "Feb 31", "Apr 31", "Nov 31", "Jan 0", "Jan 32", "Dec 99", "Feb 00", "Mar 05")) {
            val warning = "⚠ Sonnet 4.5 retires on $date. Use /model to switch."
            assertNull(date, paneWarningCommand("claude", warning))
            assertNull(date, paneWarningGuidance("claude", warning))
            assertNull(date, checkedWarningCommand(pane, screen.replace("Feb 19", date), warning))
            assertTrue(date, visiblePaneWarnings("claude", screen.replace("Feb 19", date)).isEmpty())
        }
        for (date in listOf("Feb 19", "Feb 29", "Jan 31", "Apr 30", "Dec 1", "Sep 9")) {
            assertEquals(date, "/model", paneWarningCommand("claude", "⚠ Sonnet 4.5 retires on $date. Use /model to switch."))
        }
    }

    @Test fun chooseModelRejectsChangedWarningAndUnsafeComposer() {
        val screen = capture2212("claude-model-retirement-60x21")
        val warning = visiblePaneWarnings("claude", screen).single()
        val pane = Pane("p1", "tab", "workspace", "claude", Status.IDLE, "", "/work/fixture", scrollOffset = 0)
        val changed = screen.replace("Feb 19", "Feb 20")
        assertEquals(1, paneWarningCount("claude", changed))
        assertNull("changed warning", checkedWarningCommand(pane, changed, warning))
        assertNull("missing warning", checkedWarningCommand(pane, screen.lines().drop(2).joinToString("\n"), warning))
        assertNull("draft", checkedWarningCommand(pane, screen.replace("❯", "❯ keep this draft"), warning))
        assertNull("scrollback", checkedWarningCommand(pane.copy(scrollOffset = 1), screen, warning))
        for (status in listOf(Status.WORKING, Status.NEEDS_YOU, Status.UNKNOWN)) {
            assertNull(status.name, checkedWarningCommand(pane.copy(status = status), screen, warning))
        }

        val working = screen.trimEnd() + "\n  esc to interrupt\n"
        assertTrue(composerFooterSaysWorking(working))
        assertEquals("", inputLineOf(working, "claude"))
        assertNull("working footer", checkedWarningCommand(pane, working, warning))

        val panel = """
            ┌──────────────────────┐
            │ Status               │
            │ Model   sample       │
            │ Esc to close         │
            └──────────────────────┘
        """.trimIndent()
        val withPanel = screen.replace("\n\n", "\n\n$panel\n\n")
        assertEquals("", inputLineOf(withPanel, "claude"))
        assertNotNull(infoPanelOn("claude", withPanel))
        assertNull("open panel", checkedWarningCommand(pane, withPanel, warning))

        // A compact exit dialog leaves the empty composer inside the input reader's row window.
        val question = """
            |${"▔".repeat(56)}
            |  Background work is running
            |  The following will stop when you exit:
            |  shell · Run the sample test service
            |  ❯ 1. Exit and stop tasks
            |    2. Move to background and exit
            |    3. Stay
            |  Enter to confirm · Esc to cancel
        """.trimMargin()
        val withQuestion = screen.trimEnd() + "\n\n" + question
        assertEquals("", inputLineOf(withQuestion, "claude"))
        assertEquals(listOf(warning), visiblePaneWarnings("claude", withQuestion))
        assertNull(composerDraftOf(withQuestion, "claude"))
        assertNull(infoPanelOn("claude", withQuestion))
        assertTrue(!composerFooterSaysWorking(withQuestion))
        assertNotNull(detectPrompt(withQuestion, blocked = false, agent = "claude"))
        assertNull("open question", checkedWarningCommand(pane, withQuestion, warning))
    }

    @Test fun ompCancelledAskShowsOneCanonicalWarningAndManualRetryAtAllThreeSizes() {
        val expected = "⚠ Ask Ask input was cancelled F5 to retry"
        val guidance = WarningGuidance("Review retry", "Press F5 in Oh My Pi if the cancelled Ask is still on screen.")
        for (size in listOf("134x47", "60x21", "60x47")) {
            val screen = capture2212("omp-ask-cancelled-$size")
            assertEquals(size, listOf(expected), visiblePaneWarnings("omp", screen))
            assertEquals(size, 1, paneWarningCount("omp", screen))
            assertEquals(size, guidance, paneWarningGuidance("omp", expected))
            assertNull(size, paneWarningCommand("omp", expected))
        }
        val wrapped = "⚠ Ask\n\tAsk input was cancelled\n  F5 to retry"
        assertEquals(guidance, paneWarningGuidance("omp", wrapped))
        assertNull(paneWarningCommand("omp", wrapped))
        assertEquals(listOf(expected), visiblePaneWarnings("omp", "$wrapped\n$expected"))
        assertEquals(listOf(expected), visiblePaneWarnings("omp", expected))
    }

    @Test fun ompRejectsIncompleteOrUnrelatedRetryText() {
        val screen = capture2212("omp-ask-cancelled-60x21")
        assertNull("blank separator", paneWarningCount("omp", screen.replace("  F5", "\n  F5")))
        assertNull("no retry line", paneWarningCount("omp", screen.replace("  F5 to retry", "")))
        assertNull("unrelated text", paneWarningCount("omp", screen.replace("Ask input was cancelled", "New output")))
        assertNull("wrong agent", paneWarningCount("claude", screen))
    }

    @Test fun reportsOnlyAgentSpecificUpdateAndRetrySignatures() {
        val openCode = capture2212("opencode-update-reconstructed")
        val omp = capture2212("omp-retry-reconstructed")
        assertEquals(1, paneWarningCount("opencode-example", openCode))
        assertTrue(paneWarningGuidance("opencode", visiblePaneWarnings("opencode", openCode).single())
            ?.instruction.orEmpty().contains("/update"))
        assertEquals(1, paneWarningCount("omp", omp))
        assertNull(paneWarningCommand("opencode", openCode.trim()))
        assertNull(paneWarningCommand("omp", omp.trim()))
        assertTrue(paneWarningGuidance("omp", visiblePaneWarnings("omp", omp).single())
            ?.instruction.orEmpty().contains("F5"))
        assertNull(paneWarningCount("hermes", omp))
        assertNull(paneWarningCount("omp", "I pressed F5 to retry."))
        assertNull(paneWarningCount("claude", "Your login expires in 2 days · run /login to renew"))
    }
}

class NeedsYou2212Test {
    @Test fun aliasesWakeAndPromoteRealKiroAndCopilotDialogs() {
        val cases = mapOf(
            "kiro-cli" to "kiro-trust-60",
            "github-copilot" to "copilot-hook-permission-60",
            "gh-copilot" to "copilot-hook-permission-60",
        )
        for ((agent, name) in cases) {
            val frame = capture2212(name)
            val pane = Pane("p1", "tab", "workspace", agent, Status.DONE, "", "/work/fixture")
            val marked = markScreenNeedsYou(listOf(pane), mapOf(pane.id to frame)).single()
            assertEquals(agent, Status.NEEDS_YOU, marked.status)
            assertEquals(agent, Status.DONE, marked.screenNeedsYouFrom)
            assertTrue(agent, Regex(requireNotNull(screenWakeRegex(agent))).containsMatchIn(frame))
        }
    }

    @Test fun alternateGrokBuildChannelKeepsTrustDialogCurrent() {
        val frame = capture2212("grok-trust-134").replace("[stable]", "[nightly]")
        assertTrue(frame.contains("[nightly]"))
        assertEquals("a folder trust dialog is open", extraScreenNeedsYouReason(frame, "grok"))
    }

    @Test fun shortenedKiroTrustFooterRemainsCurrent() {
        val frame = capture2212("kiro-trust-60").replace(
            "esc to exit · ↑↓ to navigate · ↵ to select", "esc exit · ↑↓ navigate · ↵ select",
        )
        assertTrue(frame.contains("esc exit · ↑↓ navigate · ↵ select"))
        assertEquals("a workspace trust dialog is open", extraScreenNeedsYouReason(frame, "kiro"))
        assertNull(extraScreenNeedsYouReason(frame + "\n❯ New prompt", "kiro"))
    }

    @Test fun clippedOpenCodeFormMayEndWithItsNativeCommandHint() {
        val frame = capture2212("opencode-question-tab1-60x21").trimEnd() + "\nctrl+p commands"
        assertTrue(hasOpenCodeClippedForm(frame))
        assertTrue(!hasOpenCodeClippedForm(frame + "\nNew output"))
    }

    @Test fun statusPromotesCapturedDialogsWithoutChangingTheSendStatus() {
        val shapes = listOf(
            Triple("grok", "plan-approval", Status.WORKING) to listOf("134", "60", "60x21"),
            Triple("grok", "trust", Status.IDLE) to listOf("134", "60"),
            Triple("kiro", "trust", Status.IDLE) to listOf("134", "60"),
            Triple("agy", "file-access", Status.DONE) to listOf("134", "60", "60x21"),
            Triple("copilot", "hook-permission", Status.WORKING) to listOf("134", "60", "60x21"),
            Triple("pi", "gate", Status.WORKING) to listOf("134", "60", "60x21"),
            Triple("opencode", "question-tab1", Status.DONE) to listOf("60x21"),
        )
        for ((case, widths) in shapes) for (width in widths) {
            val (agent, shape, status) = case
            val key = "$agent-$shape-$width"
            val pane = Pane("p1", "tab", "workspace", agent, status, "", "/work/fixture")
            val frame = capture2212(key)
            val marked = markScreenNeedsYou(listOf(pane), mapOf(pane.id to frame)).single()
            assertEquals(key, Status.NEEDS_YOU, marked.status)
            assertEquals(key, status, marked.screenNeedsYouFrom)
            assertTrue(key, Regex(requireNotNull(screenWakeRegex(agent))).containsMatchIn(frame))
            assertEquals(pane, markScreenNeedsYou(listOf(pane), mapOf(pane.id to "Ordinary chat output")).single())
        }
    }

    @Test fun aCompleteOpenCodeFormUsesItsNativeParserBeforeClippedFallback() {
        for (width in listOf("134", "60")) {
            assertTrue(!hasOpenCodeClippedForm(capture2212("opencode-question-tab1-$width")))
        }
        assertTrue(hasOpenCodeClippedForm(capture2212("opencode-question-tab1-60x21")))
    }

    @Test fun paddedGrokTrustFrameKeepsBothChoicesInScope() {
        val screen = capture2212("grok-trust-134")
        val rows = screen.trimEnd().lines()
        assertTrue(rows.lastIndex - rows.indexOfLast { it.contains("Yes, proceed") } > 21)
        assertEquals("a folder trust dialog is open", extraScreenNeedsYouReason(screen, "grok"))
    }

    @Test fun oldGrokAndKiroDialogsAboveNewOutputDoNotPromoteThePane() {
        for (width in listOf("134", "60")) {
            val grokPlan = capture2212("grok-plan-approval-$width") + "\nNew conversation output"
            val grokTrust = capture2212("grok-trust-$width") + "\n❯ New prompt"
            val kiroTrust = capture2212("kiro-trust-$width") + "\n❯ New prompt"
            assertNull(extraScreenNeedsYouReason(grokPlan, "grok"))
            assertNull(extraScreenNeedsYouReason(grokTrust, "grok"))
            assertNull(extraScreenNeedsYouReason(kiroTrust, "kiro"))
        }
    }

    @Test fun aProbeDoesNotPromoteNewHarnessStates() {
        val pane = Pane("p1", "tab", "workspace", "agy", Status.DONE, "", "/work/fixture", tabLabel = "probe-sample")
        assertEquals(pane, markScreenNeedsYou(listOf(pane), mapOf(pane.id to capture2212("agy-file-access-60x21"))).single())
    }
}
