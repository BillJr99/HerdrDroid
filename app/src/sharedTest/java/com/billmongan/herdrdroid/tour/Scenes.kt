package com.billmongan.herdrdroid.tour

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardSnapshot
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.ui.SettingsPart
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** What a made-up computer holds when a scene starts. [run] are commands of its user, for what a program of the app's own has to make. */
internal fun scene(vararg panes: JSONObject, files: Map<String, String> = emptyMap(), run: List<String> = emptyList(),
                   agents: List<String> = listOf("claude", "codex", "opencode"), more: JSONObject.() -> Unit = {}): JSONObject =
    JSONObject().put("panes", JSONArray(panes.toList())).put("files", JSONObject(files)).put("run", JSONArray(run)).put("agents", JSONArray(agents)).apply(more)

/** One pane. [screen] is text, or the name of a screen of the library; [chat] is the agent's log; [then] is what the agent does next. */
internal fun pane(id: String, label: String, agent: String? = "claude", status: String = "idle", screen: String = "$agent/idle.ansi",
                  chat: List<JSONArray> = emptyList(), then: List<JSONObject> = emptyList(), cwd: String = "~/demo", more: JSONObject.() -> Unit = {}): JSONObject =
    JSONObject().put("id", id).put("tab", "t-$id").put("label", label).put("status", status).put("screen", screen).put("cwd", cwd)
        .put("chat", JSONArray(chat)).put("then", JSONArray(then)).apply { if (agent != null) put("agent", agent).put("session", "session-$label") }.apply(more)

internal fun user(text: String) = JSONArray(listOf("user", text))
internal fun says(text: String) = JSONArray(listOf("text", text))
internal fun tool(name: String, input: JSONObject, output: String) = JSONArray(listOf("tool", name, input, output))

/** After [on] (a key, "message", or null for anything) the agent's screen and status are these, and [say] is added to its log. */
internal fun after(on: String?, screen: String, status: String, vararg say: JSONArray): JSONObject =
    JSONObject().put("screen", screen).put("status", status).put("say", JSONArray(say.toList())).apply { if (on != null) put("on", on) }

private val CHAT = listOf(
    user("Add a dark theme to the settings page."),
    says("I read the settings page first. It has **three** groups and one switch."),
    tool("Bash", JSONObject().put("command", "make test").put("description", "Run the tests"), "42 passed in 3.1s"),
    says("""The dark theme is in. What changed:

- `theme.css` has the new colours
- the switch is under **Appearance**

```sh
make test
```

| File | Lines |
|---|---|
| theme.css | 48 |
| settings.js | 12 |

The tests pass."""),
)

