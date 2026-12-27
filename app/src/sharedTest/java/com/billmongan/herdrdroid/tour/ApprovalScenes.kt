package com.billmongan.herdrdroid.tour

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.ui.showPlugin
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

// Approval requests, the coordinator's advice, plugins, codes and Run as me. Everything is made up: the two computers are the
// container of tools/tour/host, each run makes a new key there, and that key goes with the container when the run ends.

private const val QUEUE = "approval-queue"
private const val CODE = "approval-code"

/** The plugin [key] on the computer, put there as its README says. */
private fun plugin(key: String, tool: String) =
    "cp -r /plugins/$key ~/$key && chmod 755 ~/$key/$tool && herdr plugin link ~/$key && ln -s ~/$key/$tool ~/.local/bin/$tool"
private val WITH_QUEUE = plugin(QUEUE, "user-ask-queue")
internal val WITH_CODE = plugin(CODE, "user-totp")

private fun request(command: String, reason: String, summary: String, undo: String) =
    "user-ask-queue request --reason '$reason' --summary '$summary' --undo $undo --agent website <<'END'\n$command\nEND"

private val PUBLISH = request("make publish", "Publishing needs your yes.", "Publishes release 1.2 of the garden site.", "no")
private val TIDY = request("make tidy", "Tidying needs your yes.", "Tidies the old logs.", "yes")
private val LONG = request((1..14).joinToString("\n") { "echo step $it of the long clean-up of the old garden pictures" }, "A long script needs your yes.", "Cleans up old pictures.", "unknown")

/** The coordinator's advice: yes to the first request and no to the others. */
private const val ADVISE = """mkdir -p ~/.local/share/user-suggestions/coordinator && user-ask-queue list --json | python3 -c '
import json, os, sys
for n, i in enumerate(json.load(sys.stdin)["items"]):
    said = {"v": 1, "id": i["id"], "digest": i["digest"], "answer": "no" if n else "yes", "reason": "The logs are still read." if n else "The site needs it.", "by": "coordinator"}
    json.dump(said, open(os.path.expanduser("~/.local/share/user-suggestions/coordinator/" + i["id"] + ".json"), "w"))
'"""

private val WEBSITE = pane("w1:p1", "website", chat = listOf(user("Get the release ready."), says("It is ready. I asked for your approval.")))
private val KITCHEN = pane("w1:p2", "kitchen", chat = listOf(user("Update the recipes."), says("The recipes are ready. Run this command yourself:\n\n```sh\nls -l notes.txt\n```")))

/** How many requests wait on the computer. */
private fun Tour.waiting(): Int = JSONObject(atComputer(HARBOR, "user-ask-queue list --json")).getJSONArray("items")
    .let { a -> (0 until a.length()).count { a.getJSONObject(it).optString("status") == "open" } }

private fun Tour.waits(count: Int) = check(waiting() == count) { "${waiting()} requests wait on the computer, not $count" }

private fun Tour.there(tag: String) = on(hasTestTag(tag)).isNotEmpty()
private fun Tour.textOf(tag: String) = on(hasTestTag(tag)).first().config[SemanticsProperties.Text].joinToString("") { it.text }

/** The code that an authenticator app shows for [key] by the computer's clock (RFC 6238). */
private fun Tour.codeFor(key: String): String {
    val step = atComputer(HARBOR, "date +%s").trim().toLong() / 30
    val bits = key.filterNot(Char::isWhitespace).trimEnd('=').uppercase().map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it) }.joinToString("") { it.toString(2).padStart(5, '0') }
    val bytes = bits.chunked(8).filter { it.length == 8 }.map { it.toInt(2).toByte() }.toByteArray()
    val hash = Mac.getInstance("HmacSHA1").run { init(SecretKeySpec(bytes, "HmacSHA1")); doFinal(ByteBuffer.allocate(8).putLong(step).array()) }
    val number = ByteBuffer.wrap(hash, hash.last().toInt() and 15, 4).int and Int.MAX_VALUE
    return "%06d".format(number % 1_000_000)
}

/** A code works once, so the next use waits for the next one. */
private fun Tour.nextCode() {
    val now = atComputer(HARBOR, "date +%s").trim().toLong()
    settle((31 - now % 30) * 1_000)
}

private fun Tour.plugins() { dismiss(); at(Screen.Plugins(Screen.Home)); settle(3_500) }

/** The Plugins screen with one plugin unfolded, as after a tap on its card. */
private fun Tour.plugin(key: String) {
    dismiss(); onScreen { vm.drawerOpen = false; vm.showPlugin(AppPlugin.entries.first { it.key == key }) }; settle(3_500)
}

