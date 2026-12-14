package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17: the hidden parser self-check. The pure [runDetectors] is run across every capture fixture
 * (names, paths and emails already removed) so a parser change that throws or reports a line off the
 * screen fails here, and the known captures pin what each family reports: the question and its
 * options, the draft and its region, the model chip and a usage screen.
 */
class ParserSelfCheckTest {
    private fun screen(path: String): String =
        checkNotNull(javaClass.getResource(path)) { path }.readText()

    private fun hits(report: DetectorReport) =
        report.composer + report.prompt + report.model + report.status + report.draft + report.quota

    @Test fun aQuestionCaptureReportsThePromptAndItsOptions() {
        val text = screen("/captures/hd2217/claude/multi-q1.txt")
        val report = runDetectors("claude", text)
        val prompt = report.prompt.single()
        assertEquals("detectPrompt", prompt.detector)
        assertTrue(prompt.value!!.contains("Pick a colour?"))
        assertTrue(prompt.value!!.contains("Red"))
        assertTrue(prompt.value!!.contains("Blue"))
        assertTrue("line ${prompt.line} of ${text.lines().size}", prompt.line!! in 1..text.lines().size)
        // The same screen also gives the status reason the app would mark the pane with.
        assertTrue(report.status.any { it.detector == "claudeNeedsYouReason" })
    }

    @Test fun aBoxedClaudeDraftReportsBothTheDraftAndItsRegion() {
        val report = runDetectors("claude", screen("/screens/claude/captured-2.1.329/composer-titled-list-typed.ansi"))
        assertEquals("check the release notes for 2.1.2", report.draft.first { it.detector == "paneDraftOf" }.value)
        val region = report.draft.single { it.detector == "draftRegion" }
        assertTrue(region.value!!.contains(".."))
        assertTrue(region.line!! > 0)
    }

    @Test fun aCodexDraftCaptureReportsTheDraft() {
        val report = runDetectors("codex", "❯ yes\n")
        val draft = report.draft.first { it.detector == "paneDraftOf" }
        assertEquals("yes", draft.value)
        assertEquals(1, draft.line)
    }

    @Test fun aDuplicateDraftWordReportsTheComposerRowNotAnEarlierOne() {
        val report = runDetectors("codex", "an earlier row that says yes\n❯ yes\n")
        val draft = report.draft.first { it.detector == "paneDraftOf" }
        assertEquals("yes", draft.value)
        assertEquals(2, draft.line)
    }

    @Test fun aDuplicateDraftWordPrefersTheComposerOverALaterFooterRow() {
        // A boxed Claude composer: the footer row under the box repeats the draft word, but only the
        // composer row carries the prompt glyph.
        val screen = "────────────────────\n❯ yes\n────────────────────\n  esc to interrupt · yes\n"
        val report = runDetectors("claude", screen)
        val draft = report.draft.first { it.detector == "paneDraftOf" }
        assertEquals("yes", draft.value)
        assertEquals(2, draft.line)
    }

    @Test fun aHermesFooterReportsTheModelChip() {
        val report = runDetectors("hermes", screen("/captures/hd2215-submit/hermes/tree-typed.ansi"))
        assertEquals("gpt-6.2-sol", report.model.first { it.detector == "footerModel" }.value)
        assertEquals("gpt-6.2-sol", report.model.first { it.detector == "headerModel" }.value)
    }

    @Test fun aGrokUsageDialogReportsTheQuotaReading() {
        val report = runDetectors("grok", screen("/screens/grok/reconstructed-1.0.92/usage-dialog.txt"))
        assertTrue(report.quota.any { it.detector == "usageScreenShown" })
        val quota = report.quota.single { it.detector == "parseQuota" }
        assertTrue(quota.value!!.contains("Weekly limit"))
        assertTrue(quota.value!!.contains("25%"))
    }

    @Test fun aBlankScreenReportsNothing() {
        assertTrue(runDetectors("claude", "").isEmpty)
        assertTrue(runDetectors(null, "   \n  ").isEmpty)
    }

    @Test fun everyCaptureRunsAndEveryLineIsOnTheScreen() {
        val captures = QuestionCaptures.all()
        assertTrue(captures.isNotEmpty())
        for (c in captures) {
            val text = c.screen.readText()
            val report = runDetectors(c.agent, text)
            val lines = text.lines().size
            for (hit in hits(report)) hit.line?.let { assertTrue("$c: $hit", it in 1..lines) }
            assertEquals("$c is not deterministic", report, runDetectors(c.agent, text))
        }
    }

    @Test fun aCaptureWithNoQuestionReportsNoPrompt() {
        val report = runDetectors("claude", screen("/captures/claude-2214-composer/ordinary-after-cancel.txt"))
        assertTrue(report.prompt.isEmpty())
        assertFalse(report.isEmpty)
    }
}
