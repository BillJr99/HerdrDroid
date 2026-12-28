package com.billmongan.herdrdroid.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.shownChoiceLabel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.18 (the user, 2026-12-16: "The codex update now question card renders awkwardly since there is a command in the
 * response button so that part renders as black on black please fix in 2.2.18"). An option button's inline code
 * (Codex's "Update now (runs `...`)") kept the page's code background, near black in the dark theme, under the
 * highlighted button's dark label ink, and near white under its white ink in the light theme. The code stays in the
 * code font and its background is now a tint of the button's own ink, so it reads on any button.
 */
class QuestionCodeContrast2218Test {
    @After fun resetPalette() {
        Palette.dark = false; Palette.variant = DarkPalette.STANDARD; Palette.lightVariant = LightPalette.STANDARD
    }

    private val screen = checkNotNull(javaClass.getResource(
        "/golden/codex/derived-2.2.8-corpus--032-codex-update-prompt-stale-under-output.screen.txt")).readText()
        .replace("\r", "").substringBefore("• Skipped update.").trimEnd() + "\n"

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun both(check: (String) -> Unit) {
        Palette.dark = false; check("light")
        Palette.dark = true; check("dark")
    }

    /** Each code span's text on its background as painted over [container], in [ink]. */
    private fun codeContrasts(s: AnnotatedString, ink: Color, container: Color): List<Double> {
        val code = s.spanStyles.filter { it.item.fontFamily == Fonts.Mono }
        assertTrue("the command keeps the code font", code.isNotEmpty())
        return code.map { r ->
            assertEquals("the span keeps the button's ink", Color.Unspecified, r.item.color)
            contrast(ink, r.item.background.compositeOver(container))
        }
    }

    private fun updateNowLabel(): String {
        val p = checkNotNull(detectPrompt(screen, blocked = true, agent = "codex"))
        val c = p.choices.first { it.label.startsWith("Update now") }
        assertTrue(c.label.contains('`'))
        return shownChoiceLabel(p.choices, c, false)
    }

    @Test fun highlightedButtonCommandReadsInBothThemes() = both { where ->
        val ink = Palette.OnBlue
        codeContrasts(optionLabel(updateNowLabel(), ink.copy(alpha = 0.8f), "1"), ink, Palette.Blue).forEach {
            assertTrue("$where: command on the highlighted button is $it:1", it >= 4.5)
        }
    }

    @Test fun plainButtonCommandReadsInBothThemes() = both { where ->
        listOf(Palette.Card, Palette.OrangeSoft).forEach { bg ->
            codeContrasts(optionLabel("Run `make test` (recommended)", Palette.Muted, "1"), Palette.Ink, bg).forEach {
                assertTrue("$where: command on an outlined button is $it:1", it >= 4.5)
            }
        }
    }

    @Test fun optionNoteCommandOnHighlightedButtonReads() = both { where ->
        val ink = Palette.OnBlue.copy(alpha = 0.9f)
        codeContrasts(withInlineCode("Runs `npm install -g demo` first", ink), ink.copy(alpha = 1f), Palette.Blue).forEach {
            assertTrue("$where: note command on the highlighted button is $it:1", it >= 4.5)
        }
    }

    @Test fun proseOutsideButtonsKeepsThePageCodeBackground() {
        val s = withInlineCode("Run `make test` first")
        assertEquals(Palette.Code, s.spanStyles.single().item.background)
    }
}
