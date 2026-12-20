package com.billmongan.herdrdroid.acceptance

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.runtime.MutableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.abs
import org.junit.Assert.assertEquals

internal fun asset(name: String): String =
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).bufferedReader().use { it.readText() }

/** Longer than any case takes. */
private const val HUNG_MS = 150_000L
private var watching: Thread? = null

/** The app's real activity, open on [host]'s pane in place of an SSH connection. */
internal class OpenApp(private val rule: ComposeTestRule, val host: RecordingHost) : AutoCloseable {
    private val scenario: ActivityScenario<MainActivity>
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
    private fun publish() {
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

    /** Whether [text] is on the screen itself, not in the closed side drawer left of its edge. */
    fun shows(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes(false).any { it.positionInRoot.x >= 0 }

    fun has(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes(false).isNotEmpty()

    /**
     * The button or row a person would tap for [label]: the label alone first, then one that starts with it, then
     * one that contains it, then one a screen reader calls that (the title bar shortens its words). The closed side drawer is part of the screen's tree but left of its edge, so it is skipped.
     */
    private fun button(label: String): SemanticsNodeInteraction {
        val nodes = rule.onAllNodes(hasClickAction() and !hasSetTextAction())
        val found = nodes.fetchSemanticsNodes(false)
        val shown = found.map { node ->
            if (node.positionInRoot.x < 0) emptyList()
            else node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text.replace(ROW_NUMBER, "").trim() }
        }
        // A button's first text is its name; the rest describes it and can repeat another button's name.
        val at = shown.indexOfFirst { it.firstOrNull() == label }.takeIf { it >= 0 }
            ?: listOf<(String) -> Boolean>({ it == label }, { it.startsWith(label) }, { label in it })
                .firstNotNullOfOrNull { match -> shown.indexOfFirst { it.any(match) }.takeIf { it >= 0 } }
            ?: found.indexOfFirst { n -> n.positionInRoot.x >= 0 && n.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { label in it } }.takeIf { it >= 0 }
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
     * chat follows its latest row until a finger moves it, so a scroll made in code is pulled back. A drag that brings
     * it no nearer is tried again later: with the keyboard open on a small screen, a notice can leave the list no height
     * until it goes away by itself.
     */
    private fun scrollTo(find: () -> SemanticsNodeInteraction) {
        var nearest = Float.MAX_VALUE
        var stuck = 0
        repeat(60) {
            val target = find().fetchSemanticsNode()
            val list = generateSequence(target.parent) { it.parent }.firstOrNull { SemanticsActions.ScrollBy in it.config } ?: return
            val view = list.boundsInRoot
            val by = target.positionInRoot.y + target.size.height / 2f - (view.top + view.height * 0.35f)
            if (abs(by) < view.height / 8) return
            println("SCROLL button ${by.toInt()} from its place, list ${view.top} to ${view.bottom}")
            if (abs(by) < nearest - 1) { nearest = abs(by); stuck = 0 } else { if (++stuck == 4) return; settle(2_000) }
            rule.onNode(SemanticsMatcher("the list") { it.id == list.id }).performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(0f, -by.coerceIn(-height * 0.35f, height * 0.35f) / 10)) }
                moveBy(Offset.Zero, delayMillis = 200) // no fling
                up()
            }
            still(find)
        }
    }

    /**
     * Drags [list] by [by] of its height, one small move in each frame as a finger does. A drag that begins and ends
     * between two frames is one no person can make, and the app may not see it as a scroll.
     */
    private fun dragBy(list: SemanticsNode, by: (Int) -> Float) {
        val each = by(list.size.height) / 10
        val from = list.boundsInRoot.center
        val root = rule.onRoot()
        root.performTouchInput { down(from) }
        repeat(10) { rule.mainClock.advanceTimeByFrame(); root.performTouchInput { moveBy(Offset(0f, each)) } }
        repeat(3) { step() } // no fling
        root.performTouchInput { moveBy(Offset.Zero); up() }
    }

