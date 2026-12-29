package com.billmongan.herdrdroid.acceptance

import android.content.Context
import android.os.Looper
import android.os.Process
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals

internal fun asset(name: String): String =
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).bufferedReader().use { it.readText() }

/** Longer than any case takes. */
private const val HUNG_MS = 150_000L
private var watching: Thread? = null

/** The app's real activity, open on [host]'s pane in place of an SSH connection. */
internal class OpenApp(rule: ComposeTestRule, val host: RecordingHost) : Glass(rule) {
    override val scenario: ActivityScenario<MainActivity>
    lateinit var vm: AppViewModel
        private set
    private val server = Server(id = "acceptance-${System.nanoTime()}", name = "Fixture", host = "127.0.0.1", port = 1,
        user = "fixture", herdrPath = "/fixture/herdr")

    /** An app that never comes to rest would hold its case for the whole run: says what it is doing, then ends the case. */
    private val watchdog = Thread.currentThread().let { case ->
        watching?.interrupt() // left over from an app that failed to open
        thread(isDaemon = true, name = "watchdog") {
            try {
                Thread.sleep(HUNG_MS)
                repeat(5) {
                    for (t in listOf(Looper.getMainLooper().thread, case))
                        println("HUNG ${t.name} ${t.state}\n" + t.stackTrace.joinToString("\n") { "HUNG   $it" })
                    Thread.sleep(500)
                }
                case.interrupt()
                Thread.sleep(20_000)
                // Some waits ignore that: end the run, which then counts as not finished.
                Process.killProcess(Process.myPid())
            } catch (_: InterruptedException) { } // the case is over
        }.also { watching = it }
    }

    init {
        // The app reads its pane for as long as it is open. With the test clock left to run by itself, waiting for an
        // idle screen can replay those reads forever, so only [step] moves the clock.
        rule.mainClock.autoAdvance = false
        // No update check: these tests contact no real host.
        InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
            .edit().putBoolean("dailyCheck", false).commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            vm = ViewModelProvider(activity)[AppViewModel::class.java]
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            vm.holdReconnectForTest()
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, host))
            state("current", server)
            state("link", Link.CONNECTED)
            publish()
            vm.openPane("p1")
        }
        rule.waitForIdle()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private var published: String? = null
    /** The pane list the app's next refresh would read. */
    override fun publish() {
        val hosts = listOfNotNull(host, host.other)
        val now = hosts.joinToString { it.status }
        if (now == published) return
        published = now
        state("panes", hosts.map {
            val status = when (it.status) {
                "blocked" -> Status.NEEDS_YOU
                "working" -> Status.WORKING
                else -> Status.IDLE
            }
            Pane(it.id, "tab", "w1", it.agent, status, "", "/fixture", scrollOffset = 0, terminalId = it.terminal)
        })
    }

    override fun report(): String = "received=${host.received} refused=${host.refused} unknown=${host.unknown}\n" +
        "status=${host.status} shown=${vm.pane("p1")?.status} notice=${vm.notice} error=${vm.error} send note=${vm.sendNoticeFor("p1")}\n" +
        "pending=${vm.pendingSends.map { it.text to it.held }}\n" +
        runCatching { rule.onRoot(useUnmergedTree = true).printToString(60) }.getOrElse { "no single screen: ${it.message}" }

    /** Opens another pane, as a tap on it in the drawer does. */
    fun switchTo(pane: String) { rule.runOnUiThread { vm.openPane(pane) } }

    /** Taps a card's answer, and Confirm where the app [asks] again, and waits until the app has sent it. */
    fun answer(label: String, asks: Boolean = false) {
        until("the card to take an answer") { !vm.answerInFlight("p1") }
        val before = host.received.size
        tap(label)
        if (asks) {
            untilShown("the second question") { rule.onNodeWithTag("approve-all-confirm").assertExists() }
            assertEquals("sent before Confirm", before, host.received.size)
            tapTag("approve-all-confirm")
        }
        until("\"$label\" to reach the agent") { host.received.size > before && !vm.answerInFlight("p1") }
    }

    override fun close() { watchdog.interrupt(); scenario.close() }
}

/**
 * An agent's menu as its recorded screen shows it: which row the keys it receives would pick. It follows the keys
 * the screen itself names (arrows and Enter, the row's number or letter where the agent takes one, Esc), so a wrong
 * key picks the wrong row here as it would there.
 */
internal class Menu(private val rows: List<String>, private var focus: Int = 0, private val letters: Map<String, String> = emptyMap(),
                    private val numbers: Boolean = false) {
    /** The row [entry] picks, "esc" for a cancel, or null while the menu is still open. */
    fun press(entry: String): String? = when (entry) {
        "down" -> { focus = (focus + 1).coerceAtMost(rows.lastIndex); null }
        "up" -> { focus = (focus - 1).coerceAtLeast(0); null }
        "enter" -> rows[focus]
        "esc" -> letters[entry] ?: entry
        else -> letters[entry] ?: entry.toIntOrNull()?.takeIf { numbers && it in 1..rows.size }?.let { rows[it - 1] }
            ?: throw AssertionError("the agent's menu has no key \"$entry\"")
    }
}
