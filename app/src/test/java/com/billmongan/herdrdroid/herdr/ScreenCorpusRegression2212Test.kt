package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 2.2.12 regression corpus test: every screen under `app/src/test/resources/screens` that has a
 * sibling `.expect` file must satisfy strict schema validation and parse to that expected card,
 * heading, options, custom input, and error diagnosis with zero orphan `.expect` files.
 */
class ScreenCorpusRegression2212Test {

    internal data class CorpusSummary(
        val discovered: Int,
        val checked: Int,
        val matchedFiles: List<String>,
        val broken: List<String>,
    )

    companion object {
        private val VALID_KEYS = setOf("card", "blocked", "heading", "options", "error", "custom", "source", "note")
        private val VALID_CARDS = setOf("options", "fallback", "terminal-review", "none")
        private val VALID_BOOLS = setOf("true", "false")

        private fun screensRoot(): File =
            ScreenCorpusRegression2212Test::class.java.classLoader?.getResource("screens")?.let { File(it.toURI()) }
                ?: error("no screens folder on the test classpath")

        private fun parseExpect(file: File): Pair<Map<String, String>?, String?> {
            val map = linkedMapOf<String, String>()
            for ((index, raw) in file.readLines().withIndex()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val sep = line.indexOf(": ")
                if (sep <= 0) {
                    return null to "malformed .expect line ${index + 1}: $raw"
                }
                val key = line.substring(0, sep).trim()
                val value = line.substring(sep + 2).trim()
                if (key !in VALID_KEYS) {
                    return null to "unknown .expect key '$key'"
                }
                if (map.put(key, value) != null) {
                    return null to "duplicate .expect key '$key'"
                }
            }
            val card = map["card"]
            if (card != null && card !in VALID_CARDS) {
                return null to "invalid card value '$card'"
            }
            val blocked = map["blocked"]
            if (blocked != null && blocked !in VALID_BOOLS) {
                return null to "invalid blocked value '$blocked'"
            }
            if (map.isEmpty()) {
                return null to "empty .expect file"
            }
            return map to null
        }

        internal fun verifyCorpus(root: File): CorpusSummary {
            val allFiles = root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
            val broken = mutableListOf<String>()
            val matched = mutableListOf<String>()
            val expectFiles = allFiles.filter { it.name.endsWith(".expect") }

            // Every .expect file must resolve to a sibling .txt or .ansi capture file and be verified.
            for (expectFile in expectFiles) {
                val expectRel = expectFile.relativeTo(root).invariantSeparatorsPath
                val base = expectFile.path.removeSuffix(".expect")
                val captureFile = listOf(File("$base.txt"), File("$base.ansi")).firstOrNull { it.isFile }
                if (captureFile == null) {
                    broken += "ORPHAN $expectRel: missing sibling capture file"
                    continue
                }

                val rel = captureFile.relativeTo(root).invariantSeparatorsPath
                val (expect, schemaError) = parseExpect(expectFile)
                if (schemaError != null || expect == null) {
                    broken += "SCHEMA $rel: $schemaError"
                    continue
                }

                // The herdr "Hermes Telegram" pane has no agent herdr knows: the app reads its prompt blocks
                // with a blank agent, so the corpus passes none for that folder, as ScreenLibraryTest and
                // SimMatrixTest do.
                val agent = rel.substringBefore('/').takeUnless { it == "hermes-telegram" }
                val text = captureFile.readText()
                val blocked = expect["blocked"] == "true"
                val prompt = detectPrompt(text, blocked, agent)

                val cardMismatch = when (expect["card"]) {
                    "none" -> if (prompt != null) "expected no card, got \"${prompt.question}\"" else null
                    "fallback" -> if (prompt == null || prompt.choices.isNotEmpty() || prompt.region == null) "expected fallback card" else null
                    "terminal-review" -> if (prompt == null || !prompt.terminalReview || prompt.choices.isNotEmpty()) "expected terminal-review card" else null
                    else -> {
                        val actualHeading = prompt?.let { it.parts?.heading ?: it.shownParts().heading ?: it.question }
                        when {
                            prompt == null || prompt.choices.isEmpty() ->
                                "expected options card, got ${if (prompt == null) "none" else "no options"}"
                            expect["heading"] != null && actualHeading != expect["heading"] ->
                                "heading \"$actualHeading\", expected \"${expect["heading"]}\""
                            expect["options"] != null && prompt.choices.map { it.label } != expect["options"]!!.split(" | ") ->
                                "options ${prompt.choices.map { it.label }}, expected ${expect["options"]}"
                            expect["custom"] != null && prompt.openCodeCustom != expect["custom"] ->
                                "custom \"${prompt.openCodeCustom}\", expected \"${expect["custom"]}\""
                            else -> null
                        }
                    }
                }
                if (cardMismatch != null) broken += "BROKEN $rel: $cardMismatch"

                val errorMismatch = expect["error"]?.let { want ->
                    val got = detectAgentError(text).orEmpty()
                    val missing = want.split(";").map { it.trim() }.filter { it !in got }
                    missing.takeIf { it.isNotEmpty() }?.let { "agent error \"$got\", missing $it" }
                }
                if (errorMismatch != null) broken += "BROKEN $rel: $errorMismatch"

                matched += rel
            }
            return CorpusSummary(
                discovered = expectFiles.size,
                checked = matched.size,
                matchedFiles = matched,
                broken = broken,
            )
        }
    }