private val AGENTS = arrayOf(
    pane("w1:p1", "website", chat = CHAT),
    pane("w1:p2", "builder", status = "working", screen = "claude/working.ansi", chat = listOf(user("Build the release."), says("The build is running."))),
    pane("w1:p3", "helper", agent = "codex"),
    pane("w1:p4", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder."))),
    pane("w1:p5", "plain shell", agent = null, screen = "$ ls\nnotes.txt  src\n$ "),
)

private val CLAUDE_CARDS = listOf("single", "single-described", "single-long-question", "multiselect", "plan-exit", "edit-approval", "mcp-approval", "bash-approval")

private val OTHERS = listOf("codex" to "codex/question.ansi", "agy" to "agy/question.ansi", "copilot" to "copilot/question.ansi", "grok" to "grok/question.ansi",
    "opencode" to "opencode/question.ansi", "vibe" to "vibe/question.ansi", "omp" to "omp/live-2026-11-30-approval/commit-approval.ansi", "hermes" to "hermes/derived-2.2.7/approval-modern.txt")

private val REPO = listOf("mkdir -p ~/demo && cd ~/demo && git init -q && printf 'beans\\nrecipes\\n' > notes.txt && git add -A && git commit -qm 'First notes'")

/** Every scene, in the order of the docs. */
internal val SCENES: List<Scene> = listOf(
    Scene("first-start", mapOf(HARBOR to scene(*AGENTS))) {
        part("no servers") { see("No servers yet"); picture("empty") }
        part("add a server") {
            tap("Add server"); see("Add a server"); pages("empty form", 4)
            type("Name", "Harbor"); type("Address", phone.host); type("Port", "${phone.port}", replace = true); type("Username", HARBOR)
            picture("filled in"); go("Save"); settle(1_000); picture("saved")
        }
        part("sign in") {
            tap("Harbor"); see("Password for harbor"); picture("password")
            type("Password", "made-up"); tap("Connect"); see("First time connecting"); picture("host key")
            tap("It matches"); until("the connection") { connected() }
            settle(3_000); picture("connected")
        }
        part("edit a server") {
            onScreen { vm.openServers() }; settle(800); picture("servers"); tap("Edit Harbor"); see("Edit server"); pages("form", 4)
            go("Remove this server"); see("Remove Harbor?"); picture("remove"); tap("Cancel")
        }
    },
    Scene("release", mapOf(HARBOR to scene(*AGENTS))) {
        part("the board") {
            signIn(); settle(2_000)
            onScreen {
                val cards = listOf(
                    BoardCard(JSONObject().put("id", "r1").put("title", "[2.3.7] Ship the release page")
                        .put("status", "done").put("owner", "w1:p2")),
                    BoardCard(JSONObject().put("id", "r2").put("title", "[2.3.7] Blocked on the store")
                        .put("status", "blocked").put("owner", "w1:p2")
                        .put("waiting_on", JSONArray(listOf("r1")))),
                    BoardCard(JSONObject().put("id", "r3").put("title", "[2.3.7] Waiting on Bill")
                        .put("status", "waiting-on-user").put("owner", "w1:p1")),
                )
                // Exercise the cached board. The fixture server has no installed plugin.
                vm.boardConnections.remove(HARBOR)
                vm.boardStore.connected(HARBOR, "tour-board")
                vm.boardStore.snapshot(HARBOR, BoardSnapshot(null, cards), System.currentTimeMillis())
                vm.screen = Screen.Board
            }
            settle(1_200); picture("board")
            goTag("board-chart"); settle(800)
            see("board-graph-node-r2", "board-graph-node-r3")
            check(on(hasTestTag("board-graph-node-r1")).isEmpty())
            picture("chart")
            goTag("board-graph-node-r3"); settle(1_200); see("Needs User"); picture("opened card")
        }
    },
    Scene("crash-offer", emptyMap(), afterCrash = true) {
        part("report") {
            see("crash-destination", "No coordinator is known.")
            check(on(hasTestTag("crash-coordinator")).isEmpty()) { "No server is configured" }
            val dialog = hasAnyAncestor(isDialog())
            val first = on(dialog and hasClickAction()).first()
            check((hasClickAction() and hasText("Save to phone")).matches(first)) {
                "Save to phone should be first without a coordinator"
            }
            check(on(dialog and hasScrollAction()).isNotEmpty()) { "The crash dialog cannot scroll" }
            pages("crash report")
            check(on(dialog and hasTestTag("crash-dismiss") and hasText("Not now")).isNotEmpty())
            goTag("crash-dismiss")
            see("No servers yet")
            check(on(hasTestTag("crash-coordinator")).isEmpty())
        }
    },
    Scene("chat", mapOf(HARBOR to scene(*AGENTS), MEADOW to scene(pane("w1:p1", "garden", chat = CHAT)))) {
        part("sign in") { signIn(); settle(2_000); picture("first screen") }
        part("drawer") { drawer(); pages("open", 4); onScreen { vm.drawerOpen = false }; settle(600) }
        part("a chat") { openPane("w1:p1"); see("The dark theme is in"); picture("latest"); more(); picture("menu"); back() }
        part("send") {
            draft("Thank you. Add a test too."); picture("typed"); pressSend(); picture("sent")
            arrived("the message", test = message("w1:p1", "Add a test too.")); see("the tests pass"); picture("answered")
        }
        part("message options") { hold("Thank you. Add a test too."); picture("menu"); back() }
        part("terminal view") { openTerminal(); settle(1_500); picture("terminal"); more("Chat view"); picture("chat again") }
        part("a working agent") { openPane("w1:p2"); picture("working"); draft("And then the notes."); picture("typed while it works") }
        part("a shell") { openPane("w1:p5"); picture("shell") }
        part("the other server") { fromDrawer("garden"); settle(3_000); picture("garden"); check(vm.current?.id == MEADOW) { "still on ${vm.current?.id}" } }
    },
    Scene("approval", mapOf(HARBOR to scene(
        pane("w1:p4", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder.")),
            then = listOf(after("enter", "claude/idle.ansi", "idle", says("The folder is empty.")))),
    ))) {
        part("sign in") { signIn(); settle(2_000); picture("first screen") }
        part("the card in the chat") { openPane("w1:p4"); picture("asks") }
        part("answer it") { tap("Yes"); arrived("one Enter", test = key("w1:p4", "enter")); picture("answered") }
    },
    Scene("cards-claude", mapOf(HARBOR to scene(*CLAUDE_CARDS.mapIndexed { i, n -> pane("w1:p$i", n, status = "blocked", screen = "claude/captured-2.1.332-$n/screen.ansi",
        chat = listOf(user("Go on with the garden plan.")),
        then = listOf(after("enter", "claude/idle.ansi", "idle", says("Thank you. I go on.")), after("esc", "claude/idle.ansi", "idle"))) }.toTypedArray()))) {
        part("sign in") { signIn() }
        CLAUDE_CARDS.forEachIndexed { i, n -> part(n) { openPane("w1:p$i"); pages("card", 3) } }
        part("nothing went out by itself") { check(received().none { it.optString("kind") == "key" }) { "a key went out before a tap: ${received()}" } }
        part("a message waits behind a question") {
            val pane = "w1:p0"
            val text = "Add a border to the sample too."
            openPane(pane)
            see("Blue", "Send after the question")
            send(text)
            // The queue sits above the question and can be off screen with the keyboard open.
            reveal("Waits behind the question")
            see(text, "Waits behind the question")
            picture("queued")
            check(received().none { it.optString("pane") == pane && it.optString("kind") in setOf("key", "text", "message") }) {
                "Something reached the pane before the card was answered"
            }
            go("Blue")
            val answer = key(pane, "enter")
            val followUp = message(pane, text)
            arrived("the card answer", test = answer)
            arrived("the queued message", test = followUp)
            val events = received().filter { answer(it) || followUp(it) }
            check(events.size == 2 && answer(events.first()) && followUp(events.last())) { "Expected the answer then the message, got $events" }
            picture("delivered")
        }
        part("refuse") { openPane("w1:p7"); go("No"); settle(2_500); picture("after No"); check(received().any { it.optString("pane") == "w1:p7" }) { "nothing arrived" } }
    },
    Scene("cards-others", mapOf(HARBOR to scene(*OTHERS.mapIndexed { i, (agent, screen) -> pane("w1:p$i", "$agent asks", agent = agent, status = "blocked", screen = screen,
        then = listOf(after("enter", "claude/idle.ansi", "idle"))) }.toTypedArray(), agents = OTHERS.map { it.first }))) {
        part("sign in") { signIn() }
        OTHERS.forEachIndexed { i, (agent, _) -> part(agent) { openPane("w1:p$i"); pages("card", 2) } }
        part("all of them waiting") { fromDrawer("Waiting on you"); settle(3_000); pages("list", 14) }
    },
    Scene("waiting", mapOf(
        HARBOR to scene(
            pane("w1:p1", "garden", chat = listOf(user("Prepare the beds."), says("The beds are dug.\n\nShall I plant the beans now?\n\n1. Yes, plant them (recommended)\n2. No, wait for rain"))),
            pane("w1:p2", "kitchen", chat = listOf(user("Update the recipes."), says("The recipes are ready. Run this command yourself:\n\n```sh\nls -l notes.txt\n```"))),
            pane("w1:p4", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder.")),
                then = listOf(after("enter", "claude/idle.ansi", "idle", says("The folder is empty.")))),
            files = mapOf("~/demo/notes.txt" to "beans\n")),
        MEADOW to scene(pane("w1:p1", "orchard", chat = listOf(user("Count the trees."), says("There are 12 trees.\n\nWhat next?\n\n1. Number them\n2. Water them")))),
    )) {
        part("sign in") { signIn() }
        part("the list") { fromDrawer("Waiting on you"); settle(5_000); pages("waiting", 5) }
        part("remind me later") { goTag("remind-later"); picture("when"); goTag("remind-hour"); picture("set"); goTag("remind-cancel"); picture("cancelled") }
        part("report a card") { goTag("card-menu"); picture("menu"); go("Report this card"); settle(1_500); pages("report", 3); dismiss() }
        part("answer a question in a message") { at(Screen.Questions); settle(1_000); go("Yes, plant them"); picture("tapped"); arrived("the answer", test = message("w1:p1", "Yes")); settle(1_500); picture("answered") }
        part("answer on the other server") { at(Screen.Questions); go("Number them"); arrived("the answer", MEADOW, test = message("w1:p1", "Number them")); picture("answered") }
        part("one tap on the remaining question") {
            at(Screen.Questions)
            go("Yes")
            arrived("one Enter", test = key("w1:p4", "enter"))
            settle(3_000)
            check(received().count(key("w1:p4", "enter")) == 1) { "the answer went more than once" }
            picture("after one tap")
        }
        part("your answers") { at(Screen.Questions); goTag("answer-history-open"); settle(800); picture("history"); goTag("history-close") }
        // Its chat was never open: the command comes from the log, because the screen says "Run".
        part("run a command") { at(Screen.Questions); goTag("bang-run"); picture("running"); arrived("the command", test = { "ls -l notes.txt" in it.optString("text") }); settle(2_000); picture("after") }
        part("in the chat") { openPane("w1:p1"); picture("garden"); openPane("w1:p2"); picture("kitchen") }
    },
    structuredDraftsScene,
    Scene("start-work", mapOf(HARBOR to scene(*AGENTS, run = REPO))) {
        part("sign in") { signIn() }
        part("new session") {
            fromDrawer("New session"); pages("empty", 2); type("Name", "herbs"); picture("filled in"); go("Create")
            arrived("a new tab", test = { it.optString("kind") == "tab create" && it.optString("text") == "herbs" }); settle(4_000); picture("made")
        }
        part("new task") { fromDrawer("New task"); pages("empty", 3); type("Goal", "Write the planting calendar"); type("Done when", "The calendar has all twelve months"); pages("filled in", 3) }
        part("check the task") { go("Review"); settle(5_000); pages("plan", 3) }
        part("start the task") {
            go("Start task"); arrived("one new agent", test = { it.optString("kind") == "agent start" && it.optString("text") == "claude" && it.optString("pane") != "w1:n1" }); settle(6_000); pages("running", 3)
            arrived("the goal", test = { it.optString("kind") in setOf("message", "text") && "planting calendar" in it.optString("text") }); picture("started")
        }
    },
    Scene("split-job", mapOf(HARBOR to scene(
        pane("w1:p1", "garden"), agents = listOf("claude", "codex", "pi"),
        run = REPO, more = { put("split_fixture", true) },
    ))) {
        val agents = listOf("claude", "codex", "pi")
        val seasons = listOf("Spring", "Summer", "Autumn")
        part("sign in") { signIn(); settle(3_000) }
        part("propose three assignments") {
            fromDrawer("New task")
            type("Folder", "~/demo", replace = true)
            type("Goal", "Write a planting guide for three seasons")
            type("Agent proposal", seasons.mapIndexed { i, season ->
                "$season crops | ${agents[i]} | $season.md | Planting dates for $season | List three crops"
            }.joinToString("\n"))
            picture("proposal"); go("Review split")
            go("Each part can start independently"); pages("parts", 5)
        }
        part("review assignments") {
            go("Review split"); see("Start three parts"); pages("assignments", 5)
        }
        part("start three agents") {
            go("Start three parts")
            arrived("three agent starts", times = 3) { it.optString("kind") == "agent start" }
            val starts = received().filter { it.optString("kind") == "agent start" }
            check(starts.map { it.getString("pane") }.distinct().size == 3)
            agents.forEachIndexed { i, agent ->
                val id = starts.single { it.getString("text") == agent }.getString("pane")
                arrived("assignment for $agent") {
                    it.optString("pane") == id && it.optString("kind") in setOf("message", "text") &&
                        "${seasons[i]}.md" in it.optString("text")
                }
            }
            val endpoint = requireNotNull(vm.readyBoardEndpoint(HARBOR))
            val cards = runBlocking { endpoint.snapshot() }.cards
            check(cards.size == 3 && cards.map { it.id }.distinct().size == 3)
            val job = cards.map { it.data.getJSONObject("extra").getString("job") }.distinct().single()
            check(job.isNotBlank() && cards.map { it.owner }.toSet() == (1..3).map { "$job-$it" }.toSet())
            pages("launched", 4); go("Close")
            fromDrawer("Board"); settle(3_000); pages("three cards", 3)
        }
        part("one approval list") {
            fromDrawer("Waiting on you"); settle(4_000)
            untilShown("three pending requests") {
                onScreen { check(vm.openQuestionCount() == 3) }
            }
            for (season in seasons) reveal("Check the $season planting dates.")
            reveal("Check the ${seasons.first()} planting dates.")
            pages("three requests", 5)
        }
        part("one result per assignment") {
            val events = received()
            agents.forEachIndexed { i, agent ->
                val paneId = events.single { it.optString("kind") == "agent start" && it.optString("text") == agent }.getString("pane")
                val result = events.single { it.optString("kind") == "split result" && it.optString("pane") == paneId }
                check(result.getString("text").startsWith("${seasons[i]} crops:"))
                openPane(paneId); picture("result ${i + 1}")
            }
        }
    },
    Scene("ask-two", mapOf(HARBOR to scene(pane("w1:p1", "garden", more = { put("reply", "Plant the beans in **May**, after the last frost.") }),
        pane("w1:p2", "kitchen", more = { put("reply", "April is fine if you cover them at night.") }), pane("w1:p3", "helper", agent = "codex")))) {
        part("sign in") { signIn() }
        part("the page") { openPane("w1:p1"); more("Ask two agents"); pages("empty", 3) }
        part("ask") {
            type("ask-two-question", "When do I plant beans?"); goTag("ask-two-first-w1:p1"); goTag("ask-two-second-w1:p2"); pages("picked", 2); goTag("ask-two-ask")
            arrived("the question at the first", test = message("w1:p1", "When do I plant beans?")); arrived("the question at the second", test = message("w1:p2", "When do I plant beans?"))
            settle(6_000); pages("answers", 4)
        }
    },
    Scene("pages", mapOf(HARBOR to scene(*AGENTS), MEADOW to scene(pane("w1:p1", "orchard", chat = CHAT)))) {
        part("sign in") { signIn(); settle(4_000) }
        for (entry in listOf("Usage", "Servers", "Coordinator", "Plugins", "Voice Control", "Notifications", "Diagnostics")) part(entry) { if (entry == "Servers") at(Screen.Servers) else fromDrawer(entry); settle(3_000); pages(entry, 9) }
        part("summary") { openPane("w1:p1"); more("Summary"); settle(3_000); pages("Summary", 9) }
        part("search chats") { openPane("w1:p1"); more("Search chats"); picture("empty"); type("search-all-box", "dark theme"); goTag("search-all-submit"); settle(5_000); pages("found", 2); goTag("search-hit"); settle(3_000); picture("opened") }
        part("search the drawer") { drawer(); type("Search sessions", "build"); settle(800); picture("found"); type("build", "zzz", replace = true); settle(800); picture("nothing found") }
    },
    // Supplement the button-driven scenes with an independent rendering check for each route.
    Scene("screen-inventory", mapOf(HARBOR to scene(*AGENTS, run = REPO))) {
        part("sign in") { signIn() }
        val home = Screen.Home
        val agent = "w1:p1"
        val screens = listOf(
            home, Screen.Tabs, Screen.Servers, Screen.EditServer(null), Screen.Agent(agent),
            Screen.Settings(home), Screen.Plugins(home), Screen.Files(".", home), Screen.Away(home),
            Screen.Work(agent), Screen.Changes(agent), Screen.Challenge(agent, ask = true),
            Screen.AskTwo, Screen.Search, Screen.SearchAll, Screen.Usage, Screen.History(agent),
            Screen.Questions, Screen.Board, Screen.ReleaseDashboard, Screen.Cogload, Screen.ParserSelfCheck(home),
            Screen.Bench(home), Screen.WhatsNew,
        ) + SettingsPart.entries.map { Screen.Part(it, home) }
        for (screen in screens) {
            val label = if (screen is Screen.Part) screen.part.name else screen.javaClass.simpleName
            part(label) {
                at(screen)
                settle(1_200)
                check(vm.screen == screen) { "Expected $label, opened ${vm.screen}" }
                picture(label)
            }
        }
    },
    Scene("plugin-destinations", mapOf(HARBOR to scene(*AGENTS), MEADOW to scene(*AGENTS))) {
        part("sign in") { signIn() }
        for (plugin in AppPlugin.entries) part(plugin.key) {
            at(Screen.Plugins(Screen.Home))
            goTag("plugin-open-${plugin.key}")
            check((vm.screen as? Screen.Plugin)?.plugin == plugin.key)
            for (server in listOf(HARBOR, MEADOW)) {
                val row = "plugin-row-${plugin.key}-$server"
                reveal(row, hasTestTag(row))
                see(row)
                picture("${plugin.key}-$server")
            }
            back()
            check(vm.screen is Screen.Plugins)
        }
    },
    Scene("display-formats", mapOf(HARBOR to scene(*AGENTS))) {
        part("sign in") { signIn() }
        part("appearance") {
            fromDrawer("Settings")
            go("Appearance")
            picture("defaults")
            go("DD/MM")
            go("24-hour (15:05)")
            check(vm.prefs.dayFirst && vm.prefs.quotaClock24)
            val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
            vm.prefs.saveRates("""<Cube time="$today"><Cube currency="USD" rate="1.2"/><Cube currency="AUD" rate="1.8"/></Cube>""")
            goTag("display-currency")
            goTag("display-currency-AUD")
            check(vm.prefs.currencyCode == "AUD")
            picture("day-first-aud")
            back()
            go("Appearance")
            check(vm.prefs.dayFirst && vm.prefs.quotaClock24 && vm.prefs.currencyCode == "AUD")
            picture("reopened")
        }
    },
    Scene("loop", mapOf(HARBOR to scene(*AGENTS))) {
        part("sign in") { signIn(); settle(3_000) }
        part("plugins") { fromDrawer("Plugins"); settle(2_000); picture("plugins") }
        part("loop page") { goTag("plugin-row-loop"); settle(2_000); pages("loop", 4) }
    },
    Scene("settings", mapOf(HARBOR to scene(*AGENTS))) {
        part("sign in") { signIn() }
        part("every section") { fromDrawer("Settings"); picture("list"); for (name in listOf("Appearance", "App lock", "Chats", "Updates")) { fromDrawer("Settings"); go(name); settle(800); pages(name, 5) } }
        part("what's new") { fromDrawer("Settings"); go("Updates"); goTag("whats-new"); settle(800); pages("whats-new", 3) }
        part("find a setting") { fromDrawer("Settings"); type("settings-find", "quiet"); settle(500); picture("found"); go("Quiet hours"); settle(800); picture("opened") }
        part("timed default") { at(Screen.Questions); settle(1_500); goTag("waiting-settings"); settle(800); picture("page") }
        part("bench mode") { fromDrawer("Diagnostics"); go("Bench mode"); settle(1_500); pages("bench", 3) }
        // "Reports" without a number means that the store is not read yet; after a minute it must have one.
        part("more tools") { fromDrawer("Diagnostics"); go("More tools"); settle(60_000); pages("tools", 3); reveal("Reports ("); see("Reports (") }
        part("reports") { fromDrawer("Diagnostics"); goTag("reports"); settle(800); picture("list"); dismiss() }
        part("dark") { fromDrawer("Settings"); picture("light"); go("Appearance"); go("Dark"); settle(1_000); pages("appearance", 4); for (name in listOf("Settings", "Plugins", "Voice Control", "Notifications", "Diagnostics", "Coordinator")) { fromDrawer(name); settle(1_500); pages(name, 6) }; openPane("w1:p1"); picture("chat"); openPane("w1:p4"); picture("card"); drawer(); picture("drawer") }
    },
    Scene("agent-menu", mapOf(HARBOR to scene(*AGENTS, run = REPO + "cd ~/demo && echo 'new line' >> notes.txt && echo 'more' > new.txt"))) {
        part("sign in") { signIn() }
        for (entry in listOf("Search chats", "History", "Files", "Changes", "Second opinion (say done when)", "Change model…", "Sessions…", "Thinking…", "Quota limit", "Export as Markdown", "Usage"))
            part(entry) { dismiss(); openPane("w1:p1"); more(entry); settle(3_000); pages("open", 3) }
        part("a file") {
            dismiss()
            openPane("w1:p1")
            more("Files")
            hold("new.txt")
            see("Rename", "Move to ~/scratch")
            go("Move to ~/scratch")
            see("Move it", "Cancel")
            go("Cancel")
            check(atComputer(HARBOR, "cat ~/demo/new.txt").trim() == "more")
            hold("new.txt")
            go("Move to ~/scratch")
            go("Move it")
            untilShown("new.txt moved") {
                atComputer(HARBOR, "test ! -e ~/demo/new.txt && grep -qx more ~/scratch/herdrdroid-recycled-*/*-new.txt")
            }
            go("notes.txt")
            settle(2_000)
            picture("open")
        }
    },
    Scene("drawer-hold", mapOf(HARBOR to scene(*AGENTS), MEADOW to scene(pane("w1:p1", "orchard")))) {
        part("sign in") { signIn(); settle(3_000) }
        part("hold an agent") { drawer(); hold("website"); picture("menu") }
        part("rename") { go("Rename"); picture("dialog"); renameTo("shop"); arrived("the new name", test = { "rename" in it.optString("kind") && "shop" in it.optString("text") }); settle(2_500); drawer(); picture("renamed") }
        part("pin") { drawer(); hold("builder"); go("Pin to the top"); settle(1_000); drawer(); picture("pinned") }
        part("tell me when it finishes") { drawer(); hold("builder"); go("Tell me when it finishes"); settle(1_000); drawer(); picture("followed") }
        part("close while it works") { drawer(); hold("builder"); go("Close session…"); picture("asks"); go("Close session"); settle(800); picture("asks again"); go("Keep"); check(received().none { it.optString("kind") == "tab close" }) { "it was closed" } }
        part("close an idle one") { drawer(); hold("helper"); go("Close session…"); picture("asks"); go("Close session"); arrived("one close", test = { it.optString("kind") == "tab close" && it.optString("text") == "t-w1:p3" }); settle(2_000); drawer(); picture("gone") }
        part("an agent on the other server") { drawer(); hold("orchard"); picture("menu"); go("Send prompt…"); settle(800); picture("dialog") }
    },
    Scene("hard-use", mapOf(HARBOR to scene(
        pane("w1:p1", "website", chat = CHAT), pane("w1:p3", "helper", agent = "codex"),
        pane("w1:p4", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder.")),
            then = listOf(after("enter", "claude/idle.ansi", "idle", says("The folder is empty.")))),
    ))) {
        part("sign in") { signIn(); settle(2_000) }
        part("the phone is turned") {
            openPane("w1:p1"); draft("Half a thought"); scenario.recreate(); settle(3_000); picture("after the turn")
            see("Half a thought"); check(vm.openPaneId() == "w1:p1") { "another page: ${vm.screen}" }
        }
        part("away and back") {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); Thread.sleep(8_000); scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            until("the connection") { connected() }; settle(2_000); picture("back"); see("Half a thought")
        }
        part("send with two taps") { draft("Water the beds."); tapTwice("Send"); settle(4_000); arrived("the message", test = message("w1:p1", "Water the beds.")); picture("sent") }
        part("answer with two taps") { openPane("w1:p4"); tapTwice("Yes"); settle(4_000); arrived("one Enter", test = key("w1:p4", "enter")); picture("answered") }
        part("a slow computer") {
            atComputer(HARBOR, "herdr slow 4")
            try {
                openPane("w1:p3"); picture("a chat"); drawer(); picture("drawer"); fromDrawer("Waiting on you"); picture("waiting")
                fromDrawer("Plugins"); picture("plugins"); openPane("w1:p1"); draft("Slowly now."); pressSend(); picture("sent")
                arrived("the message", test = message("w1:p1", "Slowly now."))
            } finally { atComputer(HARBOR, "herdr slow 0") }
        }
    },
    Scene("trouble", mapOf(HARBOR to scene(
        pane("w1:p1", "website", chat = CHAT, then = listOf(after("message", "claude/working.ansi", "working"))),
        pane("w1:p6", "unreadable", status = "blocked", screen = "Something new\n\n  Pick a colour with the mouse\n"),
    ), MEADOW to scene())) {
        part("sign in") { signIn(); settle(3_000) }
        part("a server without agents") { drawer(); picture("drawer") }
        part("a question it can't read") { openPane("w1:p6"); picture("chat"); at(Screen.Questions); settle(3_000); picture("waiting") }
        part("the connection breaks") {
            openPane("w1:p1"); outage(25); settle(6_000); picture("offline"); send("Written while it was away."); picture("sent while offline"); settle(20_000)
            arrived("the message, once", test = message("w1:p1", "Written while it was away.")); picture("back")
        }
    },
)

private fun com.billmongan.herdrdroid.AppViewModel.openPaneId() = (screen as? Screen.Agent)?.paneId

internal fun Tour.at(screen: Screen) = onScreen { vm.drawerOpen = false; vm.screen = screen }

/** The computer's connections break, again and again for [seconds]; a second later, so that this command itself still ends well. */
private fun Tour.outage(seconds: Int) { atComputer(HARBOR, "setsid bash -c 'sleep 1; for i in $(seq ${seconds * 2}); do pkill -u harbor sshd; sleep 0.5; done' >/dev/null 2>&1 </dev/null & sleep 0.1") }
