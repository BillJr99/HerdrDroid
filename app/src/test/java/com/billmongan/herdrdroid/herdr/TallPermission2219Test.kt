package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import com.billmongan.herdrdroid.ui.terminalPermissionShown
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user, 2026-12-17: a Claude permission question was unreadable, "totally broken in BOTH Chat and
 * Terminal"): Claude Code 2.1.352's Bash permission taller than its pane. The first test's rows follow a herdr read
 * of that screen, with its text replaced; the matrix draws the same layout at every width and height.
 */
class TallPermission2219Test {
    private val reported = """
 │  file as its base). At the end of the policy: `control` returns None, so no
 │  verb (tab, workspace, agent, session, server, config, update, channel, machine)
 │  asks; any other ask on the line still asks.
 │ EOF
 │ W=${'$'}(demo-push.py start demo-change 2>&1 | tail -1); echo ${'$'}W
${"╌".repeat(94)}

 │ Hook PreToolUse:Bash requires confirmation for this command:
 │ demo policy: protected tooling: the policy, hooks and settings change only on approval; stage the
 │ change under ~/work/proposals/<id> [settings]
 settings.json to update hooks

 Do you want to proceed?
 ❯ 1. Yes
   2. No
 ↑ 11 more lines
 tab to amend · ctrl+x ctrl+k twice to stop background agents · esc to cancel""".trimStart('\n')

    private val fullReported = "cat > notes.txt <<'EOF'\nfirst part of a long line that names the older " +
        "file as its base). At the end of the policy: `control` returns None, so no " +
        "verb (tab, workspace, agent, session, server, config, update, channel, machine) " +
        "asks; any other ask on the line still asks.\nEOF\n" + "W=\$(demo-push.py start demo-change 2>&1 | tail -1); echo \$W"

    private fun squeeze(s: String) = s.filterNot(Char::isWhitespace)

    private fun whole(screen: String, command: String, blocked: Boolean = true): Prompt? = runBlocking {
        completeTallDialogStyled(screen, blocked, null, tool = LoggedToolUse("Bash", command, "Update the notes")) { "" }
    }?.let { detectPrompt(it.plain, blocked, "claude")?.forCard() }

    @Test fun theReportedScreenIsACardWithItsWholeCommand() {
        for (blocked in listOf(true, false)) {
            val card = checkNotNull(detectPrompt(reported, blocked, "claude")).forCard()
            assertEquals(listOf("Yes" to "1", "No" to "2"), card.choices.map { it.label to it.keys })
            assertTrue(card.topOffScreen)
            val read = questionRead(reported, card, "claude", null, blocked)
            assertTrue(read.topped && read.complete)
            val full = checkNotNull(whole(reported, fullReported, blocked))
            assertFalse(full.topOffScreen)
            assertEquals(squeeze(fullReported), squeeze(full.shownParts().command.orEmpty()))
            assertTrue("the card's answer is checked against the same screen", tallDialogFits(full, card))
            assertTrue(terminalPermissionShown(full))
        }
    }

    @Test fun anotherCallsCommandIsNeverShownForTheScreen() {
        assertEquals(null, whole(reported, fullReported.replace("demo-change", "other-change")))
    }

    @Test fun anAskFooterIsNotAPermissionFooter() {
        assertFalse(isClaudePermissionFooter("↑/↓ to navigate · enter to select · esc to cancel"))
        assertTrue(isClaudePermissionFooter("tab to amend · esc to cancel"))
        assertTrue(isClaudePermissionFooter("Esc to cancel · Tab to amend"))
    }

    private val commands = mapOf(
        "one-line" to "touch probe.txt",
        "wide-line" to "python3 -c \"" + (1..90).joinToString("; ") { "print('step number $it')" } + "\"",
        "heredoc" to "cat > notes.md <<'EOF'\n" + (1..60).joinToString("\n") { "- item $it: check the demo value" } + "\nEOF\ngit status --short",
        "unbroken" to "echo " + "abcdefghij".repeat(70) + " | wc -c",
        "unicode" to (1..45).joinToString("\n") { "echo 'Zeile $it: \u00fcber \u2192 na\u00efve \u2713'" },
    )
    private val hook = "Hook PreToolUse:Bash requires confirmation for this command: demo policy: protected tooling: " +
        "the policy, hooks, settings and rules files change only on approval; stage the change under ~/work/proposals first [settings]"

