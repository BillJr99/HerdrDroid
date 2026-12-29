package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionCaptures
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.menuKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/**
 * 2.2.32 (the user: "Really cut down on question render failures, answer failures and refusals"): one tap on the
 * captured questions of every agent, on a pane that behaves as real ones do. Each answer must go in once, with no
 * second tap. A moving screen with no session identity must retain typed words without sending.
 *
 * The screens are captures; what happens to them is SIMULATED (see [Trouble]). A picked row is the highlighted one where
 * the card lets it be tapped, since no capture shows the highlight on every row. Typed answers use the captures of each step.
 */
@RunWith(AndroidJUnit4::class)
class AnswerReplay2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private enum class Trouble {
        NONE,
        /** The screen moves between the app's read and the check before the keys, three times. */
        MOVES,
        /** Only the first pane read after the tap sees the dialog half drawn. */
        HALF_DRAWN,
        /** The link is down at the tap and comes back as a new connection. */
        LINK,
        /** The dialog stays up for a while after the keys. */
        SLOW_CLOSE,
    }

    private val done = "● Done.\n\n❯ "

    /** The pane: [real] is what it shows, and the app's reads may catch it half drawn. */
    private class Pane(val f: SuccessiveCardAnswerTest.Fixture, val trouble: Trouble) {
        var real = f.frame
        private var checks = 0
        var sawHalf = false
            private set

        fun start() {
            f.onPaneGet = {
                f.frame = if (trouble == Trouble.HALF_DRAWN && !sawHalf) {
                    sawHalf = true
                    half()
                } else real
            }
            f.beforeCheck = { f.frame = if (trouble == Trouble.MOVES && checks++ < 3) half() else real }
        }
        private fun half() = real.lines().let { it.dropLast((it.size / 3).coerceAtLeast(3)) }.joinToString("\n")
    }

    private fun isMove(keys: String) = keys.split(' ').all { it in setOf("up", "down", "left", "right", "ctrl+u", "tab", "shift+left", "z") }

    /** Why the answer did not go in, "" when it did, null when the capture has no answer to give from its card. */
    private fun replay(agent: String, frame: String, trouble: Trouble, act: (Prompt) -> AnswerAct?,
        keys: (String) -> String?, text: (String) -> String?): String? {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val card = f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), agent) ?: return null
            if (card.terminalReview || card.clipped) return null
            val given = act(card) ?: return null
            if (trouble == Trouble.LINK && !(asksOnly(card))) return null
            val pane = Pane(f, trouble)
            var waits = 0
            var closing: String? = null
            f.afterKeys = { k ->
                val next = keys(k)
                if (next != null && !isMove(k) && trouble == Trouble.SLOW_CLOSE) { closing = next; waits = 0; null }
                else { next?.also { pane.real = it } }
            }
            f.afterTextFn = { t -> text(t)?.also { pane.real = it } }
            val linked = kotlinx.coroutines.CompletableDeferred<Unit>()
            if (trouble != Trouble.LINK) linked.complete(Unit)
            val pass: suspend (Long) -> Unit = { ms ->
                linked.await()
                ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
                if (++waits >= 6) closing?.let { pane.real = it; f.frame = it; closing = null }
            }
            f.vm.heldAnswerPause = pass
            // The fake clock runs about fifty times as fast as this wait's.
            f.vm.answerRereadMs = 5
            f.vm.submitReceiptPause = pass
            pane.start()
            val at = checkNotNull(f.vm.pane("p1"))
            if (trouble == Trouble.LINK) f.link(Link.RECONNECTING)
            f.vm.giveAnswer(HeldAnswer("fixture", at, card, given, "answer"), confirmed = true)
            if (trouble == Trouble.LINK) { shadowOf(Looper.getMainLooper()).idle(); f.swapConnection(); f.reconnected(); linked.complete(Unit) }
            try {
                f.drainWithTime { f.vm.heldAnswer("fixture", "p1").let { it == null || it.phase == AnswerPhase.DROPPED } }
            } catch (e: AssertionError) { return "still ${f.vm.heldAnswer("fixture", "p1")?.phase}, sent ${f.sent}" }
            if (trouble == Trouble.HALF_DRAWN && !pane.sawHalf) return "the answer was never read half drawn"
            // A write-in retry requires a known session. This fixture has none.
            if (given is AnswerAct.Typed && trouble == Trouble.MOVES && at.sessionId.isNullOrBlank()) {
                val stopped = f.vm.heldAnswer("fixture", "p1")
                val draft = f.vm.chatAnswerDraft("fixture", "p1")
                return if (stopped?.note == CURRENT_CARD_NOTE && f.sent.isEmpty() && draft?.text == given.text) ""
                    else "expected retained draft and no input, sent ${f.sent}"
            }
            f.vm.heldAnswer("fixture", "p1")?.let { return "${it.note} sent ${f.sent}" }
            val answers = f.sent.filter { (given is AnswerAct.Pick || !it.startsWith("text:")) && !isMove(it) }
            // 2.3.0: after the last of several questions, a second enter submits them.
            val submitted = card.shownParts().tabs.any { it.submit } && answers == listOf("enter", "enter")
            return if (answers.size == 1 || submitted) "" else "sent ${f.sent}"
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.link(to: Link) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm)
            as androidx.compose.runtime.MutableState<Link>).value = to
    }

    /** A question, not an approval: an approval asked again needs more than its words, and may be refused. */
    private fun asksOnly(p: Prompt) = isMenu(p) || p.codexQueued || p.ompForm != null

    private fun pick(card: Prompt): AnswerAct? {
        val rows = card.choices.filter { !isTypedAnswerChoice(it.label) && it.keys.isNotBlank() && cardChoiceBlockedReason(card, it) == null }
        // One OpenCode capture has no colours, so no highlight: only Reject has keys there.
        return (rows.firstOrNull { it.keys == card.selected } ?: rows.firstOrNull { menuKeys(card, it) != null } ?: rows.firstOrNull())
            ?.let { AnswerAct.Pick(it) }
    }

    private fun report(name: String, failed: List<String>, lines: List<String>) {
        val text = (lines + failed.map { "  $it" }).joinToString("\n")
        File("build/answer-replay-$name.txt").apply { parentFile.mkdirs() }.writeText(text)
        println("REPLAY $name\n$text")
        assertEquals(text, 0, failed.size)
    }

    private fun picks(only: (String) -> Boolean, name: String) {
        val failed = mutableListOf<String>()
        val lines = mutableListOf<String>()
        for ((agent, all) in QuestionCaptures.all().filter { only(it.agent) }.groupBy { it.agent }) {
            // The claude corpus holds hundreds of near copies.
            val set = all.filterIndexed { i, _ -> i % (all.size / 45 + 1) == 0 }
            val score = Trouble.values().map { t ->
                val got = set.mapNotNull { c -> replay(agent, c.screen.readText(), t, ::pick, { done }, { null })?.let { c.id to it } }
                got.filter { it.second.isNotEmpty() }.forEach { failed += "$agent $t ${it.first}: ${it.second}" }
                "$t ${got.count { it.second.isEmpty() }}/${got.size}"
            }
            lines += "$agent " + score.joinToString(", ")
        }
        assertTrue(lines.isNotEmpty())
        report(name, failed, lines)
    }

    @Test fun oneTapAnswersClaude() = picks({ it == "claude" }, "claude")
    @Test fun oneTapAnswersCodexCopilotGrokAndAgy() = picks({ it in setOf("codex", "copilot", "grok", "agy") }, "codex-copilot-grok-agy")
    @Test fun oneTapAnswersOpenCodeOmpAndHermes() = picks({ it in setOf("opencode", "omp", "hermes") }, "opencode-omp-hermes")
    @Test fun oneTapAnswersTheOthers() = picks({ it in setOf("kiro", "vibe", "junie", "freehand", "muse", "pi") }, "others")

    private fun res(n: String) = checkNotNull(javaClass.getResource("/captures/$n.ansi")) { n }.readText().trimEnd()

    @Test fun oneSendTypesAnAnswer() {
        class Typed(val agent: String, val name: String, val steps: List<String>, val text: String)
        val long = "it was a separate allotment, because the shop's plan changed for a week, so please count both of them"
        val short = "it was a separate allotment, because the shop's plan changed for a week"
        val all = listOf("b1" to short, "b2" to long, "c1" to long, "c2" to long, "c3" to long, "c4" to long, "s1" to long, "n1" to long, "n2" to long)
            .map { (n, t) -> Typed("claude", n, listOf("0open", "1focus", "2typed", "3after").map { "hd2232/typed-answer/$n-$it" }, t) } +
            Typed("copilot", "q2", listOf("07-q2", "08-on-other", "09-typed-direct", "10-after-tiger").map { "hd2215-keys/copilot/$it" }, "tiger") +
            Typed("grok", "q1", listOf("02-question", "03-pressed-z", "04-typed", "05-after").map { "hd2215-keys/grok/$it" }, "purple")
        val failed = mutableListOf<String>()
        val lines = mutableListOf<String>()
        for ((agent, set) in all.groupBy { it.agent }) {
            lines += "$agent " + Trouble.values().joinToString(", ") { t ->
                val got = set.mapNotNull { c -> var entered = false
                    replay(agent, res(c.steps[0]), t,
                    { p -> p.choices.singleOrNull { isTypedAnswerChoice(it.label) }?.let { AnswerAct.Typed(it, c.text) } },
                    { k -> if (k == "enter") (if (entered) "Done." else res(c.steps[3])).also { entered = true } else if (k == "z" || "down" in k) res(c.steps[1]) else null },
                    { res(c.steps[2]) })?.let { c.name to it } }
                got.filter { it.second.isNotEmpty() }.forEach { failed += "$agent $t ${it.first}: ${it.second}" }
                "$t ${got.count { it.second.isEmpty() }}/${got.size}"
            }
        }
        report("typed", failed, lines)
    }
}
