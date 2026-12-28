package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 2.2.32: the two comparisons Send draft makes before Enter, in the app and on the computer. */
class DraftCompare2232Test {
    private val agents = DRAFT_CLEARABLE + setOf("omp", "copilot")

    /** The comparison before 2.2.32 looked at word breaks: every space dropped. */
    private val spacing = Regex("[\\s\u00A0\u2588\u258C\u2590\u2595\u258F]+")

    private fun wordWrap(text: String, width: Int): String {
        val rows = mutableListOf("")
        for (word in text.split(' ')) {
            var rest = word
            if (rows.last().isNotEmpty() && rows.last().length + 1 + rest.length <= width) {
                rows[rows.lastIndex] = rows.last() + " " + rest
                continue
            }
            if (rows.last().isNotEmpty()) rows.add("")
            while (rest.length > width) {
                rows[rows.lastIndex] = rest.take(width)
                rows.add("")
                rest = rest.drop(width)
            }
            rows[rows.lastIndex] = rest
        }
        return rows.joinToString("\n")
    }

    private fun cellWrap(text: String, width: Int) = text.chunked(width).joinToString("\n") { it.trim() }

    @Test fun `every captured draft still sends however it is wrapped again`() {
        val drafts = File("src/test/resources").walkTopDown().filter { it.isFile && it.length() < 200_000 }.flatMap { file ->
            val screen = file.readText()
            agents.asSequence().mapNotNull { paneDraftOf(screen, it)?.text }
        }.toSet()
        assertTrue("only ${drafts.size} captured drafts found", drafts.size >= 50)
        for (draft in drafts) {
            // A row break in a capture may have been a space or the middle of a word.
            for (logical in listOf(draft.replace("\n", " "), draft.replace("\n", ""))) {
                val widths = listOf(7, 12, 19, 28, 41, 60, 94, 200)
                val wrapped = widths.flatMap { listOf(wordWrap(logical, it), cellWrap(logical, it)) }
                val drawn = wrapped + draft + wrapped.first().replace("\n", "  \n") + "$draft█" + "$draft  "
                for (a in drawn) for (b in drawn) {
                    if (a.replace(spacing, "") != b.replace(spacing, "")) continue
                    // Two wraps of one reading of the breaks, or either of them against the capture itself.
                    assertTrue("$a\n---\n$b", sameShownDraft(a, b))
                }
            }
        }
    }

    @Test fun `the computer's check refuses a rule typed longer inside the box`() {
        val rule = "─".repeat(60)
        fun screen(text: String) = "An earlier reply\n$rule\n❯ $text\n$rule\n  ? for shortcuts"
        val shown = screen("draw A─B")
        val args = draftRegionArgs(shown, checkNotNull(draftRegion(shown, "claude")))
        val dir = kotlin.io.path.createTempDirectory("draft-check").toFile()
        try {
            val herdr = File(dir, "herdr")
            herdr.writeText(
                "#!/bin/sh\nif [ \"\$2\" = get ]; then echo '{\"result\":{\"pane\":{\"pane_id\":\"w1:p1\"," +
                    "\"scroll\":{\"offset_from_bottom\":0},\"agent_status\":\"idle\"}}}'; else cat \"\$(dirname \"\$0\")/screen\"; fi\n",
            )
            assertTrue(herdr.setExecutable(true))
            fun check(live: String): Int {
                File(dir, "screen").writeText(live)
                val run = ProcessBuilder(listOf("python3", "-c", DRAFT_REGION_CHECK, herdr.path, "w1:p1") + args)
                    .redirectErrorStream(true).start()
                run.inputStream.readBytes()
                return run.waitFor()
            }
            assertEquals(0, check(shown))
            assertEquals("the edge rule may be drawn a column wider", 0, check(shown.replace(rule, "$rule─")))
            assertTrue(check(screen("draw A──B")) != 0)
        } finally {
            dir.deleteRecursively()
        }
    }
}