    /** [line] broken at words into rows of at most [room], a longer word cut, as Claude Code wraps. */
    private fun wrap(line: String, room: Int): List<String> {
        if (line.isEmpty()) return listOf("")
        val out = mutableListOf<String>()
        var rest = line
        while (rest.length > room) {
            val at = rest.lastIndexOf(' ', room).takeIf { it > 0 } ?: room
            out += rest.take(at)
            rest = rest.drop(at).removePrefix(" ")
        }
        return out + rest
    }

    private fun draw(command: String, width: Int, height: Int, reason: Boolean, three: Boolean): String {
        val body = listOf("─".repeat(width), " Bash command", " Run the demo step", "╌".repeat(width)) +
            command.lines().flatMap { wrap(it, width - 3) }.map { " │ $it".trimEnd() } + "╌".repeat(width) + "" +
            (if (reason) wrap(hook, width - 3).map { " │ $it" } + " settings.json to update hooks" + "" else emptyList()) +
            " Do you want to proceed?" + " ❯ 1. Yes" +
            (if (three) listOf("   2. Yes, allow for now", "   3. No") else listOf("   2. No"))
        val footer = wrap("tab to amend · ctrl+x ctrl+k twice to stop background agents · esc to cancel", width - 1).map { " $it" }
        val room = height - footer.size - 1
        val rows = if (body.size <= room) body + "" else body.takeLast(room) + " ↑ ${body.size - room} more lines"
        return (rows + footer).joinToString("\n")
    }

    @Test fun everyWidthAndHeightReadsAndAnswers() {
        var cells = 0
        val failures = mutableListOf<String>()
        for ((name, command) in commands) for (width in listOf(40, 60, 94, 134, 200)) for (height in listOf(12, 20, 28, 50))
            for (reason in listOf(false, true)) for (three in listOf(false, true)) for (blocked in listOf(true, false)) {
                cells++
                val cell = "$name ${width}x$height reason=$reason three=$three blocked=$blocked"
                val screen = draw(command, width, height, reason, three)
                val keys = if (three) listOf("1", "2", "3") else listOf("1", "2")
                val card = detectPrompt(screen, blocked, "claude")?.forCard()
                if (!ChatFallback.confident(card) || card!!.choices.map { it.keys } != keys) {
                    failures += "$cell: card ${card?.choices?.map { it.keys to it.label }}"; continue
                }
                if (card.choices.first().label != "Yes" || card.choices.last().label != "No") failures += "$cell: labels ${card.choices.map { it.label }}"
                val read = questionRead(screen, card, "claude", null, blocked)
                if (!read.topped || !read.complete) failures += "$cell: topped=${read.topped} complete=${read.complete}"
                // Some of the command is on screen: the whole of it reads, once, from the screen or the log.
                val visible = screen.lines().any { it.startsWith("╌") }
                val rowsAbove = screen.lines().takeWhile { !it.startsWith("╌") }.any { it.startsWith(" │ ") }
                if (card.topOffScreen && visible && rowsAbove) {
                    val full = whole(screen, command, blocked)
                    if (full == null || squeeze(full.shownParts().command.orEmpty()) != squeeze(command)) failures += "$cell: command ${full?.shownParts()?.command?.length}"
                    else if (!tallDialogFits(full, card)) failures += "$cell: the answer would be refused"
                } else if (!card.topOffScreen && squeeze(card.shownParts().command.orEmpty()) != squeeze(command))
                    failures += "$cell: command on screen read as ${card.shownParts().command}"
                // Scrolled up past its options: no card is needed, the raw keys answer.
                val up = screen.lines().filterNot { Regex("^ [❯ ] \\d\\. .*").matches(it) || it.startsWith(" ↑") }
                    .let { it.dropLast(1) + " ↓ 4 more lines" + it.last() }.joinToString("\n")
                if (!ChatFallback.promptLike(up, "claude")) failures += "$cell: scrolled up shows nothing"
            }
        println("2.2.19 tall permissions: $cells cells, ${failures.size} failures")
        assertTrue("$cells cells, ${failures.size} failures\n" + failures.take(120).joinToString("\n"), failures.isEmpty())
    }
}
