package com.billmongan.herdrdroid.tour

import com.billmongan.herdrdroid.Screen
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
    Scene("chat", mapOf(HARBOR to scene(*AGENTS), MEADOW to scene(pane("w1:p1", "garden", chat = CHAT)))) {
        part("sign in") { signIn(); settle(2_000); picture("first screen") }
        part("drawer") { drawer(); pages("open", 4); onScreen { vm.drawerOpen = false }; settle(600) }
        part("a chat") { openPane("w1:p1"); see("The dark theme is in"); picture("latest"); more(); picture("menu"); back() }
        part("send") {
            draft("Thank you. Add a test too."); picture("typed"); send(" Now."); picture("sent")
            arrived("the message", test = message("w1:p1", "Add a test too. Now.")); see("the tests pass"); picture("answered")
        }
        part("message options") { hold("The dark theme is in"); picture("menu"); back() }
        part("terminal view") { openTerminal(); settle(1_500); picture("terminal"); more("Chat view"); picture("chat again") }
        part("a working agent") { openPane("w1:p2"); picture("working"); draft("And then the notes."); picture("typed while it works") }
        part("a shell") { openPane("w1:p5"); picture("shell") }
        part("the other server") { drawer(); go("garden"); settle(4_000); picture("garden"); check(vm.current?.id == MEADOW) { "still on ${vm.current?.id}" } }
    },
    Scene("approval", mapOf(HARBOR to scene(
        pane("w1:p4", "approver", status = "blocked", screen = "claude/captured-2.1.332-bash-approval/screen.ansi", chat = listOf(user("Show the folder.")),
            then = listOf(after("enter", "claude/idle.ansi", "idle", says("The folder is empty.")))),
    ))) {
        part("sign in") { signIn(); settle(2_000); picture("first screen") }
        part("the card in the chat") { openPane("w1:p4"); picture("asks") }
        part("answer it") { tap("Yes"); arrived("one Enter", test = key("w1:p4", "enter")); picture("answered") }
    },
)

internal fun Tour.at(screen: Screen) = onScreen { vm.drawerOpen = false; vm.screen = screen }
