package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the user, 2026-11-28): the Hermes Telegram pane's chat view. The pane has no agent herdr knows,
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
            val answer = res(name).lineSequence().dropWhile { !it.startsWith("hermes> The deployment finished.") }
                .takeWhile { it.isNotBlank() }.map { it.removePrefix("hermes> ").trim() }.toList()
            assertTrue(name + texts, texts.containsAll(answer))
            assertTrue(name + texts, "A second paragraph after a blank line." in texts)
            assertTrue(name + texts, texts.any { it.startsWith("Streaming a reply in three ch") })
            if (name == "stream-60.txt") assertTrue(name + texts, "unks." in texts)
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
            assertTrue(name + texts, texts.any { it.startsWith("choices: once, session, always, deny   (/approve 1 CHOICE,") })
            if (name == "stream-60.txt") assertTrue(name + texts, "/deny 1)" in texts)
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

    @Test fun theRealNarrowUnwrappedCaptureHasWholeRepliesAndKeepsIntentionalNewlines() {
        val segs = chat("stream-60-unwrapped.txt")
        val long = paras(segs).single { "averyveryverylongwordthatkeepsgoing" in it.text }
        assertTrue(long.text, "more than once, including in the middle of averyveryverylongwordthatkeepsgoing, and it carries" in long.text)
        assertTrue(paras(segs).any { it.text == "A second paragraph after a blank line." })
        assertEquals(listOf("a multi-line\nmessage from the phone\nwith three lines"), you(segs))
    }

    @Test fun aClippedAttachedPaneKeepsTheUnboundInputOutsideChat() {
        val tail = res("pending-134.txt").lines().takeLast(12).joinToString("\n")
        val captured = Reflow.parse(tail)
        assertTrue(paras(captured).any { it.text == "Which branch?" })
        assertTrue(paras(captured).none { it.text == "Lab phone chat about>" })
        assertEquals(Seg.Footer(listOf("Lab phone chat about>", "Scroll up to see which session.")), captured.last())

        val clipped = Reflow.parse("hermes> reply\nExample conversation> draft", hermesTelegramPane = true)
        assertEquals(listOf("reply"), paras(clipped).map { it.text })
        assertTrue(you(clipped).isEmpty())
        assertEquals(Seg.Footer(listOf("Example conversation> draft", "Scroll up to see which session.")), clipped.last())
    }

    @Test fun aClippedPromptPrefixDoesNotHideAMessageOnTheSameRow() {
        val tail = "Example conversation> hermes> reply\nExample conversation>"
        val segs = Reflow.parse(tail, hermesTelegramPane = true)
        assertEquals(listOf("reply"), paras(segs).map { it.text })
        assertTrue(you(segs).isEmpty())
        assertEquals(Seg.Footer(listOf("Example conversation>", "Scroll up to see which session.")), segs.last())
    }

    @Test fun equalWidthHardLinesAndExactWidthRowsStaySeparate() {
        val a = "a".repeat(24)
        val b = "b".repeat(30)
        val wide = "w".repeat(60)
        val text = "hermes> $a\n$b\n$wide\nconnected\n>"
        val segs = Reflow.parse(text, hermesTelegramPane = true)
        assertEquals(listOf(a, b, wide, "connected"), paras(segs).map { it.text })
        assertTrue(paras(segs).last().detail)
        assertEquals(Seg.Footer(listOf(">")), segs.last())

        val equal = Reflow.parse("hermes> ${"a".repeat(22)}\n$b\n>", hermesTelegramPane = true)
        // No detached evidence: a final bare ">" is the reply's own last line, never the prompt.
        assertEquals(listOf("a".repeat(22), b, ">"), paras(equal).map { it.text })
        assertTrue(equal.none { it is Seg.Footer })
    }

    @Test fun aComparisonAtTheEndOfAClippedReplyIsStillProse() {
        val segs = Reflow.parse("hermes> Check the comparison.\nvalue > threshold", hermesTelegramPane = true)
        assertEquals(listOf("Check the comparison.", "value > threshold"), paras(segs).map { it.text })
        assertTrue(segs.none { it is Seg.Footer })
    }

    @Test fun aDetachedPaneDoesNotReuseAnOlderPromptTitle() {
        val text = "--- attached: [telegram] An older session ---\n--- detached ---\nhermes> reply\nAn older session> visible text\n>"
        val segs = Reflow.parse(text, hermesTelegramPane = true)
        assertTrue(paras(segs).any { it.text == "An older session> visible text" })
        assertTrue(you(segs).isEmpty())
        assertEquals(Seg.Footer(listOf(">")), segs.last())
    }

    @Test fun aBlockquoteInAClippedMessageIsNotTheDetachedPrompt() {
        for (name in listOf("hermes> ", "user> ")) {
            val segs = Reflow.parse("${name}first line\n> quoted line\n>\nmore text\n> last quote", hermesTelegramPane = true)
            assertTrue(segs.toString(), segs.none { it is Seg.Footer })
            if (name == "user> ") assertEquals(listOf("first line\n> quoted line\n>\nmore text\n> last quote"), you(segs))
            else assertTrue(segs.toString(), paras(segs).map { it.text }.containsAll(listOf("first line", "> quoted line", "more text", "> last quote")))
        }
    }

    @Test fun aFinalBareQuoteStaysInsideAClippedMessageInBothDirections() {
        for (name in listOf("hermes> ", "user> ")) {
            val segs = Reflow.parse("${name}first line\n>", hermesTelegramPane = true)
            assertTrue(name + segs, segs.none { it is Seg.Footer })
            if (name == "user> ") assertEquals(listOf("first line\n>"), you(segs))
            else assertTrue(name + segs, paras(segs).map { it.text }.containsAll(listOf("first line", ">")))
        }
        // Detached-state evidence still makes a bare quote the prompt, with or without an earlier message.
        for (text in listOf("--- detached ---\n>", "hermes> reply\n--- detached ---\n>", "Hermes Telegram. /help for commands.\n>")) {
            val segs = Reflow.parse(text, hermesTelegramPane = true)
            assertEquals(text, Seg.Footer(listOf(">")), segs.last())
            assertTrue(text, you(segs).isEmpty())
        }
    }

    @Test fun aDetachedPlainTextRowIsNotAReplyButASlashCommandIsQuiet() {
        val segs = Reflow.parse("--- detached ---\n> hello\n> /list", hermesTelegramPane = true)
        assertTrue(you(segs).isEmpty())
        assertTrue(paras(segs).any { it.text == "> hello" })
    }

    @Test fun aClippedReplyWithAngleBracketsButNoPromptSpaceIsProse() {
        for (line in listOf("<div>hi</div>", "x>0", "foo -> bar", "foo -> (note)")) {
            val segs = Reflow.parse("hermes> start\n$line", hermesTelegramPane = true)
            assertTrue(line + segs, segs.none { it is Seg.Footer })
            assertTrue(line + segs, paras(segs).any { it.text == line })
        }
    }

    @Test fun reconnectIsAQuietPaneCommand() {
        val segs = Reflow.parse("hermes> hi\n/reconnect\nconnected", hermesTelegramPane = true)
        assertTrue(segs.toString(), paras(segs).any { it.text == "> /reconnect" && it.detail })
    }

    @Test fun noCapturedHermesScreenRaisesAQuestion() {
        // 2.2.15 (the user: "Make sure hermes pane questions and approvals render right both regular and telegram"): a
        // prompt block that is the newest thing on the pane, with only its empty input line under it, is a card
        // (HermesTelegramPrompt2215Test); pending-134 ends that way. The others go on after their blocks.
        for (name in listOf("list-134.txt", "stream-134.txt", "stream-60.txt", "stream-60-unwrapped.txt")) {
            assertNull(name, detectPrompt(res(name), blocked = false, agent = ""))
            assertNull(name, detectPrompt(res(name), blocked = false, agent = "hermes"))
        }
        assertTrue(detectPrompt(res("pending-134.txt"), blocked = false, agent = "")!!.hermesTelegram)
        assertNull(detectPrompt(res("pending-134.txt"), blocked = false, agent = "hermes"))
        val dir = java.io.File(checkNotNull(javaClass.getResource("/screens/hermes/captured-2.2.12-render/idle-134.txt")).toURI()).parentFile
        for (f in dir.listFiles { x -> x.name.endsWith(".txt") }!!.sortedBy { it.name }) {
            assertNull(f.name, detectPrompt(f.readText().replace("\r", ""), blocked = false, agent = "hermes"))
        }
    }

    @Test fun modernHermesApprovalAndConfirmComposersStayInTheFooter() {
        for (name in listOf("approval-modern.txt", "slash-confirm-modern.txt")) {
            val text = checkNotNull(javaClass.getResource("/screens/hermes/derived-2.2.7/$name")).readText().replace("\r", "").trimEnd('\n')
            val segs = Reflow.parse(text, agent = "hermes")
            val footer = segs.filterIsInstance<Seg.Footer>().flatMap { it.lines }
            assertTrue(name + footer, footer.any { it.startsWith("☤ gpt-6.2-sol") })
            assertTrue(name, paras(segs).none { it.text.startsWith("☤ gpt-6.2-sol") || it.text.startsWith("──") })
        }
    }

    @Test fun anotherPaneWithNoAgentIsReadAsBefore() {
        val shell = "user> not the Telegram pane\n$ ls\nfile.txt"
        val segs = Reflow.parse(shell, agent = null)
        assertEquals(0, segs.filterIsInstance<Seg.You>().size)
        assertTrue(segs.toString(), paras(segs).any { it.text.startsWith("user> not the Telegram pane") })
    }
}
