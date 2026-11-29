package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (Bill, 2026-11-28): the Hermes Telegram pane's chat view. The pane has no agent herdr knows,
 * so the app reads it with agent "". Screens: screens/hermes-telegram/captured-2.2.12-render, the
 * pane's own program (hermes_telegram.py, its TUI loop) in a herdr pane, with its test gateway
 * standing in for Hermes (invented session titles, messages and commands; no chat ids).
 */
class HermesTelegramScreen2212Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/screens/hermes-telegram/captured-2.2.12-render/$name")).readText()
        .replace("\r", "").trimEnd('\n')
    private fun chat(name: String) = Reflow.parse(res(name), agent = "")
    private fun paras(segs: List<Seg>) = segs.filterIsInstance<Seg.Para>()
    private fun you(segs: List<Seg>) = segs.filterIsInstance<Seg.You>().map { it.text }

    @Test fun messagesFromThePhoneAreBubblesAndHermesRepliesAreWholeLines() {
        for (name in listOf("stream-134.txt", "stream-60.txt")) {
            val segs = chat(name)
            val mine = you(segs)
            assertTrue(name + mine, "deploy it" in mine)
            assertTrue(name + mine, "a multi-line\nmessage from the phone\nwith three lines" in mine)
            // A reply typed in the pane is yours too; the pane's own commands are quiet lines.
            assertTrue(name + mine, "a reply typed in the pane" in mine)
            assertTrue(name, mine.none { it.startsWith("/") || it.startsWith("hermes>") || it.startsWith("user>") })
            val texts = paras(segs).map { it.text }
            assertTrue(name + texts, texts.any {
                it.startsWith("hermes> The deployment finished.") || it.startsWith("The deployment finished.")
            })
            val long = texts.single { "averyveryverylongwordthatkeepsgoing" in it }
            assertTrue(name + long, "more than once, including in the middle of averyveryverylongwordthatkeepsgoing, and it carries" in long)
            assertTrue(name + texts, "A second paragraph after a blank line." in texts)
            assertTrue(name + texts, "Streaming a reply in three chunks." in texts)
            assertTrue(name + texts, "Done after the tool." in texts)
            assertTrue(name, paras(segs).single { it.text == "--- detached ---" }.detail)
        }
    }

    @Test fun approvalsKeepTheirCommandAsTypedAndEveryChoice() {
        for (name in listOf("stream-134.txt", "stream-60.txt")) {
            val segs = chat(name)
            val codes = segs.filterIsInstance<Seg.Code>().map { it.lines }
            assertTrue(name + codes, listOf("git push origin main --token=***", "echo second line") in codes)
            assertTrue(name + codes, listOf("rm -rf build/ && make") in codes)
            val texts = paras(segs).map { it.text }
            assertTrue(name + texts, "Approval #1" in texts && "Approval #3" in texts && "Question #2" in texts)
            assertTrue(name + texts, "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)" in texts)
            assertTrue(name + texts, "reason: pushes to a remote" in texts)
            val choices = paras(segs).filter { it.mark?.startsWith("#") == true }.map { it.mark + " " + it.text }
            assertTrue(name + choices, choices.containsAll(listOf("#1 main", "#2 dev")))
            assertTrue(name + texts, "Which branch?" in texts)
        }
    }

    @Test fun theSessionListAndStatusLinesAreQuietAndThePromptIsTheFooter() {
        val segs = chat("list-134.txt")
        val rows = paras(segs).filter { it.mark == "1." || it.mark == "2." }
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.detail && it.text.startsWith("[telegram] ") })
        assertTrue(you(segs).isEmpty())
        assertEquals(Seg.Footer(listOf(">")), segs.last())
        // While attached the prompt is the session title cut to 20 characters.
        assertEquals(Seg.Footer(listOf("Lab phone chat about>")), chat("pending-134.txt").last())
    }

    @Test fun anotherPaneWithNoAgentIsReadAsBefore() {
        val shell = "user> not the Telegram pane\n$ ls\nfile.txt"
        val segs = Reflow.parse(shell, agent = null)
        assertEquals(0, segs.filterIsInstance<Seg.You>().size)
        assertTrue(segs.toString(), paras(segs).any { it.text.startsWith("user> not the Telegram pane") })
    }
}
