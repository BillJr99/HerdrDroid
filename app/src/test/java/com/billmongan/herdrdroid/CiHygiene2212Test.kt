package com.billmongan.herdrdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 2.2.12 CI hygiene checks across `app/`, `README.md`, `docs/`, and `herdr-plugin/`:
 * fails on workstation/host names, local 10-subnet addresses, personal email addresses,
 * personal script prefixes, and em dashes outside the explicit reason-documented allow-list.
 */
class CiHygiene2212Test {

    internal data class AllowEntry(
        val rule: String,
        val path: String,
        val reason: String,
    )

    internal data class HygieneRule(
        val id: String,
        val description: String,
        val pattern: Regex,
    )

    internal data class Hit(
        val rule: String,
        val path: String,
        val line: Int,
        val snippet: String,
    )

    companion object {
        private val RULES: List<HygieneRule> = listOf(
            HygieneRule(
                id = "host-names",
                description = "Host names and local addresses",
                pattern = Regex("(?i)\\bA" + "WS\\b|men" + "tir|mini" + "pc|urs" + "inus|10\\." + "0\\.0\\."),
            ),
            HygieneRule(
                id = "personal-email",
                description = "Personal email addresses",
                pattern = Regex("[A-Za-z0-9._%+-]+@(gm" + "ail|urs" + "inus)\\.[a-z]+"),
            ),
            HygieneRule(
                id = "personal-prefix",
                description = "Personal tool or file prefix",
                pattern = Regex("b" + "ill-[a-z]"),
            ),
            HygieneRule(
                id = "em-dash",
                description = "Em dash character (U+2014)",
                pattern = Regex("\u2014"),
            ),
        )

        private val RULE_IDS: Set<String> = RULES.map { it.id }.toSet()

        private val SCAN_TARGETS = listOf("app", "README.md", "docs", "herdr-plugin")

        private val SKIP_RELATIVE_DIRS = setOf(
            "app/build",
            "herdr-plugin/__pycache__",
            "herdr-plugin/.pytest_cache",
        )

        private val SKIP_DIR_NAMES = setOf(
            ".git",
            ".gradle",
            "build",
            "__pycache__",
            ".pytest_cache",
        )

        private val BINARY_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "webp", "gif", "ico",
            "jar", "class", "dex", "apk", "aab", "so",
            "keystore", "jks", "zip", "gz", "ttf", "otf", "woff", "woff2",
        )

        private const val MIN_REASON_LEN = 12
        private val ALLOWLIST_FILE = "app/src/test/resources/ci-hygiene-allowlist.txt"

