package com.billmongan.herdrdroid.herdr

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 2.2.12 Claude question corpus (Bill: "Claude is still having a hard time parsing question cards").
 * Every capture under resources/claudecorpus/<case>/<name>.* (Claude Code 2.1.332, AskUserQuestion in 1 to 4
 * questions, single and multiSelect, long questions and labels, previews, header chips, focus on Other and Chat,
 * the Submit review, plan approval, a Bash permission, folder trust, and live captures of the claude pane) goes
 * through the app's full card gate: detectPrompt(styled visible read).forCard(), questionRead(...),
 * cardRegion(...), menuKeys(...), Choice.description, and Prompt.preview. ANSWER: an answerable card whose
 * labels (checkbox prefix removed), descriptions, preview, selected focus, question, multi flag, header chips,
 * confirmation read, region check, and keys for every choice match the screen. REVIEW: terminal review only
 * (part of the question or the options is off screen). NONE: no card.
 *
 * KNOWN_GAPS is a ratchet: each entry is a capture the parser gets wrong today, with the reason. Fix one, then
 * delete its entry; the test fails if a listed capture starts passing (so the list shrinks) or an unlisted one
 * starts failing (a regression).
 */
class ClaudeCorpusCensus2212Test {
    private data class Expect(
        val kind: String,
        val question: String?,
        val contains: String?,
        val labels: List<String>,
        val multi: Boolean,
        val headers: List<String>,
        val descriptions: List<String?> = emptyList(),
        val previewContains: String? = null,
        val unnumberedMenu: Boolean = false,
        val expectComplete: Boolean = labels != listOf("Submit answers", "Cancel"),
    )
    private val root: File = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())
    private fun norm(s: String?) = (s ?: "").replace(Regex("\\s+"), " ").trim()
    private fun box(s: String) = s.replace(Regex("^(\\[[ xX✓✔]]|[☐☒✔✓☑◉○●◯])\\s+"), "").trim()

    private fun check(e: Expect, text: String, blocked: Boolean): String? {
        val c = detectPrompt(text, blocked, "claude")?.forCard()
        if (e.kind == "NONE") return if (c == null) null else "expected no card, got a card"
        if (c == null) return "expected ${e.kind}, got no card"
        if (e.kind == "REVIEW") return if (c.terminalReview && c.choices.isEmpty()) null else "expected review-only, got ${c.choices.size} options"
        if (c.terminalReview || c.choices.isEmpty()) return "expected answerable, got review or fallback"
        val labels = c.choices.map { box(norm(it.label)) }
        if (labels != e.labels) return "labels $labels != ${e.labels}"
        if (e.question != null && norm(c.question) != e.question) return "question '${norm(c.question).take(60)}' != expected"
        if (e.contains != null) {
            val all = norm((listOf(c.question) + c.shownParts().blocks.map { it.text }).joinToString(" "))
            if (e.contains !in all) return "question text missing '${e.contains}'"
        }
        if (c.multi != e.multi) return "multi ${c.multi} != ${e.multi}"
        if (e.headers.isNotEmpty()) {
            val tabs = c.shownParts().tabs.filter { !it.submit }.map { it.title }
            if (tabs != e.headers) return "headers $tabs != ${e.headers}"
        }
        if (c.selected == null) return "selected focus is null"
        val qr = questionRead(text, c, "claude", null, blocked)
        if (!qr.topped || qr.refused) return "questionRead not topped or refused (topped=${qr.topped}, refused=${qr.refused})"
        if (e.expectComplete && !qr.complete) return "questionRead not complete"
        if (!e.unnumberedMenu && cardRegion(text, c) == null) return "cardRegion is null"
        for (choice in c.choices) {
            if (menuKeys(c, choice) == null) return "menuKeys is null for '${choice.label}'"
        }
        val actualDescs = c.choices.map { it.description?.let(::norm) }
        if (e.descriptions.isNotEmpty()) {
            if (actualDescs != e.descriptions) return "descriptions $actualDescs != ${e.descriptions}"
        } else if (actualDescs.any { it != null }) {
            return "unexpected descriptions $actualDescs"
        }
        if (e.previewContains != null) {
            val prev = c.preview ?: return "expected preview containing '${e.previewContains}', got null"
            if (e.previewContains !in prev) return "preview missing '${e.previewContains}': '$prev'"
        } else if (c.preview != null) {
            return "unexpected preview '${c.preview}'"
        }
        return null
    }

    private fun read(capture: String): Pair<String, Boolean> {
        val base = File(root, capture).path
        val ansi = File("$base.visible.ansi")
        val text = if (ansi.isFile) ansi.readText() else File("$base.visible.txt").readText()
        val status = File("$base.size").takeIf { it.isFile }?.readLines()?.getOrNull(1)?.trim()
        return text to (status?.let { it == "blocked" } ?: true)
    }

    @Test fun census() {
        val bad = mutableListOf<String>()
        for ((capture, e) in EXPECT) {
            val (text, blocked) = read(capture)
            val why = check(e, text, blocked)
            val known = KNOWN_GAPS[capture]
            when {
                why != null && known == null -> bad += "REGRESSION $capture: $why"
                why == null && known != null -> bad += "FIXED (delete from KNOWN_GAPS) $capture"
                why != null -> println("known gap $capture: $why")
            }
        }
        val listed = File(root, ".").walkTopDown().filter { it.isFile && it.name.endsWith(".visible.txt") }
            .map { it.relativeTo(root).path.removeSuffix(".visible.txt") }.toSet()
        (listed - EXPECT.keys).forEach { bad += "capture without an expectation: $it" }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }

    @Test fun plainCaptureCensus() {
        val bad = mutableListOf<String>()
        for ((capture, e) in EXPECT) {
            if (e.kind != "ANSWER") continue
            val base = File(root, capture).path
            val plainFile = File("$base.visible.txt")
            if (!plainFile.isFile) continue
            val (_, blocked) = read(capture)
            val why = check(e, plainFile.readText(), blocked)
            if (why != null) bad += "PLAIN $capture: $why"
        }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }

    @Test fun nearEdgeSingleRowLabelKeepsGreyDescriptionOnStyledRead() {
        val label1 = "Configure profile behavior without extra prompts."
        // 60-col screen, rule width 58: "❯ 1. " (5) + 49 chars = 54 cols; "Lazy." (5) => 54+1+5=60 >= 56 on plain heuristic.
        org.junit.Assert.assertEquals(54, "❯ 1. $label1".length)
        val raw = listOf(
            "─".repeat(58),
            "←  \u001B[38;5;15m\u001B[48;5;153m ☐ Choice \u001B[39m\u001B[49m  ☐ Submit  →",
            "",
            "Which mode should apply?",
            "",
            "\u001B[39m❯ 1. $label1\u001B[39m",
            "     \u001B[90mLazy.\u001B[39m",
            "  2. Keep existing settings",
            "     \u001B[90mStay put.\u001B[39m",
            "  3. Type something.",
            "  4. Chat about this",
            "",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        ).joinToString("\n")
        // Plain path hits the wrap-width heuristic because "Lazy." fits inside the 56..60 threshold:
        val plainPrompt = detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(raw)), true, "claude")!!.forCard()
        org.junit.Assert.assertTrue(plainPrompt.choices[0].label.endsWith("Lazy."))
        // Sanitized styled path uses grey ANSI styling and keeps the description separate:
        val styled = sanitizeStyledLivePaneText(raw)
        val styledPrompt = detectPrompt(styled, true, "claude")!!.forCard()
        org.junit.Assert.assertEquals(label1, styledPrompt.choices[0].label)
        org.junit.Assert.assertEquals("Lazy.", styledPrompt.choices[0].description)
        org.junit.Assert.assertEquals("Keep existing settings", styledPrompt.choices[1].label)
        org.junit.Assert.assertEquals("Stay put.", styledPrompt.choices[1].description)
    }

    private companion object {
        private const val LONG_DESC_TAIL =
            "This option is described at length on purpose, so that the description wraps across several rows at narrow widths and the parser has to join the wrapped pieces back into one description without losing words."
        private val D_4OPT = listOf("One pass.", "Lazy.", "Shim.", "Clean slate.", null, null)
        private val D_BASIC = listOf("Matches the existing theme.", "Signals success more strongly.", "Stands out on dark backgrounds.", null, null)
        private val D_LONGQ = listOf("Fast; watch the 12 GB size.", "Slow but always clean.", "Needs a small cache server.", null, null)
        private val D_MULTI_LONG = listOf("Prune. $LONG_DESC_TAIL", "Scan. $LONG_DESC_TAIL", "Mail. $LONG_DESC_TAIL", null, null)
        private val D_MULTI = listOf("About 4 minutes.", "About 40 seconds.", "Needs the network.", "Needs an emulator.", null, null)
        private val D_Q2_T1 = listOf("The current release candidate.", "Next release.", null, null)
        private val D_Q2_T2 = listOf("Pixel image.", "Pixel image.", "Preview image.", null, null)
        private val D_Q2_PRE_T2 = listOf("Relative times.", "Hide them.", null, null)
        private val D_Q3_T1 = listOf("Scroll. $LONG_DESC_TAIL", "Expand. $LONG_DESC_TAIL", "Terminal. $LONG_DESC_TAIL", null, null)
        private val D_Q3_T2 = listOf("Heads-up. $LONG_DESC_TAIL", "Silent. $LONG_DESC_TAIL", null, null)
        private val D_Q3_T3 = listOf("Agent. $LONG_DESC_TAIL", "Time. $LONG_DESC_TAIL", "Folder. $LONG_DESC_TAIL", null, null)
        private val D_Q4_T2 = listOf("12 sp", "14 sp", "16 sp", "20 sp", null, null)
        private val D_Q4_T4 = listOf("Short buzz on answer.", "No vibration.", null, null)

        val EXPECT: Map<String, Expect> = linkedMapOf(
            "live/live-20261128-175503-ec0d402d55" to Expect("ANSWER", null, "Do you want to proceed?", listOf("Yes", "No"), false, listOf()),
            "neg-invalid-tool/t1-134" to Expect("NONE", null, null, listOf(), false, listOf()),
            "neg-invalid-tool/t1-60" to Expect("NONE", null, null, listOf(), false, listOf()),
            "neg-invalid-tool/t1-60x21" to Expect("NONE", null, null, listOf(), false, listOf()),
            "perm-bash/t1-134" to Expect("ANSWER", null, "Do you want to proceed?", listOf("Yes", "No"), false, listOf()),
            "perm-bash/t1-60" to Expect("ANSWER", null, "Do you want to proceed?", listOf("Yes", "No"), false, listOf()),
            "perm-bash/t1-60x21" to Expect("ANSWER", null, "Do you want to proceed?", listOf("Yes", "No"), false, listOf()),
            "plan-approval/focus3-134" to Expect("ANSWER", null, "Would you like to proceed?", listOf("Yes, and use auto mode", "Yes, manually approve edits", "Tell Claude what to change"), false, listOf()),
            "plan-approval/t1-134" to Expect("ANSWER", null, "Would you like to proceed?", listOf("Yes, and use auto mode", "Yes, manually approve edits", "Tell Claude what to change"), false, listOf()),
            "plan-approval/t1-60" to Expect("ANSWER", null, "Would you like to proceed?", listOf("Yes, and use auto mode", "Yes, manually approve edits", "Tell Claude what to change"), false, listOf()),
            "plan-approval/t1-60x21" to Expect("ANSWER", null, "Would you like to proceed?", listOf("Yes, and use auto mode", "Yes, manually approve edits", "Tell Claude what to change"), false, listOf()),
            "q1-4opt-longlabels/t1-134" to Expect("ANSWER", "Which migration path should we take for the settings store?", null, listOf("Migrate every stored profile to the new schema in one pass at startup", "Migrate lazily, one profile at a time, when each profile is first opened", "Keep the old schema and add a compatibility shim around every read", "Export everything to JSON, wipe the store and re-import it (Recommended)", "Type something.", "Chat about this"), false, listOf("Migration"), descriptions = D_4OPT),
            "q1-4opt-longlabels/t1-60" to Expect("ANSWER", "Which migration path should we take for the settings store?", null, listOf("Migrate every stored profile to the new schema in one pass at startup", "Migrate lazily, one profile at a time, when each profile is first opened", "Keep the old schema and add a compatibility shim around every read", "Export everything to JSON, wipe the store and re-import it (Recommended)", "Type something.", "Chat about this"), false, listOf("Migration"), descriptions = D_4OPT),
            "q1-4opt-longlabels/t1-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q1-basic/focus-chat-134" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q1-basic/focus-other-134" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q1-basic/focus2-134" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q1-basic/t1-134" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q1-basic/t1-60" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q1-basic/t1-60x21" to Expect("ANSWER", "Which color should the status badge use?", null, listOf("Blue (Recommended)", "Green", "Orange", "Type something.", "Chat about this"), false, listOf("Color"), descriptions = D_BASIC),
            "q5-heading-numbered/t1-wide" to Expect("ANSWER", null, "## Matching partnerships 1. Look at the course time(s) for the request.", listOf("Operations Notes.md (Recommended)", "Program Essentials.docx", "Partnership Expectations.docx", "Type something.", "Chat about this"), false, listOf("OPS notes"), descriptions = listOf("Append the 'Matching partnerships' section to OPS Operations Notes.md on X (keep a backup copy first, then verify by reading it back).", "Add it as a section in OPS Consultant Program Essentials.docx instead (backup first; formatting kept).", "Add it to OPS Partnership Expectations.docx instead (backup first; formatting kept).", null, null)),
            "q1-longq/t1-134" to Expect("ANSWER", "Before I change the release pipeline, I need one decision from you: which build cache strategy should the nightly job use (it currently takes about 47 minutes, and 31 of those are spent re-downloading dependencies)? Option A keeps the Gradle cache in a named volume called hd_cache_v2, which is fast but can grow past 12 GB. Option B rebuilds from scratch every night, which is slow but always clean. Option C uses a remote cache keyed by the lockfile hash (see build.gradle.kts, line 118: `buildCache { remote<HttpBuildCache>() }`), which needs a small server. Note: whatever you pick, the weekly full rebuild (Sundays at 03:00) stays as it is. Which one?", null, listOf("Named volume (Recommended)", "Rebuild nightly", "Remote cache", "Type something.", "Chat about this"), false, listOf("Cache"), descriptions = D_LONGQ),
            "q1-longq/t1-60" to Expect("ANSWER", "Before I change the release pipeline, I need one decision from you: which build cache strategy should the nightly job use (it currently takes about 47 minutes, and 31 of those are spent re-downloading dependencies)? Option A keeps the Gradle cache in a named volume called hd_cache_v2, which is fast but can grow past 12 GB. Option B rebuilds from scratch every night, which is slow but always clean. Option C uses a remote cache keyed by the lockfile hash (see build.gradle.kts, line 118: `buildCache { remote<HttpBuildCache>() }`), which needs a small server. Note: whatever you pick, the weekly full rebuild (Sundays at 03:00) stays as it is. Which one?", null, listOf("Named volume (Recommended)", "Rebuild nightly", "Remote cache", "Type something.", "Chat about this"), false, listOf("Cache"), descriptions = D_LONGQ),
            "q1-longq/t1-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q1-multi-longq-longlabels/t1-134" to Expect("ANSWER", "Before I change the release pipeline, I need one decision from you: which build cache strategy should the nightly job use (it currently takes about 47 minutes, and 31 of those are spent re-downloading dependencies)? Option A keeps the Gradle cache in a named volume called hd_cache_v2, which is fast but can grow past 12 GB. Option B rebuilds from scratch every night, which is slow but always clean. Option C uses a remote cache keyed by the lockfile hash (see build.gradle.kts, line 118: `buildCache { remote<HttpBuildCache>() }`), which needs a small server. Note: whatever you pick, the weekly full rebuild (Sundays at 03:00) stays as it is. Which of these should also apply (pick any)?", null, listOf("Also prune cache entries older than thirty days on every Sunday run", "Also upload the build scan to the internal dashboard after each run", "Also mail a short summary to the release channel when the job fails", "Type something", "Chat about this"), true, listOf("Extras"), descriptions = D_MULTI_LONG),
            "q1-multi-longq-longlabels/t1-60" to Expect("ANSWER", "Before I change the release pipeline, I need one decision from you: which build cache strategy should the nightly job use (it currently takes about 47 minutes, and 31 of those are spent re-downloading dependencies)? Option A keeps the Gradle cache in a named volume called hd_cache_v2, which is fast but can grow past 12 GB. Option B rebuilds from scratch every night, which is slow but always clean. Option C uses a remote cache keyed by the lockfile hash (see build.gradle.kts, line 118: `buildCache { remote<HttpBuildCache>() }`), which needs a small server. Note: whatever you pick, the weekly full rebuild (Sundays at 03:00) stays as it is. Which of these should also apply (pick any)?", null, listOf("Also prune cache entries older than thirty days on every Sunday run", "Also upload the build scan to the internal dashboard after each run", "Also mail a short summary to the release channel when the job fails", "Type something", "Chat about this"), true, listOf("Extras"), descriptions = D_MULTI_LONG),
            "q1-multi-longq-longlabels/t1-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q1-multi-longq-longlabels/toggled2-134" to Expect("ANSWER", "Before I change the release pipeline, I need one decision from you: which build cache strategy should the nightly job use (it currently takes about 47 minutes, and 31 of those are spent re-downloading dependencies)? Option A keeps the Gradle cache in a named volume called hd_cache_v2, which is fast but can grow past 12 GB. Option B rebuilds from scratch every night, which is slow but always clean. Option C uses a remote cache keyed by the lockfile hash (see build.gradle.kts, line 118: `buildCache { remote<HttpBuildCache>() }`), which needs a small server. Note: whatever you pick, the weekly full rebuild (Sundays at 03:00) stays as it is. Which of these should also apply (pick any)?", null, listOf("Also prune cache entries older than thirty days on every Sunday run", "Also upload the build scan to the internal dashboard after each run", "Also mail a short summary to the release channel when the job fails", "Type something", "Chat about this"), true, listOf("Extras"), descriptions = D_MULTI_LONG),
            "q1-multi/focus-after-next-134" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/focus-next-134" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/focus-other-134" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/t1-134" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/t1-60" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/t1-60x21" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-multi/toggled-134" to Expect("ANSWER", "Which checks should run before every push?", null, listOf("Unit tests", "Lint", "Link check", "Screenshot diff", "Type something", "Chat about this"), true, listOf("Checks"), descriptions = D_MULTI),
            "q1-nodesc-2opt/focus-other-134" to Expect("ANSWER", "Proceed with the dry run?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Confirm")),
            "q1-nodesc-2opt/t1-134" to Expect("ANSWER", "Proceed with the dry run?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Confirm")),
            "q1-nodesc-2opt/t1-60" to Expect("ANSWER", "Proceed with the dry run?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Confirm")),
            "q1-nodesc-2opt/t1-60x21" to Expect("ANSWER", "Proceed with the dry run?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Confirm")),
            "q1-preview-multiline/focus3-134" to Expect("ANSWER", "Which retry helper should I add?", null, listOf("Loop (Recommended)", "Flow", "Library", "Chat about this"), false, listOf("Retry"), previewContains = """val r = Retry.of("net", cfg)"""),
            "q1-preview-multiline/t1-134" to Expect("ANSWER", "Which retry helper should I add?", null, listOf("Loop (Recommended)", "Flow", "Library", "Chat about this"), false, listOf("Retry"), previewContains = "fun <T> retry(n: Int"),
            "q1-preview-multiline/t1-60" to Expect("ANSWER", "Which retry helper should I add?", null, listOf("Loop (Recommended)", "Flow", "Library", "Chat about this"), false, listOf("Retry"), previewContains = "val r ="),
            "q1-preview-multiline/t1-60x21" to Expect("ANSWER", "Which retry helper should I add?", null, listOf("Loop (Recommended)", "Flow", "Library", "Chat about this"), false, listOf("Retry"), previewContains = "val r ="),
            "q1-preview-short/focus-chat-134" to Expect("ANSWER", "Which log line format should we use?", null, listOf("Compact", "Verbose", "JSON", "Chat about this"), false, listOf("Log format"), previewContains = """{"t":"12:01","ok":true}"""),
            "q1-preview-short/focus2-134" to Expect("ANSWER", "Which log line format should we use?", null, listOf("Compact", "Verbose", "JSON", "Chat about this"), false, listOf("Log format"), previewContains = "12:01 [job=nightly] OK build 2.2.12 (47m)"),
            "q1-preview-short/t1-134" to Expect("ANSWER", "Which log line format should we use?", null, listOf("Compact", "Verbose", "JSON", "Chat about this"), false, listOf("Log format"), previewContains = "12:01 OK build 2.2.12"),
            "q1-preview-short/t1-60" to Expect("ANSWER", "Which log line format should we use?", null, listOf("Compact", "Verbose", "JSON", "Chat about this"), false, listOf("Log format"), previewContains = "12:01 [job=nightly]"),
            "q1-preview-short/t1-60x21" to Expect("ANSWER", "Which log line format should we use?", null, listOf("Compact", "Verbose", "JSON", "Chat about this"), false, listOf("Log format"), previewContains = "12:01 [job=nightly]"),
            "q2-mixed/submit-after-toggle-134" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t1-134" to Expect("ANSWER", "Which branch should the fix land on?", null, listOf("release/2.2.12 (Recommended)", "main", "Type something.", "Chat about this"), false, listOf("Branch", "Platforms"), descriptions = D_Q2_T1),
            "q2-mixed/t1-60" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t1-60x21" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t2-134" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t2-60" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t2-60x21" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t2-focus-next-134" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t2-toggled-134" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t3-134" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Branch", "Platforms")),
            "q2-mixed/t3-60" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-mixed/t3-60x21" to Expect("ANSWER", "Which platforms should the smoke test cover?", null, listOf("Android 14", "Android 15", "Android 16", "Type something", "Chat about this"), true, listOf("Branch", "Platforms"), descriptions = D_Q2_T2),
            "q2-preview/t1-134" to Expect("ANSWER", "Which header layout?", null, listOf("Title only", "Title and badge", "Chat about this"), false, listOf("Header", "Times"), previewContains = "HerdrDroid"),
            "q2-preview/t1-60" to Expect("ANSWER", "Which header layout?", null, listOf("Title only", "Title and badge", "Chat about this"), false, listOf("Header", "Times"), previewContains = "HerdrDroid"),
            "q2-preview/t1-60x21" to Expect("ANSWER", "Which header layout?", null, listOf("Title only", "Title and badge", "Chat about this"), false, listOf("Header", "Times"), previewContains = "HerdrDroid"),
            "q2-preview/t2-134" to Expect("ANSWER", "Show timestamps?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Header", "Times"), descriptions = D_Q2_PRE_T2),
            "q2-preview/t2-60" to Expect("ANSWER", "Show timestamps?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Header", "Times"), descriptions = D_Q2_PRE_T2),
            "q2-preview/t2-60x21" to Expect("ANSWER", "Show timestamps?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Header", "Times"), descriptions = D_Q2_PRE_T2),
            "q2-preview/t3-134" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Header", "Times")),
            "q2-preview/t3-60" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Header", "Times")),
            "q2-preview/t3-60x21" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Header", "Times")),
            "q3-longdesc/t1-134" to Expect("ANSWER", "How should cards show long questions?", null, listOf("Scroll inside the card", "Expand on tap", "Open the terminal", "Type something.", "Chat about this"), false, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T1),
            "q3-longdesc/t1-60" to Expect("ANSWER", "How should cards show long questions?", null, listOf("Scroll inside the card", "Expand on tap", "Open the terminal", "Type something.", "Chat about this"), false, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T1),
            "q3-longdesc/t1-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q3-longdesc/t1-focus3-134" to Expect("ANSWER", "How should cards show long questions?", null, listOf("Scroll inside the card", "Expand on tap", "Open the terminal", "Type something.", "Chat about this"), false, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T1),
            "q3-longdesc/t2-134" to Expect("ANSWER", "Which notification style do you prefer?", null, listOf("Heads-up", "Silent", "Type something.", "Chat about this"), false, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T2),
            "q3-longdesc/t2-60" to Expect("ANSWER", "Which notification style do you prefer?", null, listOf("Heads-up", "Silent", "Type something.", "Chat about this"), false, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T2),
            "q3-longdesc/t2-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q3-longdesc/t3-134" to Expect("ANSWER", "Which extra details should a card carry?", null, listOf("Agent name", "Elapsed time", "Working folder", "Type something", "Chat about this"), true, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T3),
            "q3-longdesc/t3-60" to Expect("ANSWER", "Which extra details should a card carry?", null, listOf("Agent name", "Elapsed time", "Working folder", "Type something", "Chat about this"), true, listOf("Layout", "Notify", "Details"), descriptions = D_Q3_T3),
            "q3-longdesc/t3-60x21" to Expect("REVIEW", null, null, listOf(), false, listOf()),
            "q3-longdesc/t4-134" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Layout", "Notify", "Details")),
            "q3-longdesc/t4-60" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Layout", "Notify", "Details")),
            "q3-longdesc/t4-60x21" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Layout", "Notify", "Details")),
            "q4-mixed/t1-134" to Expect("ANSWER", "Pick a theme.", null, listOf("Light", "Dark", "System (Recommended)", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t1-60" to Expect("ANSWER", "Pick a theme.", null, listOf("Light", "Dark", "System (Recommended)", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t1-60x21" to Expect("ANSWER", "Pick a theme.", null, listOf("Light", "Dark", "System (Recommended)", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t2-134" to Expect("ANSWER", "Pick a font size.", null, listOf("Small", "Medium", "Large", "Huge", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T2),
            "q4-mixed/t2-60" to Expect("ANSWER", "Pick a font size.", null, listOf("Small", "Medium", "Large", "Huge", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T2),
            "q4-mixed/t2-60x21" to Expect("ANSWER", "Pick a font size.", null, listOf("Small", "Medium", "Large", "Huge", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T2),
            "q4-mixed/t3-134" to Expect("ANSWER", "Which panes should be pinned?", null, listOf("claude", "codex", "hermes", "Type something", "Chat about this"), true, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t3-60" to Expect("ANSWER", "Which panes should be pinned?", null, listOf("claude", "codex", "hermes", "Type something", "Chat about this"), true, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t3-60x21" to Expect("ANSWER", "Which panes should be pinned?", null, listOf("claude", "codex", "hermes", "Type something", "Chat about this"), true, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t4-134" to Expect("ANSWER", "Enable haptics?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T4),
            "q4-mixed/t4-60" to Expect("ANSWER", "Enable haptics?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T4),
            "q4-mixed/t4-60x21" to Expect("ANSWER", "Enable haptics?", null, listOf("Yes", "No", "Type something.", "Chat about this"), false, listOf("Theme", "Font", "Pins", "Haptics"), descriptions = D_Q4_T4),
            "q4-mixed/t5-134" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t5-60" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "q4-mixed/t5-60x21" to Expect("ANSWER", null, "Review your answers", listOf("Submit answers", "Cancel"), false, listOf("Theme", "Font", "Pins", "Haptics")),
            "trust-folder/focus-yes-134" to Expect("ANSWER", null, "Is this a project you created or one you trust?", listOf("No, exit", "Yes, I trust this folder"), false, listOf(), unnumberedMenu = true),
            "trust-folder/t1-134" to Expect("ANSWER", null, "Is this a project you created or one you trust?", listOf("No, exit", "Yes, I trust this folder"), false, listOf(), unnumberedMenu = true),
            "trust-folder/t1-60" to Expect("ANSWER", null, "Is this a project you created or one you trust?", listOf("No, exit", "Yes, I trust this folder"), false, listOf(), unnumberedMenu = true),
            "trust-folder/t1-60x21" to Expect("ANSWER", null, "Is this a project you created or one you trust?", listOf("No, exit", "Yes, I trust this folder"), false, listOf(), unnumberedMenu = true),
        )
        val KNOWN_GAPS: Map<String, String> = emptyMap()
    }
}
