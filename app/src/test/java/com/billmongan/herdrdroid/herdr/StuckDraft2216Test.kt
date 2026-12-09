package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.16 Addendum 3: a stuck unsent draft in any harness's composer (including Vibe) is detected as
 * a draft and never turns into a bogus or unrenderable question card, while real questions remain
 * unaffected and truly unrenderable questions show visible terminal lines in fallback review cards.
 */
class StuckDraft2216Test {
    private val esc = "\u001B"
    private fun res(path: String): String =
        checkNotNull(javaClass.getResource(path)) { path }.readText().replace("\r", "")

    @Test
    fun vibeStuckDraftIsDetectedAndNeverParsedOrShownAsQuestionCard() {
        val stuck = "$esc[0m" + res("/fixtures/vibe-stuck-draft.ansi")
        val draft = checkNotNull(stuckComposerDraft(stuck, "vibe"))
        assertTrue(draft.text.contains("Check why the smoke test timed out"))
        assertTrue(draft.text.contains("1. Inspect server-a build output"))
        assertTrue(hasUnsentDraft(stuck, "vibe"))
        assertTrue(isStuckComposerDraft(stuck, "vibe"))
        assertNull(detectPrompt(stuck, blocked = false, agent = "vibe"))
        assertNull(detectPrompt(stuck, blocked = true, agent = "vibe"))
        assertNull(withNeedsYouCard(Status.NEEDS_YOU, null, suppressed = false, agent = "Vibe", visibleScreen = stuck, agentId = "vibe"))

        // Also when Vibe shows a longer model header row and working footer line.
        val workingLongRule = listOf(
            "${esc}[0m  Working on the summary...",
            "─────────────────────────────────────────────────────────────────────────────── Ultra Long Experimental Model Name (Hosted)[high] · auto edits ─",
            "> Wait for build? 1. Keep logs 2. Retry",
            "─────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────────",
            "⠏ Working… (14s) · ~/workspace/demo-project                                                  usage ▏      3% · ctx ▍      12.4k/202k",
        ).joinToString("\n")
        assertTrue(isStuckComposerDraft(workingLongRule, "vibe"))
        assertNull(detectPrompt(workingLongRule, blocked = true, agent = "vibe"))

        // Existing long numbered Vibe draft capture must also stay a draft, never a question card.
        val longNumbered = res("/screens/vibe/live-2026-12-04-2215/vibe-draft-long-numbered.ansi")
        assertTrue(isStuckComposerDraft(longNumbered, "vibe"))
        assertNull(detectPrompt(longNumbered, blocked = true, agent = "vibe"))
    }

    @Test
    fun vibeSteeringHintDoesNotFallBackToAnEarlierPromptInThePreview() {
        val rule = "─".repeat(120)
        val title = "GLM 5.3 Flash (Mistral Hosted)[high] · smart approve · auto-approve"
        val currentRule = "─".repeat(118 - title.length) + " " + title + " ─"
        val hint = "Send a message to steer"
        val marker = "${esc}[0m${esc}[1m${esc}[38;2;255;130;4m> ${esc}[0m"
        val footer = "← sessions · ~/agents/vibe    usage ▏ 78% · ctx ▍ 50.5k/202k"
        fun preview(prompt: String) = listOf(
            rule, "> An earlier prompt", rule, "Waiting for background work…",
            currentRule, marker + prompt, "", "", rule, footer,
        ).joinToString("\n")

        val empty = preview("${esc}[38;5;8m$hint${esc}[0m")
        assertNull(paneDraftOf(empty, "vibe"))
        assertFalse(hasUnsentDraft(empty, "vibe"))
        assertTrue(draftPanes(mapOf("p1" to Peek("", "", empty))) { "vibe" }.isEmpty())

        val typed = preview(hint)
        assertEquals(hint, paneDraftOf(typed, "vibe")?.text)
        assertTrue(hasUnsentDraft(typed, "vibe"))
    }

    @Test
    fun everyHarnessStuckDraftSuppressesFalseQuestionAndClearedBoxIsEmpty() {
        val cases = listOf(
            "vibe" to res("/screens/vibe/live-2026-11-25-probe/vibe-draft.ansi"),
            "claude" to res("/screens/claude/captured-2.1.329/composer-titled-list-typed.ansi"),
            "codex" to res("/screens/codex/live-2026-11-26-busy/draft.ansi"),
            "grok" to res("/screens/grok/captured-1.0.92-picker-draft/privacy-settled-draft.txt"),
            "pi" to res("/screens/pi/live-2026-11-25-probe/pi-draft.ansi"),
            "omp" to res("/screens/omp/live-2026-11-25-probe/omp-draft.ansi"),
            "agy" to res("/screens/agy/live-2026-11-25-probe/agy-draft.ansi"),
            "opencode" to res("/screens/opencode/live-2026-11-25-probe/oc-draft.ansi"),
            "kiro" to res("/screens/kiro/live-2026-11-25-probe/kiro-draft.ansi"),
            "muse" to res("/screens/muse/live-2026-11-25-probe/muse-draft.ansi"),
        )
        for ((agent, screen) in cases) {
            assertNotNull("$agent stuck draft should be detected", stuckComposerDraft(screen, agent))
            assertNull("$agent stuck draft (blocked=false) must not parse as question", detectPrompt(screen, blocked = false, agent = agent))
            assertNull("$agent stuck draft (blocked=true) must not parse as question", detectPrompt(screen, blocked = true, agent = agent))
        }

        // Empty composer boxes must not report a stuck draft.
        for (agent in listOf("vibe", "claude", "codex", "grok", "pi", "omp", "agy", "opencode", "kiro", "muse")) {
            val empty = res("/screens/$agent/live-2026-11-30-empty/empty.ansi")
            assertNull("$agent empty box is not a draft", stuckComposerDraft(empty, agent))
        }
    }

