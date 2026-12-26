package com.billmongan.herdrdroid.tour

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.acceptance.Glass
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** The phone that a tour runs on: an emulator, or Robolectric with one screen size. */
internal interface Phone {
    /** The size, theme and letter size, for the pictures' names and the index. */
    val size: String
    val dark: Boolean
    val font: Float
    /** The made-up computer's address and port as this phone reaches it. */
    val host: String
    val port: Int
    val folder: File
    fun picture(to: File)
    fun back(scenario: ActivityScenario<MainActivity>)
    val robolectric: Boolean get() = false
    fun pump() {}
    /** Ends a run that nothing else can end. */
    fun end() {}
}

/** One walk through a part of the app. [servers] is what each made-up computer shows at the start ([scene]). */
internal class Scene(val name: String, val servers: Map<String, JSONObject>, val afterCrash: Boolean = false, val walk: Tour.() -> Unit)

internal const val HARBOR = "harbor"
internal const val MEADOW = "meadow"

/**
 * The app open on the made-up computers of tools/tour/host. Each [part] of a scene is checked by itself: one that fails is
 * written down with its picture, and the walk goes on, so that one run shows everything. docs/tour.md has the rest.
 */
internal class Tour(rule: ComposeTestRule, val phone: Phone, private val scene: Scene) : Glass(rule, phone::pump) {
    public override lateinit var scenario: ActivityScenario<MainActivity>
        private set
    lateinit var vm: AppViewModel
        private set
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val lines = File(phone.folder.apply { mkdirs() }, "${scene.name}-${phone.size}${if (phone.dark) "-dark" else ""}-${phone.font}.jsonl").apply { delete() }
    private var shots = 0
    private var part = "start"
    private val failed = mutableListOf<String>()

    /** When the part that runs now began, for [watch]. */
    @Volatile private var began = 0L

    /** A part that never ends would hold the whole run: this writes down what the app does, then ends the part, and at last the run. */
    private fun watch(): Thread {
        val walk = Thread.currentThread()
        return thread(isDaemon = true, name = "tour-watch") {
            var told = 0L
            try {
                while (true) {
                    Thread.sleep(5_000)
                    val since = began
                    val ms = System.currentTimeMillis() - since
                    if (since == 0L || ms < SLOW_MS) continue
                    if (told != since) {
                        told = since
                        for (t in listOf(Looper.getMainLooper().thread, walk).distinct()) write("hung", "${t.name} ${t.state}\n" + t.stackTrace.take(60).joinToString("\n"))
                    }
                    if (ms > SLOW_MS * 2) phone.end() else if (ms > SLOW_MS * 3 / 2) walk.interrupt()
                }
            } catch (_: InterruptedException) { } // the walk is over
        }
    }

    fun run() {
        // An idle screen is waited for before each look at it. One that never rests has to say so soon, not after a minute each time.
        Class.forName("androidx.test.espresso.IdlingPolicies").getMethod("setMasterPolicyTimeout", Long::class.javaPrimitiveType, TimeUnit::class.java).invoke(null, 15L, TimeUnit.SECONDS)
        val watcher = watch()
        try {
            part("start") {
                scene.servers.forEach { (user, state) -> reset(user, state) }
                forget()
                if (scene.name == "advice-setting") com.billmongan.herdrdroid.store.AppPrefs(app).coordinatorAdviceOff = setOf(HARBOR)
                if (scene.afterCrash) CrashReport.write(app, "crash", "IllegalStateException: made-up crash", "")
                rule.mainClock.autoAdvance = false
                open()
            }
            if (failed.isEmpty()) scene.walk(this)
            scene.servers.keys.forEach { user ->
                val odd = received(user).filter { it.optString("kind") == "refused" }.map { it.optString("text") }.distinct()
                if (odd.isNotEmpty()) write("note", "the made-up herdr of $user did not know: $odd")
            }
        } finally { watcher.interrupt(); runCatching { close() } }
        if (failed.isNotEmpty()) throw AssertionError("${failed.size} parts failed:\n" + failed.joinToString("\n") { it.take(1500) })
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
        check(vm.getApplication<android.app.Application>() === app) { "the app of an earlier scene is still in use" }
        settle(500)
    }

