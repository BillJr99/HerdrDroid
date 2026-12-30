package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LongAsk235Test {
    @get:Rule val idle = IdleMainLooperRule()

    private fun load(name: String) = checkNotNull(javaClass.getResource("/longask/$name")).readText()
    private val input = load("ask.json")
    private val question = checkNotNull(LoggedAsk.parse(input)).questions.single()

    @Test fun first() = checkScreen("first")
    @Test fun down1() = checkScreen("down1")
    @Test fun down3() = checkScreen("down3")
    @Test fun pageup() = checkScreen("pageup")
    @Test fun notifications() = checkScreen("notifications")

    @Test fun blankRefreshesKeepTheQuestionUntilARealReadResolvesIt() {
        val full = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single-long-question/screen.txt")).readText().trimEnd()
        val f = Add34FixR1Vm2216Test.Fixture("claude", full)
        val vm = f.vm
        fun read(text: String): CardShows {
            vm.recordPaneRead(text, "p1")
            val (parsed, shows) = vm.offerQuestionRead("fixture", "p1", text)
            vm.rememberOpenCard("fixture", "p1", parsed, shows, text)
            return shows
        }
        try {
            read(full)
            assertEquals(CardShows.CARD, read(full))
            val confirmed = checkNotNull(vm.cardCache.get("fixture", "p1", vm.pane("p1"))).prompt
            for (blank in listOf("", "  ", "")) {
                assertEquals("blank length ${blank.length}", CardShows.READING, read(blank))
                assertEquals(confirmed, vm.instantCard("p1")?.prompt)
            }
            read(full)
            assertEquals(CardShows.CARD, read(full))
            assertNull(vm.instantCard("p1"))
            f.status(Status.WORKING)
            read("Working on the plan.")
            assertNull(vm.instantCard("p1"))
            assertNull(vm.cardCache.get("fixture", "p1", vm.pane("p1")))
            assertTrue(f.sent.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun theSameMenuKeepsItsHeadingThroughACutRead() {
        val full = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single-long-question/screen.txt")).readText().trimEnd()
        val cut = "✢ Working… (1m 38s · ↓ 2359 tokens)\n" + full.lines().drop(5).joinToString("\n")
        val f = Add34FixR1Vm2216Test.Fixture("claude", full)
        val vm = f.vm
        fun read(text: String): CardShows {
            vm.recordPaneRead(text, "p1")
            val (parsed, shows) = vm.offerQuestionRead("fixture", "p1", text)
            vm.rememberOpenCard("fixture", "p1", parsed, shows, text)
            return shows
        }
        try {
            read(full)
            assertEquals(CardShows.CARD, read(full))
            val whole = checkNotNull(vm.cardCache.get("fixture", "p1", vm.pane("p1")))
            assertEquals("Sample history", whole.prompt.shownParts().tabs.single().title)
            for (changed in listOf(cut.replaceFirst("every public", "one private"), cut.replace("Propose a small change", "Propose another change"))) {
                read(cut)
                assertEquals(whole.prompt, vm.instantCard("p1")?.prompt)
                assertEquals(CardShows.CARD, read(cut))
                assertEquals(whole.prompt, vm.instantCard("p1")?.prompt)
                read(changed)
                assertEquals(CardShows.CARD, read(changed))
                assertNull(vm.instantCard("p1"))
                assertTrue(checkNotNull(vm.cardCache.get("fixture", "p1", vm.pane("p1"))).prompt.topOffScreen)
                read(full)
                assertEquals(CardShows.CARD, read(full))
            }
            assertTrue(f.sent.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun waitingForTheLogKeepsTheVisibleQuestionAndOptions() {
        for (name in listOf("first", "down1", "down3", "pageup", "notifications")) {
            val screen = load("$name.txt")
            val pending = checkNotNull(com.billmongan.herdrdroid.herdr.withLoggedAskReview(null, screen, null))
            val text = pending.shownParts().blocks.joinToString(" ") { it.text }
            assertTrue(name, pending.terminalReview && "Reading the whole question" in text)
            if (name != "notifications") assertTrue(name, "garden shed door hinge" in text)
            if (name != "notifications" && name != "pageup") {
                assertTrue(name, question.labels.all { it in text } && "Type something else" in text)
            }
            val loaded = com.billmongan.herdrdroid.herdr.withLoggedAskReview(pending, screen, LoggedAsk.parse(input))
            assertTrue(name, loaded?.question == question.question && loaded.choices.size == 5)
        }
    }

    @Test fun emptyLogLeavesTheVisibleChoicesAndTerminalKeys() = emptyTail(false)
    @Test fun aLateLogReplacesTheClippedCard() = emptyTail(true)

    private fun emptyTail(arrives: Boolean) {
        val screen = load("first.txt").trimEnd()
        val f = Add34FixR1Vm2216Test.Fixture("claude", screen)
        val vm = f.vm
        try {
            f.recentResult = ExecResult(0, screen, "")
            var reads = 0
            f.askTail = {
                if (++reads <= 3 || !arrives) """{"ok":true,"items":[]}"""
                else """{"ok":true,"items":[{"name":"AskUserQuestion","state":"run","input":${org.json.JSONObject.quote(input)}}]}"""
            }
            for (n in 1..4) {
                if (n > 1) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
                f.readSelectedPane()
                f.drainWithTime { reads >= n && vm.claudeAskTail.entries.values.none { it.reading } }
                val card = checkNotNull(vm.cardParse("p1", vm.paneText))
                val text = card.shownParts().blocks.joinToString(" ") { it.text }
                when {
                    n < 3 -> assertTrue("Reading the whole question" in text)
                    n == 4 && arrives -> assertTrue(card.question == question.question && card.choices.size == 5)
                    else -> {
                        assertTrue(card.terminalReview && card.topOffScreen && "The start is not shown" in text)
                        assertTrue("Reading the whole question" !in text && question.labels.all { it in text })
                    }
                }
            }
            assertTrue(f.sent.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun aSlowTailRetriesWhileTheQuestionStaysOpen() {
        val screen = load("first.txt").trimEnd()
        val f = Add34FixR1Vm2216Test.Fixture("claude", screen)
        val vm = f.vm
        try {
            f.recentResult = ExecResult(0, screen, "")
            var reads = 0
            f.askTail = {
                if (++reads == 1) """{"ok":false}"""
                else """{"ok":true,"items":[{"name":"AskUserQuestion","state":"run","input":${org.json.JSONObject.quote(input)}}]}"""
            }
            f.readSelectedPane()
            f.drainWithTime { reads == 1 }
            assertTrue(vm.cardParse("p1", vm.paneText)?.terminalReview == true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
            f.readSelectedPane()
            f.drainWithTime { vm.pendingClaudeAsk("fixture", "p1") != null }
            assertTrue(vm.cardParse("p1", vm.paneText)?.question == question.question)
            val pane = checkNotNull(vm.pane("p1"))
            f.setVmState("panes", listOf(pane.copy(sessionId = "replacement")))
            assertNull(vm.pendingClaudeAsk("fixture", "p1"))
            f.setVmState("panes", listOf(pane))
            assertEquals(question.question, vm.pendingClaudeAsk("fixture", "p1")?.questions?.single()?.question)

            val beforeReconnect = reads
            f.connection = Any()
            assertNull(vm.pendingClaudeAsk("fixture", "p1"))
            vm.trackClaudeAsk("fixture", "p1", open = true)
            f.drainWithTime { vm.cachedClaudeAskTail("fixture", "p1") != null }
            assertTrue(reads > beforeReconnect)
            assertEquals(question.question, vm.cardParse("p1", screen)?.question)
            vm.trackClaudeAsk("fixture", "p1", open = false)
            assertNull(vm.pendingClaudeAsk("fixture", "p1"))
        } finally {
            vm.clearForTest()
        }
    }

    private fun checkScreen(name: String) {
        val screen = load("$name.txt").trimEnd()
        val f = Add34FixR1Vm2216Test.Fixture("claude", screen)
        val vm = f.vm
        try {
            f.recentResult = ExecResult(0, screen, "")
            f.setVmField("transcriptPane", "p1")
            f.setVmState("transcriptItems", listOf(
                ToolItem("t1", "c1", "AskUserQuestion", "AskUserQuestion", "other", input, null, null, null, ToolState.RUNNING),
            ))
            repeat(2) { f.readSelectedPane() }
            val parsed = vm.cardParse("p1", vm.paneText)
            val chat = vm.questionCardFor("p1", parsed, "claude", vm.paneText)
            val waiting = runBlocking { vm.wholeCard("fixture", "p1") }
            val status = vm.shownStatus(vm.panes.single())
            val cards = mapOf("parse" to parsed, "chat" to chat, "waiting" to waiting)
            fun whole(p: Prompt?) = p != null && !p.terminalReview && p.choices.size == 5 &&
                p.choices.take(4).map { it.label } == question.labels &&
                p.shownParts().blocks.any { it.text == question.question }
            val evidence = cards.mapValues { (_, p) ->
                p?.let { "whole=${whole(it)} length=${it.question.length} choices=${it.choices.size} review=${it.terminalReview}" }
            }
            assertTrue("$name $evidence agents=$status", cards.values.all(::whole) && status == Status.NEEDS_YOU)
        } finally {
            vm.clearForTest()
        }
    }
}
