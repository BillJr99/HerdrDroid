package com.billmongan.herdrdroid.acceptance

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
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
import kotlin.math.abs
import org.junit.Assert.assertEquals

internal fun asset(name: String): String =
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).bufferedReader().use { it.readText() }

/** The app's real activity, open on [host]'s pane in place of an SSH connection. */
internal class OpenApp(private val rule: ComposeTestRule, val host: RecordingHost) : AutoCloseable {
    private val scenario: ActivityScenario<MainActivity>
    lateinit var vm: AppViewModel
        private set
    private val server = Server(id = "acceptance-${System.nanoTime()}", name = "Fixture", host = "127.0.0.1", port = 1,
        user = "fixture", herdrPath = "/fixture/herdr")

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
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private var published: String? = null
    /** The pane list the app's next refresh would read. */
    private fun publish() {
        val now = host.status
        if (now == published) return
        published = now
        val status = when (now) {
            "blocked" -> Status.NEEDS_YOU
            "working" -> Status.WORKING
            else -> Status.IDLE
        }
        state("panes", listOf(Pane("p1", "tab", "w1", host.agent, status, "", "/fixture", scrollOffset = 0, terminalId = "t1")))
    }

    /** Lets the app run (its own reads, waits and retries) until [done]; fails with what is on screen. */
    fun until(what: String, timeoutMs: Long = 30_000, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            step()
            if (rule.runOnUiThread { done() }) return
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out waiting for $what\n" + report())
        }
    }

    /** Lets the app run for [ms], so a second delivery or a late write would show. */
    fun settle(ms: Long = 3_000) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) step()
    }

    private fun step() {
        rule.runOnUiThread { publish() }
        // Screen effects wait on the Compose test clock; the view model's own waits run in real time.
        rule.mainClock.advanceTimeBy(100)
        Thread.sleep(30)
    }

    fun report(): String = "received=${host.received} refused=${host.refused} unknown=${host.unknown}\n" +
        "status=${host.status} shown=${vm.pane("p1")?.status} notice=${vm.notice} error=${vm.error} send note=${vm.sendNoticeFor("p1")}\n" +
        "pending=${vm.pendingSends.map { it.text to it.held }}\n" +
        runCatching { rule.onRoot(useUnmergedTree = true).printToString(60) }.getOrElse { "no single screen: ${it.message}" }

    fun has(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes(false).isNotEmpty()

    /**
     * The button or row a person would tap for [label]: the label alone first, then one that starts with it, then
     * one that contains it. The closed side drawer is part of the screen's tree but left of its edge, so it is skipped.
     */
    private fun button(label: String): SemanticsNodeInteraction {
        val nodes = rule.onAllNodes(hasClickAction() and !hasSetTextAction())
        val shown = nodes.fetchSemanticsNodes(false).map { node ->
            if (node.positionInRoot.x < 0) emptyList()
            else node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text.replace(ROW_NUMBER, "").trim() }
        }
        // A button's first text is its name; the rest describes it and can repeat another button's name.
        val at = shown.indexOfFirst { it.firstOrNull() == label }.takeIf { it >= 0 }
            ?: listOf<(String) -> Boolean>({ it == label }, { it.startsWith(label) }, { label in it })
                .firstNotNullOfOrNull { match -> shown.indexOfFirst { it.any(match) }.takeIf { it >= 0 } }
        return nodes[at ?: throw AssertionError("no \"$label\" button in $shown")]
    }

    fun tap(label: String) {
        untilShown("a \"$label\" button") { button(label) }
        press { button(label) }
    }

    fun tapTag(tag: String) {
        untilShown(tag) { rule.onNodeWithTag(tag).assertIsEnabled() }
        press { rule.onNodeWithTag(tag) }
    }

    /**
     * Taps as a person does, once the list stands still: a touch on a moving list only stops it. [find] runs again
     * for the tap itself, because rows above the button come and go while the list scrolls.
     */
    private fun press(find: () -> SemanticsNodeInteraction) {
        still(find)
        scrollTo(find)
        find().performClick()
    }

    /** Waits until the node has kept its place for a second on the screen's own clock. */
    private fun still(find: () -> SemanticsNodeInteraction) {
        var at: Offset? = null
        var same = 0
        repeat(150) {
            step()
            val now = runCatching { find().fetchSemanticsNode().positionInRoot }.getOrNull()
            if (now != null && now == at) same++ else { at = now; same = 0 }
            if (same == 10) return
        }
        throw AssertionError("the screen never stood still\n" + report())
    }

    /**
     * Drags the list until the button is in its upper half, clear of the floating "Latest" button. It is a real drag: the
     * chat follows its latest row until a finger moves it, so a scroll made in code is pulled back.
     */
    private fun scrollTo(find: () -> SemanticsNodeInteraction) {
        var before: Offset? = null
        repeat(30) {
            val target = find().fetchSemanticsNode()
            val list = generateSequence(target.parent) { it.parent }.firstOrNull { SemanticsActions.ScrollBy in it.config } ?: return
            val view = list.boundsInRoot
            val by = target.positionInRoot.y + target.size.height / 2f - (view.top + view.height * 0.35f)
            if (abs(by) < view.height / 8 || target.positionInRoot == before) return
            before = target.positionInRoot
            rule.onNode(SemanticsMatcher("the list") { it.id == list.id }).performTouchInput {
                val drag = by.coerceIn(-height * 0.35f, height * 0.35f)
                drag(-drag)
            }
            still(find)
        }
    }

    /** The first of [labels] whose whole button is on the screen: its centre, as a place to touch. */
    fun placeOf(labels: List<String>): Offset = labels.firstNotNullOfOrNull { label ->
        runCatching { button(label).fetchSemanticsNode() }.getOrNull()?.takeIf { it.boundsInRoot.height >= it.size.height - 1 }?.boundsInRoot?.center
    } ?: throw AssertionError("none of $labels is wholly on the screen\n" + report())

    /** The name of the button a finger at [at] is on, or null. */
    fun under(at: Offset): String? = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false)
        .firstOrNull { it.boundsInRoot.contains(at) }?.config?.getOrElse(SemanticsProperties.Text) { emptyList() }
        ?.firstOrNull()?.text?.replace(ROW_NUMBER, "")?.trim()

    /** How far down the screen [label]'s button starts, or null while it is not there. */
    fun topOf(label: String): Float? = runCatching { button(label).fetchSemanticsNode().positionInRoot.y }.getOrNull()

    // A finger on one place of the glass: unlike [tap], nothing looks the button up again between down and up.
    fun fingerDown(at: Offset) { rule.onRoot().performTouchInput { down(at) } }
    fun fingerUp() { rule.onRoot().performTouchInput { up() } }

    /** Scrolls the chat up by finger, off its latest row, until one of [labels] is wholly on the screen. */
    fun scrollUpTo(labels: List<String>) {
        repeat(20) {
            val list = labels.firstNotNullOf { l -> runCatching { button(l).fetchSemanticsNode() }.getOrNull() }
                .let { n -> generateSequence(n.parent) { it.parent }.first { SemanticsActions.ScrollBy in it.config } }
            rule.onNode(SemanticsMatcher("the list") { it.id == list.id }).performTouchInput { drag(minOf(70.dp.toPx(), height * 0.35f)) }
            settle(800) // the chat decides 400 ms after the finger whether it still follows its latest row
            if (runCatching { placeOf(labels) }.isSuccess) return
        }
        placeOf(labels)
    }

    fun hideKeyboard() {
        scenario.onActivity { it.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
    }

    /** One step of the screen's clock, for a test that watches something move. */
    fun tick() = step()

    fun untilShown(what: String, check: () -> Unit) {
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            val miss = runCatching(check).exceptionOrNull() ?: return
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out waiting for $what: ${miss.message}\n" + report())
            step()
        }
    }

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

    /** The lowest text box on the screen; the closed side drawer, left of the edge, has a filter box of its own. */
    private fun messageBox(): SemanticsNodeInteraction {
        val boxes = rule.onAllNodes(hasSetTextAction())
        val at = boxes.fetchSemanticsNodes(false).withIndex().filter { it.value.positionInRoot.x >= 0 }
            .maxByOrNull { it.value.positionInRoot.y } ?: throw AssertionError("no text box on the screen")
        return boxes[at.index]
    }

    /** Types [text] in the message box and presses Send, as a person does. */
    fun send(text: String) {
        untilShown("the message box") { messageBox().assertExists() }
        messageBox().performTextInput(text)
        untilShown("the Send button") { rule.onNode(SEND).assertIsEnabled() }
        press { rule.onNode(SEND) } // the keyboard moves the button
    }

    fun openTerminal() {
        untilShown("the More button") { rule.onNodeWithContentDescription("More").assertExists() }
        press { rule.onNodeWithContentDescription("More") }
        untilShown("the pane menu") { rule.onNodeWithText("Terminal view").assertExists() }
        press { rule.onNodeWithText("Terminal view") }
    }

    private fun words(node: androidx.compose.ui.semantics.SemanticsNode) =
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString(" / ") { it.text }
    /** Run 6's own steps: one lookup by place in the list, its scroll in code, then the tap. */
    fun run6Drift(label: String): String {
        val out = StringBuilder()
        fun list() = rule.onAllNodes(hasClickAction() and !hasSetTextAction()).fetchSemanticsNodes(false)
            .filter { it.positionInRoot.x >= 0 }.mapIndexed { i, n -> "$i:${words(n).take(24)}@${n.positionInRoot.y.toInt()}" }
        val node = button(label)
        out.append("notice ${vm.notice}; looked up: ${words(node.fetchSemanticsNode())} in ${list()}\n")
        repeat(10) {
            val target = node.fetchSemanticsNode()
            val l = generateSequence(target.parent) { it.parent }.firstOrNull { SemanticsActions.ScrollBy in it.config } ?: return@repeat
            val view = l.boundsInRoot
            val top = target.positionInRoot.y - view.top
            val bottom = target.positionInRoot.y + target.size.height - view.bottom
            if (top >= 0 && bottom <= 0 || top < 0 && bottom > 0) return@repeat
            val by = if (abs(top) < abs(bottom)) top else bottom
            rule.runOnUiThread { l.config[SemanticsActions.ScrollBy].action?.invoke(0f, by) }
            settle(300)
            out.append("after scroll by $by: ${words(node.fetchSemanticsNode())} in ${list()}\n")
        }
        settle(200)
        out.append("notice ${vm.notice}; at the tap: ${words(node.fetchSemanticsNode())} in ${list()}\n")
        node.performClick()
        settle(4_000)
        return out.append("sent ${host.received}\n").toString()
    }

    fun dragProbe(label: String, part: Float, from: Float): String {
        fun list() = generateSequence(button(label).fetchSemanticsNode().parent) { it.parent }.first { SemanticsActions.ScrollBy in it.config }
        fun at() = list().let { l -> l.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { "${it.value().toInt()}/${it.maxValue().toInt()}" } }
        val l = list(); val seen = mutableListOf(at())
        rule.onNode(SemanticsMatcher("the list") { it.id == l.id }).performTouchInput {
            val by = height * part
            down(androidx.compose.ui.geometry.Offset(width / 2f, height * from))
            repeat(10) { moveBy(Offset(0f, by / 10)) }
            moveBy(Offset.Zero, delayMillis = 200)
            up()
        }
        seen += "up:" + at()
        repeat(40) { step(); at().let { if (it != seen.last()) seen += it } }
        return "under ${under(Offset(l.boundsInRoot.center.x, l.boundsInRoot.top + l.size.height * from))} list ${l.boundsInRoot.top.toInt()}..${l.boundsInRoot.bottom.toInt()} drag ${(l.size.height * part).toInt()} px: $seen $label at ${topOf(label)}"
    }

    override fun close() { scenario.close() }
}

private fun TouchInjectionScope.drag(by: Float) {
    down(center)
    repeat(10) { moveBy(Offset(0f, by / 10)) }
    moveBy(Offset.Zero, delayMillis = 200) // no fling
    up()
}

/** The round Send button, or the Send half of the split button a working agent's pane shows. */
private val SEND = hasContentDescription("Send") or SemanticsMatcher("sends immediately") {
    it.config.getOrNull(SemanticsActions.OnClick)?.label == "Send immediately"
}

private val ROW_NUMBER = Regex("""^\d+[.)]?\s+""")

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