    /** The app as it is after an install: nothing saved, and no look for a newer version, which would leave the made-up network. */
    private fun forget() {
        val left = ServerStore(app).all()
        if (left.isNotEmpty()) write("note", "servers were left over: ${left.map { it.id }}")
        app.getSharedPreferences("servers", Context.MODE_PRIVATE).edit().clear().commit()
        File(app.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty().forEach {
            app.getSharedPreferences(it.name.removeSuffix(".xml"), Context.MODE_PRIVATE).edit().clear().commit()
        }
        listOf(app.filesDir, app.noBackupFilesDir).flatMap { it.listFiles().orEmpty().toList() }.forEach { if (it.name in setOf("chats", "crash", "reports", "pane-reads")) it.deleteRecursively() }
        app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putBoolean("dailyCheck", false).commit()
    }

    // The made-up computers ------------------------------------------------------------------------

    fun reset(user: String, state: JSONObject) {
        val r = runBlocking { computer(user).execInput("herdr reset", state.toString().toByteArray(), 60) }
        check(r.exit == 0) { "the made-up computer refused the scene: ${r.out} ${r.err}" }
    }

    /** Runs [command] on the made-up computer, as someone at its keyboard would. */
    fun atComputer(user: String, command: String): String = runBlocking { computer(user).exec("bash -lc '" + command.replace("'", "'\\''") + "'", 60) }
        .also { check(it.exit == 0) { "$command: ${it.out} ${it.err}" } }.out

    fun received(user: String = HARBOR): List<JSONObject> = runBlocking { computer(user).exec("herdr received", 20) }.out.lines().filter { it.isNotBlank() }.map(::JSONObject)

    /** Waits until the computer got what [test] looks for, and then a little longer: it has to come [times] times and no more. */
    fun arrived(what: String, user: String = HARBOR, times: Int = 1, test: (JSONObject) -> Boolean) {
        fun got() = "The computer got:\n" + runCatching { received(user) }.getOrElse { listOf(JSONObject().put("no answer", "$it")) }.filter { it.optString("kind") != "refused" }.takeLast(10).joinToString("\n") { it.toString().take(300) } + "\n" + report()
        val end = System.currentTimeMillis() + 30_000
        // While the connection is broken on purpose, a look can fail too.
        while (runCatching { received(user).count(test) }.getOrDefault(0) < times) {
            check(System.currentTimeMillis() < end) { "$what did not arrive. " + got() }
            settle(400)
        }
        settle(1_500)
        val count = received(user).count(test)
        check(count == times) { "$what arrived $count times instead of $times. " + got() }
        write("arrived", what)
    }

    fun key(pane: String, key: String) = { o: JSONObject -> o.optString("pane") == pane && o.optString("kind") == "key" && o.optString("text") == key }
    fun message(pane: String, text: String) = { o: JSONObject -> o.optString("pane") == pane && o.optString("kind") in setOf("message", "text") && text in o.optString("text") }

    /** Saves [users] as servers of the app, signed in once before, and opens the first of them. */
    fun signIn(vararg users: String = scene.servers.keys.toTypedArray()) {
        val servers = users.map { u -> Server(id = u, name = u.replaceFirstChar(Char::uppercase), host = phone.host, port = phone.port, user = u, herdrPath = "herdr",
            fingerprint = fingerprint(), passwordCipher = "made up") }
        servers.forEach(ServerStore(app)::save)
        rule.runOnUiThread {
            vm.openPassword = { PASSWORD }
            vm.reloadServers()
            vm.connect(servers.first(), PASSWORD, remember = false, openAgent = true)
        }
        until("the connection") { connected() }
    }

    fun connected() = vm.current != null && !vm.connecting && vm.link == Link.CONNECTED

    private val computers = mutableMapOf<String, HerdrSsh>()
    private fun computer(user: String) = computers.getOrPut(user) { HerdrSsh(phone.host, phone.port, user, Credentials(null, PASSWORD), fingerprint(), { null }) }
    private fun fingerprint(): String = seen ?: runBlocking {
        val first = HerdrSsh(phone.host, phone.port, HARBOR, Credentials(null, PASSWORD), null, { null })
        try { first.exec("true"); error("the app did not ask about a new host key") } catch (e: UnconfirmedHostKey) { e.fingerprint } finally { first.close() }
    }.also { seen = it }

    // What a person does ----------------------------------------------------------------------------

    /** Opens the drawer from wherever the app is. A page that has none is left for the chat first. */
    fun drawer() {
        dismiss()
        onScreen { if (vm.screen !is Screen.Agent && vm.screen !in setOf(Screen.Home, Screen.Questions, Screen.Board, Screen.Cogload)) vm.screen = Screen.Home }
        // A page that opens closes the drawer, so one tap can come too early.
        untilShown("the drawer") { onScreen { if (!vm.drawerOpen) vm.drawerOpen = true }; check(on(hasTestTag("session-drawer-list")).isNotEmpty()) }
        settle(600)
    }

    /** Taps the drawer's [entry]. Rows of agents that come in can push it away once. */
    fun fromDrawer(entry: String) {
        // The page behind the drawer can mention the link in a note before the row has scrolled into view.
        fun choose() {
            if (entry != "Plugins") return go(entry)
            val link = hasAnyAncestor(hasTestTag("session-drawer-list")) and hasClickAction() and hasText(entry)
            reveal(entry, link)
            untilShown(entry) { check(on(link).isNotEmpty()) }
            press { rule.onNode(link) }
        }
        drawer(); settle(1_500)
        if (runCatching { choose() }.isFailure) { drawer(); choose() }
        settle(1_200)
    }

    fun openPane(pane: String) {
        rule.runOnUiThread { vm.drawerOpen = false; vm.openPane(pane) }
        settle(2_500)
    }

    /** Opens the agent's More menu and taps [entry], or leaves it open when that is null. */
    fun more(entry: String? = null) {
        tap("More"); settle(500)
        if (entry != null) { go(entry); settle(1_200) }
    }

    /** A finger that taps [label] twice, as an impatient one does. */
    fun tapTwice(label: String) {
        reveal(label); still { button(label) }
        button(label).performTouchInput { doubleClick() }
        settle(500)
    }

    /** Taps [label] after bringing it on the screen, and once more when rows that came in meanwhile pushed it out of the list, as a person would. */
    fun go(label: String) {
        reveal(label)
        try { tap(label) } catch (e: AssertionError) { if ("stood still" !in e.message.orEmpty() && "button" !in e.message.orEmpty()) throw e; reveal(label); tap(label) }
    }

    /** Taps the first control with the test tag [tag] after bringing it on the screen. */
    fun goTag(tag: String) {
        reveal(tag, hasTestTag(tag))
        untilShown(tag) { check(on(hasTestTag(tag)).isNotEmpty()) { "not on the screen" } }
        // Found again each time: a card that is drawn anew has another node.
        press { on(hasTestTag(tag)).first().id.let { id -> rule.onNode(SemanticsMatcher(tag) { it.id == id }) } }
        settle(500)
    }

    /** Goes back until no window lies over the app's own screen. */
    fun dismiss() {
        repeat(4) { if (rule.onAllNodes(isRoot()).fetchSemanticsNodes(false).size > 1) back() }
    }

    /** Scrolls the list in front, which can draw only its visible rows, down to its end and then from its top until [text] is there. */
    fun reveal(text: String, want: SemanticsMatcher = hasText(text, substring = true) or SemanticsMatcher("says $text") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { text in it } }) {
        fun there() = on(want).isNotEmpty()
        settle(300)
        while (!there() && scrollDown()) Unit
        if (there()) return
        front()?.let { scrollBy(it, -100_000f) }
        while (!there() && scrollDown()) Unit
    }

