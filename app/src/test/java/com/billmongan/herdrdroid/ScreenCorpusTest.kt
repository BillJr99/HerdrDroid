package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.paneDraftOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The screen fixture corpus (hd-screen-fixtures): one flat ANSI capture per screen directly
 * under screens/<agent>/, with a sibling <name>.expect.json saying what the app's own parsers
 * must make of it. Legacy captures live deeper (screens/<agent>/<version>/...) and are covered
 * by ScreenLibraryTest; this corpus is the small, scrubbed set added per docs/screen-fixtures.md.
 *
 * expect.json fields:
 *   agent:     herdr agent name, must match the folder
 *   kind:      idle | working | approval | question | menu (recorded for humans)
 *   blocked:   herdr status when captured (default false), passed to detectPrompt as the app does
 *   card:      none | card | fallback | terminal-review, what detectPrompt(forPhone(screen)) returns
 *   options:   choice labels in order, required when card is "card"
 *   question_contains: substring the parsed question must contain (optional)
 *   draft_null / draft: paneDraftOf(screen, agent) expectation (optional)
 */
class ScreenCorpusTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    /** Corpus fixtures: screens/<agent>/<name>.ansi with a sibling <name>.expect.json. */
    private fun fixtures(): List<Pair<File, File>> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ansi") && it.parentFile.parentFile == r }
            .map { it to File(it.path.removeSuffix(".ansi") + ".expect.json") }
            .filter { (_, expect) -> expect.isFile }
            .sortedBy { it.first.path }
            .toList()
    }

    @Test fun eachAgentHasAtLeastTwoFixtures() {
        val byAgent = fixtures().groupBy { it.first.parentFile.name }
        for (agent in listOf("claude", "codex", "opencode", "grok", "agy", "vibe")) {
            val found = byAgent[agent].orEmpty()
            assertTrue(
                "$agent has ${found.size} corpus fixtures, expected at least 2",
                found.size >= 2,
            )
        }
    }

    @Test fun everyFixtureParsesAsItsExpectFileSays() {
        val corpus = fixtures()
        assertTrue("corpus is empty", corpus.isNotEmpty())
        val failures = mutableListOf<String>()
        for ((screenFile, expectFile) in corpus) {
            val agent = screenFile.parentFile.name
            val label = "${screenFile.parentFile.name}/${screenFile.name}"
            val expect = JSONObject(expectFile.readText())
            val why = check(label, agent, screenFile.readText(), expect)
            if (why != null) failures += why
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun check(label: String, agent: String, text: String, expect: JSONObject): String? {
        if (expect.optString("agent") != agent) {
            return "$label: expect agent \"${expect.optString("agent")}\" does not match folder \"$agent\""
        }
        val blocked = expect.optBoolean("blocked", false)
        val prompt = detectPrompt(forPhone(text), blocked, agent)
        when (expect.optString("card")) {
            "none" -> if (prompt != null) return "$label: expected no card, got \"${prompt.question}\""
            "card" -> {
                if (prompt == null) return "$label: expected a card, got none"
                if (prompt.choices.isEmpty()) return "$label: expected a card with options, got the fallback card"
                val want = expect.optJSONArray("options")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }
                }
                if (want != null && prompt.choices.map { it.label } != want) {
                    return "$label: options ${prompt.choices.map { it.label }}, expected $want"
                }
            }
            "fallback" -> if (prompt == null || prompt.choices.isNotEmpty() || prompt.region == null) {
                return "$label: expected the fallback card"
            }
            "terminal-review" -> if (prompt == null || !prompt.terminalReview || prompt.choices.isNotEmpty()) {
                return "$label: expected a terminal-review card"
            }
            else -> return "$label: unknown card kind \"${expect.optString("card")}\""
        }
        val needle = expect.optString("question_contains").takeIf { it.isNotEmpty() }
        if (needle != null && prompt != null && needle !in prompt.question) {
            return "$label: question \"${prompt.question}\" does not contain \"$needle\""
        }
        if (expect.has("draft_null") && !expect.optBoolean("draft_null")) return "$label: bad draft_null"
        if (expect.optBoolean("draft_null", false) && paneDraftOf(text, agent) != null) {
            return "$label: expected no draft, got \"${paneDraftOf(text, agent)?.text}\""
        }
        if (expect.has("draft")) {
            val want = expect.optString("draft")
            val got = paneDraftOf(text, agent)?.text
            if (got != want) return "$label: draft \"$got\", expected \"$want\""
        }
        return null
    }

    @Test fun corpusStaysScrubbed() {
        val emailOrHomeOrPrivateIp = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+|/home/|10\.0\.""")
        val offenders = fixtures().mapNotNull { (screen, _) ->
            screen.takeIf { emailOrHomeOrPrivateIp.containsMatchIn(it.readText()) }?.name
        }
        assertEquals("unscrubbed corpus fixtures: $offenders", emptyList<String>(), offenders)
    }
}
