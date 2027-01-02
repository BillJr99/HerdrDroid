package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW
import com.billmongan.herdrdroid.ui.TextQuestion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.5: "1. Review" was sent although 1 meant Publish by then, because only the question was compared. A tapped answer is
 * found by its words among the answers that are there now, by itself and with Answer all.
 */
@RunWith(AndroidJUnit4::class)
class ChosenAnswer235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(80)
    private fun asks(vararg options: String, question: String = "Which one next?") =
        "The beds are dug.\n\n$question\n\n" + options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n")
    private fun screen(message: String) =
        message.lines().mapIndexed { i, r -> if (i == 0) "● $r" else if (r.isEmpty()) "" else "  $r" }.joinToString("\n") + "\n\n✻ Baked for 41s\n\n$rule\n❯ \n$rule\n  ⏵⏵ auto mode on"

    private val AdviceSide.pane: Pane get() = panes().single { it.id == "p1" }
    /** What was typed into the agent; the notices to the coordinator hold JSON. */
    private val AdviceSide.typed get() = prompts.filter { '{' !in it }
    private fun AdviceRig.waits(side: AdviceSide, message: String): ProseWait {
        val q = checkNotNull(TextQuestion.of(message))
        vm.prose.note(side.server.id, side.pane, q, null)
        // 2.3.24: what it asked before keeps its own card.
        val open = vm.prose.open()
        return checkNotNull(open.singleOrNull { it.serverId == side.server.id && it.mark.substringBefore('/') == ProseQuestions.markOf(q, null).substringBefore('/') }) {
            "asked=${q.question} open=${open.map { it.serverId to it.question.question }} sessions=${vm.sessions().map { listOf(it.server.id, it.pane.id, it.status, it.blocked, it.paneDraft, it.commandPending) }} notice=${vm.notice} typed=${side.typed}"
        }
    }
    private fun ProseWait.pick(label: String) = question.choices.single { it.label == label }

    /** What a tap on [label] of [w] sends when the pane shows [now]. */
    private fun AdviceRig.out(w: ProseWait, label: String, now: String, all: Boolean = false, pane: Pane = w.pane, log: List<Item>? = null) =
        runBlocking { vm.prose.outgoing(w.copy(pick = w.pick(label), mustShow = all), pane, now, w.pick(label).send) { log } }

    @Test fun proseAnswerStopsAtAnOpenPermissionEvenWithIdleStatus() = adviceRig {
        val w = waits(a, asks("Review", "Publish"))
        val pane = w.pane.copy(agent = "opencode", status = Status.IDLE)
        val dialog = "△ Permission required\n$ git status\n Allow once   Always allow   Reject"
        for (choice in listOf(null, w.pick("Review"))) {
            assertEquals(null to ProseQuestions.DIALOG, answerNow(w.question, choice, "Review", false, pane, dialog, null))
        }
    }

    @Test fun theAnswerIsFoundByItsWords() = adviceRig {
        val w = waits(a, asks("Review", "Publish"))
        val changed = null to ProseQuestions.CHANGED
        for (all in listOf(false, true)) {
            fun out(now: String) = out(w, "Review", screen(now), all)
            assertEquals("1. Review" to "", out(asks("Review", "Publish")))
            assertEquals("another order", "2. Review" to "", out(asks("Publish", "Review")))
            assertEquals("one more", "3. Review" to "", out(asks("Publish", "Wait", "Review")))
            assertEquals("swapped for another", changed, out(asks("Delete", "Publish")))
            assertEquals("there twice", changed, out(asks("Review", "Review")))
            assertEquals("only a part of it", changed, out(asks("Review and publish", "Wait")))
            assertEquals("another question waits", if (all) null to ProseQuestions.HIDDEN else "Answer to your question \"Which one next?\": Review" to "", out(asks("Review", "Publish", question = "Which one should go?")))
        }
        assertEquals("your own words need only the question", "1. Review", runBlocking { vm.prose.outgoing(w, w.pane, screen(asks("Delete", "Publish")), "1. Review") { null } }.first)
    }

    @Test fun aRenderedLinkInTheQuestionOrChoiceKeepsItsExactDestination() = adviceRig {
        val url = "https://example.org/review"
        val logged = asks("Open [report]($url)", "Wait", question = "Which [report]($url) should I open?")
        val w = waits(a, logged)
        val drawn = logged.replace("[report]", "report ")
        val label = w.question.choices.first().label
        assertEquals("1. Open report ($url)" to "", out(w, label, screen(drawn)))
        // Another address makes it another question: the answer says which address it is for.
        val named = TextQuestion.named(w.question, label) to ""
        assertTrue("($url)" in named.first)
        assertEquals(named, out(w, label, screen(drawn.replace(url, "$url/other"))))
        assertEquals(named, out(w, label, screen(logged.replaceFirst(url, "$url/other"))))
        assertEquals(null to ProseQuestions.CHANGED, out(w, label, screen(logged.replace("Open [report]($url)", "Open [report]($url/other)"))))
        assertEquals(null to ProseQuestions.CHANGED, out(w, label, screen(drawn.replace("Open report", "Delete report"))))
    }

    @Test fun punctuationCountsAndSpacesDoNot() = adviceRig {
        val w = waits(a, asks("Delete it?", "Keep  the\u00a0log", question = "Which one is it?"))
        assertEquals(null to ProseQuestions.CHANGED, out(w, "Delete it?", screen(asks("Delete it.", "Keep the log", question = "Which one is it?"))))
        assertEquals("2. Keep the log" to "", out(w, w.question.choices[1].label, screen(asks("Delete it?", "Keep the log", question = "Which one is it?"))))
    }

    /** A mark at the edge of a word is how it is drawn; inside a word it is part of a name. */
    @Test fun marksInsideAWordCount() = adviceRig {
        val w = waits(a, asks("Archive prod_backup", "Keep **all-of** it", "Use `v1.2`"))
        fun out(now: String, label: String) = out(w, label, screen(asks(now, "Wait")))
        val changed = null to ProseQuestions.CHANGED
        assertEquals("1. Archive prod_backup" to "", out("Archive prod_backup", "Archive prod_backup"))
        assertEquals("1. Archive *prod_backup*" to "", out("Archive *prod_backup*", "Archive prod_backup"))
        for (other in listOf("Archive prodbackup", "Archive prod-backup", "Archive prod backup")) assertEquals(other, changed, out(other, "Archive prod_backup"))
        assertEquals(changed, out("Keep allof it", "Keep all-of it"))
        assertEquals(changed, out("Use v12", "Use v1.2"))
        val asked = waits(a, asks("Yes, now", "Wait", question = "Which one is it for prod_backup?"))
        assertEquals("another question", changed, out(asked, "Wait", screen(asks("Yes, now", "Wait", question = "Which one is it for prodbackup?"))))
    }

    /** The question without its list, or with a part of it: no number, and the log gives none either. */
    @Test fun aListThatIsNotAllOnTheScreenGivesNoNumber() = adviceRig {
        val you = UserItem("u", "dig the beds")
        val message = asks("Review", "Publish")
        val w = waits(a, message)
        val bare = screen("The beds are dug.\n\nWhich one next?")
        for (log in listOf(null, listOf<Item>(you, TextItem("t", message)))) {
            assertEquals("Answer to your question \"Which one next?\": Review" to "", out(w, "Review", bare, log = log))
            assertNull("Answer all", out(w, "Review", bare, all = true, log = log).first)
            assertEquals("it is open, so nothing is late", "Answer to your question \"Which one next?\": Publish" to "", out(w, "Publish", bare, log = log))
        }
    }

    /** The list stands above the question, and its first rows are off the screen. */
    @Test fun aListWhoseTopIsOffTheScreenGivesTheNumbersThatShow() = adviceRig {
        fun list(vararg options: String) = options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n") + "\n\nWhich one first?"
        val whole = list("Review", "Publish", "Wait")
        val w = waits(a, whole)
        val shown = screen("2. Publish\n3. Wait\n\nWhich one first?").replace("● ", "  ")
        val you = UserItem("u", "dig the beds")
        for (all in listOf(false, true)) {
            fun out(vararg log: Item) = out(w, "Review", shown, all, log = log.toList())
            val words = if (all) null else "Answer to your question \"Which one first?\": Review"
            assertEquals(words, out(you, TextItem("t", whole)).first)
            assertEquals("no log", words, out(w, "Review", shown, all).first)
            assertEquals("the log has another list than the screen", words, out(you, TextItem("t", list("Review", "Delete", "Wait"))).first)
            assertEquals("3. Wait" to "", out(w, "Wait", shown, all))
        }
    }

    /** The agent went on: the message names the question and the answer, and has no number that could mean something else. */
    @Test fun aLateTapHasNoNumber() = adviceRig {
        val w = waits(a, asks("Review", "Publish"))
        val busy = w.pane.copy(status = Status.WORKING)
        assertEquals("Answer to your question \"Which one next?\": Review", out(w, "Review", screen("The hose is mended."), pane = busy).first)
        assertNull("not with Answer all", out(w, "Review", screen("The hose is mended."), all = true, pane = busy).first)
        assertEquals("nothing is open any more", "Answer to your question \"Which one next?\": Review", out(w, "Review", screen("The hose is mended.")).first)
        assertEquals("Answer to your question \"Which one next?\": Review", out(w.copy(moved = true), "Review", screen("The hose is mended.")).first)
    }

    /** A question at the end of the screen is open, also when herdr calls the agent at work: then nothing is late. */
    @Test fun aTapIsLateOnlyWhenNoQuestionIsOpen() = adviceRig {
        val w = waits(a, asks("Review", "Publish")).copy(moved = true)
        val changed = null to ProseQuestions.CHANGED
        for (pane in listOf(w.pane, w.pane.copy(status = Status.WORKING))) {
            fun out(now: String) = out(w, "Review", screen(now), pane = pane)
            assertEquals("the same question with other answers", changed, out(asks("Wait", "Publish")))
            assertEquals("another question waits", "Answer to your question \"Which one next?\": Review" to "", out(asks("Review", "Publish", question = "Which bed comes first?")))
            assertEquals("still open", "2. Review" to "", out(asks("Publish", "Review")))
        }
    }

    /** The log supplies no answer. Another question that is open in it makes the answer say what it answers, and never a number. */
    @Test fun anotherQuestionInTheLogMakesTheAnswerNameItsOwn() = adviceRig {
        val message = asks("Review", "Publish")
        val w = waits(a, message)
        val you = UserItem("u", "dig the beds")
        val other = TextItem("t2", "The shed is painted. Should I hang the door now?")
        val named = "Answer to your question \"Which one next?\": Review" to ""
        for (now in listOf(screen(message), screen("The hose is mended."), screen("The beds are dug.\n\nWhich one next?"))) for (all in listOf(false, true))
            assertEquals(now.take(40), if (all) null to ProseQuestions.HIDDEN else named, out(w, "Review", now, all, log = listOf(you, TextItem("t", message), UserItem("m", "[FROM:north] paint the shed"), other)))
        assertEquals("the log goes back no further than the other question", named, out(w, "Review", screen("The hose is mended."), log = listOf(you, other)))
        assertEquals("a plain message in the log leaves it late", "Answer to your question \"Which one next?\": Review" to "", out(w, "Review", screen("The hose is mended."), log = listOf(you, TextItem("t", message), UserItem("u2", "the first"), TextItem("t3", "Reviewed."))))
        assertEquals("the log does not have the question yet", "1. Review" to "", out(w, "Review", screen(message), log = listOf(you, other)))
    }

    /** Whichever was read last knows better: the screen over an older log, and a log over an older screen. */
    @Test fun ofTheScreenAndTheLogTheOneReadLastDecides() = adviceRig {
        val message = asks("Review", "Publish")
        val w = waits(a, message)
        val log = listOf<Item>(UserItem("u", "dig the beds"), TextItem("t2", "The shed is painted. Should I hang the door now?"))
        fun out(after: Boolean) = answerNow(w.question, w.pick("Review"), "1. Review", all = false, w.pane, screen(message), log, after)
        assertEquals("the log was read first", "1. Review" to "", out(after = false))
        assertEquals("the log was read after it", "Answer to your question \"Which one next?\": Review" to "", out(after = true))
    }

    /** A long answer list pushed the question off the screen. It is open, so its risky answer goes too, in words. */
    @Test fun anOpenQuestionAboveTheScreenTakesItsAnswer() = adviceRig {
        val message = "Want me to push the branch?\n\n1. Yes\n2. No\n" + "  because the beds are not dug yet\n".repeat(60).trimEnd()
        val w = waits(a, message)
        val you = UserItem("u", "dig the beds")
        val shown = screen("because the beds are not dug yet\n".repeat(30).trimEnd()).replace("● ", "  ")
        val open = listOf(you, TextItem("t", message))
        val yes = "Answer to your question \"Want me to push the branch?\": Yes"
        assertEquals(yes to "", out(w, "Yes", shown, log = open))
        assertNull("not with Answer all", out(w, "Yes", shown, all = true, log = open).first)
        val late = null to ProseQuestions.TOO_LATE
        assertEquals("no log says that it is open", late, out(w, "Yes", shown))
        assertEquals("it works again", late, out(w, "Yes", shown, pane = w.pane.copy(status = Status.WORKING), log = open))
        assertEquals("it has gone on", late, out(w, "Yes", screen("The hose is mended."), log = open + TextItem("t2", "The hose is mended.")))
        assertEquals("a plain message in the log leaves it late", late, out(w, "Yes", shown, log = open + UserItem("u2", "yes")))
    }

    /** Every word for harm, in the answer or anywhere in the paragraph that asks. */
    @Test fun theWholeLastParagraphSaysWhetherALateAnswerCouldDoHarm() = adviceRig {
        val gone = screen("The hose is mended.")
        for (label in listOf("Destroy the database", "Wipe the disk", "Erase it", "Drop the table", "Overwrite the file", "Reset the counter", "Format the card", "Purge the cache", "Revoke the key")) {
            val w = waits(a, asks(label, "Wait"))
            assertEquals(label, null to ProseQuestions.TOO_LATE, out(w, label, gone))
            assertEquals("beside $label", "Answer to your question \"Which one next?\": Wait", out(w, "Wait", gone).first)
        }
        val yes = waits(a, "The beds are dug.\n\nI can delete the backups. Should I proceed?")
        assertEquals("the sentence before it", null to ProseQuestions.TOO_LATE, out(yes, "Yes", gone))
        val calm = waits(a, "The old backups were deleted.\n\nThe beds are dug. Should I proceed?")
        assertEquals("another paragraph", "Answer to your question \"Should I proceed?\": Yes", out(calm, "Yes", gone).first)
    }

    @Test fun anAnswerThatCouldDoHarmNeverGoesLateAndItsCardStays() = adviceRig {
        val gone = screen("The hose is mended.")
        for (side in listOf(a, b)) for (label in listOf("Delete the old logs", "Publish it", "Pay for the seeds")) {
            side.worker.frame = gone
            val w = waits(side, asks("Review", label)).copy(moved = true)
            assertEquals(null to ProseQuestions.TOO_LATE, out(w, label, gone))
            assertEquals("a harmless answer beside it goes", "Answer to your question \"Which one next?\": Review", out(w, "Review", gone).first)
            assertEquals(false, tap(side, w, label))
            assertEquals(emptyList<String>(), side.typed)
            val still = vm.prose.open().single { it.key == w.key }
            assertEquals(listOf("Review", label), still.question.choices.map { it.label })
            assertTrue(vm.prose.failed(still).orEmpty().let { it.startsWith("Not sent: the agent has gone on") && "Open the chat to answer" in it })
        }
        val w = waits(a, asks("Yes", "No", question = "Which one is it for deleting the logs?")).copy(moved = true)
        assertEquals("the question says it", null to ProseQuestions.TOO_LATE, out(w, "Yes", gone))
    }

    /** The tap itself, on the open server and on another: what is typed, the card after it, and the one line. */
    private fun AdviceRig.tap(side: AdviceSide, w: ProseWait, label: String): Boolean {
        side.prompts.clear()
        var ended: Boolean? = null
        vm.prose.answer(w, w.pick(label).send, w.pick(label)) { ended = it }
        settle { ended != null }
        assertTrue("the tap on $label came to an end; typed=${side.typed} notice=${vm.notice}", ended != null)
        return ended == true
    }

    @Test fun aTapSendsTheNumberThatItsAnswerHasNow() = adviceRig {
        for (side in listOf(a, b)) {
            side.worker.frame = screen(asks("Publish", "Review"))
            val w = waits(side, asks("Review", "Publish"))
            assertTrue(tap(side, w, "Review"))
            settle { side.typed.isNotEmpty() }
            assertEquals(listOf("2. Review"), side.typed)
            assertTrue(vm.prose.open().none { it.serverId == side.server.id })
            settle { answerHistory(vm.getApplication()).isNotEmpty() }
            assertEquals("the history has what was sent", "2. Review", answerHistory(vm.getApplication()).first().answer)
        }
    }

    @Test fun anAnswerThatIsGoneSendsNothingAndTheCardIsTheNewOne() = adviceRig {
        for (side in listOf(a, b)) {
            side.worker.frame = screen(asks("Delete", "Publish"))
            val w = waits(side, asks("Review", "Publish"))
            assertEquals(false, tap(side, w, "Review"))
            assertEquals(emptyList<String>(), side.typed)
            val now = vm.prose.open().single { it.serverId == side.server.id && it.key != w.key }
            assertEquals(listOf("Delete", "Publish"), now.question.choices.map { it.label })
            assertNull("no line stays on the card", vm.prose.failed(now))
            assertEquals(TEXT_QUESTION_NEW, vm.notice)
            settle { vm.notice == null }
            assertNull("the line goes by itself", vm.notice)
        }
    }

    /** The list changes after the first look, and only the read of the send itself sees it. */
    @Test fun theScreenThatTheSendReadsDecides() = adviceRig {
        for (side in listOf(a, b)) for (case in 0..3) {
            val ask = "Which bed is number $case?"
            val then = when (case) {
                0 -> asks("Publish", "Review", question = ask)
                1 -> asks("Delete", "Publish", question = ask)
                2 -> "The hose is mended."
                else -> "The shed is painted. Should I hang the door now?"
            }
            val sent = when (case) { 0 -> listOf("2. Review"); 2, 3 -> listOf("Answer to your question \"$ask\": Review"); else -> emptyList() }
            side.worker.frame = screen(asks("Review", "Publish", question = ask))
            val w = waits(side, asks("Review", "Publish", question = ask))
            side.onRead = { side.worker.frame = screen(then) }
            tap(side, w, "Review")
            settle { if (sent.isEmpty()) vm.notice == TEXT_QUESTION_NEW else side.typed.isNotEmpty() }
            side.onRead = null
            assertEquals("${side.server.id}: $then", sent, side.typed)
            if (sent.isEmpty()) {
                assertEquals("${side.server.id}: nothing went", TEXT_QUESTION_NEW, vm.notice)
                assertTrue("${side.server.id}: its card stays", vm.prose.open().any { it.key == w.key })
            }
            if (sent.isEmpty()) assertTrue(vm.prose.open().any { it.serverId == side.server.id && it.key != w.key && it.question.question == ask && it.question.choices.none { c -> c.label == "Review" } })
            settle { vm.notice == null }
        }
    }

    /** A screen read after the look no longer has the question: no number goes, and the words do. */
    @Test fun aQuestionThatIsGoneRightBeforeTheWriteTakesNoNumber() = adviceRig {
        a.worker.frame = screen(asks("Review", "Publish"))
        val w = waits(a, asks("Review", "Publish"))
        a.onGet = { a.worker.frame = screen("The hose is mended."); runBlocking { vm.prose.read(a.server.id, w.pane, a.worker.frame) } }
        tap(a, w, "Review")
        settle { a.typed.isNotEmpty() }
        assertEquals(listOf("Answer to your question \"Which one next?\": Review"), a.typed)
    }

    /** Your answer from the chat went while this one was being refused: the card does not come back, or Answer all could send it twice. */
    @Test fun aRefusedAnswerDoesNotBringBackACardThatTheChatAnswered() = adviceRig {
        for (fromChat in listOf(false, true)) {
            val w = waits(a, asks("Review", "Publish"))
            var refuse: (String) -> Unit = {}
            vm.prose.deliver = { _, _, later -> refuse = later; null }
            assertTrue(tap(a, w, "Review"))
            assertTrue("it ended with its answer", vm.prose.open().none { it.key == w.key })
            if (fromChat) { vm.prose.unanswered(a.server.id, w.pane.id, w.question, null); waits(a, asks("Review", "Publish")); vm.prose.answered(a.server.id, w.pane.id, w.question, null, w.pick("Review").send) }
            refuse(ProseQuestions.CHANGED)
            assertEquals("answered from the chat: $fromChat", !fromChat, vm.prose.open().any { it.key == w.key })
        }
    }

    /** A screen that the app reads between its look and the write. */
    @Test fun aNewerScreenStopsTheWrite() = adviceRig {
        a.worker.frame = screen(asks("Review", "Publish"))
        val w = waits(a, asks("Review", "Publish"))
        a.onGet = { a.worker.frame = screen(asks("Delete", "Publish")); runBlocking { vm.prose.read(a.server.id, w.pane, a.worker.frame) } }
        tap(a, w, "Review")
        settle { vm.notice == TEXT_QUESTION_NEW }
        assertEquals(emptyList<String>(), a.typed)
        assertEquals(TEXT_QUESTION_NEW, vm.notice)
        assertTrue("its card stays, as nothing went", vm.prose.open().any { it.key == w.key })
        assertEquals(listOf("Delete", "Publish"), vm.prose.open().single { it.key != w.key }.question.choices.map { it.label })
        assertEquals("nothing is left in the message box", "", vm.composerDraft("p1"))
    }

    // ---- the review of the last look: what stands above the question, and the log that is read after the screen ----

    /** "Which action should I take?" over the same list means something else when the sentence before it changed. */
    @Test fun theSameQuestionAboutSomethingElseTakesNoAnswer() = adviceRig {
        fun ask(before: String) = "The beds are dug.\n\n$before Which action should I take?\n\n1. Proceed\n2. Wait"
        val w = waits(a, ask("I can preview the changes."))
        val changed = null to ProseQuestions.CHANGED
        for (all in listOf(false, true)) {
            fun out(now: String) = out(w, "Proceed", now, all)
            assertEquals("1. Proceed" to "", out(screen(ask("I can preview the changes."))))
            assertEquals("another action", changed, out(screen(ask("I can destroy the database."))))
            assertEquals("one more", changed, out(screen(ask("I can destroy the database. I can preview the changes."))))
            assertEquals("its top is off the screen", "1. Proceed" to "",
                out(screen("the changes. Which action should I take?\n\n1. Proceed\n2. Wait").replace("● ", "  ")))
        }
    }

    /** 2.3.24 (the user: "it said the question changed"): the same question again under a few harmless words takes its tap. */
    @Test fun theSameQuestionAgainUnderALeadInTakesItsTap() = adviceRig {
        val ask = "Would you like me to change those three wrong names to \"Unknown\"?"
        val w = waits(a, ask)
        assertEquals("Yes" to "", out(w, "Yes", screen("One question is still open. $ask")))
        assertEquals(null to ProseQuestions.CHANGED, out(w, "Yes", screen("I would delete the backups too. $ask")))
        val part = w.copy(question = w.question.copy(clipped = true))
        assertEquals("a card cut by the screen", "Yes" to "", out(part, "Yes", screen("One question is still open. $ask")))
        assertEquals(null to ProseQuestions.CHANGED, out(part, "Yes", screen("I would delete the backups too. $ask")))
        val short = waits(b, "Should I proceed?")
        assertEquals(null to ProseQuestions.CHANGED, out(short, "Yes", screen("Next is the garden shed. Should I proceed?")))
    }

    /** The log has marks, links and a heading that the screen draws otherwise. That is no change. */
    @Test fun theSameParagraphDrawnOtherwiseTakesItsAnswerWithOneTap() = adviceRig {
        val list = "\n\n1. Proceed\n2. Wait"
        for ((logged, drawn) in listOf(
            "I can [preview](https://x.example/a) the **changes** in `main`. Which action should I take?" to "I can preview the changes in main. Which action should I take?",
            "I can [preview](https://x.example/a) them. Which action should I take?" to "I can preview (https://x.example/a) them. Which action should I take?",
            "## Next\nWhich action should I take?" to "Next\nWhich action should I take?",
            "* Dig\n* Plant\n\nWhich action should I take?" to "- Dig\n- Plant\n\nWhich action should I take?",
        )) assertEquals(logged, "1. Proceed" to "", out(waits(a, logged + list), "Proceed", screen(drawn + list)))
    }

    /** The card itself was read from a screen that began in the middle of the paragraph: the whole one is no change. */
    @Test fun aCardWhoseTopWasOffTheScreenTakesTheWholeParagraph() = adviceRig {
        fun ask(before: String) = "$before Which action should I take?\n\n1. Proceed\n2. Wait"
        val q = checkNotNull(TextQuestion.onScreen(screen(ask("the changes in the long list of beds.")).replace("● ", "  "), "claude"))
        vm.prose.note(a.server.id, a.pane, q, null)
        val w = vm.prose.open().single()
        assertEquals("1. Proceed" to "", out(w, "Proceed", screen(ask("I can preview the changes in the long list of beds."))))
        assertEquals(null to ProseQuestions.CHANGED, out(w, "Proceed", screen(ask("I can destroy the long list of beds."))))
    }

    /** Words added in front of a long question are a change, not a screen that shows more of it. */
    @Test fun aLongQuestionWithMoreInFrontIsAnotherQuestion() = adviceRig {
        val question = "Which backup should I restore for the next scheduled rehearsal?"
        val w = waits(a, asks("Review", "Publish", question = question))
        for (all in listOf(false, true)) {
            assertEquals(null to ProseQuestions.CHANGED, out(w, "Review", screen(asks("Review", "Publish", question = "On production, $question")), all))
            assertEquals("its top is off the screen", "1. Review" to "",
                out(w, "Review", screen("should I restore for the next scheduled rehearsal?\n\n1. Review\n2. Publish").replace("● ", "  "), all))
        }
    }

    @Test fun aTapUnderAnotherParagraphSendsNothingAndTheCardHasTheNewWords() = adviceRig {
        for (side in listOf(a, b)) {
            side.worker.frame = screen("I can destroy the database. Which action should I take?\n\n1. Proceed\n2. Wait")
            val w = waits(side, "I can preview the changes. Which action should I take?\n\n1. Proceed\n2. Wait")
            assertEquals(false, tap(side, w, "Proceed"))
            assertEquals(emptyList<String>(), side.typed)
            val now = vm.prose.open().single { it.serverId == side.server.id }
            assertTrue(now.question.message, "destroy the database" in now.question.message)
        }
    }

    private fun log(vararg said: Pair<String, String>) = org.json.JSONObject().put("ok", true).put("reset", true).put("cur", org.json.JSONObject().put("off", 1))
        .put("items", org.json.JSONArray(said.mapIndexed { i, (kind, text) -> org.json.JSONObject().put("k", "k$i").put("t", kind).put("text", text) })).toString()

    private val push = "Want me to push the branch?\n\n1. Yes\n2. No"
    private val pushed = "Answer to your question \"Want me to push the branch?\": Yes"

    /** A tap on [label] of [message]: the look sees the question, and the send's own screen is [then], with [now] in the log. */
    private fun AdviceRig.overtaken(side: AdviceSide, message: String, label: String, then: String, now: String?): List<String> {
        side.worker.frame = screen(message)
        side.log = { if (side.worker.frame == then) now else log("user" to "dig the beds", "text" to message) }
        side.logReads = 0
        val w = waits(side, message)
        side.onRead = { side.worker.frame = then }
        tap(side, w, label)
        settle { side.typed.isNotEmpty() || vm.prose.open().any { it.serverId == side.server.id && vm.prose.failed(it) != null } }
        side.onRead = null
        return side.typed
    }

    /** The agent went on after the look: what its log said before that no longer counts. */
    @Test fun aRiskyAnswerIsLateWhenTheAgentWentOnAfterTheLook() = adviceRig {
        val done = screen("The work is complete.")
        for (side in listOf(a, b)) for (now in listOf(log("user" to "dig the beds", "text" to push, "text" to "The work is complete."), null)) {
            assertEquals("the log now: $now", emptyList<String>(), overtaken(side, push, "Yes", done, now))
            assertTrue(vm.prose.failed(vm.prose.open().single { it.serverId == side.server.id }).orEmpty().startsWith("Not sent: the agent has gone on"))
        }
    }

    @Test fun aHarmlessAnswerStillGoesInWordsThen() = adviceRig {
        val message = asks("Review", "Wait")
        for (side in listOf(a, b)) assertEquals(listOf("Answer to your question \"Which one next?\": Review"),
            overtaken(side, message, "Review", screen("The work is complete."), log("user" to "dig the beds", "text" to message, "text" to "The work is complete.")))
    }

    /** The question is open and only off the screen: one tap, whatever the answer is, for one more read of the log. */
    @Test fun anOpenQuestionThatLeftTheScreenTakesItsRiskyAnswerForOneMoreRead() = adviceRig {
        val message = push + "\n" + "  because the beds are not dug yet\n".repeat(60).trimEnd()
        val tail = screen("because the beds are not dug yet\n".repeat(30).trimEnd()).replace("● ", "  ")
        for (side in listOf(a, b)) {
            assertEquals(listOf(pushed), overtaken(side, message, "Yes", tail, log("user" to "dig the beds", "text" to message)))
            assertEquals("${side.server.id}: reads of the log", 2, side.logReads)
        }
    }

    @Test fun aQuestionThatStaysOnTheScreenCostsNoFurtherRead() = adviceRig {
        for (side in listOf(a, b)) {
            assertEquals(listOf("1. Yes"), overtaken(side, push, "Yes", screen(push), log("user" to "dig the beds", "text" to push)))
            assertEquals("${side.server.id}: reads of the log", 1, side.logReads)
        }
    }
}

/** What an answer to [w] sends over [screen], with [log] as the agent's log, whenever it is read. */
internal suspend fun ProseQuestions.outgoing(w: ProseWait, pane: Pane, screen: String, text: String, log: suspend () -> List<Item>?): Pair<String?, String> =
    AnswerCheck(w.question, w.pick, text, w.mustShow) { log() }.over(pane, screen)

/** Whether [screen] ends with the question of [w], with no dialog over it: then one's own words go as they are. */
internal fun ProseQuestions.stillAsks(w: ProseWait, screen: String): Boolean =
    answerNow(w.question, null, "yes", all = true, w.pane.copy(status = Status.IDLE), screen, null).first == "yes"