/**
 * Taps [tag], which asks for the phone's own lock. This phone has none, so the app says why it stops, and the walk then
 * takes the step that comes after a right fingerprint ([next]). The lock itself is not tested here.
 */
private fun Tour.pastPhoneLock(tag: String, next: () -> Unit) { goTag(tag); settle(1_500); picture("no phone lock"); if (there(tag)) onScreen(next); settle(3_000) }

/** Makes a code on Harbor as a person does, and gives its made-up key. */
private fun Tour.makeCode(): String {
    plugin(CODE)
    goTag("code-create"); picture("start")
    val code = vm.waiting.code
    pastPhoneLock("code-make") { code.create(code.typed) }
    see("code-key"); picture("key")
    val key = textOf("code-key")
    type("code-setup-field", codeFor(key)); picture("typed"); goTag("code-confirm"); see("code-done"); picture("done"); goTag("code-done")
    return key
}

/** Who coordinates, and that no agent of the computer is private: without the second the app asks nothing about questions in a message. */
private val COORDINATOR_FILE = mapOf("~/.config/herdr/agent-startup.json" to """{"agents":{},"never_open":[]}""", "~/.config/herdr/agent-startup.py" to "",
    "~/.herdrdroid/coordinator.json" to """{"version":1,"coordinator":"coordinator","pane_id":"w1:p9","paused":false,"settings":{}}""")

private fun coordinator(busy: Boolean, then: List<JSONObject> = emptyList()) = pane("w1:p9", "coordinator", status = if (busy) "working" else "idle",
    screen = if (busy) "claude/working.ansi" else "claude/idle.ansi", chat = listOf(user("You coordinate the others."), says("Ready.")), then = then, more = { put("reply", "Noted.") })

/** What the app sent to the coordinator. */
private fun Tour.notices(): List<String> = received().filter { it.optString("pane") == "w1:p9" && it.optString("kind") in setOf("message", "text") }.map { it.getString("text") }

/** Waits until the coordinator has got [times] notices. */
private fun Tour.asked(times: Int) {
    val end = System.currentTimeMillis() + 150_000
    while (notices().size < times) { check(System.currentTimeMillis() < end) { "it got ${notices().size} notices, not $times\n" + report() }; settle(2_000) }
}

/** The queue's tool behind a script that notes each decision, so that a second one shows although the queue refuses it. */
private const val COUNT_DECISIONS = """rm ~/.local/bin/user-ask-queue && cat > ~/.local/bin/user-ask-queue <<'END' && chmod 755 ~/.local/bin/user-ask-queue
#!/bin/sh
case "${'$'}1" in decide|answer) echo "${'$'}*" >> ~/.tour/decisions;; esac
exec ~/approval-queue/user-ask-queue "${'$'}@"
END"""

/** The coordinator recommends answers to a question and to two requests, and one tap sends all three. */
private fun recommendations(name: String, busy: Boolean) = Scene(name, mapOf(HARBOR to scene(
    pane("w1:p1", "website", chat = listOf(user("Prepare the beds."), says("The beds are dug.\n\nShall I plant the beans now?\n\n1. Yes, plant them\n2. No, wait for rain"))),
    coordinator(busy), files = COORDINATOR_FILE, run = listOf(WITH_QUEUE, COUNT_DECISIONS, PUBLISH, TIDY)))) {
    var label = ""
    /** The question as the notice to the coordinator has it: one line of JSON with its choices. */
    fun question(): JSONObject? = notices().flatMap { it.lines() }.filter { it.startsWith("{") }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
        .lastOrNull { it.has("options") && it.has("digest") }
    part("sign in") { signIn() }
    part("before the advice") {
        if (busy) check(vm.pane("w1:p9")?.status == com.billmongan.herdrdroid.herdr.Status.WORKING) { "the coordinator is ${vm.pane("w1:p9")?.status}" }
        fromDrawer("Waiting on you"); settle(4_000); pages("list", 6)
    }
    part("the coordinator is asked") {
        val end = System.currentTimeMillis() + 180_000
        while (question() == null || notices().none { "make publish" in it && "make tidy" in it }) {
            check(System.currentTimeMillis() < end) { "it was not asked about both kinds. It got:\n" + notices().joinToString("\n") { it.takeLast(400) } }; settle(2_000)
        }
        picture("asked")
    }
    part("the advice comes") {
        val q = checkNotNull(question())
        label = q.getJSONArray("options").getString(0)
        val said = JSONObject().put("v", 1).put("id", q.getString("id")).put("digest", q.getString("digest")).put("answer", label).put("reason", "The soil is warm enough.").put("by", "coordinator")
        atComputer(HARBOR, ADVISE)
        atComputer(HARBOR, "cat > ~/.local/share/user-suggestions/coordinator/${q.getString("id")}.json <<'END'\n$said\nEND")
        settle(25_000); at(Screen.Questions); pages("advised", 6)
    }
    part("answer all") {
        at(Screen.Questions); goTag("answer-coordinator"); settle(10_000); picture("done")
        // Publishing can't be undone, so its yes is left to the person.
        waits(1)
        val sent = received().filter { it.optString("pane") == "w1:p1" && it.optString("kind") in setOf("message", "text") }.map { it.getString("text") }
        check(sent.size == 1 && label.isNotBlank() && label in sent.single()) { "the question got $sent, not \"$label\" once" }
        val requests = JSONObject(atComputer(HARBOR, "user-ask-queue list --json")).getJSONArray("items").let { a -> (0 until a.length()).map(a::getJSONObject) }
        check(requests.map { it.getString("status") }.sorted() == listOf("denied", "open")) { "the requests ended as $requests" }
        val decisions = atComputer(HARBOR, "cat ~/.tour/decisions")
        requests.forEach { r -> check(decisions.split(r.getString("id")).size == if (r.getString("status") == "open") 1 else 2) { "${r.getString("id")} was not decided as often as it should be:\n$decisions" } }
    }
}

