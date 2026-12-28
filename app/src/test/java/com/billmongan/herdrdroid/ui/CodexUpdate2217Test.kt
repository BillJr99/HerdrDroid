package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.AgentUpdates
import com.billmongan.herdrdroid.herdr.codexResumePickerPrompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.selfFramed
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.questionRead
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (the user, 2026-12-12: "codex update card says runs and then does black background text in the card please fix
 * so it is appropriate to the color scheme and readable on the chat view"). Codex's resume-directory picker after an
 * update is a real question card, and the update's own output keeps its theme colors.
 *
 * The picker fixture is the real capture sanitized; before the fix the generic menu read joined its three header rows
 * into one run-on question and proved no top edge above it, so the card never confirmed and the chat showed the raw
 * screen in its dark terminal box.
 */
class CodexUpdate2217Test {
    private fun res(p: String) = checkNotNull(javaClass.getResource(p)) { p }.readText().replace("\r", "")
    private val picker = res("/captures/hd2217-codex-update/dir-picker.txt")
    private val installer = res("/screens/update-2.2.15/codex/success.txt")

    @Test fun resumePickerIsAConfirmedQuestionCardWithItsFourOptions() {
        val p = checkNotNull(detectPrompt(stripAnsi(picker), blocked = true, agent = "codex"))
        assertEquals("Working directory · resume", p.question)
        assertEquals(4, p.choices.size)
        assertEquals(listOf("1", "2", "3", "4"), p.choices.map { it.keys })
        assertEquals("Use session directory (/home/user/agents/codex)", p.choices[0].label)
        assertEquals("Always use current directory", p.choices[3].label)
        assertEquals("1", p.selected)
        assertTrue("the picker proves its own frame", selfFramed(p))
        // A confirmed card, not the unread terminal region the chat showed before.
        val read = questionRead(stripAnsi(picker), p, "codex", null, blocked = true)
        assertTrue(read.topped)
        assertTrue(read.complete)
    }

    @Test fun resumePickerProvesItsFrameWithNonBlankScrollbackAboveIt() {
        // A live pane keeps its update banner and scrollback above the picker; the heading is still its own row.
        val scrolled = "codex-cli 0.9.1 (latest)\n" + picker
        val p = checkNotNull(detectPrompt(stripAnsi(scrolled), blocked = true, agent = "codex"))
        assertEquals("Working directory · resume", p.question)
        assertTrue(selfFramed(p))
    }

    @Test fun resumePickerProvesItsFrameWithANumberedScrollbackRowAboveIt() {
        // Scrollback can carry a numbered row of its own; the picker's heading still scopes its options.
        val scrolled = "1. Update complete\n" + picker
        val p = checkNotNull(detectPrompt(stripAnsi(scrolled), blocked = true, agent = "codex"))
        assertEquals("Working directory · resume", p.question)
        assertEquals(listOf("1", "2", "3", "4"), p.choices.map { it.keys })
        assertTrue(selfFramed(p))
    }

    @Test fun resumePickerAcceptsWrappedExplanationWhenHeadingExceedsTwelveRowsAboveFooter() {
        // Narrow terminal wraps the explanation by 4 continuation rows: heading is 8 rows above option 1
        // and 13 rows above the footer, while all four options stay within 12 rows of the footer.
        val wrapped = "1. Old scrollback item\n" + picker.replace(
            "Current = your current working directory\n",
            "Current = your current working directory\n" +
                "  wrapped explanation line one\n" +
                "  wrapped explanation line two\n" +
                "  wrapped explanation line three\n" +
                "  wrapped explanation line four\n",
        )
        val p = checkNotNull(detectPrompt(stripAnsi(wrapped), blocked = true, agent = "codex"))
        assertEquals("Working directory · resume", p.question)
        assertEquals(listOf("1", "2", "3", "4"), p.choices.map { it.keys })
        assertTrue(selfFramed(p))

        // Heading more than 12 rows above option 1 is still rejected by the resume picker parser.
        val tooFar = picker.replace(
            "Current = your current working directory\n",
            "Current = your current working directory\n" + "  extra line\n".repeat(10),
        )
        assertNull(codexResumePickerPrompt(stripAnsi(tooFar)))
    }

    @Test fun theUpdateOutputCarriesNoAnsiAndUsesTheThemeCodeColors() {
        val o = AgentUpdates.outcome(checkNotNull(AgentUpdates.spec("codex")), installer)
        assertTrue(o is AgentUpdates.Outcome.Succeeded)
        assertFalse((o as AgentUpdates.Outcome.Succeeded).lines.any { it.contains("\u001B") })
        // The update box reads Palette.Code with Palette.Ink: light text on dark in the dark theme,
        // dark text on light in the light theme, never a hard-coded black block.
        val wasDark = Palette.dark
        try {
            Palette.dark = false
            val lightBg = Palette.Code.toArgb()
            val lightInk = Palette.Ink.toArgb()
            Palette.dark = true
            val darkBg = Palette.Code.toArgb()
            val darkInk = Palette.Ink.toArgb()
            assertTrue(luminance(lightBg) > luminance(lightInk))
            assertTrue(luminance(darkBg) < luminance(darkInk))
        } finally {
            Palette.dark = wasDark
        }
    }

    private fun luminance(argb: Int): Double {
        val r = (argb shr 16 and 0xFF) / 255.0
        val g = (argb shr 8 and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}
