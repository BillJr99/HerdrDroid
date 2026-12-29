package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.AdviceMode
import com.billmongan.herdrdroid.questions.AskPick.LATER
import com.billmongan.herdrdroid.questions.AskPick.NO
import com.billmongan.herdrdroid.questions.AskPick.YES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * 2.2.33: an agent's suggestion marks a choice on the approval form and does nothing else. The files are real, and the
 * app's own command reads them in a real shell; only the approval tool is made up.
 */
@RunWith(AndroidJUnit4::class)
class SuggestedAnswers2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val place = "list"

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rig.close(); rig.a.home.deleteRecursively(); rig.b.home.deleteRecursively() }
    }
    private val AskRig.form get() = vm.waiting.batch
    private fun AskRig.rows() = vm.waiting.open().sortedBy { it.item.id }
    private fun AskRig.pick(id: String = "Q-1") = form.pickOf(row(id))
    private fun AskRig.hint() = vm.waiting.hintOf(row("Q-1"))
    /** A tap on the marked answer of every card. */
    private fun AskRig.tapMarked() { rows().forEach { r -> form.pickOf(r)?.let { form.choose(place, r, it) } }; idle() }

    @Test fun aTapOnEachMarkedAnswerAndThenOneCodeAnswersEverySuggestedRequest() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5
        a.suggest("Q-1"); a.suggest("Q-2", "no", reason = "It is not needed."); read()
        assertEquals(listOf(YES, NO), rows().map(form::pickOf))
        assertEquals("a mark sends nothing", 0, a.decided.size)
        tapMarked()
        assertEquals(2, form.pending.size)
        form.code("123456"); idle()
        assertEquals(listOf("approved", "denied"), listOf("Q-1", "Q-2").map { a.items.getValue(it).getString("status") })
    }

    @Test fun aSuggestionSendsNothingAndNeverOpensTheCodeStep() = rig {
        a.ask("Q-1"); a.decideExit = 5; a.suggest("Q-1")
        repeat(4) { read(); idle() }
        assertEquals(YES, pick())
        assertEquals(listOf(0, 0, 0, 0), listOf(a.decided.size, a.answers.size, a.stdin.size, form.pending.size))
        form.code("123456"); idle()
        assertEquals("a code without an answer goes nowhere", 0, a.stdin.size)
    }

    @Test fun coordinatorAdviceWinsOnlyWhenValidAndCurrent() = checkAdvice(AdviceMode.IDLE)

    @Test fun alwaysKeepsTheFirstValidAdviceOnlyForTheSameRequest() = checkAdvice(AdviceMode.ALWAYS)

    private fun checkAdvice(mode: AdviceMode) = rig {
        vm.changeCoordinatorAdvice(a.server.id, mode)
        coordinator()
        adviceChecked()
        a.ask("Q-1")
        a.suggest("Q-1", "no", by = "lead", reason = "It is not needed.")
        val directory = File(a.hints, "coordinator").apply { mkdirs() }
        val file = File(directory, "Q-1.json")
        File(a.hints, "Q-1.json").copyTo(file)
        a.suggest("Q-1") { put("coordinator", true) }
        read()
        val advice = requireNotNull(hint())
        assertTrue(advice.coordinator)
        assertEquals("lead", advice.by)
        assertEquals(false, advice.approve)
        assertEquals(NO, pick())
        assertTrue(a.decided.isEmpty() && a.answers.isEmpty() && form.pending.isEmpty())

        val valid = file.readText()
        for (invalid in listOf("{", valid.replace(advice.digest, AskSide.digestOf("old")), valid.replace("Q-1", "Q-2"))) {
            file.writeText(invalid)
            read()
            if (mode == AdviceMode.ALWAYS) {
                assertEquals(advice, hint())
                assertEquals(NO, pick())
            } else {
                val fallback = requireNotNull(hint())
                assertEquals(false, fallback.coordinator)
                assertTrue(fallback.approve)
                assertEquals(YES, pick())
            }
        }
        File(a.hints, "Q-1.json").delete()
        read()
        // The agent's own suggestion is gone, so nothing stands behind the coordinator's any more.
        val alone = advice.copy(local = null)
        if (mode == AdviceMode.ALWAYS) assertEquals(alone, hint()) else assertNull(hint())
        file.writeText(valid)
        // Cross a timestamp boundary even when both writes finish in the same second.
        val restoredAt = advice.writtenMs + 2_000L
        assertTrue(file.setLastModified(restoredAt))
        read()
        val expected = if (mode == AdviceMode.ALWAYS) alone else alone.copy(writtenMs = restoredAt)
        assertEquals(expected, hint())
        assertEquals(NO, pick())
        a.ask("Q-1", command = "echo changed")
        read()
        assertNull(hint())
        assertNull(pick())
        assertTrue(a.decided.isEmpty() && a.answers.isEmpty() && form.pending.isEmpty())
    }

    @Test fun itCountsOnlyForTheRequestAsItIsNow() = rig {
        a.ask("Q-1"); a.suggest("Q-1", digest = AskSide.digestOf("another")); read()
        assertNull("another text", pick())
        a.suggest("Q-1"); read(); assertEquals(YES, pick())
        a.ask("Q-1", command = "touch other.txt"); read()
        assertNull("the request changed", pick())
        a.suggest("Q-1") { put("id", "Q-2") }; read()
        assertNull("the file is about another request", pick())
    }

    @Test fun aRequestThatChangesAfterSendStopsTheSuggestedAnswerToo() = rig {
        a.ask("Q-1"); a.suggest("Q-1"); read()
        a.ask("Q-1", command = "touch other.txt")
        tapMarked()
        assertEquals(0, a.decided.size)
    }

    @Test fun yourOwnChoiceIsNeverOverwritten() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        form.choose(place, row("Q-1"), NO); form.choose(place, row("Q-2"), LATER); idle()
        a.suggest("Q-1"); a.suggest("Q-2"); read()
        assertEquals(NO to true, pick() to form.putOff(row("Q-2")))
        assertEquals("the answer that waits for the code", listOf(false), form.pending.map { it.approve })
        a.suggest("Q-1", "no"); form.choose(place, row("Q-1"), YES); idle(); read()
        assertEquals(YES, pick())
    }

    @Test fun aSuggestionThatIsTakenBackMarksNothing() = rig {
        a.ask("Q-1"); a.suggest("Q-1"); read(); assertEquals(YES, pick())
        a.hintsFail = true; read(); assertEquals("a read that failed says nothing", YES, pick())
        a.hintsFail = false; File(a.hints, "Q-1.json").delete(); read(); assertNull(pick())
    }

    /** Deny is safe to mark anywhere; Approve only where the whole plain command is on the page. */
    @Test fun approveIsNotMarkedWhereTheCommandNeedsReading() = rig {
        val odd = mapOf(
            "Q-cut" to { id: String -> a.ask(id, command = "echo start", cut = true) },
            "Q-long" to { id: String -> a.ask(id, command = (1..40).joinToString("\n") { "echo line $it" }) },
            "Q-wide" to { id: String -> a.ask(id, command = "echo " + "word ".repeat(90)) },
            "Q-hidden" to { id: String -> a.ask(id); a.items.getValue(id).put("masked", true); Unit },
            "Q-mask" to { id: String -> a.ask(id, command = "login --key [masked]") },
            "Q-turned" to { id: String -> a.ask(id, command = "touch a\u202Etxt.b") },
            "Q-alike" to { id: String -> a.ask(id, command = "touch \u0430bc.txt") },
            "Q-blank" to { id: String -> a.ask(id, command = "") },
            "Q-final" to { id: String -> a.ask(id, undo = "no") },
            "Q-risky" to { id: String -> a.ask(id, command = "rm -r build", undo = "unknown") },
        )
        for ((id, ask) in odd) { ask(id); a.suggest(id) }
        a.ask("Q-plain"); a.suggest("Q-plain"); read()
        assertEquals(odd.keys.associateWith { null } + ("Q-plain" to YES), a.items.keys.associateWith { pick(it) })
        for (id in odd.keys) a.suggest(id, "no")
        read()
        assertEquals(setOf(NO), odd.keys.map { pick(it) }.toSet())
    }

    @Test fun aCommandThatTurnsOutToHaveAHiddenPartLosesItsMark() = rig {
        a.ask("Q-1"); a.decideExit = 6; a.suggest("Q-1"); read(); tapMarked()
        assertNull(pick())
    }

    @Test fun aFileThatIsNotAsDescribedIsIgnored() = rig {
        a.ask("Q-1")
        val file = File(a.hints, "Q-1.json")
        fun ignored(what: String) { read(); assertNull(what, pick()) }
        for (answer in listOf<Any>("maybe", "YES", true, 1)) { a.suggest("Q-1", answer); ignored("$answer") }
        for (name in listOf("v", "id", "digest", "answer", "reason", "by")) { a.suggest("Q-1") { remove(name) }; ignored("without $name") }
        a.suggest("Q-1", reason = " \n "); ignored("no reason")
        a.suggest("Q-1", by = 7); ignored("a number for a name")
        a.suggest("Q-1") { put("v", 2) }; ignored("another version")
        for (text in listOf("", "yes", "[]", "{", "[".repeat(4_000), "\u0000\u0001")) { file.writeText(text); ignored(text.take(5)) }
        a.suggest("Q-1") { put("more", "x".repeat(5_000)) }; ignored("a big file")
        file.writeBytes(ByteArray(3_000_000) { 'x'.code.toByte() }); ignored("a very big file")
    }

    @Test fun onlyPlainFilesOfOpenRequestsAreRead() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); read()
        a.suggest("Q-1")
        val elsewhere = File(a.home, "elsewhere.json")
        Files.move(File(a.hints, "Q-1.json").toPath(), elsewhere.toPath())
        Files.createSymbolicLink(File(a.hints, "Q-1.json").toPath(), elsewhere.toPath())
        File(a.hints, "Q-2.json").mkdirs()
        ProcessBuilder("mkfifo", File(a.hints, "Q-3.json").path).start().waitFor()
        val before = a.hints.walk().map { it.name to it.lastModified() }.toList()
        read()
        assertEquals(listOf(null, null, null), rows().map(form::pickOf))
        assertEquals("the app changes nothing there", before, a.hints.walk().map { it.name to it.lastModified() }.toList())
    }

    @Test fun nothingIsReadWithoutARequestOrWhileLocked() = rig {
        read(); assertEquals(0, a.hintReads)
        a.ask("Q-1"); a.suggest("Q-1"); state("locked", true)
        read(); assertEquals(0, a.hintReads)
        state("locked", false); read()
        assertEquals(1 to YES, a.hintReads to pick())
    }

    /** A decision made while the files were read: the list from before it must not bring the request back. */
    @Test fun aDecisionDuringTheReadIsNotUndoneByIt() = rig {
        a.ask("Q-1"); read()
        a.beforeHints = { a.beforeHints = {}; decide(row("Q-1")) }
        read()
        assertEquals(listOf("Q-1"), a.decided.map { it[0] })
        assertTrue(vm.waiting.open().isEmpty())
    }

    @Test fun eachServerHasItsOwnSuggestions() = rig {
        a.ask("Q-1", digest = "ab".repeat(32)); b.ask("Q-1", digest = "ab".repeat(32)); a.suggest("Q-1"); read()
        assertEquals(YES to null, form.pickOf(row("Q-1", a)) to form.pickOf(row("Q-1", b)))
    }

    @Test fun anAnswerToOneRequestSendsNoSuggestionOfAnother() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); a.suggest("Q-1"); a.suggest("Q-3"); read()
        assertEquals(listOf(YES, null, YES), rows().map(form::pickOf))
        form.choose(place, row("Q-2"), NO); idle()
        assertEquals(listOf("Q-2"), a.decided.map { it[0] })
        assertEquals("still only marked", listOf(YES, YES), rows().map(form::pickOf))
    }

    @Test fun theNoticeAndTheReadmeSayHow() {
        val notice = com.billmongan.herdrdroid.herdr.ApprovalNotice
        val path = "~/.local/share/user-suggestions/"
        assertTrue(path in notice.DEFAULT)
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "README.md").exists() }
        for (name in listOf("README.md", "docs/question-cards.md")) File(repo, name).readText().let { text ->
            assertTrue(name, path in text)
            for (field in listOf("v", "id", "digest", "answer", "reason", "by")) assertTrue("$name $field", "\"$field\"" in text)
        }
    }
}
