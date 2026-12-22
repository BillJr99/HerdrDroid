package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangCardStore
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.waitingBangCard
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.PaneAttention
import com.billmongan.herdrdroid.ui.look
import com.billmongan.herdrdroid.ui.paneAttention
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.2.20: the ways an agent's request to run a command used to show no card at all. */
@RunWith(RobolectricTestRunner::class)
class RunCardMissed2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun pane(agent: String = "claude", status: Status = Status.IDLE, id: String = "p1", sessionId: String = "s1") =
        Pane(id, "tab", "w1", agent, status, "", "/work", sessionId = sessionId, terminalId = "t1")
    private val ask = TextItem("a1", "Please run this yourself:\n\n```\n! make install\n```")
    private fun commands(items: List<Item>) = BangCommands.inNewestTurn(items).map { it.command }

    @Test fun aMessageThatCameByItselfDoesNotHideTheRequest() {
        for (auto in listOf(
            "[FROM:helper] CODED 1234abc precheck=OK",
            "This session is being continued from a previous conversation that ran out of context. Summary: none.",
            "<agent-message from=\"helper\">The build is done.</agent-message>",
            "<task-notification>\n<status>completed</status>\n</task-notification>",
        )) assertEquals(auto, listOf("make install"), commands(listOf(ask, UserItem("u1", auto), TextItem("a2", "Noted, the helper is done."))))
    }

    @Test fun aCardStaysWhileTheAgentWorksOrAsks() {
        for (status in listOf(Status.WORKING, Status.NEEDS_YOU, Status.IDLE)) {
            val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            try {
                state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
                state(vm, "link", Link.CONNECTED)
                state(vm, "panes", listOf(pane(status = status)))
                vm.bangCards.seen("s", pane(), BangCommands.inNewestTurn(listOf(ask)), 1)
                assertEquals("$status", 1, vm.bangCardsShown().size)
                assertEquals("$status", 1, vm.openQuestionCount() - if (status == Status.NEEDS_YOU) 1 else 0)
            } finally { vm.clearForTest() }
        }
    }

    @Test fun aWaitingCommandCardMakesTheAgentsMenuShowThePaneAsNeedingYou() {
        for (status in listOf(Status.IDLE, Status.WORKING, Status.DONE)) {
            val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            try {
                state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
                state(vm, "link", Link.CONNECTED)
                state(vm, "panes", listOf(pane(agent = "pi", status = status)))
                vm.bangCards.seen("s", pane(agent = "pi"), BangCommands.inNewestTurn(listOf(ask)), 1)
                val session = vm.sessions().single()
                assertTrue("$status", session.commandPending)
                assertEquals("$status", PaneAttention.QUESTION, paneAttention(session.status, command = session.commandPending))
                assertEquals("$status", "Needs you", look(session.status, command = session.commandPending).label)
            } finally { vm.clearForTest() }
        }
    }

    @Test fun clearingTheCommandCardClearsTheAgentsMenuState() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane(agent = "pi", status = Status.IDLE)))
            vm.bangCards.seen("s", pane(agent = "pi"), BangCommands.inNewestTurn(listOf(ask)), 1)
            assertTrue(vm.sessions().single().commandPending)
            vm.dismissBangCard(vm.bangCards.cards.single())
            val cleared = vm.sessions().single()
            assertFalse(cleared.commandPending)
            assertEquals(Status.IDLE, cleared.status)
        } finally { vm.clearForTest() }
    }

    @Test fun onlyThePaneWithTheCommandCardNeedsYou() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane(agent = "pi"), pane(agent = "claude", id = "p2")))
            vm.bangCards.seen("s", pane(agent = "pi"), BangCommands.inNewestTurn(listOf(ask)), 1)
            val sessions = vm.sessions().associateBy { it.pane.id }
            assertTrue(sessions.getValue("p1").commandPending)
            assertFalse(sessions.getValue("p2").commandPending)
        } finally { vm.clearForTest() }
    }

    @Test fun aCommandCardOnAnotherServerDoesNotMarkThisPane() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane(agent = "pi", status = Status.IDLE)))
            vm.bangCards.seen("other", pane(agent = "pi"), BangCommands.inNewestTurn(listOf(ask)), 1)
            assertFalse(vm.waitingBangCard("s", checkNotNull(vm.pane("p1"))))
        } finally { vm.clearForTest() }
    }

    @Test fun aCardForAnOlderOccupantDoesNotMarkThePane() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane(agent = "pi", status = Status.IDLE)))
            vm.bangCards.seen("s", pane(agent = "pi"), BangCommands.inNewestTurn(listOf(ask)), 1)
            state(vm, "panes", listOf(pane(agent = "pi", status = Status.IDLE, sessionId = "s2")))
            assertFalse(vm.waitingBangCard("s", checkNotNull(vm.pane("p1"))))
        } finally { vm.clearForTest() }
    }

    @Test fun plainWaysToAskAreFound() {
        val missed = mapOf(
            "! make install" to "make install",
            "Run this command:\n\n```sh\nmake install\n```" to "make install",
            "You need root for this, so run it yourself:\n\n```bash\nsudo make install\n```" to "sudo make install",
            "Install with:\n\n```sh\nbrew install example\n```" to "brew install example",
            "The last step is yours. On your machine, run the following to finish:\n\n```\n./install.sh --yes\n```" to "./install.sh --yes",
            "1. Finish the install:\n\n    ```\n    ! make install\n    ```" to "make install",
            "- ! make install" to "make install",
            "- `! make install`" to "make install",
            "I need you to run `make install` yourself, then tell me." to "make install",
        ).filter { (text, command) -> commands(listOf(TextItem("a", text))) != listOf(command) }.keys
        assertTrue("no card for:\n" + missed.joinToString("\n---\n"), missed.isEmpty())
    }

    @Test fun everyAgentAndEveryScriptCanRun() {
        val one = BangCommands.find("`! make install`").single()
        val many = BangCommands.find("```\n! make\n! make install\n```").single()
        val stuck = listOf("vibe" to one, "pi" to one, "claude" to many).filterNot { (agent, r) -> BangCard("s", pane(agent), r, 1).runnable }
        assertTrue("copy only: $stuck", stuck.isEmpty())
    }

    @Test fun askingAgainAfterARunShowsANewCard() {
        val store = BangCardStore()
        store.seen("s", pane(), BangCommands.inNewestTurn(listOf(ask)), 1)
        store.settle(store.cards.single())
        store.seen("s", pane(), BangCommands.inNewestTurn(listOf(ask)), 2)
        assertTrue("the same request never comes back", store.cards.isEmpty())
        store.seen("s", pane(), BangCommands.inNewestTurn(listOf(ask, UserItem("u1", "It failed, I fixed the path."),
            TextItem("a2", "Run it once more:\n\n```\n! make install\n```"))), 3)
        assertEquals(1, store.cards.size)
    }

    /** 2.2.33: herdr's status decides whether the turn is over; Claude's background work does not hold it open. */
    @Test fun aRequestOpensItsCardOnceTheTurnIsOver() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            fun cards(agent: String, status: Status): Int {
                val p = pane(agent = agent, status = status, sessionId = agent)
                state(vm, "panes", listOf(p))
                vm.readBangCards("s", p, listOf(UserItem("u0", "go"), ask))
                return vm.bangCardsShown().size
            }
            for (agent in listOf("omp", "pi", "codex", "opencode", "claude")) {
                assertEquals("$agent works", 0, cards(agent, Status.WORKING))
                assertEquals("$agent is done", 1, cards(agent, Status.DONE))
                assertEquals("$agent works on the next message", 1, cards(agent, Status.WORKING))
                vm.dismissBangCard(vm.bangCards.cards.single())
            }
        } finally { vm.clearForTest() }
    }

    @Test fun backgroundWorkDoesNotHoldTheTurnOpen() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", Server(id = "s", name = "S", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
            state(vm, "link", Link.CONNECTED)
            val p = pane(status = Status.WORKING).copy(backgroundBusy = true)
            state(vm, "panes", listOf(p))
            vm.readBangCards("s", p, listOf(ask))
            assertEquals(1, vm.bangCardsShown().size)
        } finally { vm.clearForTest() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any) {
        val f = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any>).value = value
    }
}
