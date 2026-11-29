package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
