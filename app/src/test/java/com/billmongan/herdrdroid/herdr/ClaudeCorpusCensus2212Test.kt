package com.billmongan.herdrdroid.herdr

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 2.2.12 Claude question corpus (the user: "Claude is still having a hard time parsing question cards").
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
        // Plain path (2.2.17): a capitalised row is a description, not a wrapped label, so the
        // plain read now agrees with the styled read's grey-ANSI ground truth below.
        val plainPrompt = detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(raw)), true, "claude")!!.forCard()
        org.junit.Assert.assertEquals(label1, plainPrompt.choices[0].label)
        org.junit.Assert.assertEquals("Lazy.", plainPrompt.choices[0].description)
        org.junit.Assert.assertEquals("Keep existing settings", plainPrompt.choices[1].label)
        org.junit.Assert.assertEquals("Stay put.", plainPrompt.choices[1].description)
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

        /** 2.2.13 q6: the first question's option descriptions as sent (whitespace collapsed), Claude's two rows none. */
        val Q6_DESC: Map<Int, List<String?>> = mapOf(
            0 to listOf("Let REMOTE do it after its 3 AM reset; I check main afterwards and report the PR, merge and paths.", "Send a short, explicit relay repeating your exception so REMOTE does the move now despite the pause.", null, null),
            1 to listOf("Remove the pi-openai-compat plugin from omp only (moved to ~/scratch with a PROVENANCE line, so it can be restored); omp then lists only llmproxy (plus built-ins). pi untouched.", "Leave the plugin installed; AGENTS.md and the scripts already point omp at llmproxy/... only.", null, null),
            2 to listOf("Remove the pi-openai-compat plugin from omp only (moved to ~/scratch with a PROVENANCE line, so it can be restored); omp then lists only llmproxy (plus built-ins). pi untouched.", "Leave the plugin installed; AGENTS.md and the scripts already point omp at llmproxy/... only.", null, null),
            3 to listOf("Stream it to that exact path on X, read the checksum back on X, report to Hermes.", "Tell me the name or folder you want instead.", "Leave it local; Hermes is told it's on hold.", null, null),
            4 to listOf("Verify the local checksum, overwrite leak-flo.txt on X, read back the checksum and post it on ha-leak-flo-alerts.", "Leave X as is.", null, null),
            5 to listOf("Ship RAD950 receive as simulator-only and fail-safe (withheld on this hardware), with a README note explaining why; revisit if a bench measurement or a 1PPS mod appears. Safe; no radio behavior depends on unmeasured timing.", "Let RAD950 receive run on the radio anchored to the start of each NMEA sentence, uncalibrated until you can do a bench measurement; decoding may be unreliable until then.", null, null),
            6 to listOf("Apply cat.patch on master as one commit (your author line), run the deterministic checks and tests once more on server, push, and queue the X pull; RAD950 then rebases on it.", "Hold CAT and land it together with RAD950 once that passes review.", null, null),
            7 to listOf("Inside one wrap session: ssh op@sbc5 \"elev dd if=/dev/sample0 bs=1M | gzip -\" written directly to X as sbc5.gz.new, then gzip -t check and size, then replace the old sbc5.gz. Needs your elev approval once (APPROVAL_SET). Nothing touches a RAM disk.", "Write to ~/scratch on server (56 GB free), verify, then copy to X replacing sbc5.gz, then move the local copy into scratch's stash. Slower, two copies.", "Tell me what to adjust before anything runs.", null, null),
            8 to listOf("codex reads /srv/xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxcode/course/deadlinechecks.py (already on server2); nothing more is read on sbc5.", "codex may also read /srv/xxxxxxxxxxxxxxxx/*/code/course/deadlinechecks.py on sbc5 to compare (and nothing else there).", null, null),
            9 to listOf("Run exactly this; report size, gzip test and matching checksums on the card, then replace sbc5.gz on X.", "Tell me what to adjust first.", "Hold the backup.", null, null),
            10 to listOf("agy ports them in the recommended order (safety fixes first) once CAT and RAD950 land, each batch reviewed by codex; skip the 9; credit Ferrite per the attribution rules.", "Port just the 0-byte safety/bug fixes first (TX-49, backlight, KISS sent, satellite PTT, crash fixes); decide the rest later.", "Keep the review on file; port nothing yet.", null, null),
            11 to listOf("One keystroke to dismiss it; codex keeps 0.172.0 and continues its queue. Updating can be done deliberately later.", "Let codex update itself to 0.173.0 via its installer, then continue.", "Dismiss and don't offer 0.173.0 again.", null, null),
            12 to listOf("One keystroke '2'; codex resumes its queue; the update goes through the new Hermes update flow (or a ! command you run).", "I give you the exact ! command to update codex outside the guards; codex stays parked until then.", null, null),
            13 to listOf("One Esc keystroke in the codex pane, then tool-restart-pane codex; I confirm the version and re-send its queue.", "You press Esc in the codex pane; I restart it after.", null, null),
            14 to listOf("A subagent removes the lab-due line and sets the exam to 8:00-11:00 AM on those pages, in place, no dated labels, then reads back.", "The 12/8 brief already tells you to say nothing is due for the lab.", null, null),
        )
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
            "q6-recent-1202/q00-wide" to Expect("ANSWER", null, null, listOf("Wait until Thursday (Recommended)", "Re-send: do it now", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[0]!!),
            "q6-recent-1202/q01-wide" to Expect("ANSWER", null, null, listOf("Uninstall it from omp (Recommended)", "Keep it, just unused", "Type something.", "Chat about this"), false, listOf("compat plugin", "llama.cpp"), descriptions = Q6_DESC[1]!!),
            "q6-recent-1202/q02-wide" to Expect("ANSWER", null, null, listOf("Uninstall it from omp (Recommended)", "Keep it, just unused", "Type something.", "Chat about this"), false, listOf("compat plugin", "llama.cpp"), descriptions = Q6_DESC[2]!!),
            "q6-recent-1202/q03-wide" to Expect("ANSWER", null, null, listOf("Yes, copy it (Recommended)", "Different name/place", "Not now", "Type something.", "Chat about this"), false, listOf("Backup copy", "Guide copy", "Leaky branch"), descriptions = Q6_DESC[3]!!),
            "q6-recent-1202/q04-wide" to Expect("ANSWER", null, null, listOf("Yes, replace it (Recommended)", "Not now", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[4]!!),
            "q6-recent-1202/q05-wide" to Expect("ANSWER", null, null, listOf("A: simulator-only for now (Recommended)", "B: allow uncalibrated on hardware", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[5]!!),
            "q6-recent-1202/q06-wide" to Expect("ANSWER", null, null, listOf("Commit and push (Recommended)", "Wait for RAD950", "Type something.", "Chat about this"), false, listOf("CAT commit", "Leak cleanup"), descriptions = Q6_DESC[6]!!),
            "q6-recent-1202/q07-wide" to Expect("ANSWER", null, null, listOf("Stream straight to X (Recommended)", "Via server's disk", "Change the plan", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[7]!!),
            "q6-recent-1202/q08-wide" to Expect("ANSWER", null, null, listOf("Local repo copy only (Recommended)", "Also the sbc5 copies", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[8]!!),
            "q6-recent-1202/q09-wide" to Expect("ANSWER", null, null, listOf("Yes, run it (Recommended)", "Change it", "Not now", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[9]!!),
            "q6-recent-1202/q10-wide" to Expect("ANSWER", null, null, listOf("Port the 28 after CAT/RAD950 (Recommended)", "Safety fixes only now", "Hold", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[10]!!),
            "q6-recent-1202/q11-wide" to Expect("ANSWER", null, null, listOf("Skip (2) (Recommended)", "Update now (1)", "Skip until next version (3)", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[11]!!),
            "q6-recent-1202/q12-wide" to Expect("ANSWER", null, null, listOf("Skip now (Recommended)", "I'll run the update myself", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[12]!!),
            "q6-recent-1202/q13-wide" to Expect("ANSWER", null, null, listOf("Yes, Esc then restart (Recommended)", "I'll do it myself", "Type something.", "Chat about this"), false, emptyList(), descriptions = Q6_DESC[13]!!),
            "q6-recent-1202/q14-wide" to Expect("ANSWER", null, null, listOf("Fix in place (Recommended)", "Leave them", "Type something.", "Chat about this"), false, listOf("Class notes", "Demo draw"), descriptions = Q6_DESC[14]!!),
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
