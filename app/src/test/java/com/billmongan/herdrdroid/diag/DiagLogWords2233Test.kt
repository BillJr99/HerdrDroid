package com.billmongan.herdrdroid.diag

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33: the diagnostic log holds nothing that a pane or the user wrote: only the pane, a number, the step and the result.
 * The lines of the connection itself (`ssh`) are left out here: no pane text passes them.
 */
class DiagLogWords2233Test {
    private val root = listOf("app/src/main/java", "src/main/java").map { File(it, "com/billmongan/herdrdroid") }.first { it.isDirectory }

    /** What must not be in a log call: each can hold a question, a choice, an answer, a message, a name or a server's own error text. */
    private val forbidden = listOf(
        Regex("""\.(title|label|tabLabel|sourceLabel|question|summary|message|body|text|selected)\b(?!\.length)"""),
        Regex("""\$\{?(title|label|question|summary|message|answer|draft|text|sent|last)\b(?!\.(?:length|id)\b)"""),
        Regex("""\${'$'}next\b"""),
        Regex("""\bchoice\.keys\b"""),
        Regex("""\.take\("""),
        Regex("""\bdescribe\("""),
        // A reason can quote the screen or an error.
        Regex("""[${'$'}.{]why\b(?!\.name)"""),
    )

    /** Calls that were looked at: their label or reason is one of the app's own fixed texts. */
    private val lookedAt = listOf(
        "no computer open: \$label", "not replayed: \$label", "not replayed: \${q.label}", "the computer changed: \${q.label}",
        "when the link went: \${q.label}", "it may have gone in: \${q.label}", "queued until the link is back: \${q.label}",
        "\${sent.label} for Claude", "close (\$why)", "agent view \$from -> \$paneId (\$why)", "not moved: \$why",
        "steer left in Claude's queue: \$why", "\$why while herdr says", "lost-Enter watch ended, \${step.why}",
        "picker after a mode command",
    )

    private fun calls(text: String): List<String> = Regex("""\bDiagLog\.log\(|(?<![\w.])log\((?=")""").findAll(text).map { m ->
        var depth = 1
        var end = m.range.last + 1
        while (depth > 0 && end < text.length) { when (text[end]) { '(' -> depth++; ')' -> depth-- }; end++ }
        text.substring(m.range.first, end)
    }.toList()

    private fun bad(call: String) = forbidden.any { it.containsMatchIn(call) } && lookedAt.none { it in call }

    @Test fun noLogLineHoldsWordsOfAPaneOrTheUser() {
        val all = root.walk().filter { it.extension == "kt" && it.name != "DiagLog.kt" && it.parentFile.name != "ssh" }.flatMap { f -> calls(f.readText()).map { "${f.name}: $it" } }.toList()
        assertTrue("${all.size}", all.size > 100)
        assertEquals("", all.filter(::bad).joinToString("\n"))
        assertEquals("looked at, but gone", emptyList<String>(), lookedAt.filter { ok -> all.none { ok in it } })
    }

    @Test fun theOldLinesWouldBeFound() {
        for (line in listOf(
            """DiagLog.log("answer", "${'$'}id: tapped question pill ${'$'}{index + 1} \"${'$'}{title.take(40)}\"")""",
            """DiagLog.log("answer", "${'$'}paneId: tapped (option ${'$'}{choice.keys})")""",
            """DiagLog.log("answer", "${'$'}paneId: sent ${'$'}sent")""",
            """DiagLog.log("recover", "${'$'}paneId: ${'$'}text")""",
            """DiagLog.log("send", "to ${'$'}{pane.id}: held, ${'$'}why; retrying until it goes")""",
            """DiagLog.log("send", "retry after error (${'$'}{notice.summary})")""",
        )) assertTrue(line, bad(calls(line).single()))
    }
}
