package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.NeedsYouCadence
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.ui.ChatCadence
import java.io.File
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.33: how long the app takes to show something, over a real SSH link to [SlowHerdr] at 50, 150 and 300 ms a round
 * trip. The clock is real: the main looper runs as fast as time passes. The open pane's polling loops are the agent
 * screen's own, copied here ([openLoops]), since nothing is drawn. The times are printed as a table.
 */
@RunWith(AndroidJUnit4::class)
class FastSwitchLatency2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val question = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single/screen.ansi")).readText()

    private var pumped = System.nanoTime()
    /** Runs the main looper for as long as real time has passed. */
    private fun pump() {
        Thread.sleep(2)
        val now = System.nanoTime()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos(now - pumped))
        pumped = now
    }
    private fun time(what: String, limitMs: Long = 60_000, done: () -> Boolean): Long {
        val start = System.nanoTime()
        while (!done()) { assertTrue("timed out: $what\n${com.billmongan.herdrdroid.diag.DiagLog.text().lines().takeLast(60).joinToString("\n")}", System.nanoTime() - start < limitMs * 1_000_000); pump() }
        return (System.nanoTime() - start) / 1_000_000
    }
    private fun rest(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; while (System.nanoTime() < end) pump() }

    private fun store(dir: File) = ChatStore(dir, { b: ByteArray -> b }, { b: ByteArray -> b })
    private fun model(dir: File) = AppViewModel(app).apply { chatStoreForTest = store(dir) }

    private fun openLoops(vm: AppViewModel, id: String) {
        fun open() = (vm.screen as? Screen.Agent)?.paneId == id
        vm.viewModelScope.launch {
            val cadence = ChatCadence()
            while (open()) {
                fun signs() = vm.pane(id)?.status to if (vm.transcriptPane == id) vm.transcriptItems.lastOrNull() else null
                val seen = signs()
                vm.guardScreenRead(id) { vm.readPane(id) }
                val pending = vm.cardDecisions["${vm.current?.id}|$id"]?.verdict?.shows == CardShows.READING
                cadence.pause(cadence.gapMs(vm.pane(id)?.status, false, vm.paneReadProblem != null, true, pending), seen, ::signs)
            }
        }
        vm.viewModelScope.launch { while (open()) { delay(NeedsYouCadence.LIST_GAP_MS); vm.refreshPanes() } }
        vm.viewModelScope.launch {
            vm.resetTranscript(id)
            while (open()) {
                if (!(vm.transcriptSaved.not() && vm.transcriptItems.isNotEmpty() && vm.followTranscript(id))) vm.readTranscript(id)
                delay(1_500)
            }
        }
    }
    private fun chatShows(vm: AppViewModel, id: String) = vm.transcriptPane == id && vm.transcriptItems.isNotEmpty()
    private fun shows(vm: AppViewModel, id: String) = chatShows(vm, id) || vm.cachedPaneRows(id) != null
    private fun chatIsFresh(vm: AppViewModel, id: String) = chatShows(vm, id) && !vm.transcriptSaved
    private fun cardShows(vm: AppViewModel, id: String) = vm.instantCard(id) != null ||
        vm.cardDecisions["${vm.current?.id}|$id"]?.verdict?.shows == CardShows.CARD

    @Test fun timesAtEachRoundTrip() {
        val table = StringBuilder("\nFASTSWITCH rtt | cold: content | cold: live chat | first switch: content | first switch: live chat | warm switch: content | warm: live chat | card, open pane | card, other pane then tap\n")
        // Minutes long at all three; FAST_SWITCH_TIMES=1 in the environment asks for that.
        for (rtt in if (System.getenv("FAST_SWITCH_TIMES") != null) listOf(50L, 150L, 300L) else listOf(50L)) SlowHerdr(rtt).use { far ->
            val dir = File(app.cacheDir, "chats-$rtt").apply { deleteRecursively() }
            pumped = System.nanoTime()
            run { // An earlier run of the app leaves its caches on the phone.
                val vm = model(dir)
                vm.connect(far.server, "fixture", remember = false, openAgent = true)
                time("the first run") { vm.screen is Screen.Agent }
                rest(rtt * 40 + 3_000)
                vm.onBackground(); rest(300)
                vm.clearForTest(); rest(100)
            }
            val vm = model(dir)
            vm.pendingOpen = com.billmongan.herdrdroid.herdr.PendingPane(far.server.id, "w1:p1") // as a start does, from the last agent
            val cold = System.nanoTime()
            fun since(at: Long) = (System.nanoTime() - at) / 1_000_000
            vm.connect(far.server, "fixture", remember = false, openAgent = true)
            time("cold start") { coldShows(vm) }
            val coldContent = since(cold)
            time("opened") { vm.screen is Screen.Agent }
            val first = (vm.screen as Screen.Agent).paneId
            openLoops(vm, first)
            time("cold live") { chatIsFresh(vm, first) }
            val coldLive = since(cold)
            // At once to the pane whose chat is read last.
            val next = "w1:p9"
            val a = System.nanoTime()
            vm.openPane(next); openLoops(vm, next)
            time("first switch") { shows(vm, next) }
            val switchContent = since(a)
            time("first switch, live") { chatIsFresh(vm, next) }
            val switchLive = since(a)
            rest(rtt * 40 + 3_000)
            val b = System.nanoTime()
            vm.openPane("w1:p3"); openLoops(vm, "w1:p3")
            time("warm switch") { shows(vm, "w1:p3") }
            val warmContent = since(b)
            time("warm switch, live") { chatIsFresh(vm, "w1:p3") }
            val warmLive = since(b)
            rest(4_000)
            // An agent asks, in the open pane; three times, at different points of the app's own rhythm.
            val open = (0..2).map { n ->
                val c = System.nanoTime()
                far.change { far.pane("w1:p3").let { it.screen = question; it.status = "blocked" } }
                time("the card") { cardShows(vm, "w1:p3") }
                val took = since(c)
                rest(3_000)
                far.change { far.pane("w1:p3").let { it.screen = "● Answered $n"; it.status = "working" } }
                time("no card") { !cardShows(vm, "w1:p3") && vm.pane("w1:p3")?.status == Status.WORKING }
                rest(2_300L + 700 * n)
                took
            }.sorted()[1]
            val d = System.nanoTime()
            far.change { far.pane("w1:p5").let { it.screen = question; it.status = "blocked" } }
            time("listed") { vm.pane("w1:p5")?.status == Status.NEEDS_YOU }
            vm.openPane("w1:p5"); openLoops(vm, "w1:p5")
            time("the other card") { cardShows(vm, "w1:p5") }
            table.append("FASTSWITCH $rtt | $coldContent | $coldLive | $switchContent | $switchLive | $warmContent | $warmLive | $open | ${since(d)}\n")
            println(table.lines().last { it.isNotBlank() }) // in case a later round trip fails
            vm.clearForTest(); rest(50)
        }
        println(table)
        File("build/fast-switch-times.txt").writeText(table.toString())
    }

    /** The first moment something useful can be drawn after a start. */
    private fun coldShows(vm: AppViewModel) = vm.glance != null || (vm.screen as? Screen.Agent)?.let { shows(vm, it.paneId) } == true
}
