package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import java.io.File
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

    private fun SendNowVm227Test.Fixture.marks(server: String, names: List<String>, panes: List<String> = emptyList(), unreadable: Boolean = false) {
        stored(server, names, panes, unreadable)
        state("tmpProbeServerId", server)
        state("tmpProbeResult", com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported(
            com.billmongan.herdrdroid.herdr.TmpProbe(true, emptyList(), null, emptyList(),
                privateAgents = names.takeUnless { unreadable }, privatePanes = panes)))
    }

    /** Only the phone remembers this list. */
    private fun SendNowVm227Test.Fixture.stored(server: String, names: List<String>, panes: List<String> = emptyList(), unreadable: Boolean = false) {
        vm.prefs.savePrivatePanes(server, JSONObject().apply {
            put("names", JSONArray(names))
            put("panes", JSONArray(panes))
            put("unreadable", unreadable)
        }.toString())
    }

    @Test fun storedMarksCannotAnswerBeforeTheServer() = fixture {
        stored("fixture", listOf("writer"))
        assertEquals(null, vm.paneIsPrivate("fixture", pane(), null))
        assertEquals(null, vm.paneIsPrivate("fixture", pane(tab = "writer", agent = "writer"), null))
    }

    @Test fun thePluginAndPhoneMatchTheSamePrivatePanes() = fixture {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val rows = JSONObject(File(root, "plugins/advice/tests/private_cases.json").readText()).getJSONArray("match")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            fun strings(key: String) = row.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
            marks("fixture", strings("names"), strings("panes"))
            val item = pane(row.getString("pane"), row.getString("tab"), row.getString("agent"), row.getString("label"))
            assertEquals(row.getString("id"), row.getBoolean("private"), vm.paneIsPrivate("fixture", item))
        }
    }

    /** Point 2: nothing marked is all public, and no agent is private by itself any more. */
    @Test fun notSetMeansAllPublicAndNoAgentIsPrivateByItself() = fixture {
        assertEquals(null, vm.paneIsPrivate("fixture", pane(agent = "hermes"), null))
        marks("fixture", emptyList())
        assertEquals(false, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        assertEquals(false, vm.paneIsPrivate("fixture", pane(agent = "copilot")))
        // Reports keep only Hermes private by itself: a Copilot coordinator still gets its requests.
        val open = TmpProbeResult.Supported(TmpProbe(launcher = true, agents = emptyList(), workspace = null, tmp = emptyList(), privateAgents = emptyList()))
        assertEquals(true, vm.paneIsPrivateForReport("fixture", pane(agent = "hermes"), open))
        assertEquals(false, vm.paneIsPrivateForReport("fixture", pane(tab = "copilot", agent = "copilot"), open))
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
        assertEquals(true, got.unreadable)
        assertEquals(null, vm.paneIsPrivate("fixture", pane(tab = "writer", agent = "writer")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        // Two servers hold different lists.
        marks("other", listOf("claude"))
        assertEquals(true, vm.paneIsPrivate("other", pane(tab = "claude", agent = "claude")))
        assertEquals(true, vm.paneIsPrivate("fixture", pane(agent = "hermes")))
        assertEquals(false, vm.paneIsPrivate("other", pane(agent = "hermes")))
    }

    /** The report rule: an ordinary pane on a server that answered is public, one that did not answer is unknown,
     * and Hermes is private by itself (point 7 does not get looser). */
    @Test fun theReportRuleKeepsTheOldStrictness() = fixture {
        // The fixture server has answered: an ordinary pane there is public.
        state("tmpProbeServerId", "fixture")
        state("tmpProbeResult", com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported(
            com.billmongan.herdrdroid.herdr.TmpProbe(true, emptyList(), null, emptyList(), privateAgents = emptyList())))
        marks("fixture", listOf("hermes"))
        assertEquals(false, vm.paneIsPrivateForReport("fixture", pane(tab = "claude", agent = "claude")))
        assertEquals(true, vm.paneIsPrivateForReport("fixture", pane(agent = "hermes")))
        // A server that has not answered is unknown, not public.
        assertEquals(null, vm.paneIsPrivateForReport("silent", pane(tab = "claude", agent = "claude")))
    }

    /** Point 7: the same rule in a report, where a private pane's screen stays out. */
    @Test fun aMarkedPaneIsPrivateInAReportToo() = fixture {
        marks("fixture", listOf("claude"))
        val r = vm.noteFailure("fixture", "p1", "Not sent.", mark = "m1")
        assertEquals(PRIVATE_SCREEN, r?.leftOut)
    }
}
