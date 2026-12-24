package com.billmongan.herdrdroid.tour

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollToNode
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
import com.billmongan.herdrdroid.acceptance.Glass
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import java.io.File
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
    fun pump() {}
}

/** One walk through a part of the app. [servers] is what each made-up computer shows at the start ([scene]). */
internal class Scene(val name: String, val servers: Map<String, JSONObject>, val walk: Tour.() -> Unit)

internal const val HARBOR = "harbor"
internal const val MEADOW = "meadow"

/**
 * The app open on the made-up computers of tools/tour/host. Each [part] of a scene is checked by itself: one that fails is
 * written down with its picture, and the walk goes on, so that one run shows everything. docs/tour.md has the rest.
 */
internal class Tour(rule: ComposeTestRule, val phone: Phone, private val scene: Scene) : Glass(rule, phone::pump) {
    override lateinit var scenario: ActivityScenario<MainActivity>
        private set
    lateinit var vm: AppViewModel
        private set
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val lines = File(phone.folder.apply { mkdirs() }, "${scene.name}-${phone.size}${if (phone.dark) "-dark" else ""}-${phone.font}.jsonl").apply { delete() }
    private var shots = 0
    private var part = "start"
    private val failed = mutableListOf<String>()

    fun run() {
        try {
            part("start") {
                scene.servers.forEach { (user, state) -> reset(user, state) }
                forget()
                rule.mainClock.autoAdvance = false
                open()
            }
            if (failed.isEmpty()) scene.walk(this)
            scene.servers.keys.forEach { user ->
                val odd = received(user).filter { it.optString("kind") == "refused" }.map { it.optString("text") }.distinct()
                if (odd.isNotEmpty()) write("note", "the made-up herdr of $user did not know: $odd")
            }
        } finally { runCatching { close() } }
        if (failed.isNotEmpty()) throw AssertionError("${failed.size} parts failed:\n" + failed.joinToString("\n") { it.take(1500) })
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
        settle(500)
    }

    /** The app as it is after an install: nothing saved, and no look for a newer version, which would leave the made-up network. */
    private fun forget() {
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
        val end = System.currentTimeMillis() + 30_000
        while (received(user).count(test) < times) {
            check(System.currentTimeMillis() < end) { "$what did not arrive. The computer got:\n" + received(user).takeLast(15).joinToString("\n") }
            settle(400)
        }
        settle(1_500)
        val got = received(user).count(test)
        check(got == times) { "$what arrived $got times instead of $times. The computer got:\n" + received(user).takeLast(15).joinToString("\n") }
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

    /** Opens the drawer from wherever the app is. */
    fun drawer() {
        if (!rule.runOnUiThread { vm.drawerOpen }) rule.runOnUiThread { vm.drawerOpen = true }
        untilShown("the drawer") { check(on(hasTestTag("session-drawer-list")).isNotEmpty()) }
        settle(600)
    }

    /** Taps the drawer's [entry]. */
    fun fromDrawer(entry: String) { drawer(); go(entry); settle(1_200) }

    fun openPane(pane: String) {
        rule.runOnUiThread { vm.drawerOpen = false; vm.openPane(pane) }
        settle(2_500)
    }

    /** Opens the agent's More menu and taps [entry], or leaves it open when that is null. */
    fun more(entry: String? = null) {
        tap("More"); settle(500)
        if (entry != null) { go(entry); settle(1_200) }
    }

    /** Taps [label] after bringing it on the screen. */
    fun go(label: String) { reveal(label); tap(label) }

    /** Taps the first control with the test tag [tag] after bringing it on the screen. */
    fun goTag(tag: String) {
        reveal(tag, hasTestTag(tag))
        untilShown(tag) { check(on(hasTestTag(tag)).isNotEmpty()) { "not on the screen" } }
        val id = on(hasTestTag(tag)).first().id
        press { rule.onNode(SemanticsMatcher(tag) { it.id == id }) }
        settle(500)
    }

    /** Goes back until no window lies over the app's own screen. */
    fun dismiss() {
        repeat(4) { if (rule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes(false).size > 1) back() }
    }

    /** Scrolls a list that draws only its visible rows until [text] is there. */
    fun reveal(text: String, want: SemanticsMatcher = hasText(text, substring = true)) {
        repeat(8) {
            if (on(want).isNotEmpty() || on(SemanticsMatcher("says $text") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { text in it } }).isNotEmpty()) return
            val lists = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            for (i in lists.fetchSemanticsNodes(false).indices) if (runCatching { lists[i].performScrollToNode(want) }.isSuccess) { settle(500); return }
            settle(500)
        }
    }

