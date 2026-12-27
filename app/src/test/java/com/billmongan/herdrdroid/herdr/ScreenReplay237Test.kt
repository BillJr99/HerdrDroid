package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 2.3.7 (hd237-screen-replay): the wrong-card screens, sanitized, replayed as one table. Every
 * fixture under screens/opencode/derived-2.3.7-wrong-card/ keeps a real dialog's shape with
 * invented text, and its [.expect] file pins the card the app must show. A fixture with no expect
 * file fails naming how to add one, and a leak scan keeps private words out of the repo copies.
 */
class ScreenReplay237Test {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }
    private val dir: File? get() = root?.let { File(it, "opencode/derived-2.3.7-wrong-card") }

    private fun expected(f: File): Map<String, String> =
        f.readLines().mapNotNull { l -> l.split(": ", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()

    @Test fun everySanitizedWrongCardScreenShowsItsPinnedCard() {
        val r = root ?: error("no screens folder on the test classpath")
        val screens = r.walkTopDown().filter { it.isFile && it.name.endsWith(".txt") }
            .filter { it.path.contains("/derived-2.3.7-wrong-card/") }
            .sortedBy { it.path }.toList()
        assertTrue("no sanitized wrong-card screens found", screens.isNotEmpty())
        val problems = mutableListOf<String>()
        for (f in screens) {
            val e = File(f.path.removeSuffix(".txt") + ".expect")
            if (!e.isFile) {
                problems += "${f.name}: no ${e.name}; read the screen and add card, blocked, heading and options"
                continue
            }
            val want = expected(e)
            val agent = f.parentFile.parentFile.name
            val p = detectPrompt(f.readText(), want["blocked"] == "true", agent)
            // The .expect schema says "options", "fallback", "terminal-review" or "none".
            val wantCard = if (want["card"] == "none") "none" else "card"
            val got = if (p != null && p.choices.isNotEmpty()) "card" else "none"
            if (got != wantCard) problems += "${f.name}: card $got, expected $wantCard; got question=\"${p?.question}\" labels=${p?.choices?.map { it.label }} review=${p?.terminalReview}"
            want["heading"]?.let { h ->
                val heading = p?.parts?.heading ?: p?.shownParts()?.heading ?: p?.question.orEmpty()
                if (heading != h) problems += "${f.name}: heading \"$heading\", expected \"$h\""
            }
            want["options"]?.let { o ->
                val wantLabels = o.split(" | ")
                val labels = p?.choices?.map { it.label }.orEmpty()
                if (labels != wantLabels) problems += "${f.name}: options $labels, expected $wantLabels"
            }
        }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
    }

    /** The same dialog with a blank line more above it, or its first context line gone, keeps its card. */
    @Test fun aLineMoreOrFewerAboveKeepsTheCard() {
        val d = dir ?: error("no sanitized folder on the test classpath")
        for (f in d.listFiles().orEmpty().filter { it.name.endsWith(".txt") }.sortedBy { it.name }) {
            val lines = f.readText().lines()
            val title = lines.indexOfFirst { it.contains("Permission required") }
            assertTrue("${f.name}: no dialog title", title > 0)
            val base = detectPrompt(f.readText(), false, "opencode")?.choices?.map { it.label }
            assertTrue("${f.name}: no baseline card", !base.isNullOrEmpty())
            val more = lines.toMutableList().also { it.add(title, "") }
            val fewer = lines.filterIndexed { i, _ -> i != 0 }
            assertEquals("${f.name}: one line more above", base, detectPrompt(more.joinToString("\n"), false, "opencode")?.choices?.map { it.label })
            assertEquals("${f.name}: one line fewer above", base, detectPrompt(fewer.joinToString("\n"), false, "opencode")?.choices?.map { it.label })
        }
    }

    /** The repo copies carry invented text only: no host, user, pane or private project word. */
    @Test fun noPrivateWordIsInASanitizedFixture() {
        val d = dir ?: error("no sanitized folder on the test classpath")
        val files = d.listFiles().orEmpty().filter { it.isFile }
        assertTrue("the sanitized folder is empty", files.isNotEmpty())
        val bad = listOf("bill-kanban", "mentir", "pi-tmp", "course-repo")
        val hits = files.flatMap { f -> bad.filter { f.readText().contains(it) }.map { "${f.name}: $it" } }
        assertEquals(hits.joinToString("\n"), emptyList<String>(), hits)
    }
}
