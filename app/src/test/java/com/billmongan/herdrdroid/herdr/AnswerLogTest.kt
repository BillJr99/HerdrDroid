package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.1: what the history of answers keeps, and what it never does. */
class AnswerLogTest {
    private fun entry(question: String, answer: String = "Yes", prompt: String = "", at: Long = 1_000) =
        AnswerLog.entry("claude", "Fixture", question, prompt, answer, at, Arrival.ARRIVED)

    @Test fun passwordAndCodePromptsAreNotKept() {
        listOf(
            "Password:", "[sudo] password for me:", "Enter yourpassword", "Enterpasswordfor the archive",
            "Enter passphrase for key", "Enter the 6-digit code", "Enterthe6-digitcode", "Type the six digit number",
            "Verificationcode:", "Enter your one-timecode", "Paste code here if prompted", "Enterthecode from your app",
            "OTP?", "Paste your API key", "Enter your password and verification code", "Enter passwordand\ncode",
            "Provide a personal access token", "Which secret should the job use?",
        ).forEach { assertNull(it, entry(it, "hunter2")) }
        assertNull("told by the rest of the prompt", entry("Continue?", prompt = "Enter the authorization code"))
    }

    @Test fun ordinaryQuestionsAreKeptAsTheyWere() {
        listOf("Do you want to proceed?\nls -1", "Press Enter to run the code?", "Which token budget should I use?").forEach {
            val kept = entry(it)
            assertEquals(it, kept?.question)
            assertEquals("Yes", kept?.answer)
        }
    }

    @Test fun secretsAndSixDigitCodesAreMasked() {
        val kept = checkNotNull(entry("Run curl --token abc123def456?", "use 123456. or 654 321"))
        assertFalse(kept.question, "abc123def456" in kept.question)
        assertFalse(kept.answer, "123456" in kept.answer || "654 321" in kept.answer)
        assertEquals("a version or a port stays", "Use 1.234567 on 8080", entry("Use 1.234567 on 8080")?.question)
    }

    @Test fun theListIsBoundedByCountAndAgeAndSurvivesARoundTrip() {
        var saved = ""
        repeat(AnswerLog.MAX + 5) { saved = AnswerLog.add(saved, checkNotNull(entry("Question $it", at = 1_000L + it)), 2_000) }
        val all = AnswerLog.read(saved, 2_000)
        assertEquals(AnswerLog.MAX, all.size)
        assertEquals("Question ${AnswerLog.MAX + 4}", all.first().question)
        assertEquals(Arrival.ARRIVED, all.first().arrival)
        assertEquals(emptyList<AnsweredEntry>(), AnswerLog.read(saved, 2_000 + AnswerLog.MAX_AGE_MS))
        assertEquals(emptyList<AnsweredEntry>(), AnswerLog.read("not json", 2_000))
    }
}
