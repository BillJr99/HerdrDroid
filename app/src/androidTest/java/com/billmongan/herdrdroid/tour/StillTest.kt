package com.billmongan.herdrdroid.tour

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.Screen
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A question card stays where it is while its agent goes on: the screen of each pane here changes with every read, as a real
 * one does (seconds, a spinner, a line that comes and goes, a read that is cut short, a status that flips, a log that grows).
 * It notes the place of every text on the screen in every real frame and writes each move to still.txt with what changed in
 * that frame. It runs only with the argument "tour" set to "still-1" or "still-2", each part half the cards and
 * every watch whole; the waiting checks are part 2 (docs/tour.md).
 */
@RunWith(AndroidJUnit4::class)
class StillTest : RealTime() {
    /** Every text in one frame, with its top in pixels; [seen]: those not scrolled out of view or under the header. */
    private class Frame(val ms: Long, val tops: Map<String, Int>, val seen: Set<String>)

    private fun look(from: Long): Frame {
        fun roots(v: View): List<ViewRootForTest> = listOfNotNull(v as? ViewRootForTest) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { roots(g.getChildAt(it)) } } ?: emptyList())
        val tops = LinkedHashMap<String, Int>()
        val seen = HashSet<String>()
        WindowInspector.getGlobalWindowViews().flatMap(::roots).forEach { r ->
            r.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).forEach { n ->
                val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: n.config.getOrNull(SemanticsProperties.TestTag)?.let { "#$it" }
                if (!text.isNullOrBlank() && n.size.height > 0) {
                    var key = text.take(60)
                    while (key in tops) key += "'"
                    tops[key] = n.positionInRoot.y.roundToInt()
                    if (n.boundsInRoot.height > 0f) seen += key
                }
            }
        }
        return Frame(SystemClock.uptimeMillis() - from, tops, seen)
    }

    private fun watch(seconds: Int): List<Frame> {
        val frames = mutableListOf<Frame>()
        val done = CountDownLatch(1)
        val after = Handler(Looper.getMainLooper())
        tests.runOnMainSync {
            val from = SystemClock.uptimeMillis()
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(at: Long) {
                    // Right after this frame is drawn: at its start, a card that the last one drew in the wrong place can be back already.
                    after.postAtFrontOfQueue {
                        frames += look(from)
                        if (frames.last().ms < seconds * 1000L) Choreographer.getInstance().postFrameCallback(this) else done.countDown()
                    }
                }
            })
        }
        check(done.await(seconds + 60L, TimeUnit.SECONDS)) { "the frames stopped" }
        return frames
    }

    /** Writes the moves of [name] down; returns how often a text went away from its place and came back, or left and came again. */
    private fun report(name: String, frames: List<Frame>): Int {
        val steady = { t: String -> t.drop(3).none(Char::isDigit) }
        val events = mutableListOf<String>()
        var moves = 0
        val wentFrom = HashMap<String, MutableList<Pair<Long, Int>>>()
        val left = HashMap<String, Long>()
        val back = HashMap<String, Int>()
        val again = HashMap<String, Int>()
        frames.zipWithNext().forEach { (a, b) ->
            // Several cards have the same words, told apart by their order. When one of them says something else now, that order is another one.
            val words = { f: Frame -> f.tops.keys.groupingBy { it.trimEnd('\'') }.eachCount() }
            val (was, now) = words(a) to words(b)
            val moved = b.tops.filter { (t, y) -> (t in a.seen || t in b.seen) && !t.startsWith("Asked ") && t.trimEnd('\'').let { was[it] == now[it] } && a.tops[t]?.let { it != y } == true }
            val gone = a.tops.keys - b.tops.keys
            val came = b.tops.keys - a.tops.keys
            moved.forEach { (t, y) ->
                val before = wentFrom.getOrPut(t) { mutableListOf() }
                if (before.any { b.ms - it.first < BACK_MS && abs(it.second - y) <= 1 }) { back.merge(t, 1, Int::plus); before.clear() }
                before += b.ms to a.tops.getValue(t)
            }
            gone.filter(steady).forEach { left[it] = b.ms }
            came.filter(steady).forEach { if (b.ms - (left.remove(it) ?: -BACK_MS) < BACK_MS) again.merge(it, 1, Int::plus) }
            if (moved.isNotEmpty()) moves++
            if (moved.isNotEmpty() || gone.any(steady) || came.any(steady)) events += "  ${b.ms} ms: " +
                moved.entries.take(3).joinToString { (t, y) -> "\"${t.take(28)}\" ${a.tops[t]}>$y" } + " (${moved.size} moved)" +
                (if (gone.isEmpty()) "" else " gone=${gone.take(4)}") + if (came.isEmpty()) "" else " came=${came.take(4)}"
        }
        val most = { m: Map<String, Int> -> m.entries.sortedByDescending { it.value }.take(4) }
        File(folder, "still.txt").appendText("STILL $name: frames=${frames.size} moves=$moves back=${back.values.maxOrNull() ?: 0} again=${again.values.maxOrNull() ?: 0}\n" +
            "  back: ${most(back)}\n  again: ${most(again)}\n" + (events.take(24) + "  ... ${events.size} in all").joinToString("\n") + "\n")
        // A word that comes and goes in its own place (a status) moves nothing; a part of a card that does is a card that went away.
        return maxOf(back.values.maxOrNull() ?: 0, again.filterKeys { it.startsWith("#") }.values.maxOrNull() ?: 0)
    }

    private fun shell(line: String) = ParcelFileDescriptor.AutoCloseInputStream(tests.uiAutomation.executeShellCommand(line)).use { it.readBytes() }
    /** The finger moves what the view shows down by [by] pixels, slowly, so that little of it flings. */
    private fun drag(by: Int) { shell("input swipe 320 ${600 - by / 2} 320 ${600 + by / 2} 1500"); Thread.sleep(2_500) }
    private fun picture(name: String) = tests.uiAutomation.takeScreenshot()?.let { shot -> File(folder, "still-$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    /** What the agent's screen has above its question or prompt while its other work goes on. */
    private fun live(cut: Int = 0, status: (Int) -> String, say: (Int) -> List<JSONArray> = { emptyList() }): JSONObject.() -> Unit = {
        put("live", JSONObject().put("every", 0.8).put("turns", JSONArray((0 until 20).map { i ->
            val above = listOf("${"✶✻✽✢"[i % 4]} Working… (1m ${31 + i}s · ↓ ${2100 + 37 * i} tokens)") + if (i % 3 == 0) listOf("  ⎿  Running the checks of the garden plan") else emptyList()
            JSONObject().put("above", JSONArray(above)).put("cut", if (i % 5 == 2) cut else 0).put("status", status(i)).put("say", JSONArray(say(i)))
        })))
    }

    private fun vaultLines() = com.billmongan.herdrdroid.diag.DiagLog.text().lines().filter { "[vault]" in it }.takeLast(10).joinToString("\n")

    /** Every frame of the app from [start] on, with a picture of about every tenth of a second; none may show the lock. */
    private fun noLock(name: String, start: () -> Unit) {
        val shots = mutableListOf<Pair<Long, Bitmap>>()
        val from = SystemClock.uptimeMillis()
        val camera = kotlin.concurrent.thread { while (SystemClock.uptimeMillis() - from < 4_000) tests.uiAutomation.takeScreenshot()?.let { shots += SystemClock.uptimeMillis() - from to it } ?: Thread.sleep(100) }
        val opens = kotlin.concurrent.thread { start() }
        val frames = watch(4)
        camera.join(); opens.join()
        shots.take(16).forEach { (ms, shot) -> File(folder, "still-lock-$name-${"%04d".format(ms)}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val lock = frames.filter { f -> f.tops.keys.any { "is locked" in it || "key store" in it } }
        File(folder, "still.txt").appendText("LOCK $name: frames=${frames.size} first text at ${frames.firstOrNull { it.tops.isNotEmpty() }?.ms} ms, frames with the lock: ${lock.map { it.ms }}\n")
        check(frames.any { it.tops.isNotEmpty() }) { "$name: the app showed nothing" }
        check(lock.isEmpty()) { "$name: the lock showed\n" + vaultLines() }
    }

    @Test fun anOpenWindowShowsNoLock() {
        assumeTrue("it runs by itself, from tour.yml", InstrumentationRegistry.getArguments().getString("tour") == "still")
        val guard = app.getSystemService(android.app.KeyguardManager::class.java)
        shell("locksettings set-pin 1111")
        try {
            shell("input keyevent KEYCODE_SLEEP"); Thread.sleep(2_000)
            shell("input keyevent KEYCODE_WAKEUP"); Thread.sleep(1_000)
            shell("wm dismiss-keyguard"); Thread.sleep(2_000)
            shell("input text 1111"); shell("input keyevent KEYCODE_ENTER")
            until("the phone's own unlock") { guard.isDeviceSecure && !guard.isKeyguardLocked }
            connected(scene(pane("w1:p1", "garden", chat = listOf(user("Is the bed dug?"), says("It is dug.")))), sealedServer()) {
                // The first unlock after a phone got its lock makes the keys that need it.
                tests.runOnMainSync { vm.unlocked() }
                // Asked of the key store itself: until everything is under them, a new start rightly asks for an unlock again.
                val end = SystemClock.uptimeMillis() + 60_000
                while (com.billmongan.herdrdroid.store.Vaults.migrationPending(app)) { // not on the main thread, as until would
                    check(SystemClock.uptimeMillis() < end) { "the new keys did not come\n" + vaultLines() }
                    Thread.sleep(200)
                }
                checkSavedPassword()
                shell("input keyevent KEYCODE_BACK")
            }
            val open = android.content.Intent(app, com.billmongan.herdrdroid.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            com.billmongan.herdrdroid.store.Vaults.away() // as in a new process
            noLock("start") { app.startActivity(open) }
            shell("input keyevent KEYCODE_HOME"); Thread.sleep(3_000)
            noLock("return") { shell("am start -n ${app.packageName}/com.billmongan.herdrdroid.MainActivity") }
        } finally {
            shell("locksettings clear --old 1111")
        }
    }

    @Test fun cardsKeepTheirPlace() {
        val tour = InstrumentationRegistry.getArguments().getString("tour") ?: ""
        assumeTrue("it runs by itself, from tour.yml", tour.startsWith("still"))
        val part = tour.substringAfter('-').toInt()
        File(folder, "still.txt").delete()
        val before = (1..12).flatMap { listOf(user("Question $it about the beds."), says("Answer: the bed is dug.\n\n- beans\n- peas")) }
        val long = (1..14).joinToString("\n\n") { "The bed by the ${listOf("gate", "wall", "shed", "pond")[it % 4]} can take beans or peas, and both need a stake before the wind comes up in spring." }
        val ask = "Shall I plant the beans now?\n\n1. Yes, plant them (recommended)\n2. No, wait for rain"
        val tall = "Which bed first?\n\n" + (1..9).joinToString("\n") { "$it. The bed number $it, which has the best soil of all and wants its stakes, its strings and its water before the beans go in" }
        val work: (Int) -> List<JSONArray> = { if (it % 3 == 0) listOf(tool("Bash", JSONObject().put("command", "make bed"), "done")) else emptyList() }
        val blocked = { _: Int -> "blocked" }
        val flips = { i: Int -> if (i % 4 < 2) "idle" else "working" }
        val cards = listOf(
            "approval" to pane("w1:p1", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = before, more = live(status = blocked)),
            "long menu" to pane("w1:p2", "asker", status = "blocked", screen = "claude/captured-2.1.332-single-long-question/screen.ansi", chat = before, more = live(cut = 5, status = blocked)),
            "message" to pane("w1:p3", "garden", chat = before + says(ask), more = live(status = flips)),
            "tall message" to pane("w1:p4", "orchard", chat = before + says("$long\n\n$tall"), more = live(status = flips)),
            "message, agent goes on" to pane("w1:p5", "kitchen", status = "working", chat = before + says(ask), more = live(status = { "working" }, say = work)),
            "tall message, agent goes on" to pane("w1:p6", "cellar", status = "working", chat = before + says(tall), more = live(status = { "working" }, say = work)),
            "command" to pane("w1:p7", "porch", chat = before + says("The recipes are ready. Run this command yourself:\n\n```sh\nls -l notes.txt\n```"), more = live(status = flips)),
            "screen chat" to pane("w1:p8", "helper", agent = "codex", status = "blocked", screen = "codex/question.ansi", more = live(status = blocked)),
        )
        val bad = mutableListOf<String>()
        fun case(name: String, seconds: Int) {
            val times = runCatching { report(name, watch(seconds)) }.getOrElse { bad += "$name: ${it.message}"; return }
            runCatching { picture(name.replace(Regex("[ ,]+"), "-")) }
            if (times > 0) bad += "$name: $times times"
        }
        connected(scene(*cards.map { it.second }.toTypedArray())) {
            until("the panes") { vm.pane("w1:p8") != null }
            Thread.sleep(4_000)
            cards.chunked((cards.size + 1) / 2)[part - 1].forEach { (name, pane) ->
                tests.runOnMainSync { vm.drawerOpen = false; vm.openPane(pane.getString("id")) }
                Thread.sleep(8_000)
                case("$name, at the end", 30)
                drag(120); case("$name, a little up", 12)
                drag(500); case("$name, further up", 12)
            }
            if (part == 2) {
                tests.runOnMainSync { vm.screen = Screen.Questions }
                Thread.sleep(8_000)
                case("waiting, at the start", 30)
                drag(-500); case("waiting, one drag down", 15)
                drag(-700); case("waiting, two drags down", 15)
            }
        }
        check(bad.isEmpty()) { bad.joinToString("\n") }
    }

    private companion object {
        const val BACK_MS = 2_500L
    }
}
