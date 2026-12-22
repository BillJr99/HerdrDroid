package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (hd2217-draft-false-alarm, the user 2026-12-14: "when panes get drafts in them that look unsent
 * like freehand and omp check if it is a false alarm"): a pane whose input box is empty must not be
 * shown as holding a draft. Freehand's idle placeholder and Oh My Pi's shake/context hint are the
 * agent's own empty-box text, not typing. A real typed line in the same box still is a draft.
 */
class DraftFalseAlarm2217Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217-draft/$name")) { name }.readText()

    @Test fun freehandPlaceholderIsNotADraft() {
        for (name in listOf("freehand-visible.txt", "freehand-ansi.txt")) {
            for (agent in listOf("freehand", "freehand-ai")) {
                val screen = res(name)
                assertNull("$name/$agent: freehand's placeholder must not be a draft", paneDraftOf(screen, agent))
                assertTrue("$name/$agent: freehand's box must read empty", paneBoxEmpty(screen, agent, display = true))
            }
        }
    }

    @Test fun ompShakeHintIsNotADraft() {
        for (name in listOf("omp-visible.txt", "omp-ansi.txt")) {
            val screen = res(name)
            assertNull("$name: omp's shake hint must not be a draft", paneDraftOf(screen, "omp"))
            assertTrue("$name: omp's box must read empty", paneBoxEmpty(screen, "omp", display = true))
        }
    }

    @Test fun ompStatusInTypingColourIsHiddenOnlyForDisplay() {
        val band = " π > ◑ longcat__LongCat-2.5 > 📁 ~/agents/omp ▶──28%────1M ×6─"
        val hint = "🫨 Shake ❄ <64k"
        val screen = "$band\n\u001b[38;2;136;247;102m╰─ \u001b[0m\u001b[38;2;229;229;231m$hint\u001b[0m"
        assertNull(paneDraftOf(screen, "omp"))
        assertTrue(paneBoxEmpty(screen, "omp", display = true))
        assertTrue(AgentComposers.omp(screen) == hint)
        assertTrue(!paneBoxEmpty(screen, "omp"))
        for (meter in listOf("🫨 Shake ❄ <128k", "⚡ Switch mode 🔥 1,024 K", "🫠 Pause 🫧 10%", "💡 Tip 🧊 42%")) {
            val variant = screen.replace(hint, meter)
            assertNull(meter, paneDraftOf(variant, "omp"))
            assertTrue(meter, AgentComposers.omp(variant) == meter)
            assertTrue(meter, !paneBoxEmpty(variant, "omp"))
        }
        val typed = screen.replace(hint, "$hint please check")
        assertTrue(paneDraftOf(typed, "omp")?.text == "$hint please check")
        assertTrue(paneDraftOf("$screen\n   second line", "omp")?.text == "$hint\nsecond line")
    }

    @Test fun ompStatusUsesTheWholeRowAndKeepsWritesConservative() {
        for (name in listOf("omp-visible.txt", "omp-ansi.txt")) {
            fun box(text: String) = res(name).replace("🫨 Shake ❄ <64k", text)
            for (status in listOf("🫨 Shake ❄️ ≥128K", "⚡ Switch mode 🔥 1.5M", "💡 Tip 🧊 42%")) {
                assertNull(status, paneDraftOf(box(status), "omp"))
                assertTrue(status, !paneBoxEmpty(box(status), "omp"))
            }
            for (draft in listOf("🫨 Shake this up", "🫨 Shake ❄ <64k please", "⚡ Switch mode", "look 🔥 42%")) {
                assertTrue(draft, paneDraftOf(box(draft), "omp")?.text == draft)
                assertTrue(draft, !paneBoxEmpty(box(draft), "omp"))
            }
        }
    }

    @Test fun piWorkingBoxIsNotADraft() {
        for (name in listOf("pi-visible.txt", "pi-ansi.txt")) {
            assertNull("$name: pi's working box must not be a draft", paneDraftOf(res(name), "pi"))
        }
        // The styled read the app uses positively finds the box empty (the cursor cell at column 0).
        // A plain read cannot show the cursor, so it leaves the box unknown rather than a draft.
        assertTrue("pi-ansi: pi's working box must read empty", paneBoxEmpty(res("pi-ansi.txt"), "pi", display = true))
    }

    @Test fun aRealTypedDraftIsStillFound() {
        val freehand = res("freehand-visible.txt").replace("› Ask anything · / commands · @ files", "› fix the build")
        assertTrue(paneDraftOf(freehand, "freehand")?.text == "fix the build")
        val omp = res("omp-visible.txt").replace("╰─ 🫨 Shake ❄ <64k", "╰─ fix the build")
        assertTrue(paneDraftOf(omp, "omp")?.text == "fix the build")
        val pi = res("pi-ansi.txt").replace("\u001B[0m\u001B[7m \u001B[0m", "\u001B[0m fix the build\u001B[0m")
        assertTrue(paneDraftOf(pi, "pi")?.text == "fix the build")
    }
}
