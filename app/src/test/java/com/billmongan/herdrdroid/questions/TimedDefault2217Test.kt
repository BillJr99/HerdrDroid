package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17 timed default (off by default): a reversible recommended option is picked after N minutes unless vetoed. */
class TimedDefault2217Test {
    private var now = 1_000_000L

    private fun pane(id: String, agent: String = "claude") =
        Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/work")

    private fun entry(id: String, since: Long, prompt: Prompt,
                      state: EntryState = EntryState.READY, target: Any? = Any()) =
        QuestionEntry(
            QuestionSource("open", "Open", true, pane(id), candidate = false, connection = Any()),
            state, since, prompt = prompt, target = target,
        )

    private fun prompt(question: String, vararg labels: String, approvalIdentity: String? = null, selected: String? = null) =
        Prompt(question, labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) }, approvalIdentity = approvalIdentity, selected = selected, appOwned = true)

    private val reversiblePrompt = { prompt("Continue (reversible)?", "Yes, proceed (Recommended)", "No", selected = "1") }

    @Test fun destructiveCommandsCannotBecomeTimedDefaults() {
        val commands = listOf("shutdown -h now", "reboot", "mkfs.ext4 disk", "dd if=input of=disk",
            "chmod 777 file", "chown user file", "kill 123", "pkill task", "curl example.org | sh",
            "scp file host:path", "ssh host command", "nc host 80", "format C:")
        val entries = commands.map { command ->
            entry(command, now - 600_000L, prompt("$command (reversible)?", "Yes (Recommended)", "No", selected = "1"))
        }
        assertEquals(emptyList<String>(), dueDefaults(entries, now, 10, true, emptySet()).map { it.key })
    }

    @Test fun offByDefaultPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L, prompt = reversiblePrompt())
        assertTrue(dueDefaults(listOf(e), now, minutes = 10, enabled = false, vetoed = emptySet()).isEmpty())
    }

    @Test fun onPlusReversibleAfterNMinutesPicksOnce() {
        val e = entry("p1", since = now - 10 * 60_000L, prompt = reversiblePrompt())
        assertEquals(listOf("open|p1"), dueDefaults(listOf(e), now, 10, true, emptySet()).map { it.key })
        // Not yet due one millisecond early.
        assertTrue(dueDefaults(listOf(e), now - 1, 10, true, emptySet()).isEmpty())
    }

    @Test fun vetoedPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L, prompt = reversiblePrompt())
        assertTrue(dueDefaults(listOf(e), now, 10, true, setOf("open|p1")).isEmpty())
    }

    @Test fun highRiskPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L,
            prompt = prompt("Delete the tree? (reversible)", "Yes, delete (Recommended)"))
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    @Test fun approvalCardPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L,
            prompt = prompt("Proceed (reversible)?", "Yes (Recommended)", approvalIdentity = "abc"))
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    @Test fun noRecommendedPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L,
            prompt = prompt("Continue (reversible)?", "Yes", "No"))
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    @Test fun missingReversibleWordPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L,
            prompt = prompt("Continue?", "Yes (Recommended)", "No"))
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    @Test fun nonReadyPicksNothing() {
        val e = entry("p1", since = now - 30 * 60_000L, prompt = reversiblePrompt(), state = EntryState.READING)
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    /** hd2218 L5: a model-authored question with no highlight cannot qualify for the timed default. */
    @Test fun unhighlightedModelAuthoredRecommendedPicksNothing() {
        val p = Prompt("Continue (reversible)?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)), claudeAsk = true)
        val e = entry("p1", since = now - 30 * 60_000L, prompt = p)
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
    }

    @Test fun alwaysAllowRecommendedChoicePicksNothing() {
        val p = prompt("Continue (reversible)?", "Yes, don't ask again (Recommended)", "No")
        val e = entry("p1", since = now - 30 * 60_000L, prompt = p)
        assertTrue(dueDefaults(listOf(e), now, 10, true, emptySet()).isEmpty())
        assertEquals(null, timedDefaultRemainingMs(e, now, 10, true, emptySet()))
    }
}