    fun type(field: String, text: String, replace: Boolean = false) {
        val box = hasSetTextAction() and (hasText(field, substring = true) or hasTestTag(field))
        reveal(field)
        untilShown("the box $field") { check(on(box).isNotEmpty()) }
        val at = rule.onAllNodes(box)[0]
        if (replace) at.performTextReplacement(text) else at.performTextInput(text)
        settle(300)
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
        runCatching { at.performTouchInput { up() } }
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
    fun on(matcher: SemanticsMatcher): List<SemanticsNode> = rule.onAllNodes(matcher).fetchSemanticsNodes(false).filter { it.positionInRoot.x >= 0 && it.size.width > 0 }

    fun see(vararg texts: String) = texts.forEach { t -> untilShown("\"$t\"") { check(shows(t) || on(hasTestTag(t)).isNotEmpty()) { "not on the screen" } } }

    // What the tour writes down ----------------------------------------------------------------------

    /** One thing to try. A failure is written down with a picture, and the walk goes on. */
    fun part(name: String, block: () -> Unit) {
        part = name
        val t = System.currentTimeMillis()
        try { block(); write("passed", "${System.currentTimeMillis() - t} ms") } catch (e: Throwable) {
            failed += "$name: ${e.message}"
            write("failed", e.message.orEmpty().lineSequence().take(12).joinToString("\n").take(1200))
            runCatching { picture("failed") }
        }
    }

    /** A picture of the whole screen, with what a script can say of its looks: small targets, cut text and what can be tapped. */
    fun picture(state: String) {
        settle(500)
        val name = "%s-%02d-%s-%s-%s%s-%s.png".format(scene.name, ++shots, plain(part), plain(state), phone.size, if (phone.dark) "-dark" else "", phone.font)
        phone.picture(File(phone.folder, name))
        val looks = runCatching(::looks).getOrElse { listOf("not read: ${it.message}") }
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

    /** Moves the tallest list on by most of its height; false at its end. */
    fun scrollDown(): Boolean {
        val list = on(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).filter { SemanticsActions.ScrollBy in it.config }
            .maxByOrNull { it.boundsInRoot.height * it.boundsInRoot.width } ?: return false
        val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
        val before = range.value()
        if (before >= range.maxValue()) return false
        rule.onNode(SemanticsMatcher("the list") { it.id == list.id }).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, list.boundsInRoot.height * 0.85f) }
        settle(800)
        return range.value() != before
    }

    private fun looks(): List<String> {
        val out = mutableListOf<String>()
        val seen = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false).filter { it.positionInRoot.x >= 0 && whole(it) }
        for (n in seen) {
            val d = n.layoutInfo.density.density
            val box = n.touchBoundsInRoot
            if (box.width / d < 47.5f || box.height / d < 47.5f) out += "target %.0fx%.0f dp: %s".format(box.width / d, box.height / d, nameOf(n))
        }
        for (n in rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes(false)) {
            if (n.positionInRoot.x < 0 || !whole(n)) continue
            val got = mutableListOf<TextLayoutResult>()
            rule.runOnUiThread { n.config[SemanticsActions.GetTextLayoutResult].action?.invoke(got) }
            val r = got.firstOrNull() ?: continue
            if (r.hasVisualOverflow || (0 until r.lineCount).any(r::isLineEllipsized)) out += "text cut: " + r.layoutInput.text.text.take(90)
        }
        return out.distinct()
    }

    /** Whether all of [n] is in view: one that is scrolled half away is no fault. */
    private fun whole(n: SemanticsNode): Boolean {
        val b: Rect = n.boundsInRoot
        return b.width > 0 && b.height >= n.size.height - 1 && b.width >= n.size.width - 1
    }
    private fun nameOf(n: SemanticsNode) = (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
        .joinToString(" ").ifBlank { n.config.getOrNull(SemanticsProperties.TestTag) ?: "no name" }.take(80)
    private fun taps() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes(false).filter { it.positionInRoot.x >= 0 && it.size.width > 0 }.map(::nameOf).distinct().take(80)

    private fun plain(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
    private fun write(kind: String, text: String, more: JSONObject.() -> Unit = {}) = lines.appendText(
        JSONObject().put("scene", scene.name).put("part", part).put("kind", kind).put("text", text).put("size", phone.size).put("dark", phone.dark).put("font", phone.font.toDouble())
            .apply(more).toString() + "\n")

    override fun report(): String = "screen=${vm.screen} link=${vm.link} notice=${vm.notice} error=${vm.error}\ncan be tapped: ${taps()}\n" +
        "texts: " + on(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).flatMap { n -> n.config[SemanticsProperties.Text].map { it.text.take(60) } }.take(60)

    override fun close() {
        computers.values.forEach { it.close() }
        if (::scenario.isInitialized) scenario.close()
    }

    private companion object {
        /** The made-up computers' own (tools/tour/host/Dockerfile). */
        const val PASSWORD = "made-up"
        var seen: String? = null
    }
}
