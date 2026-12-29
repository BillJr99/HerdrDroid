package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.*
import com.billmongan.herdrdroid.board.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseDashboard2310UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun dashboardOpensEvenWithoutABoard() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            vm.drawerOpen = true
            rule.setContent { SessionDrawer(vm) }
            rule.onNodeWithTag("session-drawer-list").performScrollToKey("link-Release dashboard")
            rule.onNodeWithText("Release dashboard").assertIsDisplayed().performClick()
            rule.runOnIdle {
                assertFalse(vm.drawerOpen)
                org.junit.Assert.assertEquals("ReleaseDashboard", vm.screen.javaClass.simpleName)
            }
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun repositoryEvidenceNeverCrossesOwnersOrBoards() {
        fun card(id: String, vararg links: String) = BoardCard(JSONObject().put("id", id)
            .put("title", "[2.3.10] Feature $id").put("status", "review").put("links", JSONArray(links.toList())))
        val a = "https://github.com/one/tool/pull/1"
        val b = "https://github.com/two/tool"
        val cards = listOf(card("a", a), card("b", b), card("both", a, b),
            card("shared", "https://github.com/one/tool", b), card("unknown"), card("lookalike", "https://github.com.example/one/tool"), card("hd2310-dashboard"))
        val board = BoardServer("store", loaded = true, cards = cards.associateBy { it.id })
        val repos = dashboardCards(mapOf("desk" to board, "old" to board.copy(replaced = true)))
        assertEquals(listOf("a", "shared"), repos.getValue("one/tool").map { it.card.id })
        assertEquals(listOf("b", "shared"), repos.getValue("two/tool").map { it.card.id })
        assertEquals(listOf("hd2310-dashboard"), repos.getValue("BillJr99/HerdrDroid").map { it.card.id })
        assertEquals(3, repos.size)
        assertTrue(dashboardCards(mapOf("gone" to board.copy(available = false))).isEmpty())
    }

    @Test fun titlesAndProjectIdsIncludeCompletedCardsButNotUnrelatedRepositories() {
        fun card(id: String, title: String, status: String) = BoardCard(JSONObject()
            .put("id", id).put("title", title).put("status", status))
        val cards = listOf(card("lode-web", "Channel list", "done"),
            card("galena-editor", "Editor", "backlog"),
            card("fix", "Port changes between llmproxy and pi-openai-compat.", "done"),
            card("other", "Ignore llmproxy-tools", "doing")).associateBy { it.id }
        val repos = dashboardCards(mapOf("desk" to BoardServer("demo", loaded = true, cards = cards)),
            listOf("demo/Lodestone", "demo/Galena", "demo/llmproxy", "demo/pi-openai-compat", "demo/unused"))
        assertEquals("done", repos.getValue("demo/Lodestone").single().card.status)
        assertEquals("backlog", repos.getValue("demo/Galena").single().card.status)
        assertEquals("fix", repos.getValue("demo/llmproxy").single().card.id)
        assertEquals("fix", repos.getValue("demo/pi-openai-compat").single().card.id)
        assertFalse("demo/unused" in repos)
    }

    @Test fun independentMissingRepositoryFieldsAndFixedHost() {
        val calls = mutableListOf<String>()
        val result = readDashboard("one/tool") {
            calls += it
            if (it.endsWith("/latest")) """{"tag_name":"v1"}""" else error("offline")
        }
        assertEquals("v1", result.release)
        assertNull(result.ci)
        assertTrue(calls.all { it.startsWith("https://api.github.com/repos/one/tool/") })
        assertTrue(runCatching { readDashboard("../wrong") { error("never") } }.isFailure)
    }
}