    /** A free place to touch on the first of [labels] whose whole button is on the screen: its centre, or near one of its ends. */
    fun placeOf(labels: List<String>): Offset = labels.firstNotNullOfOrNull { label ->
        runCatching { button(label).fetchSemanticsNode() }.getOrNull()?.takeIf { it.boundsInRoot.height >= it.size.height - 1 }?.let(::freePlace)
    } ?: throw AssertionError("none of $labels is wholly on the screen\n" + report())

    /** A place on [button] that no other button, such as the floating "Latest", lies over: a finger there would press that one. */
    private fun freePlace(button: SemanticsNode): Offset? {
        val around = generateSequence(button.parent) { it.parent }.map { it.id }.toSet() + button.id
        val others = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false).filter { it.id !in around }
        val box = button.boundsInRoot
        for (part in listOf(0.5f, 0.2f, 0.8f)) {
            val at = Offset(box.left + box.width * part, box.center.y)
            val over = others.firstOrNull { it.boundsInRoot.contains(at) } ?: return at
            println("SCROLL button is at $part under ${over.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString { it.text }} ${over.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }}")
        }
        return null
    }

    /** The name of the button a finger at [at] is on, or null. */
    fun under(at: Offset): String? = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false)
        .firstOrNull { it.boundsInRoot.contains(at) }?.config?.getOrElse(SemanticsProperties.Text) { emptyList() }
        ?.firstOrNull()?.text?.replace(ROW_NUMBER, "")?.trim()

    /** How far down the screen [label]'s button starts, or null while it is not there. */
    fun topOf(label: String): Float? = runCatching { button(label).fetchSemanticsNode().positionInRoot.y }.getOrNull()

    /** Where the thing a screen reader calls [name] is, or null while it is not there. */
    fun boundsOf(name: String) = rule.onAllNodes(hasContentDescription(name, substring = true)).fetchSemanticsNodes(false)
        .firstOrNull { it.positionInRoot.x >= 0 }?.boundsInRoot

    /** Every text that starts above [bottom], left to right. */
    fun textsAbove(bottom: Float) = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes(false)
        .filter { it.positionInRoot.x >= 0 && it.positionInRoot.y < bottom && it.boundsInRoot.width > 0 }
        .sortedBy { it.positionInRoot.x }.map { n -> n.config[SemanticsProperties.Text].joinToString(" ") { it.text } }

    // A finger on one place of the glass: unlike [tap], nothing looks the button up again between down and up.
    fun fingerDown(at: Offset) { rule.onRoot().performTouchInput { down(at) } }
    fun fingerUp() { rule.onRoot().performTouchInput { up() } }

    /** Scrolls the chat by finger, off its latest row, until one of [labels] is wholly on the screen. */
    fun scrollByFingerTo(labels: List<String>) {
        repeat(20) {
            untilShown("one of $labels") { checkNotNull(labels.firstNotNullOfOrNull(::topOf)) }
            val option = labels.firstNotNullOf { l -> runCatching { button(l).fetchSemanticsNode() }.getOrNull() }
            val list = generateSequence(option.parent) { it.parent }.first { SemanticsActions.ScrollBy in it.config }
            val (top, view) = option.positionInRoot.y to list.boundsInRoot
            println("SCROLL option at $top, list ${view.top} to ${view.bottom}")
            val below = top + option.size.height > view.bottom
            val reach = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density * 70
            dragBy(list) { minOf(reach, it * 0.35f).let { by -> if (below) -by else by } }
            settle(800) // the chat decides 400 ms after the finger whether it still follows its latest row
            if (runCatching { placeOf(labels) }.isSuccess) return
        }
        placeOf(labels)
    }

    fun hideKeyboard() {
        scenario.onActivity { it.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
    }

    // Only when a test asks for it: the phone counts it as an accessibility service.
    private val phone by lazy {
        InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
            serviceInfo = serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        }
    }

    /** Where the phone's own keyboard is on the glass, or null while it is down. */
    fun keyboard(): Rect? = phone.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { w -> Rect().also(w::getBoundsInScreen) }?.takeIf { it.height() > 0 }

    private fun place(node: SemanticsNode): Pair<Int, Int> {
        val at = IntArray(2).also { (node.root as ViewRootForTest).view.getLocationOnScreen(it) }
        return at[0] to at[1]
    }
    /** Where the part of [what] that shows is on the glass, in any window of the app. */
    fun onScreen(what: SemanticsMatcher): Rect = rule.onNode(what).fetchSemanticsNode().let { n ->
        val (x, y) = place(n)
        n.boundsInRoot.let { Rect(it.left.toInt() + x, it.top.toInt() + y, it.right.toInt() + x, it.bottom.toInt() + y) }
    }
    /** Whether all of [what] shows, over the line [bottom]. */
    fun wholeAbove(what: SemanticsMatcher, bottom: Int): Boolean =
        onScreen(what).bottom <= bottom && rule.onNode(what).fetchSemanticsNode().let { it.boundsInRoot.height >= it.size.height - 1 }

    /**
     * How often the window that holds [what] was laid out and drawn during [ms], while nobody touched it. A window at
     * rest is not laid out; a blinking cursor still draws it a few times.
     */
    fun layoutsAndDraws(what: SemanticsMatcher, ms: Long): Pair<Int, Int> {
        val window = (rule.onNode(what).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        val layouts = AtomicInteger()
        val draws = AtomicInteger()
        val onLayout = ViewTreeObserver.OnGlobalLayoutListener { layouts.incrementAndGet() }
        val onDraw = ViewTreeObserver.OnPreDrawListener { draws.incrementAndGet(); true }
        rule.runOnUiThread { window.viewTreeObserver.run { addOnGlobalLayoutListener(onLayout); addOnPreDrawListener(onDraw) } }
        settle(ms)
        rule.runOnUiThread { window.viewTreeObserver.run { removeOnGlobalLayoutListener(onLayout); removeOnPreDrawListener(onDraw) } }
        return layouts.get() to draws.get()
    }

    private var downAt = 0L
    private fun glass(action: Int, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val event = MotionEvent.obtain(downAt, now, action, x.toFloat(), y.toFloat(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        check(phone.injectInputEvent(event, true)) { "the touch at $x, $y did not go in" }
        event.recycle()
    }
    /** A touch on the glass itself: it reaches whatever window is there, the keyboard too. */
    fun fingerTap(at: Pair<Int, Int>) {
        glass(MotionEvent.ACTION_DOWN, at.first, at.second); tick(); glass(MotionEvent.ACTION_UP, at.first, at.second); settle(500)
    }
    fun fingerDrag(x: Int, from: Int, by: Int) {
        glass(MotionEvent.ACTION_DOWN, x, from)
        for (i in 1..10) { rule.mainClock.advanceTimeByFrame(); glass(MotionEvent.ACTION_MOVE, x, from + by * i / 10) }
        repeat(3) { tick() }
        glass(MotionEvent.ACTION_UP, x, from + by); settle(500)
    }

    /** Opens another pane, as a tap on it in the drawer does. */
    fun switchTo(pane: String) { rule.runOnUiThread { vm.openPane(pane) } }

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

    fun draft(text: String) {
        untilShown("the message box") { messageBox().assertExists() }
        messageBox().performTextInput(text)
    }

    /** Types [text] in the message box and presses Send, as a person does. */
    fun send(text: String) {
        draft(text)
        untilShown("the Send button") { rule.onNode(SEND).assertIsEnabled() }
        press { rule.onNode(SEND) } // the keyboard moves the button
    }

    fun openTerminal() {
        untilShown("the More button") { rule.onNodeWithContentDescription("More").assertExists() }
        press { rule.onNodeWithContentDescription("More") }
        untilShown("the pane menu") { rule.onNodeWithText("Terminal view").assertExists() }
        press { rule.onNodeWithText("Terminal view") }
    }

    override fun close() { watchdog.interrupt(); scenario.close() }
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