    @Test fun everyExpectedScreenParsesToExpectedCardAnd2212CapturesAreCovered() {
        val summary = verifyCorpus(screensRoot())
        assertTrue("corpus failures:\n${summary.broken.joinToString("\n")}", summary.broken.isEmpty())
        assertEquals(
            "every discovered .expect file must be verified without silent skips",
            summary.discovered,
            summary.checked,
        )
        assertTrue("expected >= 350 regression fixtures with .expect files, got ${summary.checked}", summary.checked >= 350)

        val required2212 = listOf(
            "hermes/captured-2.2.12-ci/idle-visible.txt",
            "hermes/captured-2.2.12-ci/idle-recent.txt",
            "hermes/captured-2.2.12-ci/pane-approve-134.txt",
            "hermes/captured-2.2.12-ci/pane-clarify-134.txt",
            "omp/captured-2.2.12-ci/idle-allow-tool.txt",
            "omp/captured-2.2.12-ci/allow-bash-134.txt",
            "pi/captured-2.2.12-ci/gate-after-recent.txt",
            "agy/captured-2.2.12-ci/cmd-approval-134.txt",
            "claude/captured-2.2.12-ci/plan-approval-134.txt",
            "codex/captured-2026-11-13/run-command.txt",
            "copilot/captured-2.2.12-ci/hook-permission-134.txt",
            "grok/captured-2.2.12-ci/cmd-approval-134.txt",
            "kiro/captured-2.2.12-ci/shell-approval-134.txt",
            "muse/captured-2.2.12-ci/trust-134.txt",
            "opencode/derived-2.2.11/permission-after-tool.txt",
            "opencode/derived-2.2.11/after-enter-working.txt",
        )
        val checkedSet = summary.matchedFiles.toSet()
        for (req in required2212) {
            assertTrue("missing 2.2.12 regression expectation: $req", req in checkedSet)
        }
    }

    @Test fun verifierRejectsOrphanExpectUnknownCardAndMismatchedOptions() {
        val tempRoot = Files.createTempDirectory("screen-corpus-check").toFile()
        try {
            val agentDir = File(tempRoot, "claude/test-v1").apply { mkdirs() }
            File(agentDir, "orphan.expect").writeText("card: none\nblocked: false\n")
            File(agentDir, "bad-schema.txt").writeText("hello\n")
            File(agentDir, "bad-schema.expect").writeText("card: magic\nblocked: maybe\n")
            File(agentDir, "mismatch.txt").writeText(
                "Do you want to proceed?\n❯ 1. Yes\n  2. No\n\nEsc to cancel\n",
            )
            File(agentDir, "mismatch.expect").writeText(
                "card: options\nblocked: true\noptions: Wrong | Choices\n",
            )
            File(agentDir, "wrong-none.txt").writeText(
                "Do you want to proceed?\n❯ 1. Yes\n  2. No\n\nEsc to cancel\n",
            )
            File(agentDir, "wrong-none.expect").writeText(
                "card: none\nblocked: true\n",
            )
            File(agentDir, "ansi-ok.ansi").writeText(
                "\u001B[1mDo you want to proceed?\u001B[0m\n❯ 1. Yes\n  2. No\n\nEsc to cancel\n",
            )
            File(agentDir, "ansi-ok.expect").writeText(
                "card: options\nblocked: true\noptions: Yes | No\n",
            )
            File(agentDir, "ansi-bad.ansi").writeText(
                "\u001B[1mDo you want to proceed?\u001B[0m\n❯ 1. Yes\n  2. No\n\nEsc to cancel\n",
            )
            File(agentDir, "ansi-bad.expect").writeText(
                "card: options\nblocked: true\noptions: Other | Choice\n",
            )

            val summary = verifyCorpus(tempRoot)
            assertEquals(6, summary.discovered)
            assertTrue(summary.matchedFiles.contains("claude/test-v1/ansi-ok.ansi"))
            assertTrue(summary.broken.any { it.startsWith("ORPHAN ") })
            assertTrue(summary.broken.any { it.startsWith("SCHEMA ") })
            assertTrue(summary.broken.any { "mismatch.txt" in it && "options " in it })
            assertTrue(summary.broken.any { "wrong-none.txt" in it && "expected no card" in it })
            assertTrue(summary.broken.any { "ansi-bad.ansi" in it && "options " in it })
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
