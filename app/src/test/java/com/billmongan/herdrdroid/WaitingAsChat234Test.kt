package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.4 (the user: "When waiting on you says the question changed I can usually answer it from the pane directly so it seems
 * like a bug"): the same dialog is answered from the list and from the pane's chat, with the same outcome. Mostly captures.
 */
@RunWith(AndroidJUnit4::class)
class WaitingAsChat234Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText()

    /** [shown] is on the screen when the card is read, from the list or in the chat ([test]'s argument says which). */
    private fun both(agent: String, shown: String, test: SuccessiveCardAnswerTest.Fixture.(Boolean) -> Unit) = listOf(true, false).forEach { list ->
        val f = SuccessiveCardAnswerTest.Fixture(agent, shown)
        try {
            f.reconnected(); f.foreground(true)
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            if (list) { f.vm.screen = Screen.Questions; shadowOf(Looper.getMainLooper()).idle() } else f.vm.openPane("p1")
            f.test(list)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(list: Boolean): Prompt? {
        if (!list) { repeat(3) { readSelectedPane() }; return vm.cardParse("p1", vm.paneText) }
        vm.questionsFeed.reread("fixture|p1")
        runBlocking { vm.questionsFeed.refreshNow() }
        return vm.questionsFeed.entries.singleOrNull()?.takeIf { it.state == EntryState.READY }?.prompt
    }

    private fun SuccessiveCardAnswerTest.Fixture.tap(card: Prompt, label: String, list: Boolean) {
        val choice = card.choices.first { it.label.startsWith(label) }
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Pick(choice), choice.label, fromQuestions = list,
            feedback = { vm.questionsFeed.note("fixture|p1", it) }))
    }

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
    }
    private fun SuccessiveCardAnswerTest.Fixture.held() = vm.heldAnswer("fixture", "p1")

    @Test fun explore() {
        val out = StringBuilder()
        fun shape(p: Prompt?) = p?.let { "[n=${it.choices.size} top=${it.topOffScreen} review=${it.terminalReview} reb=${it.rebuiltTallDialog} rec=${it.recoveredClaudeAsk}/${it.recoveredClippedApproval} hist=${it.historyReviewOnly} menu=${isMenu(it)} perm=${asksPermission(it)} id=${it.approvalIdentity?.length} cmd=${it.parts?.command?.length} blocks=${it.shownParts().blocks.map { b -> b.kind.name.take(3) + b.text.length }.take(6)} labels=${it.choices.map { c -> c.label.take(14) }}]" }
        fun go(name: String, agent: String, a: String, b: String, before: String, after: String, pick: Int = 1) = both(agent, a) { list ->
            out.append("$name list=$list ")
            runCatching {
                recentCapture = { n -> before.lines().takeLast(n).joinToString("\n") }
                val card = card(list)
                out.append("card=${shape(card)} ")
                if (card == null || card.choices.size <= pick) { out.append("NO TAP\n"); return@both }
                frame = b
                recentCapture = { n -> after.lines().takeLast(n).joinToString("\n") }
                afterSend = "● Done.\n\n❯ "
                val from = DiagLog.size()
                tap(card, card.choices[pick].label, list)
                val end = System.nanoTime() + 1_500_000_000
                drainWithTime { sent.isNotEmpty() || held().let { it == null || it.phase == AnswerPhase.DROPPED } || System.nanoTime() > end }
                out.append("tap=$pick sent=$sent phase=${held()?.phase} note=${held()?.note?.take(50)} changed=${held()?.changed} carried=${vm.carriedChange} log=${DiagLog.text().lines().drop(from).filter { "[answer]" in it }.map { it.drop(13).take(170) }} ")
                if (sent.isEmpty()) { frame = b; out.append("again=${shape(card(list))}") }
            }.onFailure { out.append("EX $it ") }
            out.append("\n")
        }
        val tall = "captures/hd2215-tall"
        for (n in listOf("long4-44x21", "long4-50x24-initial", "preview-t1", "multi3-t1", "multi3-submit")) {
            val (v, r) = res("$tall/claude/$n.visible.ansi") to res("$tall/claude/$n.recent.ansi")
            go("claude $n same", "claude", v, v, r, r, 0)
            go("claude $n late history", "claude", v, v, v, r, 0)
        }
        val (p1, p2) = res("$tall/claude/preview-t1.visible.ansi") to res("$tall/claude/preview-focus2.visible.ansi")
        go("claude preview focus", "claude", p1, p2, res("$tall/claude/preview-t1.recent.ansi"), res("$tall/claude/preview-focus2.recent.ansi"), 0)
        val (l1, l2) = res("$tall/claude/long4-50x24-initial.visible.ansi") to res("$tall/claude/long4-50x24-focus4.visible.ansi")
        go("claude long4 focus4", "claude", l1, l2, res("$tall/claude/long4-50x24-initial.recent.ansi"), res("$tall/claude/long4-50x24-focus4.recent.ansi"), 0)
        for (agent in listOf("claude", "agy", "opencode")) {
            val whole = res("long-dialog-2211/$agent.txt").trimEnd('\n')
            val low = whole.lines().takeLast(36).joinToString("\n")
            go("$agent long same", agent, low, low, whole, whole, 0)
            go("$agent long late history", agent, low, low, low, whole, 0)
            go("$agent long late history last", agent, low, low, low, whole, 2)
            go("$agent long grown", agent, low, whole, low, whole, 0)
            go("$agent long rebuilt then grown", agent, low, whole, whole, whole, 0)
        }
        for (agent in listOf("agy", "hermes", "grok")) {
            fun f(n: String) = res("$tall/$agent/tall-$n.visible.ansi")
            fun r(n: String) = runCatching { res("$tall/$agent/tall-$n.recent.ansi") }.getOrElse { f(n) }
            for ((a, b) in listOf("44x21" to "44x21", "44x21" to "44x21-down", "44x21" to "134x47", "134x47" to "44x21")) go("$agent $a>$b", agent, f(a), f(b), r(a), r(b))
        }
        assertEquals("", out.toString())
    }

}
