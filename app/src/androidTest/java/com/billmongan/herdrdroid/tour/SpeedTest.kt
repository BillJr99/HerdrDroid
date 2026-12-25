package com.billmongan.herdrdroid.tour

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How long a tap takes until its screen shows, in real time on the emulator. The tour's own test clock decides when a frame is
 * drawn, so this runs without a Compose rule and looks at the screen after each real frame. It writes speed.txt, one line for
 * each way: the middle and the longest of [TIMES] runs in ms, and the longest wait between two frames meanwhile. It runs only
 * with the argument "tour" set to "speed" (docs/tour.md).
 */
@RunWith(AndroidJUnit4::class)
class SpeedTest {
    private val tests = InstrumentationRegistry.getInstrumentation()
    private val app = tests.targetContext.applicationContext as android.app.Application
    private lateinit var vm: AppViewModel

    private class Run(val ms: Long, val gap: Long)

    /** What is on the screen now, in every window. */
    private fun shows(text: String): Boolean {
        fun roots(v: View): List<ViewRootForTest> = listOfNotNull(v as? ViewRootForTest) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { roots(g.getChildAt(it)) } } ?: emptyList())
        fun SemanticsNode.has() = positionInRoot.x >= 0 && boundsInRoot.height > 0 && config.getOrNull(SemanticsProperties.Text).orEmpty().any { text in it.text }
        return WindowInspector.getGlobalWindowViews().flatMap(::roots).any { r -> r.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).any { it.has() } }
    }

    private fun time(text: String, act: () -> Unit): Run {
        val done = CountDownLatch(1)
        var end = 0L
        var gap = 0L
        var start = 0L
        tests.runOnMainSync {
            check(!shows(text)) { "\"$text\" is on the screen already" }
            start = SystemClock.uptimeMillis()
            var last = start
            act()
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(at: Long) {
                    val now = SystemClock.uptimeMillis()
                    gap = maxOf(gap, now - last)
                    last = now
                    if (shows(text)) { end = now; done.countDown() } else if (now - start < MOST_MS) Choreographer.getInstance().postFrameCallback(this) else done.countDown()
                }
            })
        }
        done.await(MOST_MS + 5_000, TimeUnit.MILLISECONDS)
        check(end > 0) { "\"$text\" did not show within ${MOST_MS / 1000} s" }
        return Run(end - start, gap)
    }

    private fun until(what: String, test: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 60_000
        var ok = false
        while (!ok) {
            tests.runOnMainSync { ok = test() }
            check(ok || SystemClock.uptimeMillis() < end) { "$what did not come" }
            Thread.sleep(100)
        }
    }

    private fun go(screen: Screen) { tests.runOnMainSync { vm.drawerOpen = false; vm.screen = screen }; Thread.sleep(1_500) }
    private fun chat(pane: String) { tests.runOnMainSync { vm.drawerOpen = false; vm.openPane(pane) }; Thread.sleep(2_500) }

    @Test fun times() {
        assumeTrue("the times are taken by themselves, from tour.yml", InstrumentationRegistry.getArguments().getString("tour") == "speed")
        val folder = File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir"))).apply { mkdirs() }
        val long = (1..40).flatMap { listOf(user("Question $it about the beds."), says("Answer $it. The bed **number $it** is dug.\n\n- beans\n- peas\n\n```sh\nmake bed-$it\n```")) }
        val state = scene(
            pane("w1:p1", "garden", chat = long + says("The garden is ready.")), pane("w1:p2", "kitchen", chat = long + says("The kitchen is clean.")),
            pane("w1:p3", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder."))))
        fun ssh(seen: String?) = HerdrSsh(HOST, PORT, HARBOR, Credentials(null, PASSWORD), seen, { null })
        val seen = runBlocking {
            val first = ssh(null)
            try { first.exec("true"); error("no question about a new host key") } catch (e: UnconfirmedHostKey) { e.fingerprint } finally { first.close() }
        }
        runBlocking { ssh(seen).let { s -> try { check(s.execInput("herdr reset", state.toString().toByteArray(), 60).exit == 0) } finally { s.close() } } }
        app.getSharedPreferences("servers", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putBoolean("dailyCheck", false).commit()
        val server = Server(id = HARBOR, name = "Harbor", host = HOST, port = PORT, user = HARBOR, herdrPath = "herdr", fingerprint = seen, passwordCipher = "made up")
        ServerStore(app).save(server)
        val lines = File(folder, "speed.txt").apply { delete() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
            tests.runOnMainSync { vm.openPassword = { PASSWORD }; vm.reloadServers(); vm.connect(server, PASSWORD, remember = false, openAgent = true) }
            until("the connection") { !vm.connecting && vm.link == Link.CONNECTED && vm.pane("w1:p3") != null }
            Thread.sleep(5_000)
            val failed = mutableListOf<String>()
            fun way(name: String, text: String, before: () -> Unit, act: () -> Unit) {
                val runs = runCatching { List(TIMES) { before(); time(text, act) } }.onFailure { failed += "$name: ${it.message}" }.getOrNull() ?: return
                val ms = runs.map { it.ms }.sorted()
                val line = JSONObject().put("way", name).put("first", runs.first().ms).put("middle", ms[TIMES / 2]).put("longest", ms.last()).put("gap", runs.maxOf { it.gap })
                lines.appendText("$line\n"); println("SPEED $line")
            }
            way("switch to another chat", "The kitchen is clean.", { chat("w1:p1") }) { vm.openPane("w1:p2") }
            way("open the chat of a question", "Your answer", { chat("w1:p1") }) { vm.openPane("w1:p3") }
            way("open the left menu", "New session", { chat("w1:p1") }) { vm.drawerOpen = true }
            way("open Waiting on you", "Your answer", { chat("w1:p1") }) { vm.screen = Screen.Questions }
            way("open Settings", "Settings", { chat("w1:p1") }) { vm.screen = Screen.Settings(Screen.Home) }
            way("open Plugins", "Board", { chat("w1:p1") }) { vm.screen = Screen.Plugins(Screen.Home) }
            way("open Usage", "Usage", { chat("w1:p1") }) { vm.screen = Screen.Usage }
            check(failed.isEmpty()) { failed.joinToString("\n") }
        }
    }

    private companion object {
        const val TIMES = 7
        const val MOST_MS = 20_000L
        const val HOST = "10.0.2.2"
        const val PORT = 2222
        const val PASSWORD = "made-up"
    }
}
