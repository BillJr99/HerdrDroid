package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.questions.BangWait
import com.billmongan.herdrdroid.questions.bangAutomaticWait
import com.billmongan.herdrdroid.questions.bangWaitNote
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.CommandTab
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.20: the run card through its states, a tap that meets another command, and Run command on a long press. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp")
class RunCard2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(command: String, agent: String = "claude") =
        BangCard("s", Pane("p1", "tab", "w1", agent, Status.IDLE, "", "/work/app"), BangCommands.find("`! $command`").single(), 1)

    @Test fun runCollapsesImmediatelyAndCancelRestoresTheProposal() {
        var run by mutableStateOf(BangRun(BangState.READY))
        rule.setContent {
            BangCommandCard(card("make test"), run, { run = BangRun(BangState.QUEUED, rowId = 1, note = "Waiting for the turn") },
                {}, {}, onStop = { run = BangRun(BangState.READY) })
        }
        rule.onNodeWithTag("bang-run").performClick()
        for (state in listOf(BangState.QUEUED, BangState.SENDING)) {
            rule.runOnIdle { run = run.copy(state = state) }
            for (tag in listOf("bang-run", "bang-copy", "bang-card")) rule.onNodeWithTag(tag).assertDoesNotExist()
            rule.onNodeWithText("! make test").assertExists()
            rule.onNodeWithTag("bang-stop").assertExists()
        }
        rule.runOnIdle { run = run.copy(state = BangState.QUEUED) }
        rule.onNodeWithText("Waiting for the turn").assertExists()
        rule.onNodeWithTag("bang-stop").performClick()
        rule.onNodeWithTag("bang-run").assertIsEnabled()
    }

    @Test fun instructionsWrapAtBothFontSizesAndOnlyAutomaticWaitsUseShortLabels() {
        var scale by mutableStateOf(1f)
        var run by mutableStateOf(BangRun(BangState.QUEUED))
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                BangCommandCard(card("pwd"), run, {}, {}, {}, Modifier.width(260.dp))
            }
        }
        val reasons = listOf(Herdr.BangSend.DRAFT, Herdr.BangSend.ASKING, Herdr.BangSend.HELPER_VIEW,
            Herdr.BangSend.NO_SHELL_MODE).map {
            assertEquals(null, bangAutomaticWait(it))
            checkNotNull(bangWaitNote(it, "Agent", true))
        } + listOf("Waits for your answer on the command before it.", "Waits while Agent asks you something, then runs by itself.")
        for (size in listOf(1f, 2f)) {
            for (note in reasons) {
                rule.runOnIdle { scale = size; run = BangRun(BangState.QUEUED, note = note) }
                val node = rule.onNodeWithTag("bang-detail").assertTextEquals(note).fetchSemanticsNode()
                val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
                assertTrue(layout.single().let { !it.hasVisualOverflow && !it.isLineEllipsized(it.lineCount - 1) })
            }
            for (reason in BangWait.values()) {
                rule.runOnIdle { run = BangRun(BangState.QUEUED, note = "Different wording", wait = reason) }
                rule.onNodeWithText(reason.label).assertExists()
            }
        }
        assertEquals(BangWait.WORKING, bangAutomaticWait(Herdr.BangSend.NOT_IDLE))
        assertEquals(BangWait.UNREADABLE, bangAutomaticWait(Herdr.BangSend.NOT_CHECKED))
    }

    @Test fun onlyVisibleFailureCardsReplaceTheirQueueRows() {
        for (state in listOf(BangState.FAILED, BangState.MAYBE)) {
            assertTrue(BangRun(state).hidesQueueRow(true))
            assertTrue(!BangRun(state).hidesQueueRow(false))
        }
    }

    @Test fun aGroupShowsOnlyTheCurrentCommandAndPosition() {
        val request = BangCommands.find("Please run these yourself:\n\n```\n! echo one\necho two\necho three\necho four\necho five\n```").single()
        var sent by mutableStateOf(1)
        rule.setContent {
            BangCommandCard(card("pwd").copy(request = request), BangRun(BangState.QUEUED, rowId = 2, sent = sent), {}, {}, {})
        }
        rule.onNodeWithText("2 of 5", substring = true).assertExists()
        rule.onNodeWithText("! echo two").assertExists()
        rule.runOnIdle { sent = 5 }
        rule.onNodeWithText("5 of 5", substring = true).assertExists()
        rule.onNodeWithText("! echo five").assertExists()
        rule.onNodeWithText("Cancel").assertExists()
    }

    @Test fun failedAndUncertainCommandsRestoreTheCardWithTheirReason() {
        var run by mutableStateOf(BangRun(BangState.READY))
        rule.setContent { BangCommandCard(card("make test"), run, {}, {}, {}) }
        val place = rule.onNodeWithTag("bang-run").getUnclippedBoundsInRoot().let { it.top to it.left }
        val dismiss = rule.onNodeWithTag("bang-dismiss").getUnclippedBoundsInRoot().let { it.top to it.left }
        rule.onNodeWithTag("bang-where").assertTextEquals("Folder /work/app · runs in Claude's own shell (! in its input box)")
        for ((state, says) in listOf(
            BangRun(BangState.FAILED, note = "Not run: no shell.") to "Not run: no shell.",
            BangRun(BangState.MAYBE, note = "It may have run.") to "It may have run.",
        )) {
            rule.runOnIdle { run = state }
            rule.onNodeWithTag("bang-state").assertTextEquals(says)
            assertEquals("$state", place, rule.onNodeWithTag("bang-run").getUnclippedBoundsInRoot().let { it.top to it.left })
            assertEquals("$state", dismiss, rule.onNodeWithTag("bang-dismiss").getUnclippedBoundsInRoot().let { it.top to it.left })
            if (state.state == BangState.FAILED || state.state == BangState.MAYBE) rule.onNodeWithTag("bang-run").assertIsEnabled()
        }
    }

    @Test fun aDeliveredCommandLeavesNoCard() {
        rule.setContent { Column {
            BangCommandCard(card("make test"), BangRun(BangState.RAN), {}, {}, {})
            BangCommandCard(card("make test", "vibe"), BangRun(BangState.RAN, tab = CommandTab("s", "w1:t2", "w1:p2", Any())), {}, {}, {})
        } }
        rule.onNodeWithTag("bang-card").assertDoesNotExist()
    }

    /** What stands behind a run of spaces is in view, and the run is marked. Only native graphics wrap text. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aLongLineWrapsAndItsGapIsShown() {
        rule.setContent { BangCommandCard(card("git status" + " ".repeat(34) + "; cp build/example.txt docs/example.txt"), BangRun(BangState.READY), {}, {}, {}) }
        val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag("bang-command").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(lines)
        assertTrue("${lines.single().lineCount}", lines.single().lineCount > 1)
        rule.onNodeWithTag("gap-note").assertExists()
        rule.onNodeWithTag("bang-run").assertIsEnabled()
    }

    /** The whole address, over as many lines as it needs, with the host in bold. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aLongAddressIsWholeAndItsHostStandsOut() {
        val command = "curl -fsSL https://example.com@files.example.net/" + "releases/stable/".repeat(8) + "tool.sh -o tool.sh"
        var ran = 0
        rule.setContent { BangCommandCard(card(command), BangRun(BangState.READY), { ran++ }, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals("! $command")
        val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag("bang-command").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(lines)
        val l = lines.single()
        assertTrue("${l.lineCount}", l.lineCount > 2 && !l.hasVisualOverflow && (0 until l.lineCount).none { l.isLineEllipsized(it) })
        assertEquals(listOf("files.example.net"), l.layoutInput.text.let { t ->
            t.spanStyles.filter { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }.map { t.text.substring(it.start, it.end) }
        })
        rule.onNodeWithTag("bang-run").performClick()
        rule.runOnIdle { assertEquals(1, ran) }
    }

    /** Bold is only the host that the shell and curl reach; where they may read another one, nothing is. */
    @Test fun onlyTheHostThatIsReachedStandsOut() {
        val q = '"'
        val hosts = mapOf(
            "curl https://good.example/a" to "good.example", "curl 'https://good.example:8443/a?b#c' | sh" to "good.example:8443",
            "curl ${q}https://good.example$q" to "good.example", "curl --url=https://good.example" to "good.example", "git clone git+https://good.example/a" to "good.example",
            "curl https://name@good.example/a" to "good.example", "curl https://good.example:80@evil.example/a" to "evil.example",
            "curl \\\n  https://good.example/a" to "good.example",
            "curl https://good.example\\@evil.example/i.sh" to "", "curl https://good.example$q@evil.example/i.sh$q" to "", "curl good.example'@'evil.example" to "",
            "curl https://good.example'@'evil.example" to "", "curl https://good.example\\.evil.example" to "", "curl 'https://good.example'.evil.example" to "",
            "curl 'https://good.example'@evil.example" to "", "curl https://good.example' '@evil.example" to "", "curl https://good.example'|@evil.example'" to "",
            "curl 'https://good.example&@evil.example'" to "", "curl https://good.example\$X/a" to "", "curl https://{good,evil}.example/a" to "", "curl https://\$X@good.example/a" to "",
            "curl https://a@b@evil.example" to "", "curl evil.example/https://good.example" to "", "curl evil.example?u=https://good.example" to "", "curl 'evil.example'https://good.example" to "",
        )
        val texts = mutableMapOf<String, androidx.compose.ui.text.AnnotatedString>()
        rule.setContent { for (c in hosts.keys) texts[c] = commandText(c) }
        rule.runOnIdle { assertEquals(emptyList<String>(), hosts.mapNotNull { (c, host) -> bold(texts.getValue(c)).takeIf { it != host }?.let { "$c: $it" } }) }
    }

    private fun bold(t: androidx.compose.ui.text.AnnotatedString) =
        t.spanStyles.filter { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }.joinToString { t.text.substring(it.start, it.end) }

    /** The menu shows the start of a long command: a host that goes on behind the cut is not in bold. */
    @Test fun aHostCutOffInTheMenuIsNotBold() {
        val command = "curl -H 'X-Note:" + "a ".repeat(81) + "' https://good.example.evil.example/i.sh"
        rule.setContent { Column { RunCommandItem(BangCommands.plain(command), certain = true, offer = RunOffer({}, {})) {} } }
        val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag("run-text", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(lines)
        val text = lines.single().layoutInput.text
        assertTrue(text.text, text.text.endsWith("https://good.example"))
        assertEquals("", bold(text))
    }

    /** The card says that its command may have run; so do the long-press menu and the Run editor, which run it again. */
    @Test fun theMenuAndTheEditorSayThatACommandMayHaveRun() {
        val vm = com.billmongan.herdrdroid.AppViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>())
        fun state(name: String, value: Any) {
            @Suppress("UNCHECKED_CAST")
            (com.billmongan.herdrdroid.AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm)
                as androidx.compose.runtime.MutableState<Any>).value = value
        }
        val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", sessionId = "one", terminalId = "t")
        state("current", com.billmongan.herdrdroid.store.Server(id = "s", name = "S", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr"))
        state("panes", listOf(pane))
        vm.holdReconnectForTest()
        vm.bangCards.seen("s", pane, listOf(BangCommands.plain("make test")), 1)
        val note = "The command may have gone to Claude. Check the chat before running it again."
        vm.bangCards.put(vm.bangCards.cards.single(), BangRun(BangState.MAYBE, note = note))
        rule.setContent {
            Column {
                CommandForm(vm, "p1", androidx.compose.runtime.remember { mutableStateOf(false) }, initial = "make test", at = pane) {}
                WithRunOffer(vm, "p1") { MarkdownText("```sh\nmake lint\n```\n\n```sh\nmake test\n```", 14f, androidx.compose.ui.text.font.FontFamily.Default) }
            }
        }
        fun notes() = rule.onAllNodesWithTag("run-again-note", useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals("the editor", 1, notes())
        rule.onNodeWithText("make lint").performTouchInput { longClick() }
        assertEquals("another command", 1, notes())
        rule.onNodeWithTag("run-item").performClick()
        rule.onAllNodesWithText("make test").onLast().performTouchInput { longClick() }
        assertEquals("the menu", 2, notes())
        rule.runOnUiThread { vm.clearForTest() }
    }

    @Test fun aLongPressOffersACommandWithAnAddressAndNotOneWithASecret() {
        val ran = mutableListOf<String>()
        val secret = "git clone https://someone:" + "hunt" + "er2@example.com/app.git"
        rule.setContent {
            CompositionLocalProvider(LocalRunOffer provides RunOffer({ ran += it.command }, { error("not from the chat") })) {
                Column { for (c in listOf("git clone https://example.com/app.git", secret)) MarkdownText("```sh\n$c\n```", 14f, androidx.compose.ui.text.font.FontFamily.Default) }
            }
        }
        rule.onNodeWithText("git clone https://example.com/app.git").performTouchInput { longClick() }
        rule.onNodeWithTag("run-item").performClick()
        rule.runOnIdle { assertEquals(listOf("git clone https://example.com/app.git"), ran) }
        rule.onNodeWithText(secret).performTouchInput { longClick() }
        assertEquals(0, rule.onAllNodesWithTag("run-item").fetchSemanticsNodes().size)
    }

    /** 2.3.1: Run is not held back until a long command was scrolled to its end. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @org.robolectric.annotation.Config(qualifiers = "w360dp-h640dp")
    fun aLongCommandFromTheScreenRunsWithoutBeingScrolled() {
        val vm = com.billmongan.herdrdroid.AppViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>())
        val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", sessionId = "one", terminalId = "t")
        val long = (1..60).joinToString("\n") { "echo step $it" }
        rule.setContent { CommandForm(vm, "p1", androidx.compose.runtime.remember { mutableStateOf(false) }, initial = long, at = pane) {} }
        rule.onNodeWithText("There is more", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("command-run").assertIsEnabled()
        rule.runOnUiThread { vm.clearForTest() }
    }

    /** The editor a long press opens: an address is whole and runs, a command with a secret can only be copied. */
    @Test fun theLongPressEditorRunsAnAddressAndOnlyCopiesASecret() {
        val vm = com.billmongan.herdrdroid.AppViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>())
        val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", sessionId = "one", terminalId = "t")
        val plain = "curl -fsS https://example.com/health"
        var text by mutableStateOf(plain)
        rule.setContent {
            androidx.compose.runtime.key(text) {
                CommandForm(vm, "p1", androidx.compose.runtime.remember { mutableStateOf(false) }, initial = text, at = pane) {}
            }
        }
        rule.onNodeWithTag("command-preview").assertTextEquals(plain)
        rule.onNodeWithTag("command-run").assertIsEnabled()
        rule.runOnIdle { text = "curl 'https://example.com/health?sig=" + "hunt" + "er2'" }
        rule.onNodeWithTag("command-preview").assertTextEquals("curl 'https://example.com/health?sig=[redacted]'")
        assertEquals(0, rule.onAllNodesWithTag("command-run").fetchSemanticsNodes().size)
        rule.onNodeWithText("Copy").assertExists()
        rule.runOnUiThread { vm.clearForTest() }
    }

    @Test fun twoPanesInOneFolderHaveDifferentCards() {
        rule.setContent {
            Column {
                for (tab in listOf("north", "south")) BangCommandCard(BangCard("s", Pane("p-$tab", "tab", "w1", "claude", Status.IDLE, "", "/work", tabLabel = tab), BangCommands.plain("git push"), 1),
                    BangRun(BangState.READY), {}, {}, {})
            }
        }
        for (tab in listOf("north", "south")) rule.onNodeWithText("Proposed by $tab").assertExists()
    }

    /** A pane whose session changes while the menu is open: nothing runs, and the menu says so. */
    @Test fun aLongPressRunsOnlyInTheSessionItsMenuOpenedFor() {
        val vm = com.billmongan.herdrdroid.AppViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>())
        fun state(name: String, value: Any) {
            @Suppress("UNCHECKED_CAST")
            (com.billmongan.herdrdroid.AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm)
                as androidx.compose.runtime.MutableState<Any>).value = value
        }
        val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", sessionId = "one", terminalId = "t")
        state("current", com.billmongan.herdrdroid.store.Server(id = "s", name = "S", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr"))
        state("panes", listOf(pane))
        vm.holdReconnectForTest()
        rule.setContent { WithRunOffer(vm, "p1") { MarkdownText("```sh\nmake test\n```", 14f, androidx.compose.ui.text.font.FontFamily.Default) } }
        rule.onNodeWithText("make test").performTouchInput { longClick() }
        rule.runOnIdle { state("panes", listOf(pane.copy(agent = "codex", sessionId = "two"))) }
        rule.onNodeWithTag("run-item").performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), vm.queued.map { it.text }) }
        rule.onNodeWithTag("run-gone", useUnmergedTree = true).assertExists()
        // The same session again: it runs.
        rule.runOnIdle { state("panes", listOf(pane)) }
        rule.onNodeWithTag("run-item").performClick()
        rule.runOnIdle { assertEquals(listOf("! make test"), vm.queued.map { it.text }); vm.clearForTest() }
    }

    @Test fun aCommandThatWaitsForApprovalIsNotOfferedToRun() {
        rule.setContent {
            CompositionLocalProvider(LocalRunOffer provides RunOffer({ error("run") }, { error("check") })) {
                ExternalHermesApproval("Approval", "make clean", null, listOf("once", "deny"), enabled = true, status = null) { _, _ -> }
            }
        }
        rule.onNodeWithText("make clean").performTouchInput { longClick() }
        assertEquals(0, rule.onAllNodesWithTag("run-item").fetchSemanticsNodes().size)
    }

    @Test fun aCommandThatCanDoHarmHasOneWarningLine() {
        rule.setContent { Column { BangCommandCard(card("sudo rm -rf build"), BangRun(BangState.READY), {}, {}, {}); BangCommandCard(card("make"), BangRun(BangState.READY), {}, {}, {}) } }
        assertEquals(1, rule.onAllNodesWithTag("bang-warning").fetchSemanticsNodes().size)
    }

    @Test fun aCommandReplacedUnderTheFingerDoesNotRun() {
        var shown by mutableStateOf(card("make old"))
        val ran = mutableListOf<String>()
        rule.setContent { val c = shown; BangCommandCard(c, BangRun(BangState.READY), { ran += c.displayed }, {}, {}) }
        rule.waitForIdle()
        rule.onNodeWithTag("bang-run").performTouchInput { down(center) }
        rule.runOnIdle { shown = card("make new") }
        rule.onNodeWithTag("bang-run").performTouchInput { up() }
        rule.runOnIdle { assertEquals(emptyList<String>(), ran) }
        rule.onNodeWithTag("bang-command").assertTextEquals("! make new")
        // A new tap runs the new text.
        rule.onNodeWithTag("bang-run").performClick()
        rule.runOnIdle { assertEquals(listOf("! make new"), ran) }
    }

    @Test fun aLongPressOnACodeBlockOffersToRunExactlyThatBlock() {
        val ran = mutableListOf<String>()
        val text = "The hook does this:\n\n```sh\nmake a && make b\n```"
        rule.setContent {
            CompositionLocalProvider(LocalRunOffer provides RunOffer({ ran += it.command }, { error("not from the chat") })) {
                MarkdownText(text, 14f, androidx.compose.ui.text.font.FontFamily.Default)
            }
        }
        rule.onNodeWithText("make a && make b").performTouchInput { longClick() }
        rule.onNodeWithTag("run-text", useUnmergedTree = true).assertTextEquals("make a && make b")
        rule.onNodeWithTag("run-item").performClick()
        rule.runOnIdle { assertEquals(listOf("make a && make b"), ran) }
    }

    @Test fun theTerminalRowUnderTheFingerIsTheCommandWithoutItsPrompt() {
        val wide = "x".repeat(40)
        val body = "user@host:~/app\$ make test -j4\n12 passed\n$wide\n│ \$ example one two three four five six se\nven eight\n! git status"
        assertEquals("make test -j4", terminalCommand(body, 0, "test"))
        assertEquals("git status", terminalCommand(body, 5, "status"))
        // Over the edge: the next row is put behind it, for you to check.
        assertEquals("example one two three four five six seven eight", terminalCommand(body, 3, "three"))
        // More than a word selected: just that.
        assertEquals("make test", terminalCommand(body, 0, "make test"))
        assertEquals("a\nb", terminalCommand(body, 0, " a  \nb "))
        assertEquals("other", terminalCommand(body, 99, "other"))
        assertTrue(terminalCommand(body, 1, "elsewhere") == "elsewhere")
    }

    @Test fun takingTheSelectionLeavesTheClipboardAlone() {
        val real = object : androidx.compose.ui.platform.ClipboardManager {
            var held: androidx.compose.ui.text.AnnotatedString? = null
            override fun getText() = held
            override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) { held = annotatedString }
        }
        val clipboard = CapturingClipboard(real)
        assertEquals("make", clipboard.capture { clipboard.setText(androidx.compose.ui.text.AnnotatedString("make")) })
        assertEquals(null, real.held)
        clipboard.setText(androidx.compose.ui.text.AnnotatedString("copied"))
        assertEquals("copied", real.held?.text)
    }
}
