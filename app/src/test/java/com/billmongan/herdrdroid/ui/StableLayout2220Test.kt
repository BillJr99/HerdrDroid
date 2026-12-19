package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.cogload.CogloadAction
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.ProcInfo
import com.billmongan.herdrdroid.herdr.SecretTarget
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpAgent
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferPhase
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.WorkInfo
import com.billmongan.herdrdroid.hermes.Ask
import com.billmongan.herdrdroid.hermes.HermesChat
import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesPhase
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasStateDescription
import com.billmongan.herdrdroid.herdr.PaneReadFrame
import com.billmongan.herdrdroid.herdr.PaneReadRequests
import com.billmongan.herdrdroid.herdr.PaneReadState
import com.billmongan.herdrdroid.hermes.GatewayPrompt
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptTarget
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.gatewayPromptsFromSnapshot
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 2.2.20: the screen changes by itself (an agent finishes, a list refreshes, a question is answered elsewhere) and
 * a tap must still do what the user aimed at. Two checks, used for one screen after another:
 *
 *  - [staysPut]: note every control that can be tapped, let the screen change, and look again. The middle of each
 *    control may now belong to the same control or to nothing that can be tapped, never to another control.
 *  - [held]: press a control, let the screen change, then lift the finger. Only the pressed control may act.
 *
 * Runs at 320 dp wide because a dialog with a full-width text field never goes idle under Robolectric at about
 * 340 dp and up (see NewTmpPane2217UiTest).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class StableLayout2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val fired = mutableListOf<String>()

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    // ---- The two checks ---------------------------------------------------------------------

    private data class Control(val label: String, val box: Rect)

    private fun SemanticsNode.box() =
        Rect(positionOnScreen, Offset(positionOnScreen.x + size.width, positionOnScreen.y + size.height))

    private fun SemanticsNodeInteraction.middle() = fetchSemanticsNode().box().center

    private fun controls(where: SemanticsMatcher?): List<Control> {
        val tappable = hasClickAction() and isEnabled()
        return rule.onAllNodes(if (where == null) tappable else tappable and where).fetchSemanticsNodes().map { n ->
            val words = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            Control(words.joinToString(" "), n.box())
        }
    }

    /** What can be tapped at this point; [where] keeps out what lies behind a dialog or menu. */
    private fun under(at: Offset, where: SemanticsMatcher? = null) =
        controls(where).filter { it.box.contains(at) }.map { it.label }.toSet()

    private fun staysPut(where: SemanticsMatcher? = null, settle: () -> Unit = { rule.waitForIdle() }, change: () -> Unit) {
        settle()
        val before = controls(where).map { it to under(it.box.center, where) }
        assertTrue("nothing to check", before.isNotEmpty())
        rule.runOnUiThread { change() }
        settle()
        val moved = before.mapNotNull { (control, old) ->
            (under(control.box.center, where) - old).takeIf { it.isNotEmpty() }?.let { "${control.label} became $it" }
        }
        assertEquals("a control took the place of another", emptyList<String>(), moved)
    }

    private fun held(control: SemanticsNodeInteraction, change: () -> Unit) {
        val at = control.fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput { down(at) }
        rule.runOnUiThread { change() }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
    }

    /**
     * Two taps on one spot, where the first makes the next card take the place of the one tapped: only the first counts.
     * A click without a finger (a screen reader) is held to the same, and a calm tap on the next card always works.
     */
    private fun onlyTheFirstTapCounts(control: String, done: () -> Int, twoCards: () -> Unit) {
        rule.mainClock.autoAdvance = false
        fun settle() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle() }
        fun first() = rule.onAllNodesWithText(control, substring = true).onFirst()
        for (gap in listOf(50L, 150L, 300L)) {
            rule.runOnUiThread { twoCards() }
            settle()
            val at = first().fetchSemanticsNode().boundsInRoot.center
            val before = done()
            fun tap() { rule.onRoot().performTouchInput { down(at); up() }; rule.waitForIdle() }
            tap()
            assertEquals("a calm tap", before + 1, done())
            rule.mainClock.advanceTimeBy(gap)
            rule.waitForIdle()
            assertTrue("the next card is under the finger", first().fetchSemanticsNode().boundsInRoot.contains(at))
            if (gap < 300) {
                first().performSemanticsAction(SemanticsActions.OnClick)
                rule.waitForIdle()
                assertEquals("a screen reader's click after $gap ms", before + 1, done())
                rule.onAllNodes(hasStateDescription("It just moved. Tap again."), useUnmergedTree = true).assertCountEquals(1)
            }
            tap()
            assertEquals("a second tap after $gap ms", before + 1, done())
            settle()
            tap()
            assertEquals("a calm tap on the next card", before + 2, done())
        }
    }

    private val inDialog = hasAnyAncestor(isDialog())
    private val inMenu = hasAnyAncestor(isPopup())

    // ---- State ------------------------------------------------------------------------------

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun <T> state(owner: Any, name: String) = field(owner, "$name\$delegate").get(owner) as MutableState<T>

    private fun server(id: String) = Server(id = id, name = "server $id", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr")

    private fun pane(id: String, agent: String, status: Status = Status.IDLE) =
        Pane(id = id, tabId = "t$id", workspaceId = "w", agent = agent, status = status, title = "", cwd = "/fixture/$id", terminalId = "term-$id")

    private fun model(vararg panes: Pane): AppViewModel = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            vm = v
            v.holdReconnectForTest()
            state<Server?>(v, "current").value = server("a")
            state<Link>(v, "link").value = Link.OFFLINE
            v.panes = panes.toList()
        }
    }

    // ---- 1. Approvals in a live Hermes chat --------------------------------------------------

    private class Gateway : HermesGatewayPort {
        override val open = true
        override val connectionIdentity: Any = Any()
        override val frames = MutableSharedFlow<JSONObject>()
        val answers = mutableListOf<String>()
        override suspend fun connect() = Unit
        override fun close() = Unit
        override fun respond(id: Any, result: JSONObject) { answers += "$id:${result.optString("choice")}" }
        override fun decline(id: Any, method: String) = Unit
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long) = JSONObject()
    }

    private fun ask(id: String) = Ask.Approval(id, "command $id", "", listOf("once", "deny"))

    private fun hermes(gateway: Gateway, vararg asks: Ask): HermesChat {
        val v = model()
        return rule.runOnUiThread {
            HermesChat(gateway, v.viewModelScope, pollDelayMs = 60_000).also { chat ->
                field(v, "hermes").set(v, chat)
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<List<Ask>>(chat, "asks").value = asks.toList()
            }
        }
    }

    @Test fun aHeldHermesAnswerNeverGoesToTheNextQuestion() {
        val gateway = Gateway()
        val chat = hermes(gateway, ask("one"), ask("two"))
        rule.setContent { HermesLiveChat(checkNotNull(vm), onReturnToPane = {}) }
        held(rule.onAllNodesWithText("Deny").onFirst()) { state<List<Ask>>(chat, "asks").value = listOf(ask("two")) }
        assertEquals(emptyList<String>(), gateway.answers)
    }

    @Test fun aDoubleTapAnswersOneHermesQuestion() {
        val gateway = Gateway()
        val chat = hermes(gateway)
        rule.setContent { HermesLiveChat(checkNotNull(vm), onReturnToPane = {}) }
        onlyTheFirstTapCounts("Deny", { gateway.answers.size }) { state<List<Ask>>(chat, "asks").value = listOf(ask("q${n++}"), ask("q${n++}")) }
    }

    private fun questions(gateway: () -> List<GatewayPrompt> = { emptyList() }, onGateway: (GatewayPrompt) -> Unit = {},
        cards: () -> List<HermesPromptCard> = { emptyList() }, onCard: (HermesPromptCard) -> Unit = {}) = rule.setContent {
        QuestionsList(emptyList(), 0L, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> },
            onKey = { _, _, _ -> }, onType = { _, _, _ -> }, gateway = gateway(), onGateway = { p, _, _, _ -> onGateway(p) }, hermes = cards(),
            hermesCard = { c ->
                HermesQuestionCard(c, 0L, null, actionsAvailable = true, onShow = {}, onOpen = {}, place = cards().indexOf(c)) { _, _ -> onCard(c) }
            })
    }

    private var n = 0

    @Test fun aDoubleTapAnswersOneGatewayPrompt() {
        var prompts by mutableStateOf(emptyList<GatewayPrompt>())
        questions(gateway = { prompts }, onGateway = { fired += it.promptId; prompts = prompts - it })
        fun prompt(id: String) = gatewayPromptsFromSnapshot(JSONObject().put("session_id", "demo-chat").put("subscription_id", "sub")
            .put("prompts", JSONArray(listOf(JSONObject().put("kind", "approval").put("prompt_id", id).put("execution_generation", 3)
                .put("command", "echo demo").put("description", "Demo reason.").put("choices", JSONArray(listOf("once", "deny")))))),
            "demo-chat", "telegram")!!.single()
        onlyTheFirstTapCounts("Deny", { fired.size }) { prompts = List(2) { prompt("p${n++}") } }
    }

    @Test fun aDoubleTapAnswersOneHermesCardInQuestions() {
        var cards by mutableStateOf(emptyList<HermesPromptCard>())
        questions(cards = { cards }, onCard = { fired += it.id; cards = cards - it })
        val session = HermesSession("tg-one", "Telegram conversation", "", 0.0, "telegram", true, null)
        fun card(id: String) = HermesPromptCard("server", GatewayPromptKey("tg-one", id, 3), session, approval = true, since = 0L,
            native = HermesNativePrompt(HermesNativePromptTarget("tg-one", id, 3, 0, Any(), Any()), HermesNativePromptKind.APPROVAL,
                "Permission required", "printf sample", null, listOf("once", "deny"), false))
        onlyTheFirstTapCounts("Deny", { fired.size }) { cards = List(2) { card("p${n++}") } }
    }

    @Test fun aDoubleTapClosesOnePaneRead() {
        val v = model(pane("p1", "claude"))
        rule.setContent { PaneReadPanel(v, "p1") }
        val reads = state<List<PaneReadRequests.Card<Any>>>(v.paneReads, "cards")
        fun read(id: String) = PaneReadRequests.Card<Any>(id, Unit, "a", "p1", "claude", PaneReadFrame("K7P3QX", "server", "codex", null, "check"),
            deadline = 0L, state = PaneReadState.CANCELLED, note = "Cancelled. Nothing was read.")
        var closed = 0
        var left = 0
        onlyTheFirstTapCounts("Close", { closed += left - reads.value.size; left = reads.value.size; closed }) {
            reads.value = List(2) { read("r${n++}") }
            left = 2
        }
    }

    @Test fun aHermesQuestionIsAnsweredOnce() {
        val gateway = Gateway()
        val one = ask("one")
        val chat = hermes(gateway, one)
        rule.runOnUiThread { chat.approve(one, "once"); chat.approve(one, "deny"); chat.cancelAsk(one) }
        assertEquals(listOf("one:once"), gateway.answers)
    }

    // ---- 2 and 12. Messages to other agents (the dialog itself: CrossServerHermesDestinationTest) ----

    @Test fun forceSendNeverTakesThePlaceOfCancel() {
        var refused by mutableStateOf(false)
        rule.setContent {
            CrossServerCardView(source = "agent", requested = "x", destination = "codex", text = "message", code = "K7P3QX",
                state = AppViewModel.CrossServerState.PENDING, note = null, choices = emptyList(), onChoose = {},
                onApprove = {}, onCancel = {}, onClose = {}, retry = refused, onForce = if (refused) ({}) else null)
        }
        val cancel = rule.onNodeWithText("Cancel").middle()
        rule.runOnIdle { refused = true }
        rule.waitForIdle()
        assertTrue("Force Send is under the finger that aimed at Cancel", "Force Send" !in under(cancel))
    }

    @Test fun aHeldDestinationNeverPicksTheNextOne() {
        var destinations by mutableStateOf(listOf("codex on one", "codex on two"))
        rule.setContent { DestinationChoices(destinations, enabled = true) { fired += it } }
        held(rule.onNodeWithText("codex on one")) { destinations = destinations.drop(1) }
        assertEquals(emptyList<String>(), fired)
    }

    // ---- 8. The coordinator's queue ----------------------------------------------------------

    private var actions by mutableStateOf(listOf(CogloadAction("1", "codex", "cancel", "Cancel one"), CogloadAction("2", "codex", "cancel", "Cancel two")))
    private var candidates by mutableStateOf(listOf(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "pi")))

    private fun coordinator(section: String) = rule.setContent {
        CogloadBody(coordinator = "claude", quiet = false, section = section, summary = "", lines = emptyList(), actions = actions,
            draft = "", notice = null, pluginNote = null, sendEnabled = false, candidates = candidates, onSection = {}, onQuiet = {},
            onCoordinator = { fired += "coordinator:$it" }, onDraft = {}, onSend = {}, onDictate = {}, onRefresh = {}, onMark = {},
            onCancel = { fired += "cancel:$it"; actions = actions.filter { a -> a.id != it } }, onMerge = {}, onMenu = {}, onBack = {})
    }

    @Test fun aHeldCancelInTheCoordinatorQueueNeverDropsTheNextMessage() {
        coordinator("Queue")
        held(rule.onNodeWithText("Cancel one")) { actions = actions.drop(1) }
        assertEquals(emptyList<String>(), fired)
    }

    @Test fun aDoubleTapCancelsOneQueuedMessage() {
        coordinator("Queue")
        onlyTheFirstTapCounts("Cancel one", { fired.size }) { actions = List(2) { CogloadAction("${n++}", "codex", "cancel", "Cancel one") } }
    }

    @Test fun theOpenCoordinatorMenuKeepsItsRows() {
        coordinator("Queue")
        rule.onNodeWithTag("cogload-coordinator-dropdown").performClick()
        staysPut(inMenu) { candidates = listOf(pane("p0", "grok"), pane("p2", "codex"), pane("p3", "pi")) }
        rule.onNodeWithTag("cogload-coordinator-option-p1").assertIsNotEnabled()
        rule.onNodeWithTag("cogload-coordinator-option-p3").performClick()
        rule.runOnIdle { assertEquals(listOf("coordinator:pi"), fired) }
    }

    // ---- 9. Stop everything, and the menus on the list of agents -------------------------------

    private fun tabs(v: AppViewModel) {
        rule.mainClock.autoAdvance = false // the list polls for as long as it is shown
        rule.setContent { TabsScreen(v) }
        step()
    }
    /**
     * A change reaches the frozen clock only when the main thread is idle, and so does a menu's new window: without the
     * first wait the frames run before the change and the test looks at the old screen.
     */
    private fun step() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(500); rule.waitForIdle() }

    @Test fun stopEverythingStopsOnlyTheAgentsItListed() {
        val v = model(pane("p1", "claude", Status.WORKING), pane("p2", "codex"))
        tabs(v)
        rule.onNodeWithContentDescription("More").performClick()
        step()
        rule.onNodeWithText("Stop everything…").performClick()
        step()
        val stop = rule.onNodeWithText("Stop").middle()
        rule.runOnUiThread { v.panes = listOf(pane("p1", "claude", Status.WORKING), pane("p2", "codex", Status.WORKING)) }
        step()
        rule.onNodeWithText("1 of 1 will be stopped.").assertExists()
        assertEquals("the button stays where it was", stop, rule.onNodeWithText("Stop").middle())
        rule.onAllNodesWithText("/fixture/p2", substring = true).fetchSemanticsNodes().let { shown ->
            assertTrue("the new agent is not in the question", shown.none { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> "•" in t.text } })
        }
        // Finished, and at work again: that turn began after the question.
        rule.runOnUiThread { v.panes = listOf(pane("p1", "claude"), pane("p2", "codex", Status.WORKING)) }
        step()
        rule.onNodeWithText("0 of 1 will be stopped.").assertExists()
        rule.runOnUiThread { v.panes = listOf(pane("p1", "claude", Status.WORKING), pane("p2", "codex", Status.WORKING)) }
        step()
        rule.onNodeWithText("0 of 1 will be stopped.").assertExists()
        rule.onNodeWithText("Stop").assertIsNotEnabled()
        assertEquals("the button stays where it was", stop, rule.onNodeWithText("Stop").middle())
    }

    @Test fun stopEverythingLeavesOutWhatFinishedWhatCameLaterAndWhatWasReplaced() {
        val listed = listOf(pane("p1", "claude", Status.WORKING), pane("p2", "codex", Status.WORKING), pane("p3", "pi", Status.WORKING),
            pane("p5", "claude", Status.WORKING))
        val now = listOf(pane("p1", "claude", Status.WORKING), pane("p2", "codex"), pane("p3", "grok", Status.WORKING), pane("p4", "omp", Status.WORKING),
            pane("p5", "claude", Status.WORKING).copy(terminalId = "another")) // the same agent, started again in the same pane
        assertEquals(listOf("p1"), stillToStop(listed, now).map { it.id })
    }

    @Test fun theOpenMenuOnTheAgentListKeepsItsItems() {
        val v = model(pane("p1", "claude"))
        rule.runOnUiThread { state<List<Server>>(v, "servers").value = listOf(server("a"), server("b")) }
        tabs(v)
        rule.onNodeWithContentDescription("More").performClick()
        step()
        staysPut(inMenu, ::step) {
            val ssh = HerdrSsh("example.invalid", 1, "u", Credentials(null, null), null, { null })
            v.boardConnections["b"] = AppViewModel.BoardConnection(Herdr(ssh, "herdr", Backend.TUI), Any(), null, null,
                offer = BoardSetupKind.entries.first { it.mode != null })
        }
    }

    @Test fun theOpenListOfMachinesKeepsItsRows() {
        val v = model(pane("p1", "claude"))
        rule.runOnUiThread { state<List<Server>>(v, "servers").value = listOf(server("a"), server("b"), server("c")) }
        tabs(v)
        rule.onNodeWithText("server a").performClick()
        step()
        staysPut(inMenu, ::step) { state<List<Server>>(v, "servers").value = listOf(server("a"), server("c")) }
    }

    @Test fun aServerCheckMovesNoMachineInTheOpenList() {
        val v = model(pane("p1", "claude"))
        rule.runOnUiThread { state<List<Server>>(v, "servers").value = listOf(server("a"), server("b"), server("c")) }
        tabs(v)
        rule.onNodeWithText("server a").performClick()
        step(); step()
        // The first row may change its own words; every edge must stay.
        fun places() = listOf("server b", "server c", "All servers…").map { it to rule.onNode(hasText(it, substring = true) and inMenu).fetchSemanticsNode().box() }
        val before = places()
        rule.runOnUiThread {
            state<Map<String, AppViewModel.ServerHealth>>(v, "serverHealth").value =
                mapOf("b" to AppViewModel.ServerHealth(AppViewModel.Health.DOWN, "Can't reach it", 0L))
        }
        step()
        rule.onNodeWithText("Can't reach it", substring = true).assertExists()
        assertEquals(before, places())
    }

    // ---- 11 and 15. What runs under an agent ---------------------------------------------------

    private fun work(v: AppViewModel, vararg procs: ProcInfo) =
        mapOf("p1" to WorkInfo(procs.toList(), emptyList(), emptyList(), agentOwnedOnly = true))
            .also { w -> rule.runOnUiThread { state<Map<String, WorkInfo>>(v, "work").value = w } }

    private fun theStepsOfStoppingAProcessKeepTheirPlaces() {
        val v = model(pane("p1", "codex"))
        rule.runOnUiThread { v.openPane("p1") }
        work(v, ProcInfo(10, 1, 1, "sleeper", "sleeper 100", 5, 0.0, 1024))
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        rule.onNodeWithText("sleeper").performClick()
        rule.waitForIdle()
        fun places() = listOf("Stop…", "Stop it", "Force stop", "Close").map { it to rule.onNodeWithText(it).fetchSemanticsNode().box() }
        val before = places()
        rule.onNodeWithText("Stop…").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Stop sleeper and everything it started?", substring = true).assertExists()
        assertEquals("while it asks", before, places())
        rule.onNodeWithText("Stop it").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Not connected.").assertExists()
        assertEquals("with the result", before, places())
    }

    @Test fun theStepsOfStoppingAProcessHaveTheirOwnPlaces() = theStepsOfStoppingAProcessKeepTheirPlaces()

    @Test fun theyKeepThemWithLargeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        theStepsOfStoppingAProcessKeepTheirPlaces()
    }

    @Config(qualifiers = "w320dp-h480dp")
    @Test fun theyKeepThemWithTheLargestTextOnAShortScreen() {
        RuntimeEnvironment.setFontScale(2f)
        theStepsOfStoppingAProcessKeepTheirPlaces()
    }

    private fun screen(path: String) = checkNotNull(javaClass.getResource("/screens/claude/$path")).readText().replace("\r", "")

    @Test fun sendNowNeverTakesThePlaceOfBackground() {
        val v = model(pane("p1", "claude"))
        rule.runOnUiThread { v.openPane("p1") }
        // A shell that keeps running, so the group and its heading stay while Claude's own task ends.
        work(v, ProcInfo(10, 1, 1, "sleeper", "sleeper 100", 5, 0.0, 1024))
        rule.runOnUiThread { state<Map<String, String>>(v, "workScreens").value = mapOf("p1" to screen("captured-2.1.332-background/foreground-tick-a.txt")) }
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        val background = rule.onNodeWithText("Background it (Ctrl+B)").assertIsDisplayed().middle()
        rule.runOnUiThread { state<Map<String, String>>(v, "workScreens").value = mapOf("p1" to screen("sim/sendnow-queued.ansi")) }
        rule.waitForIdle()
        rule.onNodeWithText("Send now (interrupt)").assertIsDisplayed()
        assertEquals(emptySet<String>(), under(background))
    }

    // ---- 13. The offer to close a temporary pane ------------------------------------------------

    @Test fun theTemporaryPaneOfferKeepsOpenAndCloseInPlace() {
        var phase by mutableStateOf(TmpOfferPhase.TRACKING)
        rule.setContent {
            TmpPaneOfferCard(TmpOfferCard("a", "t1", "pi-tmp1", "p1", "p0", 1L, phase, 1L), onOpen = {}, onClose = {}, onKeep = {})
        }
        val open = rule.onNodeWithText("Open").middle()
        rule.runOnIdle { phase = TmpOfferPhase.OFFERED }
        rule.waitForIdle()
        assertEquals(setOf("Open"), under(open))
    }

    // ---- 16. Cards in a list -------------------------------------------------------------------

    @Test fun aHeldDismissNeverDropsTheNextWarning() {
        var warnings by mutableStateOf(listOf("first warning", "second warning").map { AppViewModel.PaneWarningDetail(it, canDiagnose = false) })
        rule.setContent {
            PaneWarningCards(AppViewModel.PaneWarningReview("p1", warnings = warnings), onClose = {}, onTerminal = {}, onCopy = {},
                onDismiss = { fired += it }, onDiagnose = {}, onRestart = {})
        }
        held(rule.onAllNodesWithText("Dismiss").onFirst()) { warnings = warnings.drop(1) }
        assertEquals(emptyList<String>(), fired)
    }

    @Test fun aDoubleTapDismissesOneWarning() {
        var warnings by mutableStateOf(emptyList<AppViewModel.PaneWarningDetail>())
        rule.setContent {
            PaneWarningCards(AppViewModel.PaneWarningReview("p1", warnings = warnings), onClose = {}, onTerminal = {}, onCopy = {},
                onDismiss = { fired += it; warnings = warnings.filter { w -> w.text != it } }, onDiagnose = {}, onRestart = {})
        }
        onlyTheFirstTapCounts("Dismiss", { fired.size }) { warnings = List(2) { AppViewModel.PaneWarningDetail("warning ${n++}", canDiagnose = false) } }
    }

    /** The user's own scroll is not a card that moved: the next tap counts at once. */
    @Test fun aTapRightAfterAScrollCounts() {
        rule.setContent {
            PaneWarningCards(AppViewModel.PaneWarningReview("p1", warnings = List(12) { AppViewModel.PaneWarningDetail("warning $it", canDiagnose = false) }),
                onClose = {}, onTerminal = {}, onCopy = {}, onDismiss = { fired += it }, onDiagnose = {}, onRestart = {})
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val panel = rule.onNode(hasScrollAction())
        val view = panel.fetchSemanticsNode().boundsInRoot
        val before = rule.onNodeWithText("warning 2").fetchSemanticsNode().positionInRoot.y
        panel.performTouchInput { down(center); repeat(6) { moveBy(Offset(0f, -24f)) }; advanceEventTime(400); up() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(80)
        rule.waitForIdle()
        assertTrue("it scrolled", rule.onNodeWithText("warning 2").fetchSemanticsNode().positionInRoot.y < before - 20)
        val at = rule.onAllNodesWithText("Dismiss").fetchSemanticsNodes().map { it.boundsInRoot }
            .first { it.height > 20 && it.top > view.top + 10 && it.bottom < view.bottom - 10 }.center
        rule.onRoot().performTouchInput { down(at); up() }
        rule.waitForIdle()
        assertEquals(1, fired.size)
    }

    // ---- Pickers -------------------------------------------------------------------------------

    @Test fun theAgentPickerKeepsItsRows() {
        val v = model(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "pi"))
        rule.setContent { ForwardPicker(v, exclude = null, onPick = { fired += it.id }, onDismiss = {}) }
        staysPut(inDialog) { v.panes = listOf(pane("p0", "grok"), pane("p2", "codex"), pane("p3", "pi")) }
        rule.onNodeWithText("p2", substring = true).performClick()
        rule.runOnIdle { assertEquals(listOf("p2"), fired) }
    }

    @Test fun theAgentPickerNeverSendsToAnotherAgentInTheSamePane() {
        val v = model(pane("p1", "claude"), pane("p2", "codex"))
        rule.setContent { ForwardPicker(v, exclude = null, onPick = { fired += "${it.id}:${it.agent}" }, onDismiss = {}) }
        rule.runOnIdle { v.panes = listOf(pane("p1", "claude"), pane("p2", "pi")) }
        rule.onAllNodesWithText("p2", substring = true).onFirst().performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), fired) }
    }

    @Test fun theSecretDialogsOpenListsKeepTheirRows() {
        fun target(id: String, agent: String, on: String = "Mini") = SecretTarget("s-$on", id, on, agent)
        val claude = target("p1", "Claude")
        var targets by mutableStateOf(listOf(claude, target("p2", "Codex"), target("p3", "Pi"), target("p4", "Claude", "Lab"), target("p5", "Claude", "Desk")))
        rule.setContent { SendSecretDialog(targets, claude, { _, _, _ -> true }, { _, _, _ -> true }, {}) }
        rule.onNodeWithText("Agent: Claude", substring = true).performClick()
        staysPut(inDialog) { targets = targets.filter { it.paneId != "p2" } }
        rule.onNodeWithText("Agent: Claude", substring = true).performClick()
        rule.onNodeWithText("Session: Claude on Mini", substring = true).performClick()
        staysPut(inDialog) { targets = targets.filter { it.paneId != "p4" } }
    }

    @Test fun theOpenListOfSessionsKeepsItsRows() {
        fun session(id: String) = PastSession(id, null, 0, "Session $id", 1)
        var sessions by mutableStateOf(listOf(session("a"), session("b"), session("c")))
        rule.setContent {
            SessionsDialog("Claude", sessions, null, isCurrent = { false }, canSwitch = true, switchNote = null, herdrOutOfDate = false,
                idle = true, onNew = {}, onPick = { fired += it.ref }, onPicker = null, dismissOnPick = false, onDismiss = {})
        }
        staysPut(inDialog) { sessions = listOf(session("new"), session("b"), session("c")) }
        rule.onNodeWithText("Session new").assertDoesNotExist()
        rule.onNodeWithText("shows the next time you open it", substring = true).assertExists()
        rule.onNodeWithText("Session b").performClick()
        rule.runOnIdle { assertEquals(listOf("b"), fired) }
    }

    @Test fun aRestartedAgentInTheSamePaneIsNotTheOneInTheList() {
        val v = model(pane("p1", "claude"), pane("p2", "codex"))
        rule.setContent { ForwardPicker(v, exclude = null, onPick = { fired += it.id }, onDismiss = {}) }
        rule.runOnIdle { v.panes = listOf(pane("p1", "claude"), pane("p2", "codex").copy(terminalId = "another")) }
        rule.onNodeWithText("No longer open", substring = true).performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), fired) }
    }

    private fun probe(v: AppViewModel, vararg agents: String) {
        state<String>(v, "tmpProbeServerId").value = "a"
        state<TmpProbeResult?>(v, "tmpProbeResult").value =
            TmpProbeResult.Supported(TmpProbe(launcher = true, agents = agents.map { TmpAgent(it, false, null) }, workspace = "w", tmp = emptyList()))
    }

    @Test fun theNewPaneDialogKeepsItsAgentAndItsRows() {
        val v = model()
        rule.runOnUiThread { probe(v, "omp", "codex") }
        rule.setContent { NewTmpPaneDialog(v, "a", "server a", sendPreview = "hello", onOpenAndSend = {}, onDismiss = {}) }
        rule.onNodeWithText("Agent: omp").assertIsDisplayed()
        staysPut(inDialog) { probe(v, "pi", "omp", "codex") }
        rule.onNodeWithText("Agent: omp").assertIsDisplayed()
    }

    // ---- The chat's own menu ---------------------------------------------------------------------

    @Test fun theOpenChatMenuKeepsItsItems() {
        fun item(key: String, group: Int) = ChatMenuItem(key, "Item $key", group)
        var items by mutableStateOf(listOf(item("view", 1), item("files", 1), item("sessions", 2), item("usage", 3)))
        rule.setContent { Column(Modifier.fillMaxWidth()) { ChatOverflowMenu(true, items, onDismiss = {}) { fired += it.key } } }
        staysPut(inMenu) { items = listOf(item("view", 1), item("sessions", 2), item("usage", 3), item("close", 3)) }
        rule.onNodeWithTag("chat-menu-files").assertIsNotEnabled()
        rule.onNodeWithTag("chat-menu-close").performClick()
        rule.runOnIdle { assertEquals(listOf("close"), fired) }
    }
}
