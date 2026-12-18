package com.billmongan.herdrdroid.acceptance

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.notify.Notify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * One agent asks a second question while the first one's alert is open in the notification shade. A finger that was
 * aimed at the first question's button must not answer the second one. The alerts come from the app's own watcher and
 * the taps go through Android's real shade to the app's own receiver; only the agent is a stand-in.
 */
@RunWith(Parameterized::class)
internal class NotificationButtonsAcceptanceTest(private val pair: String) {
    @get:Rule val rule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val shade = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val alerts = context.getSystemService(NotificationManager::class.java)

    private val question = asset("claude-2214-composer/question.txt")
    private val approval = asset("claude/sim/approval.ansi")
    private val animals = listOf("Red" to "Cat", "red" to "cat", "Green" to "Mouse", "green" to "mouse", "Blue" to "Bird", "blue" to "bird",
        "color" to "animal", "Color" to "Animal").fold(question) { s, (a, b) -> s.replace(a, b) }
    private val colorRows = listOf("Red", "Green", "Blue", "Other")
    private val animalRows = listOf("Cat", "Mouse", "Bird", "Other")
    private val approvalRows = listOf("Yes", "Yes, and switch", "No")

    private val first = if (pair.startsWith("question")) question to colorRows else approval to approvalRows
    private val second = when (pair) {
        "question, question" -> animals to animalRows
        "approval, approval" -> approval.replace("sample.txt", "plan-b.txt") to approvalRows
        else -> approval to approvalRows
    }