    fun type(field: String, text: String, replace: Boolean = false) {
        val box = hasSetTextAction() and (hasText(field, substring = true) or hasTestTag(field))
        reveal(field)
        untilShown("the box $field") { check(on(box).isNotEmpty()) }
        val at = rule.onAllNodes(box)[0]
        if (replace) at.performTextReplacement(text) else at.performTextInput(text)
        settle(300)
    }

    fun renameTo(name: String) {
        // Robolectric can stall on the first semantics lookup after editing this dialog.
        // Capture the visible button's action while the old name is still in the field.
        val save = if (phone.robolectric) {
            val node = button("Save").assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            checkNotNull(node.config[SemanticsActions.OnClick].action)
        } else null
        type("Name", name, replace = true)
        if (save == null) go("Save") else onScreen { check(save()) }
    }

    fun hold(label: String) {
        reveal(label)
        untilShown("\"$label\" to hold") { check(holdable(label).isNotEmpty()) }
        val id = holdable(label).first().id
        val at: SemanticsNodeInteraction = rule.onNode(SemanticsMatcher("held") { it.id == id })
        still { at }
        at.performTouchInput { down(center) }
        repeat(8) { step() }
        settle(500)
        // The row may have moved away meanwhile. A finger that stays down would spoil every later hold.
        runCatching { at.performTouchInput { up() } }.recoverCatching { rule.onAllNodes(androidx.compose.ui.test.isRoot())[0].performTouchInput { up() } }
        settle(700)
    }
    private fun holdable(label: String) = on(SemanticsMatcher("can be held: $label") { n ->
        SemanticsActions.OnLongClick in n.config && (n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label in it.text } ||
            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { label in it })
    })

    /** Does [block] on the app's own thread, for a step that is not the thing under test. */
    fun onScreen(block: () -> Unit) = rule.runOnUiThread(block)

    fun back() { phone.back(scenario); settle(900) }

    /** The nodes of [matcher] that are on the screen and not in the closed drawer. */
    fun on(matcher: SemanticsMatcher): List<SemanticsNode> = rule.onAllNodes(matcher).fetchSemanticsNodes(false).let { all ->
        // Places are read on the app's own thread, where nothing moves meanwhile. A list keeps a row that has just left it,
        // or that comes next, without drawing it: its nodes are found, but nobody can see or tap them.
        rule.runOnUiThread { all.filter { it.layoutInfo.isPlaced && it.positionInRoot.x >= 0 && it.size.width > 0 } }
    }

    fun see(vararg texts: String) = texts.forEach { t -> untilShown("\"$t\"") { check(shows(t) || on(hasTestTag(t)).isNotEmpty()) { "not on the screen" } } }

    // What the tour writes down ----------------------------------------------------------------------

    /** One thing to try. A failure is written down with a picture, and the walk goes on. */
    // Avoid Espresso and semantics here. Both wait for the idle state that just timed out.
    private fun sampleIdleFailure() {
        val main = Looper.getMainLooper().thread
        repeat(5) { sample ->
            if (sample > 0) Thread.sleep(200)
            val stack = main.stackTrace.joinToString("\n")
            val clock = rule.mainClock
            val states = Recomposer.runningRecomposers.value.map {
                "hasPendingWork=${it.hasPendingWork} currentState=${runBlocking { it.state.first() }} changes=${it.changeCount}"
            }
            write("idle-sample", "main ${main.state}\n$stack") {
                put("sample", sample + 1).put("timeMs", System.currentTimeMillis())
                put("clockMs", clock.currentTime).put("autoAdvance", clock.autoAdvance)
                put("recomposers", org.json.JSONArray(states))
            }
        }
    }

    fun part(name: String, block: () -> Unit) {
        part = name
        val t = System.currentTimeMillis()
        began = t
        try { block(); write("passed", "${System.currentTimeMillis() - t} ms") } catch (e: Throwable) {
            failed += "$name: ${e.message}"
            write("failed", e.message.orEmpty().ifBlank { e.toString() }.lineSequence().take(20).joinToString("\n").take(2400))
            if (e !is AssertionError && e !is IllegalStateException || "measure" in e.message.orEmpty()) write("stack", e.stackTraceToString().take(6000))
            if (generateSequence(e) { it.cause }.any { it.javaClass.simpleName == "AppNotIdleException" }) {
                runCatching { sampleIdleFailure() }.onFailure { write("note", "Idle sampling failed: $it") }
            }
            if ("idle" in e.message.orEmpty()) runCatching { write("windows", windows()) }
            // A line that comes twice a second would leave no room for what the connection did.
            val log = com.billmongan.herdrdroid.diag.DiagLog.text().lines()
            write("log", (log.filter { "[link]" in it }.takeLast(40) + log.takeLast(20)).distinct().joinToString("\n"))
            began = System.currentTimeMillis()
            runCatching { picture("failed") }
            // A window that this part left open would fail every part after it.
            runCatching { dismiss() }
        } finally { began = 0 }
    }

    /** A picture of the whole screen, with what a script can say of its looks: small targets, cut text and what can be tapped. */
    fun picture(state: String) {
        settle(500)
        val name = "%s-%02d-%s-%s-%s%s-%s.png".format(scene.name, ++shots, plain(part), plain(state), phone.size, if (phone.dark) "-dark" else "", phone.font)
        // The phone gives no picture of a screen that the app keeps out of screenshots: the key and the codes.
        if (runCatching { phone.picture(File(phone.folder, name)) }.isFailure) { write("note", "no picture of $state: this screen is kept out of pictures"); return }
        val looks = runCatching(::looks).getOrElse { listOf("not read: " + it.stackTraceToString().take(3000)) }
        write("picture", state) { put("file", name).put("looks", org.json.JSONArray(looks)).put("taps", org.json.JSONArray(taps())) }
    }

    /** Pictures of a long screen, one for each height of it. */
    fun pages(state: String, most: Int = 12) {
        picture("$state 1")
        for (n in 2..most) {
            if (!scrollDown()) return
            picture("$state $n")
        }
    }

    /** The list in front: the drawer's while it is open, else the largest of the window on top. */
    private fun front(): SemanticsNode? {
        val all = on(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).filter { SemanticsActions.ScrollBy in it.config }
        val top = rule.onAllNodes(isRoot()).fetchSemanticsNodes(false).lastOrNull()?.root
        val here = all.filter { it.root === top }.ifEmpty { all }
        return here.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "session-drawer-list" }?.takeIf { vm.drawerOpen }
            ?: rule.runOnUiThread { here.maxByOrNull { it.boundsInRoot.height * it.boundsInRoot.width } }
    }

    private fun scrollBy(list: SemanticsNode, by: Float) {
        rule.onNode(SemanticsMatcher("the list") { it.id == list.id }).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        settle(800)
    }

    /** Moves the list in front on by most of its height; false at its end. */
    fun scrollDown(): Boolean {
        val list = front() ?: return false
        val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
        val before = range.value()
        if (before >= range.maxValue()) return false
        scrollBy(list, rule.runOnUiThread { list.boundsInRoot.height } * 0.85f)
        return range.value() != before
    }

    /** Each window of the app, and which of its views still ask to be laid out. */
    private fun windows(): String = rule.runOnUiThread {
        fun asking(v: View): List<String> = (if (v.isLayoutRequested) listOf(v.javaClass.name.substringAfterLast('.')) else emptyList()) +
            ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { asking(g.getChildAt(it)) } } ?: emptyList())
        WindowInspector.getGlobalWindowViews().joinToString("\n") { v ->
            "${v.javaClass.simpleName} ${v.width}x${v.height} measured ${v.measuredWidth}x${v.measuredHeight} shown=${v.isShown} attached=${v.isAttachedToWindow} asks to be laid out: ${asking(v)}"
        }
    }

    private fun looks(): List<String> {
        val buttons = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false)
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes(false)
        return rule.runOnUiThread {
            val small = buttons.filter { it.positionInRoot.x >= 0 && whole(it) }.mapNotNull { n ->
                val d = n.layoutInfo.density.density
                val box = n.touchBoundsInRoot
                if (box.width / d < 47.5f || box.height / d < 47.5f) "target %.0fx%.0f dp: %s".format(box.width / d, box.height / d, nameOf(n)) else null
            }
            val cut = texts.filter { it.positionInRoot.x >= 0 && whole(it) }.mapNotNull { n ->
                val got = mutableListOf<TextLayoutResult>()
                n.config[SemanticsActions.GetTextLayoutResult].action?.invoke(got)
                got.firstOrNull()?.takeIf { r -> r.hasVisualOverflow || (0 until r.lineCount).any(r::isLineEllipsized) }?.let { "text cut: " + it.layoutInput.text.text.take(90) }
            }
            (small + cut).distinct()
        }
    }

    /** Whether all of [n] is in view: one that is scrolled half away is no fault. */
    private fun whole(n: SemanticsNode): Boolean {
        val b: Rect = n.boundsInRoot
        return b.width > 0 && b.height >= n.size.height - 1 && b.width >= n.size.width - 1
    }
    private fun nameOf(n: SemanticsNode) = (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
        .joinToString(" ").ifBlank { n.config.getOrNull(SemanticsProperties.TestTag) ?: "no name" }.take(80)
    private fun taps() = on(hasClickAction()).map(::nameOf).distinct().take(80)

    private fun plain(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
    private fun write(kind: String, text: String, more: JSONObject.() -> Unit = {}) = lines.appendText(
        JSONObject().put("scene", scene.name).put("part", part).put("kind", kind).put("text", text).put("size", phone.size).put("dark", phone.dark).put("font", phone.font.toDouble())
            .apply(more).toString() + "\n")

    override fun noted(what: String) = write("note", what)

    override fun report(): String = "screen=${vm.screen} link=${vm.link} notice=${vm.notice} error=${vm.error}\ncan be tapped: ${taps()}\n" +
        "texts: " + on(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).flatMap { n -> n.config[SemanticsProperties.Text].map { it.text.take(60) } }.take(60)

    override fun close() {
        computers.values.forEach { it.close() }
        if (::scenario.isInitialized) scenario.close()
    }

    private companion object {
        /** The made-up computers' own (tools/tour/host/Dockerfile). */
        const val PASSWORD = "made-up"
        /** Longer than any part takes that ends. */
        const val SLOW_MS = 240_000L
        var seen: String? = null
    }
}