private val APPROVAL_SCENES = listOf(
    Scene("requests", mapOf(HARBOR to scene(WEBSITE, run = listOf(WITH_QUEUE, PUBLISH, TIDY, LONG)))) {
        part("sign in") { signIn() }
        part("the cards") { fromDrawer("Waiting on you"); settle(4_000); pages("requests", 7); waits(3) }
        part("the whole command") { at(Screen.Questions); goTag("ask-show"); pages("open", 3) }
        part("approve one") { at(Screen.Questions); goTag("ask-approve"); settle(4_000); picture("approved"); waits(2) }
        part("deny one") { goTag("ask-deny"); settle(4_000); picture("denied"); waits(1) }
        part("not now") { goTag("ask-later"); settle(2_000); picture("put off"); waits(1) }
        part("in the agent's chat") { openPane("w1:p1"); picture("chat") }
    },
    Scene("requests-with-a-code", mapOf(HARBOR to scene(WEBSITE, run = listOf(WITH_QUEUE, WITH_CODE, PUBLISH, TIDY)))) {
        var key = ""
        part("sign in") { signIn(); settle(2_000) }
        part("make a code") { key = makeCode() }
        part("approve asks for the code") { fromDrawer("Waiting on you"); settle(4_000); goTag("ask-approve"); see("code-field"); picture("asks"); waits(2) }
        part("a wrong code") { type("code-field", "000000"); settle(4_000); picture("refused"); waits(2) }
        part("the right code") { nextCode(); type("code-field", codeFor(key)); settle(5_000); picture("approved"); waits(1) }
    },
    recommendations("recommendations", busy = false),
    // Before 2.3.4 a coordinator that was at work was never asked.
    recommendations("recommendations-while-busy", busy = true),
    Scene("advice-setting", mapOf(HARBOR to scene(WEBSITE,
        coordinator(busy = true, then = listOf(after("wake", "claude/idle.ansi", "idle"), after("work", "claude/working.ansi", "working"))),
        files = COORDINATOR_FILE, run = listOf(WITH_QUEUE)))) {
        fun choose(mode: String) { fromDrawer("Coordinator"); settle(2_000); goTag("coordinator-advice-$mode-harbor"); picture("chosen") }
        fun stays(asked: Int) { fromDrawer("Waiting on you"); settle(60_000); picture("a minute later"); check(notices().size == asked) { "the coordinator got ${notices().size} notices, not $asked" } }
        part("sign in") { signIn() }
        part("never") {
            onScreen { check(!vm.coordinatorAdviceEnabled(HARBOR)) }
            atComputer(HARBOR, PUBLISH)
            stays(0)
        }
        part("never while a write waits") {
            val waiting = CountDownLatch(1)
            val release = CountDownLatch(1)
            val resumed = CountDownLatch(1)
            val advice = vm.waiting.batch.advice
            advice.beforeWriteForTest = {
                waiting.countDown()
                check(release.await(60, TimeUnit.SECONDS))
                resumed.countDown()
            }
            try {
                choose("always")
                until("the advice write on SSH") { waiting.count == 0L }
                goTag("coordinator-advice-never-harbor")
                onScreen { check(!vm.coordinatorAdviceEnabled(HARBOR)) }
            } finally {
                advice.beforeWriteForTest = null
                release.countDown()
            }
            until("the waiting write to resume") { resumed.count == 0L }
            stays(0)
        }
        part("only when it isn't busy, and it is") { choose("idle"); stays(0) }
        part("only when it isn't busy, and it is free") { atComputer(HARBOR, "herdr pane send-keys w1:p9 wake"); asked(1); picture("asked") }
        part("always, while it works") {
            settle(8_000); atComputer(HARBOR, "herdr pane send-keys w1:p9 work"); choose("always")
            atComputer(HARBOR, TIDY); fromDrawer("Waiting on you"); asked(2); picture("asked")
        }
    },
    Scene("plugins", mapOf(HARBOR to scene(WEBSITE), MEADOW to scene(pane("w1:p1", "orchard")))) {
        part("sign in") { signIn(); settle(3_000) }
        part("the list") { fromDrawer("Plugins"); settle(4_000); pages("plugins", 4) }
        part("check for updates") { plugins(); goTag("plugins-check"); settle(5_000); picture("checked") }
        part("all of one") { plugin(CODE); picture("unfolded"); goTag("plugin-more-$CODE"); picture("more") }
        for (key in listOf(QUEUE, CODE, "approvals", "cogload", "board")) part("install $key") {
            plugin(key); picture("unfolded"); goTag("plugin-button-$key-harbor"); settle(1_500); picture("asks"); goTag("plugin-confirm"); picture("works")
            arrived("one link of $key", test = { it.optString("kind") == "plugin" && it.optString("text").startsWith("link ") && "/$key" in it.optString("text") }); settle(4_000); picture("installed")
        }
        part("remove the approval queue") {
            plugin(QUEUE); if (!there("plugin-remove-$QUEUE-harbor")) goTag("plugin-more-$QUEUE"); goTag("plugin-remove-$QUEUE-harbor"); settle(1_000); picture("asks"); goTag("plugin-confirm")
            arrived("one unlink", test = { it.optString("kind") == "plugin" && it.optString("text").startsWith("unlink ") }); settle(3_000); picture("removed")
            atComputer(HARBOR, "test ! -e ~/.local/bin/user-ask-queue")
        }
        part("the board") { dismiss(); fromDrawer("Board"); settle(4_000); pages("board", 3) }
        part("the coordinator") { fromDrawer("Coordinator"); settle(4_000); pages("coordinator", 5) }
    },
    Scene("copy-a-code", mapOf(HARBOR to scene(WEBSITE, run = listOf(WITH_CODE)), MEADOW to scene(pane("w1:p1", "orchard"), run = listOf(WITH_CODE)))) {
        var key = ""
        val code by lazy { vm.waiting.code }
        part("sign in") { signIn(); settle(4_000) }
        part("make a code") { key = makeCode() }
        part("choose the other server") { plugin(CODE); goTag("code-share"); settle(3_000); picture("which server"); goTag("code-to-meadow"); settle(1_500); picture("explained") }
        part("copy it") {
            nextCode(); type("code-setup-field", codeFor(key)); picture("typed"); pastPhoneLock("code-make") { code.copy(code.typed) }; picture("copied")
            // One code is enough when the second server took it too, before it ran out.
            if (!there("code-done")) { nextCode(); type("code-setup-field", codeFor(key)); goTag("code-confirm") }
            see("code-done"); picture("done"); goTag("code-done")
            check("\"set\"" in atComputer(MEADOW, "user-totp status --json")) { "Meadow has no code" }
        }
    },
    Scene("run-as-me", mapOf(HARBOR to scene(KITCHEN, files = mapOf("~/demo/notes.txt" to "beans\n"), run = listOf(WITH_CODE)))) {
        var key = ""
        part("sign in") { signIn(); settle(2_000) }
        part("the card before it is on") { openPane("w1:p2"); see("bang-card"); picture("card") }
        part("make a code") { key = makeCode() }
        part("turn it on") { plugin(CODE); goTag("run-as-me-switch"); settle(1_500); picture("on"); check(HARBOR in vm.runAsMeServers) { "it is still off" } }
        part("the form") { openPane("w1:p2"); goTag("bang-shell"); settle(2_000); pages("form", 2) }
        part("a wrong code") { type("shell-code", "000000"); picture("typed"); goTag("shell-run"); settle(5_000); picture("refused"); check(!shows("notes.txt\n")) { "it ran" } }
        part("the right code") { if (!there("shell-code")) goTag("bang-shell"); nextCode(); type("shell-code", codeFor(key), replace = true); goTag("shell-run"); see("shell-output"); picture("ran") }
    },
)

/** Every scene; these come first, so that each part of a run starts with one. */
internal val ALL_SCENES: List<Scene> = APPROVAL_SCENES + SCENES
