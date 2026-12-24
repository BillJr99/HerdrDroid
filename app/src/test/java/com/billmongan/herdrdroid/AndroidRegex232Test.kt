package com.billmongan.herdrdroid

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.2: Android's regex engine refuses a "{" or "}" that is neither a count nor escaped, and Java's takes it. So such a
 * pattern passes every test here and crashes the app on a phone, as "Run as me" did in 2.3.1.
 */
class AndroidRegex232Test {
    private val quote = "\"\"\""
    private val literal = Regex("(?s)$quote(.*?)$quote(?!\")|\"((?:[^\"\\\\\\n]|\\\\.)*)\"")
    private val start = Regex("""\bRegex\(\s*""")
    private val join = Regex("""(?:\s|//[^\n]*\n)*\+(?:\s|//[^\n]*\n)*""")

    /** The patterns written out in [source], with their lines; a Kotlin value inside one stands as X. */
    private fun patterns(source: String): List<Pair<Int, String>> = start.findAll(source).mapNotNull { m ->
        val whole = StringBuilder()
        var at = m.range.last + 1
        while (true) {
            val part = literal.matchAt(source, at) ?: break
            val raw = part.value.startsWith(quote)
            whole.append((if (raw) part.groupValues[1] else part.groupValues[2].replace("\\\\", "\\")).replace(Regex("""\$\{(?:'\$'|\w+(?:\([^)]*\))?)\}"""), "X"))
            at = part.range.last + 1
            at = join.matchAt(source, at)?.let { it.range.last + 1 } ?: break
        }
        if (whole.isEmpty()) null else source.substring(0, m.range.first).count { it == '\n' } + 1 to whole.toString()
    }.toList()

    private fun refused(pattern: String): Boolean = pattern
        .replace(Regex("""(?s)\\[pP]\{\w+\}|\\."""), "")
        .replace(Regex("""\[\^?\]?[^\]]*\]"""), "")
        .replace(Regex("""\{\d+(?:,\d*)?\}"""), "")
        .any { it == '{' || it == '}' }

    @Test fun theCheckKnowsWhatAndroidRefuses() {
        for (p in listOf("""\$\{[^}]*}""", "a}b", "a{b")) assertTrue(p, refused(p))
        assertEquals(emptyList<String>(), listOf("""\$\{[^}]*\}""", "a{2,}b{3}", """\p{Lu}[{}]+""", """[^]}]x""").filter(::refused))
    }

    @Test fun everyPatternInTheAppIsOneAndroidTakes() {
        val files = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        val all = files.flatMap { f -> patterns(f.readText()).map { (line, p) -> "${f.name}:$line" to p } }
        assertTrue("found ${all.size}", all.size > 1000)
        assertEquals(emptyList<String>(), all.filter { refused(it.second) }.map { "${it.first} ${it.second}" })
    }
}