        private fun resolveRepoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
            while (dir != null) {
                if (File(dir, "settings.gradle.kts").isFile &&
                    File(dir, "README.md").isFile &&
                    File(dir, "app/src").isDirectory
                ) {
                    return dir
                }
                dir = dir.parentFile
            }
            error("Unable to locate HerdrDroid repository root from user.dir=${System.getProperty("user.dir")}")
        }

        private fun isBinaryFile(file: File): Boolean {
            if (file.extension.lowercase() in BINARY_EXTENSIONS) return true
            val buf = ByteArray(8192)
            val n = file.inputStream().use { it.read(buf) }
            for (i in 0 until n) {
                if (buf[i].toInt() == 0) return true
            }
            return false
        }

        private fun collectTargetFiles(root: File): List<File> {
            val out = mutableListOf<File>()
            for (targetName in SCAN_TARGETS) {
                val target = File(root, targetName)
                require(target.exists()) { "Missing required CI hygiene scan target: $targetName" }
                if (target.isFile) {
                    if (!isBinaryFile(target)) out += target
                    continue
                }
                target.walkTopDown()
                    .onEnter { dir ->
                        val rel = dir.relativeTo(root).invariantSeparatorsPath
                        rel !in SKIP_RELATIVE_DIRS && dir.name !in SKIP_DIR_NAMES
                    }
                    .filter { it.isFile && !isBinaryFile(it) }
                    .forEach { out += it }
            }
            return out.sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        }

        internal fun parseAllowList(lines: List<String>): Pair<List<AllowEntry>, List<String>> {
            val entries = mutableListOf<AllowEntry>()
            val errors = mutableListOf<String>()
            val seen = mutableSetOf<Pair<String, String>>()
            lines.forEachIndexed { idx, raw ->
                val lineNo = idx + 1
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val parts = line.split("|").map { it.trim() }
                if (parts.size != 3) {
                    errors += "Allow-list line $lineNo must have 3 '|' fields (<rule> | <path> | <reason>): $raw"
                    return@forEachIndexed
                }
                val (rule, path, reason) = parts
                if (rule !in RULE_IDS) {
                    errors += "Allow-list line $lineNo has unknown rule '$rule'"
                }
                if (path.isEmpty() || path.startsWith("/") || "\\" in path || ".." in path.split('/')) {
                    errors += "Allow-list line $lineNo has invalid repo-relative path '$path'"
                }
                if (path.any { it in "*?[]" }) {
                    errors += "Allow-list line $lineNo uses forbidden wildcard/glob in path '$path'"
                }
                if (reason.length < MIN_REASON_LEN) {
                    errors += "Allow-list line $lineNo must state a specific reason (>= $MIN_REASON_LEN chars) for '$path'"
                }
                if (!seen.add(rule to path)) {
                    errors += "Allow-list line $lineNo duplicates ($rule, $path)"
                }
                if (rule in RULE_IDS && path.isNotEmpty()) {
                    entries += AllowEntry(rule, path, reason)
                }
            }
            return entries to errors
        }

        internal fun scanDirectory(root: File, allowListFile: File): List<String> {
            val problems = mutableListOf<String>()
            if (!allowListFile.isFile) {
                problems += "Missing allow-list file: ${allowListFile.path}"
                return problems
            }
            val (entries, parseErrors) = parseAllowList(allowListFile.readLines())
            problems += parseErrors

            val allowedCounts = mutableMapOf<Pair<String, String>, Int>()
            for (entry in entries) {
                val target = File(root, entry.path)
                if (!target.isFile) {
                    problems += "Allow-list entry points to missing file (${entry.rule}): ${entry.path}"
                } else {
                    allowedCounts[entry.rule to entry.path] = 0
                }
            }

            val hits = mutableListOf<Hit>()
            for (file in collectTargetFiles(root)) {
                val rel = file.relativeTo(root).invariantSeparatorsPath
                val lines = file.readLines()
                lines.forEachIndexed { idx, lineText ->
                    for (rule in RULES) {
                        if (rule.pattern.containsMatchIn(lineText)) {
                            val key = rule.id to rel
                            if (key in allowedCounts) {
                                allowedCounts[key] = (allowedCounts[key] ?: 0) + 1
                            } else {
                                hits += Hit(rule.id, rel, idx + 1, lineText.trim().take(120))
                            }
                        }
                    }
                }
            }

            for ((key, count) in allowedCounts.entries.sortedBy { "${it.key.first}:${it.key.second}" }) {
                if (count == 0) {
                    problems += "Stale allow-list entry (0 hits found) for (${key.first}, ${key.second})"
                }
            }
            for (hit in hits) {
                problems += "[${hit.rule}] ${hit.path}:${hit.line}: ${hit.snippet}"
            }
            return problems
        }
    }

    @Test fun repositoryMatchesNoForbiddenPatternsOutsideExplicitAllowList() {
        val root = resolveRepoRoot()
        val problems = scanDirectory(root, File(root, ALLOWLIST_FILE))
        assertTrue(
            "CI hygiene violations found:\n" + problems.joinToString("\n"),
            problems.isEmpty(),
        )
    }

    @Test fun everyHygieneRuleDetectsSyntheticViolations() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-rules").toFile()
        try {
            SCAN_TARGETS.forEach { name ->
                val f = File(tempRoot, name)
                if (name.endsWith(".md")) f.writeText("clean readme\n") else f.mkdirs()
            }
            File(tempRoot, "docs/sample.md").writeText("clean docs\n")
            File(tempRoot, "herdr-plugin/note.txt").writeText("clean plugin\n")
            File(tempRoot, "app/src/bad.txt").apply { parentFile.mkdirs() }.writeText(
                listOf(
                    "edge-" + "A" + "WS-account",
                    "box men" + "tir-one",
                    "box mini" + "pc2",
                    "dept urs" + "inus-cs",
                    "addr 10." + "0.0.19",
                    "user@gm" + "ail.com",
                    "faculty@urs" + "inus.edu",
                    "tool b" + "ill-kanban",
                    "punctuation\u2014dash",
                ).joinToString("\n") + "\n",
            )
            val allow = File(tempRoot, ALLOWLIST_FILE).apply {
                parentFile.mkdirs()
                writeText("# empty allowlist\n")
            }
            val problems = scanDirectory(tempRoot, allow)
            assertEquals(problems.joinToString("\n"), 10, problems.size)
            assertTrue(problems.count { it.startsWith("[host-names]") } == 6)
            assertTrue(problems.count { it.startsWith("[personal-email]") } == 2)
            assertTrue(problems.count { it.startsWith("[personal-prefix]") } == 1)
            assertTrue(problems.count { it.startsWith("[em-dash]") } == 1)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun allowListRejectsSilentWildcardReasonlessMissingAndStaleEntries() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-allow").toFile()
        try {
            SCAN_TARGETS.forEach { name ->
                val f = File(tempRoot, name)
                if (name.endsWith(".md")) f.writeText("clean readme\n") else f.mkdirs()
            }
            File(tempRoot, "app/src/fixture.txt").apply { parentFile.mkdirs() }.writeText("upstream text\u2014dash and mini" + "pc\n")
            val allow = File(tempRoot, ALLOWLIST_FILE).apply { parentFile.mkdirs() }

            allow.writeText(
                listOf(
                    "em-dash | app/src/*.txt | wildcard not allowed here",
                    "em-dash | app/src/fixture.txt | short",
                    "unknown-rule | app/src/fixture.txt | invalid rule id should fail",
                    "em-dash | app/src/does-not-exist.txt | missing target file fails",
                    "host-names | README.md | stale entry with zero matching lines",
                    "em-dash | app/src/fixture.txt | captured fixture preserving upstream punctuation",
                    "em-dash | app/src/fixture.txt | duplicate entry must fail validation",
                ).joinToString("\n") + "\n",
            )
            val badProblems = scanDirectory(tempRoot, allow)
            assertTrue(badProblems.any { "wildcard/glob" in it })
            assertTrue(badProblems.any { "specific reason" in it })
            assertTrue(badProblems.any { "unknown rule" in it })
            assertTrue(badProblems.any { "missing file" in it })
            assertTrue(badProblems.any { "Stale allow-list entry" in it })
            assertTrue(badProblems.any { "duplicates" in it })
            // Allowing em-dash must not suppress host-names on the same file.
            assertTrue(badProblems.any { it.startsWith("[host-names] app/src/fixture.txt:") })

            // Exact single-rule allow-list succeeds once the unallowed host-names violation is fixed.
            File(tempRoot, "app/src/fixture.txt").writeText("upstream text\u2014dash only\n")
            allow.writeText("em-dash | app/src/fixture.txt | captured fixture preserving upstream punctuation\n")
            val okProblems = scanDirectory(tempRoot, allow)
            assertTrue(okProblems.joinToString("\n"), okProblems.isEmpty())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
