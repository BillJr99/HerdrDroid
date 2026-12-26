package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.6: which panes a server keeps private. The server's own pane setup file is the one source, and the app keeps a
 * copy per server: not set means all public, a name covers its whole family, a pane id covers that tab, and a read
 * that failed is not "not set".
 */
@RunWith(AndroidJUnit4::class)
class PrivatePanes236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun fixture(test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture("claude", "")
        try { f.shown(); f.test() } finally { f.vm.clearForTest(); shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun SendNowVm227Test.Fixture.pane(id: String = "p1", tab: String = "hermes", agent: String? = "hermes", label: String? = null) =
        Pane(id, "tab$id", "w1", agent, Status.IDLE, "", "/fixture", tabLabel = tab, serverTabLabel = label)

    /** A server whose own list says [names] and [panes], as the app's copy of it. */
    private fun SendNowVm227Test.Fixture.marks(server: String, names: List<String>, panes: List<String> = emptyList(), unreadable: Boolean = false) {
        vm.prefs.savePrivatePanes(server, JSONObject().apply {
            put("names", JSONArray(names))
            put("panes", JSONArray(panes))
            put("unreadable", unreadable)
        }.toString())
    }

    /** Point 2: nothing marked is all public, and no agent is private by itself any more. */
    @Test fun notSetMeansAllPublicAndNoAgentIsPrivateByItself() = fixture {
        assertEquals(false, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        assertEquals(false, vm.paneIsPrivate("fixture", pane(agent = "copilot")))
        assertEquals(false, vm.paneIsPrivate("fixture", pane(tab = "claude", agent = "claude")))
        // A pane the app does not know at all stays unknown, not public.
        assertEquals(null, vm.paneIsPrivate("fixture", null))
    }

    /** Point 5: a name matches agent, tab or label, ignoring case, and NAME-something. */
    @Test fun aNameMatchesEverySpellingAndItsFamily() = fixture {
        marks("fixture", listOf("hermes"))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(agent = "HERMES")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(tab = "hermes-telegram", agent = "hermes")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(tab = "hermes", agent = "hermes", label = "Hermes 2")))
        // A new session of the same pane and a restart stay private: the family is the name.
        assertEquals(true, vm.paneIsPrivate("fixture", pane(id = "p9", tab = "hermes", agent = "hermes")))
        assertEquals(false, vm.paneIsPrivate("fixture", pane(tab = "claude", agent = "claude")))
    }

    /** Point 9: a pane id mark covers that tab and its sessions, not every pane of the program. */
    @Test fun aPaneMarkCoversThatTabAndNotTheProgram() = fixture {
        marks("fixture", emptyList(), panes = listOf("p1"))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(id = "p1", tab = "writer")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(id = "p1", tab = "writer", agent = "writer")))
        // Another tab of the same program stays public.
        assertEquals(false, vm.paneIsPrivate("fixture", pane(id = "p2", tab = "writer-2", agent = "writer")))
    }

    /** Point 6: a read that failed is not "not set": the last known list holds and says so. */
    @Test fun anUnreadableListIsTheLastKnownOneAndSaysSo() = fixture {
        marks("fixture", listOf("hermes"), unreadable = true)
        val got = vm.privateMarks("fixture")
        assertTrue("the read said it could not be used", got.unreadable)
        assertEquals(true, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        // Two servers hold different lists.
        marks("other", listOf("claude"))
        assertEquals(true, vm.paneIsPrivate("other", pane(tab = "claude", agent = "claude")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        assertEquals(false, vm.paneIsPrivate("other", pane(agent = "hermes")))
    }

    /** Point 7: the same rule in a report, where a private pane's screen stays out. */
    @Test fun aMarkedPaneIsPrivateInAReportToo() = fixture {
        marks("fixture", listOf("hermes"))
        val r = vm.noteFailure("fixture", "p1", "Not sent.", mark = "m1")
        assertTrue("a private pane's screen stays out", r?.leftOut == PRIVATE_SCREEN)
    }
}
