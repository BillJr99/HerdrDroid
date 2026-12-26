package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.questions.ASK_CHANGED
import com.billmongan.herdrdroid.questions.ASK_CHANGED_AWAY
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.WaitingOnYou
import com.billmongan.herdrdroid.questions.sameRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.4 (the user: "when answering an approval I sometimes get the question has changed if so it should refresh and then
 * send it automatically whenever possible, only re ask if it changes"). A pane's own screen is in [SlowTap2232Test] too.
 */
@RunWith(AndroidJUnit4::class)
class AnswerRefresh234Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) { val rig = AskRig(); try { rig.test() } finally { rig.close() } }
    private fun digest(n: Int) = AskSide.digestOf("again $n")

    // ---- the approval queue ----

    @Test fun theSameRequestFiledAgainTakesTheAnswerByItself() = rig {
        a.ask("Q-1"); read()
        val drawn = row("Q-1")
        a.ask("Q-1", digest = digest(1), age = 5)
        assertEquals(listOf(WaitingOnYou.APPROVED), send(drawn to true))
        assertEquals("once, with the digest of now", listOf(digest(1)), a.decided.map { it[3] })
    }

    @Test fun anAnswerThatWaitsForACodeStaysWithTheSameRequest() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        send(row("Q-1") to true)
        a.ask("Q-1", digest = digest(1)); read()
        assertEquals(AskPick.YES, vm.waiting.batch.pickOf(row("Q-1")))
        assertEquals(listOf(digest(1)), vm.waiting.batch.pending.map { it.row.item.digest })
    }

    @Test fun aRequestThatMovesAfterTheLastLookIsReadAndAnsweredAgain() = rig {
        a.ask("Q-1"); read()
        a.beforeDecide = { if (a.decided.size == 1) a.ask("Q-1", digest = digest(1)) }
        assertEquals(listOf(WaitingOnYou.APPROVED), send(row("Q-1") to true))
        assertEquals(2 to digest(1), a.decided.size to a.decided.last()[3])
    }

    @Test fun afterTwoMoreTriesItAsksAgain() = rig {
        a.ask("Q-1"); read()
        a.beforeDecide = { a.ask("Q-1", digest = digest(a.decided.size)) }
        assertEquals(listOf(ASK_CHANGED), send(row("Q-1") to true))
        assertEquals(3, a.decided.size)
        read(); idle()
        assertEquals("nothing more goes by itself", 3, a.decided.size)
        assertEquals("it still waits", listOf("Q-1"), vm.waiting.open().map { it.item.id })
    }

    @Test fun anotherCommandBetweenTheLookAndTheAnswerIsAskedAgain() = rig {
        a.ask("Q-1", command = "rm -r out/1"); read()
        a.beforeDecide = { a.ask("Q-1", command = "rm -r out/2") }
        assertEquals(listOf(COMMAND_CHANGED), send(row("Q-1") to true))
        assertEquals(1, a.decided.size)
        assertEquals("open", a.items.getValue("Q-1").getString("status"))
        assertNull(vm.waiting.batch.pickOf(row("Q-1")))
    }

    @Test fun aRequestThatIsNotThereInFullIsAskedAgain() = rig {
        fun ask(again: Boolean) = listOf(Triple("Q-1", "touch a", true), Triple("Q-2", "", false), Triple("Q-3", "echo [masked]", false)).forEach { (id, command, cut) ->
            a.ask(id, command = command, cut = cut, digest = AskSide.digestOf("$id $again"))
        }
        ask(false); read()
        val drawn = listOf("Q-1", "Q-2", "Q-3").map { row(it) to true }
        ask(true)
        assertEquals(List(3) { ASK_CHANGED }, send(*drawn.toTypedArray()))
        assertEquals(0, a.decided.size)
    }

    @Test fun anAnswerThatMayHaveArrivedDoesNotFollow() = rig {
        a.ask("Q-1"); a.decideExit = null; a.downAfterBreak = true; read()
        send(row("Q-1") to true)
        assertEquals(1, a.decided.size)
        a.decideExit = 0; a.listFails = false
        a.ask("Q-1", digest = digest(1)); read(); idle(); read(); idle()
        assertEquals(1, a.decided.size)
        assertEquals(ASK_CHANGED_AWAY, vm.waiting.noteOf(row("Q-1")))
    }

    @Test fun anAnswerGivenOfflineFollowsTheSameRequest() = rig {
        a.ask("Q-1"); read()
        state("link", Link.OFFLINE); idle()
        send(vm.waiting.listed().single() to true)
        a.ask("Q-1", digest = digest(1))
        a.connection = Any(); state("link", Link.CONNECTED); idle()
        read(); idle(); read(); idle()
        assertEquals(listOf(digest(1)), a.decided.map { it[3] })
    }

    @Test fun oneDecidedElsewhereGetsNothing() = rig {
        a.ask("Q-1"); read()
        val drawn = row("Q-1")
        a.end("Q-1", "denied", "telegram")
        assertEquals(listOf("Denied from Telegram. Nothing was sent."), send(drawn to true))
        assertEquals(0, a.decided.size)
    }

    @Test fun aRefusedCodeIsNotUsedAgainForARequestThatMoved() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        send(row("Q-1") to true, row("Q-2") to true, codes = mapOf(a.server.id to "000000"))
        a.ask("Q-1", digest = digest(1)); a.ask("Q-2", command = "touch other.txt"); read(); idle()
        assertEquals(listOf("000000\n"), a.stdin)
        assertEquals("the changed one no longer waits for a code", listOf("Q-1"), vm.waiting.batch.pending.map { it.row.item.id })
        vm.waiting.batch.code("123456"); idle()
        assertEquals(listOf("000000\n", "123456\n"), a.stdin)
        assertEquals(listOf("answer", "-", "yes", "Q-1:${digest(1)}"), a.answers.last())
    }

    @Test fun onlyTheTimesAndTheDigestOfARequestMayDiffer() = rig {
        a.ask("Q-1"); read()
        val i = row("Q-1").item
        assertTrue(sameRequest(i, i.copy(digest = digest(1), created = 1, expires = 2)))
        for (other in listOf(i.copy(command = i.command + " "), i.copy(cwd = "/"), i.copy(host = "x"), i.copy(pane = "x"), i.copy(tab = "x"), i.copy(agent = "x"),
            i.copy(summary = "x"), i.copy(reason = "x"), i.copy(undo = Undo.NO), i.copy(cut = true), i.copy(masked = true), i.copy(id = "Q-2")))
            assertFalse("$other", sameRequest(i, other))
    }

    // ---- a question on a pane ----

    private val yes = Choice("Yes", "1", false)
    private val always = Choice("Yes, and don't ask again", "2", false)
    private val no = Choice("No", "3", false)
    private val moved = listOf(no.copy(keys = "1"), yes.copy(keys = "2"), always.copy(keys = "3"))
    private fun permission(command: String = "make test", choices: List<Choice> = listOf(yes, always, no), about: String = "Runs the tests", identity: String? = null) = Prompt(
        "Bash command $about Do you want to proceed?", choices, selected = "1",
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, "Bash command"), QBlock(QKind.COMMAND, command), QBlock(QKind.TEXT, about))), approvalIdentity = identity)
    private fun place(was: Prompt, now: Prompt, c: Choice) = (followAnswer(was, now, AnswerAct.Pick(c)) as? AnswerAct.Pick)?.choice?.keys

    @Test fun changedCommandCannotInheritAnAnswer() {
        val first = permission("git status && echo one")
        val next = permission("git status && echo two")
        assertFalse(com.billmongan.herdrdroid.questions.QuestionsAggregator.sameQuestion(first, next))
        assertFalse(cardAnswerStillFits(first, next))
        assertNull(place(first, next, yes))
    }

    @Test fun theAnswerIsFoundByItsWords() {
        assertEquals("2", place(permission(), permission(choices = moved), yes))
        assertEquals("1", place(permission(), permission(choices = moved), no))
        assertEquals("one that lasts too: it names what it allows, and its command is the same", "3", place(permission(), permission(choices = moved), always))
        assertNull("a key means a place", followAnswer(permission(), permission(choices = moved), AnswerAct.Key("enter")))
        assertNull("only the highlight moved: there is nothing to follow", place(permission(), permission().copy(selected = "3"), yes))
    }

    @Test fun anotherWidthIsTheSameQuestion() {
        val wide = permission(identity = "│ Bash command │\n│ make test │\n│ Runs the tests │\n❯ 1. Yes")
        val narrow = permission(about = "Runs  the\ntests", identity = "│ Bash command │\n│ make test │\n│ Runs the │\n│ tests │\n  1. Yes")
        assertEquals("1", place(wide, narrow, yes))
        assertNull("other rows", place(wide, narrow.copy(approvalIdentity = "Bash command\nmake all\nRuns the tests\n1. Yes"), yes))
        assertEquals("rows on one side only: its words decide", "1", place(wide, narrow.copy(approvalIdentity = null), yes))
        assertNull("a line break in a command may be a real one", place(permission("make test"), permission("make\ntest"), yes))
    }

    @Test fun anythingElseIsAskedAgain() {
        fun asked(now: Prompt, was: Prompt = permission()) = assertNull("$now", place(was, now, was.choices.first()))
        asked(permission("make tests", moved))
        asked(permission("rm -r out", moved))
        asked(permission(choices = moved, about = "Runs other tests"))
        asked(permission(choices = moved.drop(1)))
        asked(permission(choices = listOf(yes.copy(keys = "2"), yes.copy(keys = "1"), no)))
        asked(permission(choices = moved).copy(clipped = true))
        asked(permission(choices = moved).copy(topOffScreen = true))
        asked(permission(choices = moved).copy(terminalReview = true))
        asked(permission(choices = moved).copy(multi = true))
        asked(permission("", moved), permission(""))
        // Hermes on Telegram: the number is the request's own, not a place in the list.
        val telegram = listOf(yes.copy(keys = "/approve 3 once"), no.copy(keys = "/deny 3"))
        asked(permission(choices = telegram.map { it.copy(keys = it.keys.replace('3', '4')) }), permission(choices = telegram))
    }

    @Test fun aMenusAnswerAndTypedWordsFollowToo() {
        val menu = Prompt("Which one?", listOf(Choice("Red", "1", false), Choice("Blue", "2", false), Choice("Type something.", "3", false)), claudeAsk = true)
        val now = menu.copy(choices = listOf(menu.choices[1].copy(keys = "1"), menu.choices[0].copy(keys = "2"), menu.choices[2]))
        assertEquals("1", place(menu, now, menu.choices[1]))
        assertEquals(AnswerAct.Typed(now.choices[2], "Green"), followAnswer(menu, now, AnswerAct.Typed(menu.choices[2], "Green")))
        assertNull(place(menu, now.copy(question = "Which two?"), menu.choices[1]))
        fun seen(p: Prompt, row: String, text: String) = p.copy(preview = text, selected = row)
        assertEquals("a preview belongs to the highlighted row", "1", place(seen(menu, "1", "a"), seen(now, "2", "b"), menu.choices[1]))
        assertNull("another one for the same row", place(seen(menu, "1", "a"), seen(now, "1", "b"), menu.choices[1]))
    }

    @Test fun theDifferenceIsNamedInPlainWords() {
        assertEquals("The command is different now.", whatChanged(permission(), permission("make all")))
        assertEquals("The request is different now.", whatChanged(permission(), permission(about = "Other")))
        assertEquals("The options are different now.", whatChanged(permission(), permission(choices = listOf(yes, no))))
        assertNull(whatChanged(permission(), permission(choices = moved)))
        assertEquals("Not sent. The command is different now. Choose an answer on the current card.", withChange(CURRENT_CARD_NOTE, "The command is different now."))
        assertEquals("The command is different now. $ANSWER_MARKED", withChange(ANSWER_MARKED, "The command is different now."))
        assertEquals(QUESTION_GONE_NOTE, withChange(QUESTION_GONE_NOTE, "The command is different now."))
    }

    @Test fun anAnswerFollowsAtMostTwice() = rig {
        val held = HeldAnswer(a.server.id, a.pane(), permission(), AnswerAct.Pick(yes), "Yes")
        assertTrue(held.follow(permission(choices = moved)))
        assertEquals("2", held.choice?.keys)
        assertTrue(held.follow(permission()))
        assertFalse(held.follow(permission(choices = moved)))
        assertEquals("1", held.choice?.keys)
    }
}
