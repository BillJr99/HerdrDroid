package com.billmongan.herdrdroid.acceptance

import android.graphics.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ClaudeAskSim
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.SimQ
import com.billmongan.herdrdroid.herdr.ContextReading
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.WorkInfo
import com.billmongan.herdrdroid.ui.SEND_SECRET_ITEM
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Release acceptance rows 2, 3, 5, 6, 7, 9 and 10, and a sheet that must come to rest, each on the app's real screens with a recording agent behind them. */
@RunWith(AndroidJUnit4::class)
class ViewsAcceptanceTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun questions(): List<SimQ> {
        val all = JSONObject(asset("hd2219/claude-ask/q3.json")).getJSONArray("questions")
        return (0 until all.length()).map { i ->
            val q = all.getJSONObject(i)
            val options = q.getJSONArray("options")
            SimQ(q.getString("header"), q.getString("question"), q.getBoolean("multiSelect"),
                (0 until options.length()).map { options.getJSONObject(it).let { o -> o.getString("label") to o.getString("description") } })
        }
    }

    /** A Claude pane whose question dialog is the model the captures check row for row (ClaudeMultiAskReal2219Test). */
    private fun claudeAsking(sim: ClaudeAskSim) = RecordingHost("claude", sim.screen(), "blocked").also { host ->
        host.react = { entry ->
            sim.press(entry.removePrefix("text:"))
            if (sim.submitted == null) host.screen = sim.screen()
            else { host.screen = sim.receipt() + "\n" + asset("claude/sim/idle.ansi"); host.status = "idle" }
        }
    }

    /** Row 2: tabs, moving between questions, a picked answer, a typed one, a multi-select and Submit, in one dialog. */
    @Test fun row2ClaudeQuestionCardAnswersTheWholeDialog() {
        val qs = questions()
        val sim = ClaudeAskSim(qs, 60)
        val host = claudeAsking(sim)
        OpenApp(rule, host).use { app ->
            for (q in qs) app.untilShown("the ${q.header} tab") { assertTrue(app.has(q.header)) }
            app.tapTag("card-step-next")
            app.until("the second question") { sim.tab == 1 }
            app.untilShown("the second question's card") { assertTrue(app.has(qs[1].labels[0])) }
            app.tapTag("card-step-back")
            app.until("the first question again") { sim.tab == 0 }
            app.answer(qs[0].labels[1])
            assertEquals(app.report(), qs[0].labels[1], sim.single[0])

            app.tap("Type something else")
            app.untilShown("the answer box") { rule.onNodeWithTag("chat-typed-answer-input").assertExists() }
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Only after the retest")
            app.tapTag("chat-typed-answer-send")
            app.until("the typed answer to reach the agent") { sim.single[1] == "Only after the retest" && !app.vm.answerInFlight("p1") }

            val boxes = listOf(qs[2].labels[0], qs[2].labels[2])
            for (box in boxes) app.answer(box)
            assertEquals(app.report(), boxes, sim.checked[2].toList())
            app.answer("Next")
            app.untilShown("the review") { assertTrue(app.has("Submit answers")) }
            app.answer("Submit answers")
            app.settle()
            assertEquals(app.report(), listOf(qs[0].labels[1], "Only after the retest", boxes.joinToString(", ")), sim.submitted)
        }
    }

    /** Row 3: each arrow in Terminal view reaches an idle agent, in order and once. */
    @Test fun row3TerminalArrowsReachAnIdleAgent() {
        for (agent in listOf("claude", "codex", "opencode")) {
            val host = RecordingHost(agent, asset("$agent/sim/idle.ansi"), "idle")
            OpenApp(rule, host).use { app ->
                app.openTerminal()
                listOf("↑", "↓", "←", "→").forEachIndexed { i, key ->
                    app.tap(key)
                    app.until("$key to reach $agent") { host.received.size > i }
                }
                app.settle(1_000)
                assertEquals(app.report(), listOf("up", "down", "left", "right"), host.received.toList())
            }
        }
    }

    /** Row 3: the same keys work Claude's open question from Terminal view. */
    @Test fun row3TerminalArrowsMoveAnOpenQuestion() {
        val sim = ClaudeAskSim(questions(), 60)
        val host = claudeAsking(sim)
        OpenApp(rule, host).use { app ->
            app.openTerminal()
            listOf("→", "→", "←", "↓", "↓", "↑").forEachIndexed { i, key ->
                app.tap(key)
                app.until("$key to reach the agent") { host.received.size > i }
            }
            app.settle(1_000)
            assertEquals(app.report(), listOf("right", "right", "left", "down", "down", "up"), sim.log)
            assertEquals("second question, second row", 1 to 1, sim.tab to sim.focus)
        }
    }

    /** Row 5: a running subagent opens from the pane's header and its own conversation shows, apart from its parent's. */
    @Test fun row5RunningSubagentShowsItsOwnConversation() {
        val file = "/fixture/.claude/projects/-fixture/s1/subagents/agent-a1.jsonl"
        val host = RecordingHost("claude", asset("claude/working.ansi"), "working")
        host.subagents = """[{"id":"a1","file":"$file","title":"Read the sample files","updated":${System.currentTimeMillis() / 1000},"active":true,"kb":3}]"""
        host.subagentLogs[file] = """{"ok":true,"cur":{"pin":"$file","off":10},"reset":true,"items":[""" +
            """{"k":"u1","t":"user","text":"Read the three sample files"},{"k":"t1","t":"text","text":"The helper read all three sample files."}]}"""
        OpenApp(rule, host).use { app ->
            app.tap("1 subagent")
            app.tap("Read the sample files")
            app.untilShown("the subagent's conversation") {
                assertTrue(app.has("Read the three sample files") && app.has("The helper read all three sample files."))
            }
            assertTrue("marked read-only\n${app.report()}", app.has("read-only"))
            assertEquals("looking sends nothing", emptyList<String>(), host.received.toList())
        }
    }

    /** Row 5: with a subagent's view open in Claude, the header says so and one tap goes back to the parent. */
    @Test fun row5SubagentViewSwitchesBackToTheParent() {
        val host = RecordingHost("claude", asset("claude/view-switch-2.1.341/subagent-view.txt"), "idle")
        // The recorded list is main, a waiting helper, then the open helper.
        val views = Menu(listOf("main", "waiting helper", "open helper"), focus = 2)
        val picked = mutableListOf<String>()
        host.react = { entry -> views.press(entry)?.let { picked += it; host.screen = asset("claude/sim/idle.ansi") } }
        OpenApp(rule, host).use { app ->
            app.tap("Input: general-purpose")
            app.tap("main")
            app.until("the switch to reach Claude") { picked.isNotEmpty() }
            app.settle(1_000)
            assertEquals(app.report(), listOf("main"), picked)
            app.untilShown("the parent's input") { assertTrue(!app.has("Input: general-purpose") && app.boundsOf("Input: general-purpose") == null) }
        }
    }

    /** Row 6: Codex's working-directory question after a resume shows as a card and the tapped folder reaches Codex. */
    @Test fun row6CodexResumeDirectoryPickerTakesTheTappedFolder() {
        val rows = listOf("Use session directory", "Use current directory", "Always use session directory", "Always use current directory")
        val host = RecordingHost("codex", asset("hd2217-codex-update/dir-picker.txt"), "idle")
        val menu = Menu(rows, numbers = true)
        val picked = mutableListOf<String>()
        host.react = { entry -> menu.press(entry)?.let { picked += it; host.screen = asset("codex/sim/idle.ansi") } }
        OpenApp(rule, host).use { app ->
            for (row in rows) app.untilShown(row) { assertTrue(app.has(row)) }
            app.answer("Use current directory")
            app.settle()
            assertEquals(app.report(), listOf("Use current directory"), picked)
        }
    }

    /** Grok's recorded empty box with [styled] text ([width] columns wide on screen) after its prompt mark. */
    private fun grokBox(styled: String, width: Int): String {
        val rows = asset("grok/live-2026-12-12-ghost/grok-composer-empty.ansi").split('\n').toMutableList()
        val at = rows.indexOfLast { "❯ " in it }
        val blank = " ".repeat(width)
        check(blank in rows[at].substringAfter("❯ "))
        rows[at] = rows[at].substringBefore("❯ ") + "❯ \u001B[0m" + styled + "\u001B[0m" + rows[at].substringAfter("❯ ").replaceFirst(blank, "")
        return rows.joinToString("\n")
    }

    /** Row 7: Grok's grey suggestion is not a draft: no draft card, and a message goes out alone. */
    @Test fun row7GrokGhostTextIsNeitherADraftNorSent() {
        val ghost = "summarize the last change"
        val host = RecordingHost("grok", grokBox("\u001B[38;2;128;128;128m$ghost", ghost.length), "idle")
        host.react = { host.screen = asset("grok/sim/working.ansi"); host.status = "working" }
        OpenApp(rule, host).use { app ->
            app.settle()
            rule.onNodeWithTag("pane-draft-card").assertDoesNotExist()
            app.send("Run the checks")
            app.until("the message to reach Grok") { host.received.isNotEmpty() }
            app.settle()
            assertEquals(app.report(), 1, host.received.count { "Run the checks" in it })
            assertTrue("the suggestion was sent\n${app.report()}", host.received.none { ghost in it })
        }
    }

    /** Row 7: text really typed in Grok's box is a draft; Clear draft removes exactly it and never presses Enter. */
    @Test fun row7GrokRealDraftShowsAndClears() {
        var draft = "fix the failing build"
        fun box() = grokBox("\u001B[38;2;225;225;225m$draft", draft.length)
        val host = RecordingHost("grok", box(), "idle")
        host.react = { entry ->
            check(entry == "backspace") { "unexpected $entry" }
            draft = draft.dropLast(1)
            host.screen = box()
        }
        OpenApp(rule, host).use { app ->
            app.untilShown("the draft card") { rule.onNodeWithTag("pane-draft-text").assertExists(); assertTrue(app.has(draft)) }
            app.tapTag("pane-draft-clear")
            app.tapTag("pane-draft-confirm-clear")
            app.until("the box to be empty") { draft.isEmpty() }
            app.untilShown("the draft card to go") { rule.onNodeWithTag("pane-draft-card").assertDoesNotExist() }
            assertEquals(app.report(), List("fix the failing build".length) { "backspace" }, host.received.toList())
        }
    }

    /** Row 7: Send draft presses Enter once on the real draft. */
    @Test fun row7GrokRealDraftSends() {
        val draft = "fix the failing build"
        val host = RecordingHost("grok", grokBox("\u001B[38;2;225;225;225m$draft", draft.length), "idle")
        host.react = { host.screen = asset("grok/sim/working.ansi"); host.status = "working" }
        OpenApp(rule, host).use { app ->
            app.tapTag("pane-draft-send")
            app.tapTag("pane-draft-confirm-send")
            app.until("Enter to reach Grok") { host.received.isNotEmpty() }
            app.settle()
            assertEquals(app.report(), listOf("enter"), host.received.toList())
        }
    }

    /** Row 9: the menu button, the agent's name and More keep their places while everything beside them comes, goes and changes. */
    @Test fun row9TitleBarStaysStill() {
        val host = RecordingHost("claude", asset("claude/sim/idle.ansi"), "idle")
        OpenApp(rule, host).use { app ->
            val names = listOf("All agents", "Pane ", "More")
            app.untilShown("the title bar") { names.forEach { checkNotNull(app.boundsOf(it)) } }
            app.settle(1_000)
            fun places() = names.associateWith { n -> app.boundsOf(n)?.let { "${it.left}, ${it.top}" } }
            val still = places()
            val wrong = mutableListOf<String>()
            fun change(what: String, set: () -> Unit) {
                rule.runOnUiThread(set)
                repeat(4) {
                    app.tick()
                    for ((name, at) in places()) if (at != still[name]) wrong += "$what: $name went from ${still[name]} to $at"
                }
                // What the bar really showed, so that a pass with a badge left out can be told from one with it.
                println("TITLE $what shows ${app.textsAbove(checkNotNull(app.boundsOf("More")).bottom)}")
            }
            val now = System.currentTimeMillis()
            fun quota(percent: Double) = mapOf("claude" to QuotaReading(now, listOf(QuotaItem("Claude weekly", percent, null))))
            fun context(percent: Double) = mapOf("claude" to ContextReading(percent, now))
            fun running(shells: Int) = mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), reportedBackgroundShells = shells, subagentsVerified = true))
            for (status in listOf("working", "blocked", "idle")) change("status $status") { host.status = status }
            for (percent in listOf(5.0, 55.0, 100.0)) change("quota $percent") { app.state("quotas", quota(percent)) }
            for (percent in listOf(7.0, 41.0, 93.0)) change("context $percent") { app.state("contextUse", context(percent)) }
            for (shells in listOf(1, 12)) change("$shells shells") { app.state("work", running(shells)) }
            for (count in listOf(2, 12)) change("$count warnings") { app.state("warningBatch", warnings(app, count)) }
            change("stale") { app.state("stalePanes", setOf("${app.vm.current!!.id}|p1")) }
            change("status working with all of them") { host.status = "working" }
            change("link down") { app.state("link", Link.RECONNECTING) }
            change("link back") { app.state("link", Link.CONNECTED) }
            val panes = app.vm.panes
            change("loading") { app.state("panes", emptyList<Pane>()) }
            change("loaded") { app.state("panes", panes) }
            change("all gone") {
                app.state("quotas", emptyMap<String, QuotaReading>()); app.state("contextUse", emptyMap<String, ContextReading>())
                app.state("work", emptyMap<String, WorkInfo>()); app.state("warningBatch", null); app.state("stalePanes", emptySet<String>())
            }
            val what = wrong.distinct().joinToString("\n").ifEmpty { "nothing moved" }
            println("TITLE $what")
            assertTrue(what, wrong.isEmpty())
        }
    }

    /** The app's own reading of [count] warnings on the pane; its classes are private to the view model. */
    private fun warnings(app: OpenApp, count: Int): Any {
        fun made(name: String, vararg args: Any?) = Class.forName("com.billmongan.herdrdroid.AppViewModel\$$name").declaredConstructors
            .first { it.parameterCount == args.size }.apply { isAccessible = true }.newInstance(*args)
        val herdr = checkNotNull(app.vm.herdr)
        val reading = made("WarningReading", app.vm.panes.single(), count, android.os.SystemClock.elapsedRealtime(), null)
        return made("WarningBatch", app.vm.current!!.id, herdr, herdr.connectionIdentity, mapOf("p1" to reading))
    }

    /**
     * Row 10: with the phone's keyboard up, a finger scrolls the Send a secret window to its last row and back, and its
     * Save button stays in sight and works. The text is a dummy.
     */
    @Test fun row10SecretWindowScrollsAndSavesWithTheKeyboardUp() {
        val host = RecordingHost("claude", asset("claude/sim/idle.ansi"), "idle")
        OpenApp(rule, host).use { app ->
            // The menu beside the message box.
            app.tap("⋯")
            app.untilShown("the menu item") { rule.onNodeWithText(SEND_SECRET_ITEM).assertExists() }
            rule.onNodeWithText(SEND_SECRET_ITEM).performScrollTo()
            app.settle(500)
            rule.onNodeWithText(SEND_SECRET_ITEM).performClick()
            val field = hasContentDescription("Secret text")
            app.untilShown("the window") { rule.onNode(field).assertExists() }
            app.fingerTap(app.onScreen(field).center())
            rule.onNode(field).performTextInput("dummy text for this test")
            var keyboard: Rect? = null
            app.until("the keyboard") { app.keyboard().also { keyboard = it } != null }
            app.settle(1_500)
            keyboard = app.keyboard()
            val top = checkNotNull(keyboard).top
            val log = mutableListOf("keyboard from $top")

            fun sees(what: SemanticsMatcher) = app.wholeAbove(what, top)
            fun scrolledTo(name: String, what: SemanticsMatcher, up: Boolean): Boolean {
                repeat(12) {
                    if (sees(what)) return true
                    val area = app.onScreen(hasScrollAction() and hasAnyDescendant(field))
                    val middle = (area.top + minOf(area.bottom, top)) / 2
                    log += "$name at ${app.onScreen(what).toShortString()}, window's rows ${area.toShortString()}"
                    val reach = (minOf(area.bottom, top) - area.top) * 2 / 5
                    app.fingerDrag(area.centerX(), middle + (if (up) reach else -reach) / 2, if (up) -reach else reach)
                }
                return sees(what)
            }
            val save = hasText("Save on server") and hasClickAction()
            val wrong = mutableListOf<String>()
            if (!sees(save)) wrong += "Save is not in sight: ${app.onScreen(save).toShortString()}"
            if (!scrolledTo("the last row", hasContentDescription("Session"), up = true)) wrong += "the last row can't be reached"
            if (!sees(save)) wrong += "Save is not in sight at the last row: ${app.onScreen(save).toShortString()}"
            if (!scrolledTo("the text", field, up = false)) wrong += "the secret's own box can't be reached again"
            if (app.keyboard() == null) wrong += "the keyboard went away"
            val what = "$wrong; $log"
            println("SECRET $what")
            assertTrue(what, wrong.isEmpty())
            app.fingerTap(app.onScreen(save).center())
            app.untilShown("the window to close after Save") { rule.onNode(field).assertDoesNotExist() }
        }
    }

    /** The New temporary pane sheet as the drawer opens it. */
    @Test fun theNewPaneSheetComesToRest() = newPaneSheet("tmp-create") { app ->
        app.tap("All agents")
        app.tap("＋ New temporary pane")
    }

    /** The same sheet as a draft opens it, to send that draft to a new pane. */
    @Test fun theNewPaneSheetForADraftComesToRest() = newPaneSheet("tmp-send-button") { app ->
        app.draft("dummy message")
        app.tap("⋯")
        app.untilShown("the menu item") { rule.onNodeWithText("Send to new pane...").performScrollTo() }
        app.settle(500)
        rule.onNodeWithText("Send to new pane...").performClick()
    }

    /**
     * With the keyboard down, up, and up with text, the sheet is still after two seconds. With the keyboard up a finger
     * scrolls it to its last row, and its button stays in sight.
     */
    private fun newPaneSheet(button: String, open: (OpenApp) -> Unit) {
        val host = RecordingHost("claude", asset("claude/sim/idle.ansi"), "idle")
        host.agents = """{"name":"pi","model_flag":true,"default_model":"m1"},{"name":"omp","model_flag":true,"default_model":null}"""
        OpenApp(rule, host).use { app ->
            open(app)
            val card = hasTestTag("tmp-card")
            val create = hasTestTag(button)
            app.untilShown("the sheet") { rule.onNode(card).assertExists() }
            val wrong = mutableListOf<String>()
            fun rests(name: String) {
                app.settle(2_000)
                val before = app.onScreen(create)
                val (layouts, draws) = app.layoutsAndDraws(create, 2_000)
                val after = app.onScreen(create)
                println("SHEET $button, $name: $layouts layouts and $draws draws in 2 s, button at ${after.toShortString()}")
                // A window that never rests is drawn in every frame, about 120 times in 2 s.
                if (layouts > 0 || draws > 40 || before != after) wrong += "$name: $layouts layouts, $draws draws, button from ${before.toShortString()} to ${after.toShortString()}"
            }
            rests("keyboard down")
            // By finger: Compose's own performScrollTo never ends when the box can't be brought wholly into a small view.
            scrollByFinger(app, card, Int.MAX_VALUE)
            app.fingerTap(app.onScreen(card).center())
            app.until("the keyboard") { app.keyboard() != null }
            rests("keyboard up")
            rule.onNode(card).performTextInput("dummy")
            rests("keyboard up, text typed")
            val top = app.keyboard()?.top
            if (top == null) wrong += "the keyboard went away"
            else {
                val last = hasTestTag("tmp-status")
                scrollByFinger(app, last, top)
                println("SHEET $button, scrolled: last row at ${app.onScreen(last).toShortString()}, button at ${app.onScreen(create).toShortString()}, keyboard from $top")
                if (!app.wholeAbove(last, top)) wrong += "the last row can't be reached over the keyboard"
                if (!app.wholeAbove(create, top)) wrong += "the button is not in sight over the keyboard"
            }
            assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        }
    }

    /** Drags the list that holds [what] up until all of it shows, over the line [bottom], or it comes no further. */
    private fun scrollByFinger(app: OpenApp, what: SemanticsMatcher, bottom: Int) {
        repeat(12) {
            if (app.wholeAbove(what, bottom)) return
            val area = app.onScreen(hasScrollAction() and hasAnyDescendant(what))
            val end = minOf(area.bottom, bottom)
            println("SHEET scrolls: wanted at ${app.onScreen(what).toShortString()}, rows ${area.toShortString()}")
            app.fingerDrag(area.centerX(), end - (end - area.top) / 4, -(end - area.top) / 2)
        }
    }

    private fun Rect.center() = centerX() to centerY()
}