    @Test
    fun realQuestionsAndApprovalsStillParseAcrossHarnesses() {
        val realPrompts = listOf(
            "vibe" to res("/captures/hd2214-keys/vibe/02-question.ansi"),
            "vibe" to res("/captures/hd2215-cards/vibe/trust-134x47.visible.ansi"),
            "claude" to res("/screens/claude/derived-2.2.8-corpus/019-claude-bash-permission.txt"),
            "codex" to res("/screens/codex/derived-2.2.8-corpus/028-codex-run-command-approval.txt"),
            "grok" to res("/captures/grok-4.7-2213/grok-prompt-permission-rule.txt"),
            "agy" to res("/screens/agy/derived-2.2.8-subagent-approval/approval.txt"),
            "kiro" to res("/golden/kiro/probe-shell-approval-371.screen.txt"),
        )
        for ((agent, screen) in realPrompts) {
            val p = detectPrompt(screen, blocked = true, agent = agent)
            assertNotNull("$agent real question should still parse", p)
            assertFalse("$agent real question must not suppress choices", p!!.choices.isEmpty())
            assertNull("$agent real question is not a stuck draft", stuckComposerDraft(screen, agent))
        }
        val vibeOptions = checkNotNull(detectPrompt(res("/captures/hd2214-keys/vibe/02-question.ansi"), blocked = true, agent = "vibe"))
        assertEquals(
            listOf(
                "Red - A warm, bold primary color",
                "Green - A fresh, natural color",
                "Blue - A calm, cool primary color",
            ),
            vibeOptions.choices.map { it.label },
        )

        val vibeMainWait = res("/screens/vibe/live-2026-12-05-subagent/main-wait.ansi")
        assertNull(stuckComposerDraft(vibeMainWait, "vibe"))
        assertNotNull(detectPrompt(vibeMainWait, blocked = true, agent = "vibe"))

        val agyParent = res("/screens/agy/captured-1.5.18-native-question/parent.txt")
        assertNull(stuckComposerDraft(agyParent, "agy"))
        val agyPrompt = checkNotNull(detectPrompt(agyParent, blocked = false, agent = "agy"))
        assertTrue(agyPrompt.terminalReview)

        val hermesBatch = res("/screens/hermes/derived-1.4.9/1002-clarify-multi-question-batch.txt")
        assertNull(stuckComposerDraft(hermesBatch, "hermes"))
        val hermesPrompt = checkNotNull(detectPrompt(hermesBatch, blocked = true, agent = "hermes"))
        assertFalse(hermesPrompt.choices.isEmpty())
    }

    @Test
    fun unrenderableQuestionFallsBackToTerminalReviewWithVisibleText() {
        val visibleScreen = listOf(
            "Ran analysis across module alpha.",
            "Please pick a custom confirmation action below:",
            "Confirm step A / abort step B (custom prompt)",
        ).joinToString("\n")

        val card = checkNotNull(
            withNeedsYouCard(
                status = Status.NEEDS_YOU,
                prompt = null,
                suppressed = false,
                agent = "Vibe",
                visibleScreen = visibleScreen,
                agentId = "vibe",
            ),
        )
        assertTrue(card.terminalReview)
        assertTrue(card.unreadQuestion)
        assertTrue(card.choices.isEmpty())
        val region = checkNotNull(card.region)
        assertTrue(region.any { it.contains("Confirm step A / abort step B") })
        assertFalse(region.contains(UNREAD_SCREEN))
    }

    @Test
    fun framedVibeDraftWithLeadingNumberedItemOrDialogPhraseContinuationStaysADraft() {
        val base = "$esc[0m" + res("/fixtures/vibe-stuck-draft.ansi")
        val leadingNumbered = base.replace(
            "> [1] Check why the smoke test timed out on step 2?",
            "> 1. Inspect the logs",
        )
        val numberedDraft = checkNotNull(stuckComposerDraft(leadingNumbered, "vibe"))
        assertTrue(numberedDraft.bounded)
        assertTrue(numberedDraft.text.startsWith("1. Inspect the logs"))
        assertTrue(hasUnsentDraft(leadingNumbered, "vibe"))
        assertNull(detectPrompt(leadingNumbered, blocked = true, agent = "vibe"))

        val withDialogPhraseInComposer = base.replace(
            "2. Confirm whether the cache warmed cleanly",
            "Press enter to confirm or esc",
        )
        assertFalse(hasRealDialogSignal(withDialogPhraseInComposer, "vibe"))
        val phraseDraft = checkNotNull(stuckComposerDraft(withDialogPhraseInComposer, "vibe"))
        assertTrue(phraseDraft.text.contains("Press enter to confirm or esc"))
        assertNull(detectPrompt(withDialogPhraseInComposer, blocked = true, agent = "vibe"))
    }
}
