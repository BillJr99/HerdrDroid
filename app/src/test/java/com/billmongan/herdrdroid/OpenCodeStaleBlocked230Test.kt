package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.PaneDraftAction
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WriteGate
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.admit
import com.billmongan.herdrdroid.herdr.hasRealDialogSignal
import com.billmongan.herdrdroid.herdr.isStaleBlockedStatus
import com.billmongan.herdrdroid.herdr.openCodeComposerDraft
import com.billmongan.herdrdroid.herdr.openCodeComposerEmpty
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.0 (the user: "Opencode phantom draft reported in pane and a command that won't send because it claims it is asking
 * a question"): herdr can leave an OpenCode pane blocked after a dismissed or failed turn. Screens captured live from
 * OpenCode 2.5.1.
 */
@RunWith(AndroidJUnit4::class)
class OpenCodeStaleBlocked230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(name: String) = checkNotNull(
        javaClass.getResource("/screens/opencode/live-2026-12-23-blocked/$name"),
    ).readText().replace("\r", "")

    private val empty = capture("after-question-dismissed.ansi")
    private val question = capture("question.ansi")

    /** The captured empty box with [text] typed in its text row. */
    private fun typed(text: String): String {
        val rows = empty.split('\n').toMutableList()
        val mode = rows.indexOfLast { "Build" in it && "flagship free" in it }
        val row = rows[mode - 2]
        val at = row.indexOf('┃') + 1
        val pad = row.indexOf("  ", at)
        rows[mode - 2] = row.substring(0, pad) + "  " + text + row.substring(pad + 2 + text.length)
        return rows.joinToString("\n")
    }

    @Test fun `the captures read as an empty box and as a question`() {
        assertTrue(openCodeComposerEmpty(empty))
        assertNull(openCodeComposerDraft(empty))
        assertEquals("fix the build", openCodeComposerDraft(typed("fix the build")))
    }

    @Test fun `blocked is stale only while the box is on screen`() {
        for (screen in listOf(empty, typed("fix the build"))) {
            assertTrue(isStaleBlockedStatus("opencode", Status.NEEDS_YOU, screen))
            assertFalse(isStaleBlockedStatus("opencode", Status.IDLE, screen))
            assertFalse(isStaleBlockedStatus("claude", Status.NEEDS_YOU, screen))
        }
        assertFalse(isStaleBlockedStatus("opencode", Status.NEEDS_YOU, question))
        assertFalse(isStaleBlockedStatus("opencode", Status.NEEDS_YOU, ""))
        assertTrue(hasRealDialogSignal(question, "opencode"))
    }

    @Test fun `the words of a permission dialog in the transcript are not a dialog`() {
        val rows = typed("fix the build").split('\n')
        val quoted = (listOf("     Permission required") + rows).joinToString("\n")
        assertFalse(hasRealDialogSignal(quoted, "opencode"))
    }

    private val pane = Pane("p1", "tab", "w1", "opencode", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1", scrollOffset = 0)

    private class Host(val pane: Pane, var screen: String, val after: String) : PaneDraftAction.Port {
        val keys = mutableListOf<String>()
        override suspend fun pane(id: String) = pane
        override suspend fun viewport(id: String) = screen
        override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
            permit.admit()
            this.keys += keys
            screen = after
            return true
        }
        override suspend fun pause(ms: Long) {}
    }

    @Test fun `Send on the card sends a real draft under a stale blocked status and holds on a question`() = runBlocking {
        val act = PaneDraftAction(PaneDispatch(), WriteGate())
        val host = Host(pane, typed("fix the build"), empty)
        assertEquals(PaneDraftAction.Outcome.SENT, act.sendOnTap("srv", pane, "fix the build", { true }, host))
        assertEquals(listOf("enter"), host.keys)

        val asking = Host(pane, question, question)
        assertEquals(PaneDraftAction.Outcome.REFUSED, act.sendOnTap("srv", pane, "fix the build", { true }, asking))
        assertTrue(asking.keys.isEmpty())
    }

    private fun fixture(screen: String, test: Add34FixR1Vm2216Test.Fixture.() -> Unit) {
        val f = Add34FixR1Vm2216Test.Fixture("opencode", screen)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private fun Add34FixR1Vm2216Test.Fixture.read(screen: String) {
        frame = screen
        recentResult = com.billmongan.herdrdroid.ssh.ExecResult(0, screen, "")
        readSelectedPane()
    }

    @Test fun `a real draft under a stale blocked status can be sent from its card`() = fixture(typed("fix the build")) {
        read(typed("fix the build"))
        val shown = checkNotNull(vm.paneDraft)
        assertTrue(shown.actionable)
        assertTrue(shown.clearable)
    }

    @Test fun `a draft that has left the box does not stay behind a stale blocked status`() = fixture(typed("fix the build")) {
        read(typed("fix the build"))
        assertNotNull(vm.paneDraft)
        read(empty)
        assertNull(vm.paneDraft)
        assertFalse("p1" in vm.paneDrafts)
    }

    @Test fun `a real question over a draft still holds it`() = fixture(typed("fix the build")) {
        read(typed("fix the build"))
        read(question)
        assertTrue(vm.paneDraft?.heldByQuestion != false)
    }
}