    @Before fun prepare() {
        shade.serviceInfo = shade.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) shade.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(context)
        alerts.cancelAll()
        shell("mkdir -p /data/local/tmp/notification-buttons")
    }

    @After fun closeShade() {
        shade.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        alerts.cancelAll()
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(shade.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { shell("screencap -p /data/local/tmp/notification-buttons/${pair.replace(", ", "-")}-$name.png") }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun add(node: AccessibilityNodeInfo?) {
            if (node == null) return
            all += node
            for (i in 0 until node.childCount) add(node.getChild(i))
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) shade.clearCache()
        shade.windows.mapNotNull { it.root }.filter { it.packageName == "com.android.systemui" }.forEach { it.refresh(); add(it) }
        return all.filter { it.isVisibleToUser }
    }
    /** The alert's buttons as the shade shows them, by label. */
    private fun buttons(): List<Pair<String, Rect>> = nodes().filter { it.viewIdResourceName == "android:id/action0" }
        .map { it.text.toString() to Rect().also(it::getBoundsInScreen) }
    private fun alertText() = alerts.activeNotifications.map { it.notification }.firstOrNull { Notify.isActionableCard(it) }
        ?.let { "${it.extras.getCharSequence(Notification.EXTRA_TEXT)}" }
    private fun title() = alerts.activeNotifications.firstOrNull { it.packageName == context.packageName }
        ?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)

    private var downAt = 0L
    private fun finger(action: Int, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val event = MotionEvent.obtain(downAt, now, action, x.toFloat(), y.toFloat(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue("the touch went in", shade.injectInputEvent(event, true))
        event.recycle()
    }

    private val started = SystemClock.elapsedRealtime()
    private val seen = mutableListOf<String>()
    private fun look(): List<Pair<String, Rect>> {
        val now = buttons()
        val text = now.joinToString { "${it.first} ${it.second.toShortString()}" }.ifEmpty { "no buttons" }
        if (seen.lastOrNull()?.substringAfter(" ms: ") != text) seen += "${SystemClock.elapsedRealtime() - started} ms: $text"
        return now
    }

    /** Opens the app with the first question's alert in the open shade. [test] gets the app, the agent and the first button. */
    private fun withFirstAlert(test: (OpenApp, RecordingHost, Pair<String, Rect>) -> Unit) {
        val host = RecordingHost("claude", asset("claude/sim/idle.ansi"), "idle")
        OpenApp(rule, host).use { app ->
            app.settle(1_000)
            app.state("watching", true)
            poll(app)
            ask(app, host, first)
            app.until("the first question's alert") { alertText() != null }
            assertTrue("the shade opens", shade.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
            val end = SystemClock.elapsedRealtime() + 15_000
            var expanded = false
            while (buttons().isEmpty()) {
                app.tick()
                if (!expanded && SystemClock.elapsedRealtime() > end - 11_000) {
                    nodes().firstOrNull { it.viewIdResourceName == "android:id/expand_button" }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    expanded = true
                }
                if (SystemClock.elapsedRealtime() > end) {
                    picture("no-buttons")
                    throw AssertionError("no buttons in the shade; alert title=${title()} text=${alertText()} ids=${nodes().mapNotNull { it.viewIdResourceName }.distinct()}")
                }
            }
            app.settle(1_500)
            picture("1-first")
            test(app, host, look().first())
        }
    }

    /** What the app's refresh does with a new pane list while the pane is not on its screen. */
    private fun poll(app: OpenApp) {
        app.tick()
        rule.runOnUiThread {
            app.vm.foreground = false
            val server = checkNotNull(app.vm.current)
            app.vm.noticeChanges(server.id, server.label, app.vm.panes) { app.vm.herdr }
        }
    }

    private val entries = mutableListOf<String>()
    private fun ask(app: OpenApp, host: RecordingHost, dialog: Pair<String, List<String>>) {
        val menu = Menu(dialog.second, numbers = true)
        host.react = { entry -> runCatching { menu.press(entry) }.getOrElse { "key $entry" }?.let { entries += it; host.screen = asset("claude/sim/idle.ansi"); host.status = "idle" } }
        host.screen = dialog.first; host.status = "blocked"
        poll(app)
    }

    /** Words only the second question has. */
    private val mark = if (pair == "question, question") "animal" else if (pair == "approval, approval") "plan-b.txt" else "sample.txt"
    private var textAt = 0L

    /** The agent moves on by itself (answered at the computer) and asks the second question at once. [buttons]: wait for its buttons too. */
    private fun swap(app: OpenApp, host: RecordingHost, buttons: Boolean = true) {
        host.screen = asset("claude/working.ansi"); host.status = "working"
        poll(app)
        repeat(2) { app.tick(); look() }
        textAt = 0L
        ask(app, host, second)
        val end = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            app.tick()
            val shown = look().isNotEmpty()
            val inShade = nodes().any { mark in (it.text ?: "") }
            if (inShade && textAt == 0L) { textAt = SystemClock.elapsedRealtime(); seen += "${textAt - started} ms: the second question's text" }
            if (inShade && (shown || !buttons)) return
            if (SystemClock.elapsedRealtime() > end) {
                picture("no-second")
                throw AssertionError("the second question's buttons did not show: $seen title=${title()}")
            }
        }
    }

    private fun note(what: String, host: RecordingHost) =
        "MOVING [notification $pair] $what; buttons $seen; sent ${host.received}, picked $entries; alert now <${title()}>".also(::println)

    private fun tap(at: Rect) {
        finger(MotionEvent.ACTION_DOWN, at.centerX(), at.centerY()); SystemClock.sleep(60); finger(MotionEvent.ACTION_UP, at.centerX(), at.centerY())
    }

    /** A tap meant for the first question that lands [lateMs] after the second one can be read. */
    private fun lateTap(lateMs: Long) = withFirstAlert { app, host, aimed ->
        swap(app, host, buttons = false)
        while (SystemClock.elapsedRealtime() - textAt < lateMs) { app.tick(); look() }
        val under = look().firstOrNull { it.second.contains(aimed.second.centerX(), aimed.second.centerY()) }?.first
        val after = SystemClock.elapsedRealtime() - textAt
        tap(aimed.second)
        picture("2-tapped-$lateMs")
        app.settle(4_000)
        val what = note("tap $after ms after the second question's text: aimed at <${aimed.first}>, then under it <$under>", host)
        assertEquals(what, emptyList<String>(), host.received.toList())
    }

    @Test fun aTap100MsAfterTheSecondQuestionSendsNothing() = lateTap(100)
    @Test fun aTap500MsAfterTheSecondQuestionSendsNothing() = lateTap(500)
    @Test fun aTap1000MsAfterTheSecondQuestionSendsNothing() = lateTap(1_000)
    @Test fun aTap3000MsAfterTheSecondQuestionSendsNothing() = lateTap(3_000)

    /** The second question's alert has one button, which opens the app and answers nothing. */
    @Test fun theSecondQuestionsAlertOnlyOpensTheApp() = withFirstAlert { app, host, _ ->
        swap(app, host)
        repeat(100) { app.tick(); look() }
        val own = look()
        own.firstOrNull()?.let { tap(it.second) }
        app.settle(4_000)
        val what = note("the second question's own buttons ${own.map { it.first }}", host)
        assertEquals(what, listOf("OPEN"), own.map { it.first.uppercase() })
        assertEquals(what, emptyList<String>(), host.received.toList())
    }

    /** With no alert on the pane for more than ten seconds, a question has its own buttons again and they answer it. */
    @Test fun aQuestionAfterAQuietWhileAnswersFromItsAlert() = withFirstAlert { app, host, aimed ->
        host.screen = asset("claude/working.ansi"); host.status = "working"
        poll(app)
        // The quiet time starts when the first alert is gone, not when its question is.
        val gone = SystemClock.elapsedRealtime() + 15_000
        while (look().isNotEmpty() && SystemClock.elapsedRealtime() < gone) app.tick()
        assertEquals("the first alert stayed", 0, look().size)
        val quiet = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < quiet) { app.tick(); look() }
        ask(app, host, second)
        val end = SystemClock.elapsedRealtime() + 15_000
        while (look().isEmpty() && SystemClock.elapsedRealtime() < end) app.tick()
        app.settle(1_500)
        val own = look().firstOrNull()
        own?.let { tap(it.second) }
        app.settle(4_000)
        val what = note("after 12 quiet seconds, first <${aimed.first}>, then tap on <${own?.first}>", host)
        assertTrue(what + "\n" + app.report(), entries.size == 1 && own?.first.equals(second.second[0], ignoreCase = true))
    }

    @Test fun aPressHeldAcrossTheSwapAnswersNothing() = withFirstAlert { app, host, aimed ->
        val (x, y) = aimed.second.centerX() to aimed.second.centerY()
        finger(MotionEvent.ACTION_DOWN, x, y)
        val swapped = runCatching { swap(app, host) }
        val under = look().firstOrNull { it.second.contains(x, y) }?.first
        picture("3-held")
        finger(MotionEvent.ACTION_UP, x, y)
        app.settle(4_000)
        val what = note("held across the swap: down on <${aimed.first}> at $x,$y, up on <$under>, swap ${swapped.exceptionOrNull()?.message ?: "shown"}", host)
        assertEquals(what, emptyList<String>(), host.received.toList())
    }

    @Test fun theFirstAlertsOwnButtonSendsNothingAfterTheSwap() = withFirstAlert { app, host, aimed ->
        val old = alerts.activeNotifications.map { it.notification }.first { Notify.isActionableCard(it) }.actions.first { "${it.title}".equals(aimed.first, ignoreCase = true) }.actionIntent
        swap(app, host)
        old.send()
        app.settle(4_000)
        val what = note("the first alert's own <${aimed.first}> sent after the swap", host)
        assertEquals(what, emptyList<String>(), host.received.toList())
    }

    /** So that the three above cannot pass on an alert whose buttons do nothing. */
    @Test fun aTapOnTheShownButtonAnswers() = withFirstAlert { app, host, aimed ->
        finger(MotionEvent.ACTION_DOWN, aimed.second.centerX(), aimed.second.centerY()); SystemClock.sleep(60)
        finger(MotionEvent.ACTION_UP, aimed.second.centerX(), aimed.second.centerY())
        app.settle(4_000)
        val what = note("plain tap on <${aimed.first}>", host)
        assertTrue(what + "\n" + app.report(), entries.size == 1)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun pairs() = listOf("question, question", "approval, approval", "question, approval")
    }
}
