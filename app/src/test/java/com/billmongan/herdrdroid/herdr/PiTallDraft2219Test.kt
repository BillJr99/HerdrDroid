package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (hd2219-pi-tall-draft): a draft taller than pi's box shows "↑ 16 more" or "↓ 16 more" in the box's
 * borders. It read as no draft, so no card showed and a message was not held for it. Captures from pi 1.10.0: 24 rows
 * typed and never sent, with the cursor at the end, in the middle and at the start.
 */
class PiTallDraft2219Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2219-pi-tall/$name")) { name }.readText()
    private fun rows(r: IntRange) = r.joinToString("\n") { "draft row $it" }

    private val shown = mapOf(
        "pi-tall-bottom.ansi" to "↑ 16 more\n" + rows(17..24),
        "pi-tall-middle.ansi" to "↑ 11 more\n" + rows(12..19) + "\n↓ 5 more",
        "pi-tall-top.ansi" to rows(1..8) + "\n↓ 16 more",
    )

    @Test fun aDraftTallerThanTheBoxShowsWhatIsOnScreenAndSaysHowMuchIsNot() {
        for ((name, text) in shown) for (screen in listOf(res(name), stripAnsi(res(name)))) {
            assertEquals(name, text, paneDraftOf(screen, "pi")?.text)
            assertEquals(name, text, stuckComposerDraft(screen, "pi")?.text)
            // The list's Draft status needs the styles; a plain read never shows it (2.2.15).
            assertEquals(name, '\u001B' in screen, hasUnsentDraft(screen, "pi"))
        }
    }

    @Test fun aSendIsHeldForIt() {
        for (name in shown.keys) {
            assertNotNull(name, composerDraftOf(res(name), "pi"))
            assertFalse(name, paneBoxEmpty(res(name), "pi"))
            assertNull("$name: never taken for the whole line", inputLineOf(res(name), "pi"))
        }
    }

    @Test fun noKeyIsOfferedForADraftTheAppSeesInPart() {
        for (name in shown.keys) {
            val draft = checkNotNull(paneDraftOf(res(name), "pi")) { name }
            assertFalse(name, draft.bounded)
            assertFalse(name, clearableDraft("pi", draft))
            assertTrue(name, checkNotNull(draftSendBlock(draft, Status.IDLE, "pi")).contains("more rows than the screen shows"))
        }
    }

    @Test fun aMoreRowInTheConversationIsNotTheBox() {
        // SIMULATED: the same border text in a transcript row over an ordinary one-row draft.
        val real = checkNotNull(javaClass.getResource("/captures/hd2219-pi-draft/pi-scrolled-draft.ansi")).readText()
        val screen = "─".repeat(40) + " ↑ 3 more " + "─".repeat(43) + "\n" + real
        assertEquals("draft while scrolled", paneDraftOf(screen, "pi")?.text)
        assertTrue(checkNotNull(paneDraftOf(screen, "pi")).bounded)
    }
}
