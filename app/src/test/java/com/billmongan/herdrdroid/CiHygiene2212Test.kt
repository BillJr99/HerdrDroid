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
        val line: Int,
        val count: Int,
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
        private val ALLOWLISTABLE_RULES: Set<String> = setOf("em-dash")
        private const val ALLOWED_FIXTURE_PREFIX = "app/src/test/"
        private const val TMP_LAUNCHER_PATH = "app/src/main/assets/tmp_pane.py"
        private const val RESERVED_LAUNCHER_DECLARATION =
            "NEVER_OPEN = {\"copilot\", \"opencode-private\", \"hermes\", \"mini" + "pc\"}"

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

        private fun collectTargetFiles(root: File): Pair<List<File>, List<String>> {
            val out = mutableListOf<File>()
            val errors = mutableListOf<String>()
            for (targetName in SCAN_TARGETS) {
                val target = File(root, targetName)
                if (!target.exists()) {
                    errors += "Missing required CI hygiene scan target: $targetName"
                    continue
                }
                val found = if (target.isFile) {
                    if (!isBinaryFile(target)) listOf(target) else emptyList()
                } else {
                    target.walkTopDown()
                        .onEnter { dir ->
                            val rel = dir.relativeTo(root).invariantSeparatorsPath
                            rel !in SKIP_RELATIVE_DIRS && dir.name !in SKIP_DIR_NAMES
                        }
                        .filter { it.isFile && !isBinaryFile(it) }
                        .toList()
                }
                if (found.isEmpty()) {
                    errors += "Scan root '$targetName' contains zero eligible text files"
                } else {
                    out += found
                }
            }
            return out.sortedBy { it.relativeTo(root).invariantSeparatorsPath } to errors
        }

        internal fun parseAllowList(lines: List<String>): Pair<List<AllowEntry>, List<String>> {
            val entries = mutableListOf<AllowEntry>()
            val errors = mutableListOf<String>()
            val seen = mutableSetOf<Triple<String, String, Int>>()
            lines.forEachIndexed { idx, raw ->
                val lineNo = idx + 1
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val parts = line.split("|").map { it.trim() }
                if (parts.size != 5) {
                    errors += "Allow-list line $lineNo must have 5 '|' fields (<rule> | <path> | <line> | <count> | <reason>): $raw"
                    return@forEachIndexed
                }
                val (rule, path, lineStr, countStr, reason) = parts
                if (rule !in RULE_IDS) {
                    errors += "Allow-list line $lineNo has unknown rule '$rule'"
                } else if (rule !in ALLOWLISTABLE_RULES) {
                    errors += "Allow-list line $lineNo forbids allow-listing privacy rule '$rule'"
                }
                if (path.isEmpty() || path.startsWith("/") || "\\" in path || ".." in path.split('/')) {
                    errors += "Allow-list line $lineNo has invalid repo-relative path '$path'"
                }
                if (path.any { it in "*?[]" }) {
                    errors += "Allow-list line $lineNo uses forbidden wildcard/glob in path '$path'"
                }
                if (rule in ALLOWLISTABLE_RULES && !path.startsWith(ALLOWED_FIXTURE_PREFIX)) {
                    errors += "Allow-list line $lineNo may only allow-list approved fixture paths under $ALLOWED_FIXTURE_PREFIX: '$path'"
                }
                val targetLine = lineStr.toIntOrNull()
                if (targetLine == null || targetLine < 1) {
                    errors += "Allow-list line $lineNo has invalid line number '$lineStr'"
                }
                val expectedCount = countStr.toIntOrNull()
                if (expectedCount == null || expectedCount < 1) {
                    errors += "Allow-list line $lineNo has invalid occurrence count '$countStr'"
                }
                if (reason.length < MIN_REASON_LEN) {
                    errors += "Allow-list line $lineNo must state a specific reason (>= $MIN_REASON_LEN chars) for '$path'"
                }
                if (targetLine != null && !seen.add(Triple(rule, path, targetLine))) {
                    errors += "Allow-list line $lineNo duplicates ($rule, $path, $targetLine)"
                }
                if (rule in ALLOWLISTABLE_RULES && path.startsWith(ALLOWED_FIXTURE_PREFIX) &&
                    targetLine != null && targetLine >= 1 && expectedCount != null && expectedCount >= 1
                ) {
                    entries += AllowEntry(rule, path, targetLine, expectedCount, reason)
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

            val (files, rootErrors) = collectTargetFiles(root)
            problems += rootErrors

            val expectedCounts = mutableMapOf<Triple<String, String, Int>, Int>()
            val observedCounts = mutableMapOf<Triple<String, String, Int>, Int>()
            for (entry in entries) {
                val target = File(root, entry.path)
                if (!target.isFile) {
                    problems += "Allow-list entry points to missing file (${entry.rule}): ${entry.path}"
                } else {
                    val key = Triple(entry.rule, entry.path, entry.line)
                    expectedCounts[key] = entry.count
                    observedCounts[key] = 0
                }
            }

            val hits = mutableListOf<Hit>()
            for (file in files) {
                val rel = file.relativeTo(root).invariantSeparatorsPath
                val lines = file.readLines()
                lines.forEachIndexed { idx, lineText ->
                    val lineNo = idx + 1
                    for (rule in RULES) {
                        val matchCount = rule.pattern.findAll(lineText).count()
                        // The launcher must name reserved agents to refuse opening them.
                        if (rule.id == "host-names" && matchCount == 1 &&
                            rel == TMP_LAUNCHER_PATH && lineText == RESERVED_LAUNCHER_DECLARATION
                        ) continue
                        if (matchCount > 0) {
                            val key = Triple(rule.id, rel, lineNo)
                            val expected = expectedCounts[key]
                            if (expected == null) {
                                hits += Hit(rule.id, rel, lineNo, lineText.trim().take(120))
                            } else {
                                observedCounts[key] = matchCount
                                if (matchCount != expected) {
                                    problems += "[${rule.id}] $rel:$lineNo: found $matchCount match(es), allow-list approves exactly $expected: ${lineText.trim().take(120)}"
                                }
                            }
                        }
                    }
                }
            }

            for ((key, count) in observedCounts.entries.sortedBy { "${it.key.first}:${it.key.second}:${it.key.third}" }) {
                if (count == 0) {
                    problems += "Stale allow-list entry (0 hits found) for (${key.first}, ${key.second}:${key.third})"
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

    @Test fun everyHygieneRuleDetectsSyntheticViolationsAcrossEveryScanRoot() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-rules").toFile()
        try {
            SCAN_TARGETS.forEach { name ->
                val f = File(tempRoot, name)
                if (name.endsWith(".md")) f.writeText("readme addr 10." + "0.0.19\n") else f.mkdirs()
            }
            File(tempRoot, "docs/sample.md").writeText("docs user@gm" + "ail.com\n")
            File(tempRoot, "herdr-plugin/note.txt").writeText("plugin b" + "ill-kanban and punctuation\u2014dash\n")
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
            assertEquals(problems.joinToString("\n"), 14, problems.size)
            assertTrue(problems.count { it.startsWith("[host-names]") } == 7)
            assertTrue(problems.count { it.startsWith("[personal-email]") } == 3)
            assertTrue(problems.count { it.startsWith("[personal-prefix]") } == 2)
            assertTrue(problems.count { it.startsWith("[em-dash]") } == 2)
            assertTrue(problems.any { "] README.md:" in it })
            assertTrue(problems.any { "] docs/sample.md:" in it })
            assertTrue(problems.any { "] herdr-plugin/note.txt:" in it })
            assertTrue(problems.any { "] app/src/bad.txt:" in it })
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun emptyOrExcludedScanRootIsRejected() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-empty-root").toFile()
        try {
            File(tempRoot, "README.md").writeText("clean readme\n")
            File(tempRoot, "app/src/clean.txt").apply { parentFile.mkdirs() }.writeText("clean app\n")
            File(tempRoot, "docs").mkdirs() // empty dir
            File(tempRoot, "herdr-plugin/__pycache__/ignored.txt").apply { parentFile.mkdirs() }.writeText("ignored\n")
            File(tempRoot, "herdr-plugin/binary.png").writeBytes(byteArrayOf(0, 1, 2, 3))
            val allow = File(tempRoot, ALLOWLIST_FILE).apply {
                parentFile.mkdirs()
                writeText("# empty allowlist\n")
            }
            val problems = scanDirectory(tempRoot, allow)
            assertTrue(problems.joinToString("\n"), problems.any { "Scan root 'docs' contains zero eligible text files" in it })
            assertTrue(problems.joinToString("\n"), problems.any { "Scan root 'herdr-plugin' contains zero eligible text files" in it })
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun reservedAgentExceptionRequiresExactLauncherDeclarationAndPath() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-launcher").toFile()
        try {
            val declaration = "NEVER_OPEN = {\"copilot\", \"opencode-private\", \"hermes\", \"mini" + "pc\"}"
            val launcher = File(tempRoot, "app/src/main/assets/tmp_pane.py").apply { parentFile.mkdirs() }
            launcher.writeText("$declaration\n")
            File(tempRoot, "README.md").writeText("clean readme\n")
            File(tempRoot, "docs/sample.md").apply { parentFile.mkdirs() }.writeText("clean docs\n")
            File(tempRoot, "herdr-plugin/note.txt").apply { parentFile.mkdirs() }.writeText("clean plugin\n")
            val allow = File(tempRoot, ALLOWLIST_FILE).apply {
                parentFile.mkdirs()
                writeText("# empty allowlist\n")
            }
            assertEquals(emptyList<String>(), scanDirectory(tempRoot, allow))

            launcher.appendText("$declaration # unrelated mini" + "pc\n")
            launcher.appendText(declaration.replace("NEVER_OPEN", "OTHER_LIST") + "\n")
            File(tempRoot, "docs/sample.md").writeText("$declaration\n")
            val violations = scanDirectory(tempRoot, allow)
            assertEquals(violations.joinToString("\n"), 3, violations.size)
            assertTrue(violations.any { it.startsWith("[host-names] app/src/main/assets/tmp_pane.py:2:") })
            assertTrue(violations.any { it.startsWith("[host-names] app/src/main/assets/tmp_pane.py:3:") })
            assertTrue(violations.any { it.startsWith("[host-names] docs/sample.md:1:") })
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun allowListRejectsPrivacyRulesNonFixturesWildcardsAndExtraOccurrences() {
        val tempRoot = Files.createTempDirectory("ci-hygiene-allow").toFile()
        try {
            File(tempRoot, "README.md").writeText("clean readme\n")
            File(tempRoot, "docs/sample.md").apply { parentFile.mkdirs() }.writeText("clean docs\n")
            File(tempRoot, "herdr-plugin/note.txt").apply { parentFile.mkdirs() }.writeText("clean plugin\n")
            val fixture = File(tempRoot, "app/src/test/fixture.txt").apply {
                parentFile.mkdirs()
                writeText("upstream text\u2014dash and mini" + "pc\n")
            }
            val allow = File(tempRoot, ALLOWLIST_FILE).apply { parentFile.mkdirs() }

            allow.writeText(
                listOf(
                    "em-dash | app/src/test/*.txt | 1 | 1 | wildcard not allowed here",
                    "em-dash | app/src/test/fixture.txt | 1 | 1 | short",
                    "unknown-rule | app/src/test/fixture.txt | 1 | 1 | invalid rule id should fail",
                    "host-names | app/src/test/fixture.txt | 1 | 1 | privacy rules can never be allow-listed",
                    "em-dash | README.md | 1 | 1 | non-fixture paths cannot be allow-listed",
                    "em-dash | app/src/test/does-not-exist.txt | 1 | 1 | missing target file fails",
                    "em-dash | app/src/test/clean.txt | 9 | 1 | stale entry with zero matching lines",
                    "em-dash | app/src/test/fixture.txt | 1 | 1 | captured fixture preserving upstream punctuation",
                    "em-dash | app/src/test/fixture.txt | 1 | 1 | duplicate entry must fail validation",
                ).joinToString("\n") + "\n",
            )
            File(tempRoot, "app/src/test/clean.txt").writeText("clean fixture\n")
            val badProblems = scanDirectory(tempRoot, allow)
            assertTrue(badProblems.any { "wildcard/glob" in it })
            assertTrue(badProblems.any { "specific reason" in it })
            assertTrue(badProblems.any { "unknown rule" in it })
            assertTrue(badProblems.any { "forbids allow-listing privacy rule 'host-names'" in it })
            assertTrue(badProblems.any { "approved fixture paths" in it })
            assertTrue(badProblems.any { "missing file" in it })
            assertTrue(badProblems.any { "Stale allow-list entry" in it })
            assertTrue(badProblems.any { "duplicates" in it })
            // Allowing em-dash must not suppress host-names on the same file.
            assertTrue(badProblems.any { it.startsWith("[host-names] app/src/test/fixture.txt:") })

            // Exact single-occurrence allow-list succeeds once unallowed host-names text is removed.
            fixture.writeText("upstream text\u2014dash only\n")
            allow.writeText("em-dash | app/src/test/fixture.txt | 1 | 1 | captured fixture preserving upstream punctuation\n")
            val okProblems = scanDirectory(tempRoot, allow)
            assertTrue(okProblems.joinToString("\n"), okProblems.isEmpty())

            // Adding a second em-dash on the same line OR on a new line in the same file still fails.
            fixture.writeText("upstream text\u2014dash\u2014extra\nsecond\u2014line\n")
            val extraProblems = scanDirectory(tempRoot, allow)
            assertTrue(extraProblems.joinToString("\n"), extraProblems.any { "app/src/test/fixture.txt:1: found 2 match(es), allow-list approves exactly 1" in it })
            assertTrue(extraProblems.joinToString("\n"), extraProblems.any { it.startsWith("[em-dash] app/src/test/fixture.txt:2:") })
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
