package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuseBadge239Test {
    private fun screen(path: String) = checkNotNull(javaClass.getResource("/$path")).readText()
    private val blocked = Pane("p1", "tab", "w1", "muse", Status.NEEDS_YOU, "", "/work", scrollOffset = 0)
    private fun marked(text: String, pane: Pane = blocked) =
        markScreenNeedsYou(listOf(pane), mapOf(pane.id to text)).single()

    @Test fun automaticCommandReviewIsWorkUntilAnActualMenuAppears() {
        val progress = "◆ Reviewing approval request (59s · esc to interrupt)\n  shell command: git status"
        val footer = "\n── ctrl+o to expand ────────────\n❯\n───────────────────────────────\n  muse-spark-1.3 · medium · /work · Launch overrides"
        val width = footer.lines()[3].length
        val wrapped = progress.substringBefore("git status").padEnd(progress.indexOf('\n') + 1 + width, 'x') + "\ncontinued"
        for (text in listOf(progress, progress + footer, wrapped + footer, "◈ Reviewing approval request (2s)" + footer)) {
            assertEquals(Status.WORKING, marked(text).goneOn)
            assertEquals(Status.NEEDS_YOU, marked(text).sendStatus)
            assertNull(detectPrompt(text, blocked = true, agent = "muse"))
            assertNull(unreadWaitingCard("Muse", "muse", text))
        }
        val narrow = wrapped.substringBeforeLast('\n') + "\n\n" + "Choose one".padEnd(width, '?') +
            "\n\n" + "  ⟩ 1. First".padEnd(width, 'x') + "\n" + "    2. Second".padEnd(width, 'x') +
            "\n\nEnter to select · ↑/↓ to move ·\nEsc to interrupt" + footer
        assertNull(marked(narrow).goneOn)
        assertEquals(true, detectPrompt(narrow, blocked = true, agent = "muse")?.museAsk)
        val ask = progress + "\n" + screen("captures/hd2232-render/muse/two-q1.ansi")
        assertNull(marked(ask).goneOn)
        assertEquals(true, detectPrompt(ask, blocked = true, agent = "muse")?.museAsk)
        assertNull(marked(progress + footer.replace("❯", "❯ draft")).goneOn)
    }

    @Test fun toolWorkAndIdleComposerClearOnlyTheStaleBadge() {
        for ((path, status) in listOf("sim/working" to Status.WORKING, "live-1.4.24-busy/busy-empty" to Status.WORKING,
            "sim/idle" to Status.IDLE)) {
            val raw = screen("screens/muse/$path.ansi")
            assertEquals(path, status, marked(raw).goneOn)
            assertEquals(path, Status.NEEDS_YOU, marked(raw).sendStatus)
            assertEquals(path, status, marked(raw, blocked.copy(status = status)).status)
            assertNull(path, unreadWaitingCard("Muse", "muse", raw))
            assertNull(path, marked(raw, blocked.copy(scrollOffset = 1)).goneOn)
            assertNull(path, marked(raw, blocked.copy(tabLabel = "probe-muse")).goneOn)
        }
    }

    @Test fun alternateEmptyPromptClearsOnlyAStaleBadge() {
        fun alternate(path: String) = stripAnsi(screen(path)).replace("❯", "⟩")
        val idle = alternate("screens/muse/sim/idle.ansi")
        assertEquals(Status.IDLE, marked(idle).goneOn)
        assertEquals(Status.NEEDS_YOU, marked(idle).sendStatus)
        assertNull(unreadWaitingCard("Muse", "muse", idle))
        assertEquals(Status.WORKING, marked(alternate("screens/muse/sim/working.ansi")).goneOn)
        assertNull(marked(alternate("screens/muse/sim/draft.ansi")).goneOn)
        assertNull(marked(alternate("captures/hd2232-render/muse/two-q1.ansi")).goneOn)
    }

    private fun expanded(path: String, hint: String = "ctrl+o to expand"): String {
        val rows = stripAnsi(screen(path)).lines().toMutableList()
        val top = rows.indexOfLast { it.trim() == "❯" } - 1
        rows[top] = "── $hint " + "─".repeat(114)
        return rows.joinToString("\n")
    }

    @Test fun expandShortcutOnTheBorderClearsStaleMenuAndUnreadBadges() {
        for ((name, status) in listOf("idle" to Status.IDLE, "working" to Status.WORKING)) {
            val text = expanded("screens/muse/sim/$name.ansi")
            assertEquals(name, status, marked(text).goneOn)
            assertEquals(Status.NEEDS_YOU, marked(text).sendStatus)
            assertNull(unreadWaitingCard("Muse", "muse", text))
            assertNull(marked(text, blocked.copy(scrollOffset = 1)).goneOn)
            assertNull(marked(text.replace("❯", "❯ draft")).goneOn)
        }
        assertNull(marked(expanded("screens/muse/sim/idle.ansi", "Approve this?")).goneOn)
    }

    @Test fun aRotatingTipIsNotAQuestionOrADraft() {
        val tip = "❯ /tasks shows workflows, subagents and terminals in one place"
        val idle = expanded("screens/muse/sim/idle.ansi").replace("❯", tip)
        assertEquals(Status.IDLE, marked(idle).goneOn)
        assertNull(unreadWaitingCard("Muse", "muse", idle))
        assertNull(marked(idle.replace(tip, "$tip now")).goneOn)
        val dialog = expanded("captures/hd2232-render/muse/two-q1.ansi").replace("❯", tip)
        assertNull(marked(dialog).goneOn)
        assertEquals(true, detectPrompt(dialog, blocked = true, agent = "muse")?.museAsk)
    }

    @Test fun expandShortcutDoesNotHideARealQuestion() {
        val text = expanded("captures/hd2232-render/muse/two-q1.ansi")
        assertNull(marked(text).goneOn)
        assertEquals(true, detectPrompt(text, blocked = true, agent = "muse")?.museAsk)
    }

    @Test fun anOpenQuestionAboveTheEmptyBoxStillNeedsAnAnswer() {
        val question = screen("captures/hd2232-render/muse/two-q1.ansi")
        assertNull(marked(question).goneOn)
        assertEquals(Status.NEEDS_YOU, marked(question, blocked.copy(status = Status.WORKING)).status)
        assertNull(marked(screen("screens/muse/sim/approval.ansi")).goneOn)
        assertNull(marked(screen("screens/muse/sim/draft.ansi")).goneOn)
        val idle = stripAnsi(screen("screens/muse/sim/idle.ansi"))
        assertNull(marked(idle + "\nNew output").goneOn)
        assertNull(marked(idle.replace("❯", "❯ draft")).goneOn)
        assertNull(marked("❯").goneOn)
    }
}
