package com.billmongan.herdrdroid.notify

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.widgetSeen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** 2.2.33: the home-screen widget over every server, in both sizes, locked and unread. */
@RunWith(AndroidJUnit4::class)
class AgentsWidget2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val min = 60_000L
    private val now = 1_000_000 * min

    @After fun tearDown() { AgentsWidget.appLocked = null }

    private fun pane(id: String, status: Status, agent: String? = "claude", terminal: String = "t-$id", tab: String = "") =
        Pane(id, "tab", "w", agent, status, "", "/fixture", tabLabel = tab, terminalId = terminal)

    private fun two() = WidgetState()
        .seen("a", "Alpha", listOf(pane("1", Status.NEEDS_YOU), pane("2", Status.WORKING), pane("3", Status.IDLE)), now - 12 * min) { it.id == "3" }
        .seen("a", "Alpha", listOf(pane("1", Status.NEEDS_YOU), pane("2", Status.WORKING), pane("3", Status.IDLE)), now) { it.id == "3" }
        .seen("b", "Beta", listOf(pane("1", Status.NEEDS_YOU, "pi"), pane("4", Status.DONE)), now) { false }

    private fun shown(s: WidgetState, wide: Boolean = true, locked: Boolean = false, at: Long = now, context: Context = app): View =
        AgentsWidget.views(context, s, at, locked, wide).apply(context, FrameLayout(context))
    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()

    // ---- what is counted -------------------------------------------------------------------------------

    @Test fun everyServerCountsAndTheLongestWaitComesFirst() {
        val s = two()
        assertEquals(listOf(2, 1, 1), listOf(s.waiting, s.working, s.held))
        assertEquals(listOf("Claude" to "Alpha", "pi" to "Beta"), s.queue().map { it.first.name to it.second })
        assertEquals("the wait goes on from when it was first seen", now - 12 * min, s.queue().first().first.since)
    }

    @Test fun anAgentIsCountedOnceAndShellsAndProbesNever() {
        val s = WidgetState().seen("a", "Alpha", listOf(pane("1", Status.NEEDS_YOU), pane("2", Status.WORKING), pane("3", Status.IDLE, agent = null),
            pane("4", Status.NEEDS_YOU, tab = "probe-x")), now) { true }
        assertEquals(listOf(1, 1, 0), listOf(s.waiting, s.working, s.held))
    }

    @Test fun aLaterAgentInTheSamePaneStartsItsOwnWait() {
        val s = two().seen("a", "Alpha", listOf(pane("1", Status.NEEDS_YOU, terminal = "new")), now + min) { false }
        assertEquals(now + min, s.servers.getValue("a").waiting.getValue("1").since)
    }

    @Test fun theStateSurvivesTheEndOfTheAppAndTheOldFormatIsEmpty() {
        assertEquals(two(), WidgetState.read(two().save()))
        assertEquals(WidgetState(), WidgetState.read("""{"server":"Alpha","needs":1,"working":0,"lines":"x","at":5}"""))
        assertEquals(WidgetState(), WidgetState.read("{"))
    }

    // ---- what is shown ---------------------------------------------------------------------------------

    @Test fun theWideWidgetNamesWhoWaits() {
        val v = shown(two())
        assertEquals("2", v.text(R.id.widget_count))
        assertEquals("1 working · 1 held", v.text(R.id.widget_summary))
        assertTrue(v.text(R.id.widget_list), v.text(R.id.widget_list).lines().first().endsWith("on Alpha, waiting 12 min"))
    }

    @Test fun theSmallWidgetHasTheCounts() {
        val v = shown(two(), wide = false)
        assertEquals("2", v.text(R.id.widget_count))
        assertEquals("1 working · 1 held", v.text(R.id.widget_summary))
        assertNull(v.findViewById<View>(R.id.widget_list))
    }

    @Test fun lockedShowsCountsAndNoNames() {
        for (wide in listOf(true, false)) {
            val v = shown(two(), wide, locked = true, at = now + 60 * min)
            val said = listOfNotNull(v.text(R.id.widget_count), v.text(R.id.widget_summary), v.text(R.id.widget_when),
                v.findViewById<TextView>(R.id.widget_list)?.text, v.contentDescription).joinToString()
            assertTrue(said, "2" in said && "1 working" in said)
            for (name in listOf("Claude", "pi", "Alpha", "Beta")) assertFalse("$name in $said", name in said)
        }
    }

    private fun clock(at: Long, seenAt: Long = now + 10 * min) = AgentsWidget.clock(app, at, seenAt)

    /** Android may redraw it late, so a fresh reading has its time too, and a screen reader hears it. */
    @Test fun aFreshReadingHasItsTime() {
        for (wide in listOf(true, false)) {
            val v = shown(two().seen("b", "Beta", emptyList(), now + 2 * min) { false }, wide, at = now + 2 * min)
            assertEquals("the older of the two", "As of ${clock(now)}", v.text(R.id.widget_when))
            assertEquals(View.VISIBLE, v.findViewById<View>(R.id.widget_when).visibility)
            assertTrue(v.contentDescription.toString(), "As of ${clock(now)}" in v.contentDescription)
        }
        assertTrue(clock(now), ":" in clock(now))
        assertNotEquals("another day is named", clock(now, now), clock(now, now + 48 * 60 * min))
    }

    /** Real font metrics: Robolectric's default ones ignore the text size. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun theTimeLeavesRoomForThreeAgents() {
        val s = WidgetState().seen("a", "Alpha", (1..3).map { pane("$it", Status.NEEDS_YOU) }, now) { false }
        val d = app.resources.displayMetrics.density
        val v = shown(s)
        v.measure(View.MeasureSpec.makeMeasureSpec((276 * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((117 * d).toInt(), View.MeasureSpec.EXACTLY))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val list = v.findViewById<TextView>(R.id.widget_list)
        assertEquals(3, list.lineCount)
        assertTrue("${list.top} + ${list.layout.height} in ${v.height}", list.top + list.layout.height <= v.height)
    }

    @Test fun anUnreadServerIsSaidToBeOld() {
        fun said(s: WidgetState, at: Long) = shown(s, at = at).text(R.id.widget_when)
        assertEquals("Last seen from ${clock(now)}, 10 min ago", said(two(), now + 10 * min))
        val alone = WidgetState().seen("a", "Alpha", emptyList(), now) { false }
        assertEquals("Last seen ${clock(now)}, 10 min ago", said(alone, now + 10 * min))
        val later = now + 200 * min
        val apart = two().seen("b", "Beta", emptyList(), now + 194 * min) { false }
        assertEquals("the oldest one", "Last seen from ${clock(now, later)}, 3 h ago", said(apart, later))
        val three = apart.seen("c", "Gamma", emptyList(), later) { false }
        assertEquals("As of ${clock(later, later)}, 2 servers from ${clock(now, later)}", said(three, later))
        val one = two().seen("b", "Beta", emptyList(), later) { false }
        assertEquals("As of ${clock(later, later)}, 1 server ${clock(now, later)}", said(one, later))
        assertEquals("Open the app to connect", shown(WidgetState()).text(R.id.widget_when))
        assertEquals("a clock set back", null, WidgetState.age(-5 * min))
    }

    @Test fun aScreenReaderHearsOneSentence() {
        val v = shown(two(), at = now + 10 * min)
        val said = v.contentDescription.toString()
        assertTrue(said, said.startsWith("HerdrDroid. 2 waiting on you, 1 working, 1 held. Longest: "))
        assertTrue(said, said.endsWith("Last seen from ${clock(now)}, 10 min ago. Opens the waiting list."))
    }

    @Test fun lightAndDarkHaveTheirOwnColours() {
        fun themed(night: Int) = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night
        })
        val light = themed(Configuration.UI_MODE_NIGHT_NO)
        val dark = themed(Configuration.UI_MODE_NIGHT_YES)
        for (c in listOf(R.color.widget_ground, R.color.widget_text, R.color.widget_muted, R.color.widget_needs))
            assertNotEquals(light.getColor(c), dark.getColor(c))
    }

    /** At twice the font the count, the words beside it and the first waiting agent still fit 4x2, and the counts 2x1. */
    @Test fun theLargestFontStillFits() {
        val big = app.createConfigurationContext(Configuration(app.resources.configuration).apply { fontScale = 2f })
        val d = big.resources.displayMetrics.density
        fun laid(wide: Boolean, w: Int, h: Int) = shown(two(), wide, context = big).also {
            it.measure(View.MeasureSpec.makeMeasureSpec((w * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * d).toInt(), View.MeasureSpec.EXACTLY))
            it.layout(0, 0, it.measuredWidth, it.measuredHeight)
        }
        val wide = laid(true, 276, 220)
        val list = wide.findViewById<TextView>(R.id.widget_list)
        assertTrue("${list.top} + ${list.lineHeight} in ${wide.height}", list.top + list.lineHeight <= wide.height)
        val small = laid(false, 130, 102)
        val summary = small.findViewById<TextView>(R.id.widget_summary)
        assertTrue(summary.height > 0 && summary.bottom <= small.height && summary.width > 0)
    }

    @Test fun theSizeDecidesTheLayout() {
        assertFalse("2x1", AgentsWidget.wide(130, 51))
        assertTrue("4x2", AgentsWidget.wide(276, 117))
        assertTrue("3x2, as placed before 2.2.33", AgentsWidget.wide(203, 117))
        assertFalse("4x1", AgentsWidget.wide(276, 51))
    }

    // ---- when it is drawn ------------------------------------------------------------------------------

    private fun place() = shadowOf(AppWidgetManager.getInstance(app)).createWidget(AgentsWidget::class.java, R.layout.widget_agents)

    @Test fun theAgesAreRedrawnByAnAlarmThatDoesNotWakeThePhone() {
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        AppPrefs(app).widgetState = two().seen("a", "Alpha", emptyList(), System.currentTimeMillis()) { false }.save()
        AgentsWidget.update(app)
        assertTrue("no widget, no alarm", alarms.scheduledAlarms.isEmpty())
        place()
        AgentsWidget.update(app)
        assertEquals(AlarmManager.ELAPSED_REALTIME, alarms.scheduledAlarms.single().type)
        AppPrefs(app).widgetState = two().seen("a", "Alpha", emptyList(), System.currentTimeMillis() - 25 * 60 * min) { false }
            .let { it.copy(servers = it.servers - "b") }.save()
        AgentsWidget().onReceive(app, Intent(AgentsWidget.TICK))
        assertEquals("a day unread: its age still goes on", AlarmManager.ELAPSED_REALTIME, alarms.scheduledAlarms.single().type)
        assertNull("it starts no service", shadowOf(app).nextStartedService)
    }

    @Test fun theNextRedrawIsWhenSomethingInItChanges() {
        fun read(vararg ago: Long) = ago.foldIndexed(WidgetState()) { i, s, m -> s.seen("$i", "S$i", emptyList(), now - m * min) { false } }.redrawIn(now)
        assertEquals("just read: when it turns old", 5 * min, read(0))
        assertEquals("the first one to turn old", 1 * min, read(0, 4, 30))
        assertEquals("all old: the ages", 10 * min, read(30, 200))
        assertEquals("a day unread", 60 * min, read(25 * 60))
        assertEquals("one of them is still read", 2 * min, read(25 * 60, 3))
        assertNull("nothing in it ages", read())
    }

    @Test fun theLastWidgetTakesItsAlarmWithIt() {
        place()
        AppPrefs(app).widgetState = two().seen("a", "Alpha", emptyList(), System.currentTimeMillis()) { false }.save()
        AgentsWidget.update(app)
        AgentsWidget().onDisabled(app)
        assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test fun aTapOpensTheWaitingList() {
        val tap = Intent(app, MainActivity::class.java).putExtra(Notify.EXTRA_AGENT_LIST, true)
        val activity = Robolectric.buildActivity(MainActivity::class.java, tap).create()
        try {
            val vm = ViewModelProvider(activity.get())[AppViewModel::class.java]
            assertEquals(Screen.Questions, vm.screen)
            assertFalse(vm.drawerOpen)
        } finally {
            activity.destroy()
        }
    }

    /** Nothing changed but the time it was read, which the widget shows. */
    @Test fun theSameReadingAgainMovesTheTimeShown() {
        val vm = AppViewModel(app)
        try {
            val a = Server(id = "wt", name = "Alpha", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
            @Suppress("UNCHECKED_CAST")
            (AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm)
                as androidx.compose.runtime.MutableState<Any?>).value = listOf(a)
            place()
            val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
            val at = System.currentTimeMillis()
            fun redrawnAfter(ms: Long): Boolean {
                AgentsWidget().onDisabled(app)
                vm.widgetSeen("wt", listOf(pane("1", Status.WORKING)), complete = true, now = at + ms)
                return alarms.scheduledAlarms.isNotEmpty()
            }
            assertTrue(redrawnAfter(0))
            assertFalse("not at every poll", redrawnAfter(30_000))
            assertTrue(redrawnAfter(61_000))
        } finally {
            vm.clearForTest()
        }
    }

    /** With no server left there is no later reading that would take its agents out. */
    @Test fun deletingTheLastServerEmptiesTheWidget() {
        val vm = AppViewModel(app)
        try {
            val a = Server(id = "wz", name = "Alpha", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
            AppPrefs(app).widgetState = WidgetState().seen("wz", "Alpha", listOf(pane("1", Status.NEEDS_YOU)), now) { false }.save()
            vm.deleteServer(a)
            assertEquals(WidgetState(), WidgetState.read(AppPrefs(app).widgetState))
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun theAppWritesWhatItReadAndForgetsARemovedServer() {
        val vm = AppViewModel(app)
        try {
            val a = Server(id = "wa", name = "Alpha", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
            fun servers(vararg s: Server) {
                @Suppress("UNCHECKED_CAST")
                (AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm)
                    as androidx.compose.runtime.MutableState<Any?>).value = s.toList()
            }
            fun saved() = WidgetState.read(AppPrefs(app).widgetState)
            val b = a.copy(id = "wb", name = "Beta")
            servers(a, b)
            vm.widgetSeen("wa", listOf(pane("1", Status.NEEDS_YOU)), complete = true, now = now)
            vm.widgetSeen("wb", listOf(pane("1", Status.WORKING)), complete = true, now = now)
            assertEquals(listOf(1, 1), listOf(saved().waiting, saved().working))
            vm.widgetSeen("wb", listOf(pane("1", Status.DONE)), complete = false, now = now + 9 * min)
            assertEquals("a partial list changes the counts, not the time", 0 to now, saved().working to saved().servers.getValue("wb").at)
            vm.widgetSeen("wb", listOf(pane("1", Status.NEEDS_YOU)), complete = false, now = now + 10 * min)
            assertEquals("a wait seen in a partial list starts then, not at the last whole one", now + 10 * min to now,
                saved().servers.getValue("wb").let { it.waiting.getValue("1").since to it.at })
            vm.widgetSeen("wa", listOf(pane("1", Status.NEEDS_YOU)), complete = true, now = now + 2 * min)
            assertEquals("the same again moves the time", now + 2 * min, saved().servers.getValue("wa").at)
            servers(a)
            vm.widgetSeen("wa", emptyList(), complete = true, now = now + 3 * min)
            assertEquals(setOf("wa"), saved().servers.keys)
        } finally {
            vm.clearForTest()
        }
    }
}
