package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Golden screen corpus (card hd-golden-corpus-1129). Every `golden/<harness>/<case>.screen.txt` is read
 * through the same entry points the app uses (detectPrompt, then Prompt.forCard) and compared with
 * `<case>.expected.json`: kind (OPTIONS, NO_CARD, TERMINAL:..., CLIPPED_CTRLF, FALLBACK_KEYS ...), the
 * question the card shows, its option labels and the multi flag.
 *
 * A case with "review": true is listed in the test output but never asserted (a live capture whose
 * current parse nobody has verified yet). A review case only has to parse without throwing.
 *
 * Update mode: run with UPDATE_GOLDEN=1 in the environment (for example
 * `UPDATE_GOLDEN=1 ./gradlew testDebugUnitTest --tests '*GoldenCorpus2212Test*'`). It rewrites every
 * expected.json from the current parser output, keeping each case's "review" flag, "blocked" and "source",
 * and fails nothing. Review the git diff, then set "review" to false only for cases you have checked by eye.
 */
class GoldenCorpus2212Test {
    private val root: File = File(javaClass.classLoader!!.getResource("golden")!!.toURI())
    private val update = System.getenv("UPDATE_GOLDEN") == "1"

    private fun norm(s: String?) = (s ?: "").replace(Regex("""\s+"""), " ").trim()

    private fun verdict(harness: String, p: Prompt?): String {
        if (p == null) return "NO_CARD"
        val c = p.forCard()
        return when {
            c.terminalReview -> when {
                c.hermesClarify -> "TERMINAL:hermes-clarify"
                c.codexQuestion -> "TERMINAL:codex-question"
                c.openCodeForm -> "TERMINAL:opencode-form"
                c.unreadQuestion -> "TERMINAL:unread"
                c.readingQuestion -> "TERMINAL:reading"
                c.question.startsWith("The start of this question is above the screen") -> "TERMINAL:clipped-open-terminal"
                harness == "claude" && c.region != null -> "TERMINAL:claude-review"
                else -> "TERMINAL:preview-incomplete"
            }
            c.clipped -> "CLIPPED_CTRLF"
            c.claudeBackground -> "CLAUDE_BACKGROUND"
            c.choices.isEmpty() && c.region == listOf(UNREAD_SCREEN) -> "UNREAD"
            c.choices.isEmpty() -> "FALLBACK_KEYS"
            else -> "OPTIONS"
        }
    }

    private class Got(val kind: String, val question: String, val options: List<String>, val multi: Boolean)

    private fun parse(harness: String, text: String, blocked: Boolean): Got {
        val p = detectPrompt(text, blocked, harness)
        if (p == null) return Got("NO_CARD", "", emptyList(), false)
        val c = p.forCard()
        return Got(verdict(harness, p), norm(c.question).take(300), c.choices.map { norm(it.label) }, c.multi)
    }

    @Test fun goldenCorpus() {
        val screens = root.walkTopDown().filter { it.isFile && it.name.endsWith(".screen.txt") }.sortedBy { it.path }.toList()
        assertTrue("no golden screens found under $root", screens.isNotEmpty())
        val failures = mutableListOf<String>()
        var asserted = 0
        val review = mutableListOf<String>()
        for (s in screens) {
            val rel = s.relativeTo(root).path
            val harness = rel.substringBefore('/')
            val ef = File(s.path.removeSuffix(".screen.txt") + ".expected.json")
            val meta = JSONObject(ef.readText())
            val isReview = meta.optBoolean("review", false)
            val got = try { parse(harness, s.readText(), meta.optBoolean("blocked", true)) }
                catch (t: Throwable) { failures += "$rel threw ${t.javaClass.simpleName}: ${t.message}"; continue }
            if (update) {
                meta.put("kind", got.kind); meta.put("question", got.question)
                meta.put("options", JSONArray(got.options)); meta.put("multi", got.multi)
                writeSource(rel, meta)
                continue
            }
            if (isReview) { review += "$rel kind=${got.kind} options=${got.options.size}"; continue }
            asserted++
            val wantOptions = meta.getJSONArray("options").let { a -> (0 until a.length()).map { a.getString(it) } }
            if (meta.getString("kind") != got.kind) failures += "$rel kind: want ${meta.getString("kind")} got ${got.kind}"
            if (meta.getString("question") != got.question) failures += "$rel question: want '${meta.getString("question")}' got '${got.question}'"
            if (wantOptions != got.options) failures += "$rel options: want $wantOptions got ${got.options}"
            if (meta.getBoolean("multi") != got.multi) failures += "$rel multi: want ${meta.getBoolean("multi")} got ${got.multi}"
        }
        println("GOLDEN asserted=$asserted review=${review.size} total=${screens.size} update=$update")
        review.forEach { println("GOLDEN-REVIEW $it") }
        assertTrue("golden mismatches (UPDATE_GOLDEN=1 rewrites them):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyScreenHasExpectedAndEveryHarnessIsCovered() {
        val screens = root.walkTopDown().filter { it.isFile && it.name.endsWith(".screen.txt") }.toList()
        for (s in screens) assertTrue("missing expected.json for ${s.name}", File(s.path.removeSuffix(".screen.txt") + ".expected.json").isFile)
        val harnesses = screens.map { it.relativeTo(root).path.substringBefore('/') }.toSet()
        val want = setOf("claude", "codex", "pi", "omp", "hermes", "opencode", "grok", "kiro", "vibe", "copilot", "agy", "muse")
        assertTrue("harnesses without a golden case: ${want - harnesses}", harnesses.containsAll(want))
    }

    /** UPDATE_GOLDEN writes next to the sources (gradle runs unit tests with the module folder as user.dir). */
    private fun writeSource(rel: String, meta: JSONObject) {
        val src = File(System.getProperty("user.dir"), "src/test/resources/golden/" + rel.removeSuffix(".screen.txt") + ".expected.json")
        src.writeText(meta.toString(2) + "\n")
    }
}
