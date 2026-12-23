package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * Suggestions never choose an answer. The files are real, and the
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
    private fun AskRig.rows() = form.asked(vm.waiting.open().sortedBy { it.item.id })
    private fun AskRig.pick(id: String = "Q-1") = form.pickOf(row(id))
    private fun AskRig.hint(id: String = "Q-1") = vm.waiting.hintOf(row(id))
    private fun AskRig.sendAll() { form.send(place, rows()); idle() }

    @Test fun onlyExplicitChoicesGoToReviewAndThenTheCodeStep() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5
        a.suggest("Q-1"); a.suggest("Q-2", "no", reason = "It is not needed."); read()
        assertEquals(listOf(true, false), rows().map { vm.waiting.hintOf(it)?.approve })
        assertEquals(listOf(null, null), rows().map(form::pickOf))
        assertEquals(0, form.page(place, rows()))
        sendAll()
        assertTrue(a.decided.isEmpty() && a.answers.isEmpty() && form.pending.isEmpty())
        form.choose(place, rows(), row("Q-1"), YES)
        assertEquals(1, form.page(place, rows()))
        form.choose(place, rows(), row("Q-2"), NO)
        assertEquals(2, form.page(place, rows()))
        sendAll()
        assertEquals(2, form.pending.size)
        form.code("123456"); idle()
        assertEquals(listOf("approved", "denied"), listOf("Q-1", "Q-2").map { a.items.getValue(it).getString("status") })
    }

    @Test fun aSuggestionSendsNothingAndNeverOpensTheCodeStep() = rig {
        a.ask("Q-1"); a.decideExit = 5; a.suggest("Q-1")
        repeat(4) { read(); idle() }
        assertNull(pick())
        assertEquals(listOf(0, 0, 0, 0), listOf(a.decided.size, a.answers.size, a.stdin.size, form.pending.size))
        form.code("123456"); idle()
        assertEquals("a code without Send goes nowhere", 0, a.stdin.size)
    }

    @Test fun coordinatorAdviceWinsOnlyWhenValidAndCurrent() = rig {
        a.ask("Q-1")
        a.suggest("Q-1", "no", by = "claude", reason = "It is not needed.")
        val directory = File(a.hints, "coordinator").apply { mkdirs() }
        val file = File(directory, "Q-1.json")
        File(a.hints, "Q-1.json").copyTo(file)
        a.suggest("Q-1") { put("coordinator", true) }
        read()
        val advice = requireNotNull(hint())
        assertTrue(advice.coordinator)
        assertEquals("claude", advice.by)
        assertEquals(false, advice.approve)
        assertNull(pick())
        sendAll()
        assertTrue(a.decided.isEmpty() && a.answers.isEmpty() && form.pending.isEmpty())

        val valid = file.readText()
        for (invalid in listOf("{", valid.replace(advice.digest, AskSide.digestOf("old")), valid.replace("Q-1", "Q-2"))) {
            file.writeText(invalid)
            read()
            val fallback = requireNotNull(hint())
            assertEquals(false, fallback.coordinator)
            assertTrue(fallback.approve)
            assertNull(pick())
        }
        File(a.hints, "Q-1.json").delete()
        read()
        assertNull(hint())
        file.writeText(valid)
        read()
        assertEquals(advice, hint())
        assertNull(pick())
    }

    @Test fun itCountsOnlyForTheRequestAsItIsNow() = rig {
        a.ask("Q-1"); a.suggest("Q-1", digest = AskSide.digestOf("another")); read()
        assertNull("another text", hint())
        a.suggest("Q-1"); read(); assertEquals(true, hint()?.approve)
        a.ask("Q-1", command = "touch other.txt"); read()
        assertNull("the request changed", hint())
        a.suggest("Q-1") { put("id", "Q-2") }; read()
        assertNull("the file is about another request", hint())
    }

    @Test fun aRequestThatChangesBeforeSendStopsAnExplicitAnswer() = rig {
        a.ask("Q-1"); a.suggest("Q-1"); read()
        form.pick(row("Q-1"), YES)
        a.ask("Q-1", command = "touch other.txt")
        sendAll()
        assertEquals(0, a.decided.size)
    }

    @Test fun yourOwnChoiceIsNeverOverwritten() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        form.pick(row("Q-1"), NO); form.pick(row("Q-2"), LATER)
        a.suggest("Q-1"); a.suggest("Q-2"); read()
        assertEquals(listOf(NO, LATER), rows().map(form::pickOf))
        a.suggest("Q-1", "no"); form.pick(row("Q-1"), YES); read()
        assertEquals(YES, pick())
    }

    @Test fun aSuggestionThatIsTakenBackDisappears() = rig {
        a.ask("Q-1"); a.suggest("Q-1"); read(); assertEquals(true, hint()?.approve)
        a.hintsFail = true; read(); assertEquals("a read that failed says nothing", true, hint()?.approve)
        a.hintsFail = false; File(a.hints, "Q-1.json").delete(); read(); assertNull(hint())
    }

    @Test fun neitherAnswerIsMarkedForPlainOrUnusualCommands() = rig {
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
        assertTrue(a.items.keys.all { pick(it) == null })
        for (id in odd.keys) a.suggest(id, "no")
        read()
        assertTrue(odd.keys.all { hint(it)?.approve == false && pick(it) == null })
    }

    @Test fun aCommandThatTurnsOutToHaveAHiddenPartLosesItsMark() = rig {
        a.ask("Q-1"); a.decideExit = 6; a.suggest("Q-1"); read()
        form.pick(row("Q-1"), YES); sendAll()
        assertNull(pick())
    }

    @Test fun aFileThatIsNotAsDescribedIsIgnored() = rig {
        a.ask("Q-1")
        val file = File(a.hints, "Q-1.json")
        fun ignored(what: String) { read(); assertNull(what, hint()); assertNull(what, pick()) }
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
        assertTrue(rows().all { vm.waiting.hintOf(it) == null && form.pickOf(it) == null })
        assertEquals("the app changes nothing there", before, a.hints.walk().map { it.name to it.lastModified() }.toList())
    }

    @Test fun nothingIsReadWithoutARequestOrWhileLocked() = rig {
        read(); assertEquals(0, a.hintReads)
        a.ask("Q-1"); a.suggest("Q-1"); state("locked", true)
        read(); assertEquals(0, a.hintReads)
        state("locked", false); read()
        assertEquals(1 to true, a.hintReads to hint()?.approve)
        assertNull(pick())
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
        assertEquals(true, vm.waiting.hintOf(row("Q-1", a))?.approve)
        assertNull(vm.waiting.hintOf(row("Q-1", b)))
    }

    @Test fun suggestionsNeverSkipQuestionsBeforeReview() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); a.suggest("Q-1"); a.suggest("Q-3"); read()
        assertEquals(0, form.page(place, rows()))
        form.choose(place, rows(), row("Q-1"), YES)
        assertEquals(1, form.page(place, rows()))
        form.choose(place, rows(), row("Q-2"), NO)
        assertEquals(2, form.page(place, rows()))
        form.choose(place, rows(), row("Q-3"), YES)
        assertEquals("on to the review", 3, form.page(place, rows()))
        assertEquals(listOf(YES, NO, YES), rows().map(form::pickOf))
    }

    @Test fun theNoticeAndTheReadmeSayHow() {
        val notice = com.billmongan.herdrdroid.herdr.ApprovalNotice
        val path = "~/.local/share/user-suggestions/"
        assertTrue(path in notice.DEFAULT)
        assertEquals("it fits", notice.DEFAULT, notice.clean(notice.DEFAULT))
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "README.md").exists() }
        for (name in listOf("README.md", "docs/question-cards.md")) File(repo, name).readText().let { text ->
            assertTrue(name, path in text)
            for (field in listOf("v", "id", "digest", "answer", "reason", "by")) assertTrue("$name $field", "\"$field\"" in text)
        }
    }
}
