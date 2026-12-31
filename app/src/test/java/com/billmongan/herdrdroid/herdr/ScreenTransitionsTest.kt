package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replay screen changes with simulated session and transcript reads. */
class ScreenTransitionsTest {
    private fun resource(path: String) = checkNotNull(javaClass.getResource(path)).readText()

    @Test fun resumeUsesThePickerAndReplacesThePreviousConversation() {
        val sessions = parseSessions(JSONArray("""[
            {"ref":"recent","title":"Release notes"},
            {"ref":"older","title":"Parser bug"}
        ]"""))
        val chosen = sessions.single { it.title == "Parser bug" }
        val controls = checkNotNull(SessionControls.forAgent("codex"))
        assertNull(controls.resume(chosen))
        assertEquals("/resume", controls.picker)

        val screen = stripAnsi(resource("/captures/hd2217-codex-update/dir-picker.txt"))
        val picker = checkNotNull(detectPrompt(screen, blocked = true, agent = "codex"))
        assertTrue(questionRead(screen, picker, "codex", null, blocked = true).complete)
        val current = picker.choices.single { it.label.startsWith("Use current directory") }
        assertEquals(listOf("down", "enter"), menuKeys(picker, current))
        val moved = screen.replace("› 1.", "  1.").replace("  2.", "› 2.")
        val refreshed = checkNotNull(detectPrompt(moved, blocked = true, agent = "codex"))
        assertEquals(current.keys, refreshed.selected)
        assertEquals(listOf("enter"), menuKeys(refreshed, current))

        val cursor = Transcript.withLive("", "pane", chosen.ref)
        val messages = mapOf("recent" to "Draft the notes", "older" to "Fix token 43")
        val text = messages.getValue(JSONObject(cursor).getString("hsid"))
        val read = Transcript.parseRead("""{"ok":true,"reset":true,"items":[{"k":"u","t":"user","text":"$text"}]}""")
        val previous = listOf(UserItem("old", "Draft the notes"))
        assertEquals(listOf(UserItem("u", "Fix token 43")), Transcript.merge(previous, read.items, read.reset))
    }

    @Test fun grokGhostClearsAndOnlyTheRealDraftSurvives() {
        val empty = resource("/screens/grok/live-2026-12-12-ghost/grok-composer-empty.ansi")
        val ghost = "\u001b[2mfix parser\u001b[0m"
        val typed = "\u001b[38;2;225;225;225mfix parser\u001b[0m"
        fun checkFrame(content: String, expected: String?) {
            val screen = empty.replace("❯ ", "❯ $content")
            assertEquals(expected, composerDraftOf(screen, "grok")?.text)
            assertEquals(expected, paneDraftOf(screen, "grok")?.text)
            assertEquals(expected.orEmpty(), inputLineOf(screen, "grok"))
        }
        checkFrame(ghost, null)
        checkFrame("", null)
        checkFrame(typed, "fix parser")
        checkFrame("", null)
    }

    @Test fun selectTheSecondOfTwoHelpersReadItsAnswerAndReturnToMain() {
        val path = "/screens/claude/view-switch-2.1.341"
        val main = resource("$path/main-view.txt")
        val helper = resource("$path/subagent-view.txt")
        val target = claudeViews(main).single { "Reading sample files" in it.label }
        assertEquals(listOf("down", "down", "enter"), claudeViewSwitchKeys(main, target.label))
        assertEquals(target.label, claudeViews(helper).single { it.selected }.label)
        assertNull(claudeViewSwitchKeys(helper, target.label))

        val items = JSONArray(resource("/bg-tasks-2215/subagent-items.json"))
        val raw = (0 until items.length()).map { items.getJSONObject(it) }
        val answer = Transcript.merge(emptyList(), raw, reset = true).last() as TextItem
        assertTrue(answer.text.startsWith("Two files: lexer.kt and parser.kt."))
        assertEquals(listOf("up", "up", "enter"), claudeViewSwitchKeys(helper, "main"))
        assertEquals("main", claudeActiveView(main))
        assertNull(claudeViewSwitchKeys(main, "main"))
    }
}
