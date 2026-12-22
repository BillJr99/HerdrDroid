package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.CancellationException

/**
 * 2.2.8 (the user, 2026-11-25: "long pressing it allows me to copy it or other things like share, add
 * send immediately to that menu which would background all foreground tasks until it sends"; and
 * "could it indicate what is currently in the foreground vs background ... and refresh as I click
 * background"): moving an agent's foreground command to the background with the agent's own key,
 * as often as it takes, until a goal is met.
 *
 * Only agents whose screen shows the move were enabled, from captures in a throwaway pane
 * (2026-11-25, a `sleep 120` in each agent's own shell mode, then Ctrl+B):
 * - Claude Code draws "(ctrl+b to run in background)" under a running command; after Ctrl+B the hint is gone.
 * - Grok 1.0.92 shows "Ctrl+b:send to bg" in its key row while a command runs; after Ctrl+B it is gone
 *   ("Running (user)" becomes "Ran (user)").
 * - Agy 1.5.17 shows nothing while a command runs; the first Ctrl+B shows "press … again to send command
 *   to background" in its key row, the second moves it ("(run in background)", "1 task(s)"). Ctrl+B with
 *   nothing running changes nothing on screen.
 * - Muse Code 1.4.24 advertises Ctrl+B beneath a running shell and shows the same task in its background list.
 *
 * Each press goes in one command on the computer ([Herdr.sendBackgroundKey]) that first checks the
 * pane's occupant and reads its screen again ([BACKGROUND_CHECK]): the key goes only while that
 * screen still shows the step's hint and no question, approval or panel. Never Esc or Ctrl+C.
 */
internal class Backgrounder(private val agent: String?, private val port: Port, private val limits: Limits = Limits()) {
    interface Port {
        /** A fresh read of the pane's screen, or null when it can't be read. */
        suspend fun screen(): String?
        /** A question, approval prompt or panel is open on [screen], or the pane's occupant changed. */
        fun blocked(screen: String): Boolean
        /** The goal is met (the message went, or the agent is idle and the caller can send). */
        fun done(screen: String): Boolean
        /**
         * Presses the background key once for [step], behind the computer's own check of the screen.
         * False: the check refused (the screen no longer shows the step's hint); nothing was typed.
         */
        suspend fun press(step: BackgroundStep, viewport: String): Boolean
        suspend fun pause(ms: Long)
    }

    data class Limits(
        /** Ctrl+B presses at most, over the whole run. */
        val maxPresses: Int = 6,
        /** Reads at most, over the whole run (each [pollMs] apart): about 90 seconds by default. */
        val maxReads: Int = 60,
        val pollMs: Long = 1_500,
    )

    enum class Outcome {
        /** [Port.done] held. */
        DONE,
        /** A question, approval or panel opened: nothing more was pressed. */
        BLOCKED,
        /** The host no longer sees the viewport the app verified. */
        CHANGED,
        /** The host reports a different occupant. */
        TARGET_CHANGED,
        /** The host could not complete its pre-write check. */
        CHECK_FAILED,
        /** The host reached the key write but could not confirm delivery. */
        UNCERTAIN,
        /** The screen could not be read twice running. */
        UNREADABLE,
        /** 2.2.15: the pane stayed scrolled back at the computer, so no key was sent. */
        SCROLLED,
        /** 2.2.15: the pane is no longer in the computer's list. */
        NOT_LISTED,
        /** The hint was still there after a press and a full wait: the key did not take. */
        STUCK,
        /** The reads or presses ran out before the goal. */
        TIMED_OUT,
    }

    /** Runs until [Port.done], pressing the key each time the screen shows a step ([backgroundStep]). */
    suspend fun run(): Outcome {
        var presses = 0
        var misses = 0
        var pressedAt = -1
        var pressedStep: BackgroundStep? = null
        var armedAt = -100
        for (read in 0 until limits.maxReads) {
            if (read > 0) port.pause(limits.pollMs)
            val screen = try { port.screen() } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            if (screen == null) { if (++misses >= 2) return Outcome.UNREADABLE; continue }
            misses = 0
            if (port.blocked(screen)) return Outcome.BLOCKED
            if (port.done(screen)) return Outcome.DONE
            val step = backgroundStep(agent, screen)
            if (step == null) { pressedAt = -1; pressedStep = null; continue }
            // Agy's first press only shows its confirmation when a command runs: at most once in 6 reads.
            if (step == BackgroundStep.AGY_ARM && read - armedAt < 6) continue
            // The same hint three reads after a press: the key didn't take.
            if (pressedAt >= 0 && step == pressedStep && step != BackgroundStep.AGY_ARM) {
                if (read - pressedAt < 3) continue
                return Outcome.STUCK
            }
            if (presses >= limits.maxPresses) return Outcome.TIMED_OUT
            val pressed = port.press(step, screen)
            if (step == BackgroundStep.AGY_ARM) armedAt = read
            if (!pressed) return Outcome.CHANGED
            presses++
            pressedAt = read
            pressedStep = step
        }
        return Outcome.TIMED_OUT
    }
}

/** What the background key does now, by the screen (2.2.8); each has its own check on the computer. */
internal enum class BackgroundStep(val check: String) {
    /** Claude Code's "(ctrl+b to run in background)" under a running command. */
    CLAUDE("claude"),
    /**
     * 2.2.13 (the user, 2026-12-01): Claude Code's own send-now key (Ctrl+Enter) for messages it shows as queued while a
     * turn runs and no task can move. Never pressed by [Backgrounder]; only by Send now (interrupt), after a confirmation.
     */
    CLAUDE_QUEUED("claude-queued"),
    /**
     * 2.2.18 (card hd2218-remove-queued): Claude Code's Up, which moves its queued messages back into the empty input
     * box. Only by Remove on a greyed message, after a confirmation, and only while exactly one message is queued.
     */
    CLAUDE_QUEUED_EDIT("claude-queued-edit"),
    /** Grok's "Ctrl+b:send to bg" key hint. */
    GROK("grok"),
    MUSE("muse"),
    /** Agy at its empty input with no dialog: the first Ctrl+B, which asks for a second when a command runs. */
    AGY_ARM("agy-arm"),
    /** Agy's "press … again to send command to background". */
    AGY_CONFIRM("agy-confirm"),
}

private fun tailRows(screen: String, n: Int): List<String> =
    stripAnsi(screen).lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }.takeLast(n)

private val GROK_BG_HINT = Regex("""(^|│|\s)Ctrl\+b:send to bg(\s|│|$)""")
private val AGY_CONFIRM_ROW = Regex("""^press .{0,12}again to send command to background(\s.*)?$""")
private val CLAUDE_BOX_RULE = Regex("""^[─━]{4,}""")
private val RULE_ROW = Regex("""^[─━]{20,}.*$""")
/** A dialog's own rows near the bottom: kept in step with [BACKGROUND_CHECK]. */
private val BG_DIALOG = Regex("""Do you want to|Enter to confirm|Esc to cancel|❯\s*\d+\.|Yes, proceed|Allow once|allow tool""", RegexOption.IGNORE_CASE)

/** Grok shows "Ctrl+b:send to bg" in its last row while a command runs (captured 1.0.92). */
internal fun grokBackgroundHint(screen: String): Boolean = tailRows(screen, 1).any { GROK_BG_HINT.containsMatchIn(it) }

/** Agy's key row asks for a second Ctrl+B (captured 1.5.17). */
internal fun agyConfirmShown(screen: String): Boolean = tailRows(screen, 1).any { AGY_CONFIRM_ROW.matches(it.trim()) }

/** Agy at rest: its empty ">" row between two rules near the bottom, "? for shortcuts" under them. */
internal fun agyComposerReady(screen: String): Boolean {
    val rows = tailRows(screen, 10).filter { it.isNotBlank() }
    if (rows.isEmpty() || !rows.last().trimStart().startsWith("? for shortcuts")) return false
    val at = rows.indexOfLast { it.trim() == ">" }
    return at in 1 until rows.size - 1 && RULE_ROW.matches(rows[at - 1].trim()) && RULE_ROW.matches(rows[at + 1].trim())
}

/** A dialog drawn at the bottom of the screen ([BG_DIALOG]). */
internal fun backgroundDialogShown(screen: String): Boolean = tailRows(screen, 14).any { BG_DIALOG.containsMatchIn(it) }

private const val MUSE_BACKGROUND_HINT = "└ (ctrl+b to send to background)"
private val MUSE_RUNNING_ROW = Regex("""^◆ Running command · (.+) \u2014 running \(\d+(?:\.\d+)?s · esc to interrupt\)$""")
private val MUSE_RULE_ROW = Regex("""^─{20,}$""")
private val MUSE_FOOTER = Regex("""^muse-[^ ]+ · .+$""")

/** Native running-shell row immediately above an empty Muse composer and its footer. */
internal fun museForegroundTask(screen: String): String? {
    if (backgroundDialogShown(screen)) return null
    val rows = tailRows(screen, 7).filter { it.isNotBlank() }.map(String::trim)
    val frame = rows.takeLast(6)
    if (frame.size != 6 || frame[1] != MUSE_BACKGROUND_HINT || frame[3] != "❯" ||
        !MUSE_RULE_ROW.matches(frame[2]) || !MUSE_RULE_ROW.matches(frame[4]) ||
        !MUSE_FOOTER.matches(frame[5])) return null
    return MUSE_RUNNING_ROW.matchEntire(frame[0])?.groupValues?.get(1)
}

internal fun museBackgroundReceiptCount(screen: String, task: String): Int =
    tailRows(screen, 80).count { it.trimStart().startsWith("◆ Backgrounded · $task · ") }

internal fun museBackgroundConfirmed(screen: String, task: String, previousReceipts: Int): Boolean {
    val running = Regex("""^└ ◈ ${Regex.escape(task)}\s+running\s+\d+(?:\.\d+)?s$""")
    val footer = tailRows(screen, 3).map(String::trim)
    return footer.size == 3 && footer[0] == "main · ↓ to select" && running.matches(footer[1]) &&
        MUSE_FOOTER.matches(footer[2]) && museBackgroundReceiptCount(screen, task) > previousReceipts
}

/** The step the background key would take on [screen] for [agent], or null when it would do nothing the app can check. */
internal fun backgroundStep(agent: String?, screen: String): BackgroundStep? {
    if (backgroundDialogShown(screen)) return null
    return when (agent?.lowercase()) {
        "claude" -> BackgroundStep.CLAUDE.takeIf { claudeBackgroundHint(screen) }
        "grok" -> BackgroundStep.GROK.takeIf { grokBackgroundHint(screen) }
        "muse" -> BackgroundStep.MUSE.takeIf { museForegroundTask(screen) != null }
        "agy" -> when {
            agyConfirmShown(screen) -> BackgroundStep.AGY_CONFIRM
            agyComposerReady(screen) -> BackgroundStep.AGY_ARM
            else -> null
        }
        else -> null
    }
}

/** Claude's footer, the row over its helper list: "  ⏵⏵ auto mode on · …", "  ⏸ manual mode on", "  ? for shortcuts", "  ! for shell mode"; vim mode puts "-- INSERT -- " first. */
private val HELPER_LIST_FOOTER = Regex("""^ {1,4}(?:-- [A-Z][A-Z ]* -- )?(?:⏵⏵?|⏸|[?!]) \S.*$""")

/** A helper in the list under Claude's box ("  ◯ general-purpose  Sleeping…  23s"), or its overflow row ("  ↓ 4 more"). */
private val HELPER_LIST_ROW = Regex("""^ {2}(?:[●◯○◉✓✔✗✘] \S.*? {2,}\S.*|[↓↑] \d+ more)$""")

/**
 * [screen] without the list of Claude's helpers under its input box, main selected: the rows the computer's check
 * judges (2.2.32). Every row must have the list's own shape, and the list must stand one blank row under Claude's
 * footer, as in every capture, so a panel that only looks like it stays.
 */
internal fun withoutHelperList(screen: String): String {
    val raw = screen.replace("\r", "").split("\n")
    val rows = raw.map { stripAnsi(it).trimEnd() }
    val main = rows.indexOfLast { it.isNotBlank() && !HELPER_LIST_ROW.matches(it) }
    return if (main >= 2 && rows[main] == "  ● main" && rows[main - 1].isBlank() && HELPER_LIST_FOOTER.matches(rows[main - 2])) raw.take(main).joinToString("\n") else screen
}

/** At most three rows under Claude's input box, its helper list aside: more is a panel. Kept in step with [BACKGROUND_CHECK]. */
private fun claudeFooterShort(screen: String): Boolean {
    val rows = stripAnsi(withoutHelperList(screen)).split("\n")
    val box = rows.indexOfLast { it.trimStart().startsWith("❯") }
    val end = (box + 1 until rows.size).firstOrNull { CLAUDE_BOX_RULE.containsMatchIn(rows[it].trimStart()) } ?: return false
    return rows.drop(end + 1).count { it.isNotBlank() } <= 3
}

/** The step [screen] passes on the computer: the same rules as [BACKGROUND_CHECK], for tests and the fake. */
internal fun backgroundCheckPasses(step: BackgroundStep, screen: String): Boolean = when (step) {
    BackgroundStep.CLAUDE -> backgroundStep("claude", withoutHelperList(screen)) == step && claudeFooterShort(screen)
    BackgroundStep.CLAUDE_QUEUED -> !backgroundDialogShown(withoutHelperList(screen)) && claudeFooterShort(screen) && claudeQueuedHint(screen)?.let(::claudeSendNowKey) != null &&
        claudeQueueRunning(screen) && claudeComposerRegion(screen) != null
    BackgroundStep.CLAUDE_QUEUED_EDIT -> !backgroundDialogShown(withoutHelperList(screen)) && claudeFooterShort(screen) && claudeRunningTasks(screen).isEmpty() &&
        claudeEditableQueue(screen)?.size == 1 && claudeTurnRunning(screen) && claudeComposerRegion(screen) != null
    BackgroundStep.GROK -> backgroundStep("grok", screen) == step
    BackgroundStep.MUSE -> backgroundStep("muse", screen) == step
    BackgroundStep.AGY_ARM -> !backgroundDialogShown(screen) && !agyConfirmShown(screen) && agyComposerReady(screen)
    BackgroundStep.AGY_CONFIRM -> !backgroundDialogShown(screen) && agyConfirmShown(screen)
}

/**
 * Run on the computer just before the background key, in the same command (2.2.8, from Muse's review):
 * reads the pane's visible screen and exits 0 only when it still shows the step's hint ([backgroundCheckPasses]),
 * 6 with [BACKGROUND_REFUSED_MARK] when it doesn't, 4 when it couldn't read. Arguments: herdr, pane, step, and for claude the sha256 of [claudeRunningTask] and of the whole input box [claudeComposerRegion] (2.2.13).
 */
internal val BACKGROUND_CHECK = """
    import hashlib, re, subprocess, sys
    herdr, pane, step = sys.argv[1:4]
    want = None if len(sys.argv) <= 4 or sys.argv[4] == '-' else sys.argv[4]
    want_box = sys.argv[5] if len(sys.argv) > 5 else None
    try:
        # 2.2.13: the input box is compared with its styles (a muted suggestion and typed text differ only there).
        args = [herdr, 'pane', 'read', pane, '--source', 'visible'] + (['--format', 'ansi'] if want_box is not None else [])
        out = subprocess.check_output(args, timeout=8).decode('utf-8', 'replace')
    except Exception:
        sys.exit(4)
    if len(sys.argv) > 4:
        # 2.2.13: the task-identity form still needs the live bottom of the pane, not a scrolled-back view.
        try:
            import json
            rec = json.loads(subprocess.check_output([herdr, 'pane', 'get', pane], timeout=5))['result']['pane']
            # The app refuses a task-identity Claude check when herdr reports blocked or an unnamed state;
            # non-Claude shell backgrounding (`want is None`) checks bottom scroll + live hint + no dialog.
            if (rec.get('scroll') or {}).get('offset_from_bottom') != 0 or (want is not None and rec.get('agent_status') not in ('idle', 'working')):
                print('$BACKGROUND_REFUSED_MARK')
                sys.exit(6)
        except SystemExit:
            raise
        except Exception:
            sys.exit(4)
    raw_rows = out.replace('\r', '').split('\n')
    rows = [re.sub(r'\x1b\[[0-9;?]*[ -/]*[@-~]', '', r).rstrip() for r in raw_rows]
    while rows and not rows[-1].strip():
        rows.pop()
    if step.startswith('claude'):
        # 2.2.32: the list Claude draws under its box while helpers run ("  ● main", "  ◯ general-purpose  …", "  ↓ 4 more")
        # is not a panel: without it, the rules below judge the same rows as with no helper. Only with main selected, and
        # only when every row has the list's own shape, one blank row under Claude's footer. Kept in step with withoutHelperList.
        cut = len(rows)
        while cut and (not rows[cut - 1].strip() or re.match(r'^ {2}(?:[●◯○◉✓✔✗✘] \S.*? {2,}\S|[↓↑] \d+ more$)', rows[cut - 1])):
            cut -= 1
        if cut > 2 and rows[cut - 1] == '  ● main' and not rows[cut - 2].strip() and re.match(r'^ {1,4}(?:-- [A-Z][A-Z ]* -- )?(?:⏵⏵?|⏸|[?!]) \S', rows[cut - 3]):
            rows = rows[:cut - 1]
    def tail(n):
        return rows[-n:]
    DIALOG = re.compile(r'Do you want to|Enter to confirm|Esc to cancel|❯\s*\d+\.|Yes, proceed|Allow once|allow tool', re.I)
    RULE = re.compile(r'^[─━]{20,}')
    BOX_RULE = re.compile(r'[─━]{4,}')
    TRAIL = re.compile(r'(?:[ \t\u00a0]|\x1b\[0?m)+\Z')
    # Close and confirm hints of a panel or a question that the one-line DIALOG phrases miss.
    PANEL = re.compile(r'\b(?:esc|enter|tab)\b[^a-z]{0,6}to (?:close|exit|dismiss|go back|select|amend|confirm|cancel|navigate)|to navigate', re.I)
    def dialog():
        return any(DIALOG.search(r) for r in tail(14))
    def claude():
        box = max([i for i, r in enumerate(rows) if r.lstrip().startswith('❯')], default=-1)
        # The whole input box (2.2.13, Codex review 2), with its styles, as the app saw it: from the prompt row to
        # the next rule. Kept in step with claudeComposerRegion in ClaudeKeyOffer.kt.
        end = None
        if box >= 1 and BOX_RULE.match(rows[box - 1].lstrip()):
            end = next((j for j in range(box + 1, len(rows)) if BOX_RULE.match(rows[j].lstrip())), None)
        if end is None:
            return False
        region = '\n'.join(TRAIL.sub('', raw_rows[k]) for k in range(box, end))
        # The app's refusal rules again: no recognized dialog or panel in the last rows, and a short footer under the box.
        if any(PANEL.search(r) for r in rows[-14:]) or len([r for r in rows[end + 1:] if r.strip()]) > 3:
            return False
        above = rows[:box] if box >= 0 else rows
        hint = re.compile(r'^\(?\s*ctrl\s*\+\s*b to run in background\s*\)?$', re.I)
        running = re.compile(r'Running…|\((?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s(?: · [^()]*)?\)\s*$')
        tail = re.compile(r'\s*\((?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s(?: · [^()]*)?\)\s*$')
        ttail = re.compile(r'\s*·\s*(?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s\s*$')
        dollar = re.compile(r'^⎿\s+\$ .+$')
        idents = []
        for i in range(max(0, len(above) - 40), len(above)):
            r = above[i]
            if not hint.match(r.strip()) or not r.startswith(' '):
                continue
            at = next((j for j in range(i - 1, max(0, i - 2) - 1, -1) if above[j].strip()), None)
            if at is None or not running.search(above[at]):
                continue
            first = at
            while (not dollar.fullmatch(above[first].strip()) and first > 0 and at - first < 8
                   and above[first].startswith('     ') and above[first - 1].strip()):
                first -= 1
            if first < at and dollar.fullmatch(above[first].strip()):
                idents.append('\n'.join(above[first:at] + [tail.sub('', above[at])]))
                continue
            if above[at].startswith('     ') and tail.search(above[at]) and 'Running…' not in above[at] and not dollar.fullmatch(above[at].strip()):
                return False
            title = next((above[j] for j in range(at - 1, -1, -1) if above[j].strip()), '')
            idents.append(tail.sub('', above[at].strip()) + '|' + ttail.sub('', title.strip().lstrip('●⏺ ')))
        # 2.2.13 (best effort, honest): exactly one running task, the one the app saw (its identity, not the whole
        # screen: the timer and output tick every second), and the whole input box exactly as the app saw it empty
        # (rows and styles; a muted suggestion included), so any draft typed since the app's read refuses the key. The key is still sent
        # in a later command: the race between this read and that key is not closed.
        if len(idents) != 1:
            return False
        if want is not None and hashlib.sha256(idents[0].encode('utf-8')).hexdigest() != want:
            return False
        if want_box is not None:
            if hashlib.sha256(region.encode('utf-8')).hexdigest() != want_box:
                return False
        return True
    def grok():
        return bool(rows) and re.search(r'(^|│|\s)Ctrl\+b:send to bg(\s|│|$)', rows[-1]) is not None
    def queued(loose=False):
        # 2.2.13 (Bill, 2026-12-01): messages Claude holds while a turn runs ("⎿  Queued · ctrl+enter to send now"),
        # the footer's "esc to interrupt", the same queued messages and the same input
        # box as the app saw. Kept in step with claudeQueuedMessages and claudeTurnRunning in ClaudeKeyOffer.kt.
        box = max([i for i, r in enumerate(rows) if r.lstrip().startswith('❯')], default=-1)
        if box < 1 or not BOX_RULE.match(rows[box - 1].lstrip()):
            return False
        end = next((j for j in range(box + 1, len(rows)) if BOX_RULE.match(rows[j].lstrip())), None)
        if end is None:
            return False
        region = '\n'.join(TRAIL.sub('', raw_rows[k]) for k in range(box, end))
        if any(PANEL.search(r) for r in rows[-14:]) or len([r for r in rows[end + 1:] if r.strip()]) > 3:
            return False
        above = rows[:box]
        if not any(re.search(r'(^|·)\s*esc to interrupt(\s|·|$)', r.strip()) for r in rows[end + 1:]):
            # 2.2.32: vim mode leaves those words out and a narrow pane cuts them: then Claude's spinner must be the last
            # row at the left edge above the box. Not for Remove, and not when the footer's task row has the keyboard
            # (reverse video, "enter to view tasks" outside vim mode). Kept in step with claudeTurnShown.
            foot = rows[end + 1] if end + 1 < len(rows) else ''
            foot_raw = raw_rows[end + 1] if foot else ''
            if (loose or '\x1b' not in foot_raw or re.search(r'\x1b\[(?:[01];)*7[;m]', foot_raw) or
                    'enter to' in foot or 'esc to stop' in foot):
                return False
            if foot.endswith('…'):
                m = re.match(r'^ {1,4}(?:-- [A-Z][A-Z ]* -- )?(?:⏵⏵?|⏸) \S.* · ([e/][^·]*)…$', foot)
                if not m or not any(h.startswith(m.group(1)) for h in ('esc to interrupt', '/tasks to see subagents')):
                    return False
            elif not re.match(r'^ {1,4}-- [A-Z][A-Z ]* -- (?:⏵⏵?|⏸) \S', foot):
                return False
            last = next((r for r in reversed(rows[:box - 1]) if r.strip() and not r.startswith('  ')), '')
            if not re.match(r'^[*·✢✳✶✻✽]\s+(?!Waiting for )\S.*…(?:\s+\(.*|\s*)$', last):
                return False
        # 2.2.18 (Bill: "Yes, send it now"): a running task with its Ctrl+B hint no longer refuses; Ctrl+Enter sends the queue into the turn.
        # Each queued message whole (review round 2): its "❯ " prompt row and its indented wrapped rows down to the
        # Queued row. A marker without that prompt row refuses the key. Kept in step with claudeQueuedMessages.
        # 2.2.18 (loose, Remove): any wording of the Queued row, a running task with its Ctrl+B hint refuses, no stacked
        # messages (a "❯ " row right above a queued message refuses), and exactly one queued message. Kept in step with claudeEditableQueue.
        if loose and any(r.startswith(' ') and re.match(r'^\(?\s*ctrl\s*\+\s*b to run in background\s*\)?$', r.strip(), re.I) for r in above):
            return False
        # 2.2.18: the row names the send-now key (Ctrl+Enter before Claude Code 2.1.346, then "ctrl+x ctrl+s"); one
        # key the app knows, on every queued row. Earlier queued messages stack above under one row (2.1.346), each a
        # muted "❯ " row; without styles a stack can't be told from the sent prompt. Kept in step with claudeQueuedOrNull.
        # 2.2.32 (2.1.355): a helper's message Claude holds too is a "› Message from @name" row between them, never one of
        # the user's messages; when it is the last one, the key stands alone under it ("  ctrl+enter to send now").
        MARK = re.compile(r'^⎿\s+Queued · (\S.*?) to send now$')
        BARE = re.compile(r'^  (\S.*?) to send now$')
        PEER = '› Message from @'
        styled = '\x1b' in out
        def muted(r):
            at = r.find('❯')
            if at < 0:
                return False
            k = at + 1
            while k < len(r) and r[k] in ' \u00a0':
                k += 1
            return k < len(r) and r[k] != '\x1b'
        def bare(i):
            # The key's own row right under a helper's message, which a narrow pane may wrap onto indented rows.
            k = i - 1
            while k > 0 and above[k].startswith('  ') and above[k].strip():
                k -= 1
            if k < 0 or not above[k].startswith(PEER) or (k < i - 1 and not ' '.join(r.strip() for r in above[k:i]).endswith('(ctrl+o to expand)')):
                return None
            return BARE.match(above[i])
        names = []
        hints = set()
        for i, r in enumerate(above):
            m = MARK.match(r.strip()) or (not loose and bare(i))
            if m:
                hints.add(m.group(1))
                # 2.2.18: no row limit, and one blank row at a time inside the message.
                j = i - 1
                while j >= 0 and not above[j].lstrip().startswith('❯') and (loose or not above[j].startswith(PEER)):
                    if not above[j].strip():
                        if j == 0 or not above[j - 1].strip():
                            break
                        j -= 1
                        continue
                    if not above[j].startswith('  '):
                        break
                    j -= 1
                peer = j >= 0 and not loose and above[j].startswith(PEER)
                if j < 0 or not (peer or above[j].startswith('❯ ')):
                    return False
                if loose:
                    # Like claudeEditableQueue, look past wrapped rows of an earlier message.
                    k = next((k for k in range(j - 1, -1, -1) if above[k].strip() and
                              (not above[k].startswith('  ') or above[k].lstrip().startswith('❯'))), None)
                    if k is not None and above[k].lstrip().startswith('❯'):
                        return False
                    names.append('\n'.join(above[j:i]))
                    continue
                group = [] if peer else ['\n'.join(above[j:i])]
                while True:
                    k = j - 1
                    # One blank row at a time, between messages and (2.2.32, with styles to tell a sent prompt) inside one.
                    while k >= 0 and not above[k].lstrip().startswith('❯') and not MARK.match(above[k].strip()):
                        if not above[k].strip():
                            if k == 0 or not above[k - 1].strip() or not (styled or k == j - 1):
                                break
                        elif not above[k].startswith('  '):
                            break
                        k -= 1
                    if k >= 0 and above[k].startswith(PEER):
                        j = k
                        continue
                    if k < 0 or not above[k].startswith('❯ '):
                        break
                    if not styled:
                        return False
                    if not muted(raw_rows[k]):
                        break
                    group.insert(0, '\n'.join(above[k:j]).rstrip('\n'))
                    j = k
                names.extend(group)
        if loose:
            if len(names) != 1:
                return False
        elif not names or len(hints) != 1 or next(iter(hints)).lower() not in ('ctrl+enter', 'ctrl+x ctrl+s'):
            return False
        if not loose:
            names.append('Queued · ' + next(iter(hints)))
        if want is not None and hashlib.sha256('\n\n'.join(names).encode('utf-8')).hexdigest() != want:
            return False
        if want_box is not None and hashlib.sha256(region.encode('utf-8')).hexdigest() != want_box:
            return False
        return True
    def muse():
        t = [r.strip() for r in tail(7) if r.strip()][-6:]
        return (len(t) == 6 and
                re.fullmatch(r'◆ Running command · (.+) \u2014 running \(\d+(?:\.\d+)?s · esc to interrupt\)', t[0]) is not None and
                t[1] == '└ (ctrl+b to send to background)' and
                re.fullmatch(r'─{20,}', t[2]) is not None and t[3] == '❯' and
                re.fullmatch(r'─{20,}', t[4]) is not None and
                re.fullmatch(r'muse-[^ ]+ · .+', t[5]) is not None)
    def agy_confirm():
        return bool(rows) and re.match(r'^press .{0,12}again to send command to background(\s.*)?$', rows[-1].strip()) is not None
    def agy_ready():
        t = [r for r in tail(10) if r.strip()]
        if not t or not t[-1].lstrip().startswith('? for shortcuts'):
            return False
        at = max([i for i, r in enumerate(t) if r.strip() == '>'], default=-1)
        return 1 <= at < len(t) - 1 and RULE.match(t[at - 1].strip()) is not None and RULE.match(t[at + 1].strip()) is not None
    ok = not dialog() and {
        'claude': claude, 'claude-queued': queued, 'claude-queued-edit': lambda: queued(True), 'grok': grok, 'muse': muse,
        'agy-arm': lambda: agy_ready() and not agy_confirm(),
        'agy-confirm': agy_confirm,
    }.get(step, lambda: False)()
    if not ok:
        print('$BACKGROUND_REFUSED_MARK')
        sys.exit(6)
""".trimIndent()

internal const val BACKGROUND_REFUSED_MARK = "@@herdrdroid-background-refused@@"
internal const val BACKGROUND_REFUSED_EXIT = 6

/**
 * Whether the app can move [agent]'s foreground work to the background for Send immediately, and if
 * not, why (2.2.8). Null: it can.
 */
internal fun backgroundSupport(agent: String?, agentName: String, manual: Boolean = false): String? = when (ruleAgent(agent)) {
    // 2.2.13: Send immediately never presses Ctrl+B for Claude; only the Background button does, once per tap.
    "claude" -> if (manual) null else "$agentName's Background button moves a running task. Send immediately doesn't press a key for it."
    "grok", "agy" -> null
    "opencode" -> "The app can’t verify a shortcut that moves a running $agentName task to the background. Use Terminal."
    "muse" -> if (manual) null else "Use the Background button for $agentName. Send immediately stays queued."
    else -> "$agentName has no key that moves a running task to the background, so this waits until it is ready."
}

/**
 * 2.2.18: whether a greyed (agent-queued) message offers Send immediately at all. Agents with no key that sends a
 * queued message sooner (Codex, whose working-turn messages are already delivered by its steering Enter, and the
 * rest of [backgroundSupport]'s last group) do not show the item; OpenCode and Muse keep it with their reason.
 */
/**
 * 2.2.18: what Send immediately does, under the item. Claude: its own Ctrl+Enter sends the queue into the running
 * turn (after a confirmation); the others: the background key, pressed until the message goes.
 */
internal fun sendImmediatelyNote(agent: String?): String =
    if (ruleAgent(agent) == "claude") "Sends queued messages into Claude's running turn (its send-now key, after you confirm)"
    else "Moves running commands to the background until it goes"

internal fun sendImmediatelyOffered(agent: String?): Boolean = ruleAgent(agent) in setOf("claude", "grok", "agy", "opencode", "muse")

/** True when [screen] shows [agent] running a command in the foreground that Ctrl+B can move (agy: its confirmation). */
internal fun foregroundHint(agent: String?, screen: String): Boolean = when (backgroundStep(agent, screen)) {
    BackgroundStep.CLAUDE, BackgroundStep.GROK, BackgroundStep.AGY_CONFIRM -> true
    else -> false
}

/** What the chat says after Send immediately on a message in the agent's own queue (2.2.8). */
internal fun backgroundOutcomeText(outcome: Backgrounder.Outcome, agentName: String): String? = when (outcome) {
    Backgrounder.Outcome.DONE -> null
    Backgrounder.Outcome.BLOCKED -> "Stopped moving tasks to the background: $agentName has a question or panel open. Answer it first."
    Backgrounder.Outcome.CHANGED -> "Stopped: $agentName's running view changed. The message is still in its queue."
    Backgrounder.Outcome.TARGET_CHANGED -> "Stopped: the pane occupant changed. No key was sent to the replacement."
    Backgrounder.Outcome.CHECK_FAILED -> "Stopped: the check on the computer failed."
    Backgrounder.Outcome.UNCERTAIN -> "Ctrl+B may have reached $agentName. No further key was sent."
    Backgrounder.Outcome.UNREADABLE -> "Stopped: $agentName's screen couldn't be read. The message is still in its queue."
    Backgrounder.Outcome.SCROLLED -> "Stopped: $agentName's pane is scrolled back at the computer. Scroll it to the bottom; the message is still in its queue."
    Backgrounder.Outcome.NOT_LISTED -> "Stopped: that pane isn't open on the computer just now. The message is still in its queue."
    Backgrounder.Outcome.STUCK -> "Ctrl+B didn't move $agentName's running command to the background. The message is still in its queue."
    Backgrounder.Outcome.TIMED_OUT -> "$agentName hasn't taken the message yet. It is still in its queue."
}

/** Where a shell under a pane runs, as its agent's screen shows it for certain (2.2.8). */
internal enum class RunPlace { FOREGROUND, BACKGROUND, UNKNOWN }

/** Claude Code's command row above a running row: "! sleep 120" (shell mode) or "● Bash(sleep 600)". */
private val CLAUDE_BANG_ROW = Regex("""^! (.+)$""")
private val CLAUDE_TOOL_ROW = Regex("""^[●⏺]\s*Bash\((.+?)\)?$""")
/** Claude Code's count of background shells in its mode row ("⏵⏵ auto mode on · 1 shell · ↓ to manage"). */
private val CLAUDE_SHELL_COUNT = Regex("""·\s+(\d+) shells?\b""")
private val CLAUDE_MODE_LINE = Regex("""^ {1,4}(⏵⏵|⏸|⏵)\s+\S.*$""")
private val CLAUDE_HINT_ROW = Regex("""^\(?\s*ctrl\s*\+\s*b to run in background\s*\)?$""", RegexOption.IGNORE_CASE)
/** 2.2.13: the timer a running row ends with: "(4s)", "(12s · 9 lines)", "(1m 3s · 40 lines)". */
private val CLAUDE_RUN_TIMER = Regex("""\s*\((?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s(?: · [^()]*)?\)\s*$""")
/** 2.2.13 (Claude Code 2.1.332+): the command on the running row itself, "⎿  $ git status (12s · 9 lines)". */
private val CLAUDE_DOLLAR_ROW = Regex("""^⎿\s+\$ (.+)$""")

/**
 * The commands Claude Code shows running in the foreground. Two shapes, both from captures:
 *  - 2.2.8 (2.1.330): the command row right above its running row and hint ("! sleep 122", "  ⎿  Running… (4s)",
 *    "     (ctrl+b to run in background)").
 *  - 2.2.13 (2.1.332, 2.1.334): the command on the running row, "  ⎿  $ git status (12s · 9 lines)", wrapped onto
 *    rows indented under it when long, the timer on its last row, the hint under that; the row above is Claude's
 *    title for it, not the command (the user, 2026-12-01: the chat showed a `git` command the shell list didn't mark).
 * A cut command ends in "…". Every hint must give a command, or none is returned (the screen isn't understood).
 */
internal fun claudeForegroundCommands(screen: String): List<String> = foregroundRows(screen).map { it.command }

private data class ForegroundRow(val command: String, val wrapped: Boolean = false)

private fun foregroundRows(screen: String): List<ForegroundRow> {
    val all = stripAnsi(screen).replace("\r", "").split("\n").map { it.trimEnd() }
    val box = all.indexOfLast { it.trimStart().startsWith("❯") }
    val rows = if (box >= 0) all.take(box) else all
    val out = mutableListOf<ForegroundRow>()
    for (i in rows.indices) {
        if (!CLAUDE_HINT_ROW.matches(rows[i].trim()) || !rows[i].startsWith(" ")) continue
        val running = (i - 1 downTo maxOf(0, i - 2)).firstOrNull { rows[it].isNotBlank() } ?: continue
        if (!rows[running].contains("Running…") && !CLAUDE_RUN_TIMER.containsMatchIn(rows[running])) continue
        out += dollarCommand(rows, running) ?: run {
            val head = (running - 1 downTo maxOf(0, running - 2)).firstOrNull { rows[it].isNotBlank() } ?: return emptyList()
            val r = rows[head].trim()
            val command = CLAUDE_BANG_ROW.matchEntire(r)?.groupValues?.get(1) ?: CLAUDE_TOOL_ROW.matchEntire(r)?.groupValues?.get(1)
            ForegroundRow(command?.trim() ?: return emptyList())
        }
    }
    return out
}

/** Parse the display text without treating a visual wrap as an exact shell argument boundary. */
private fun dollarCommand(rows: List<String>, last: Int): ForegroundRow? {
    // A wrapped command: rows indented deeper than its "⎿" (the timer on the last one), up to 8, under the "⎿  $" row.
    for (start in last downTo maxOf(0, last - 8)) {
        val m = CLAUDE_DOLLAR_ROW.matchEntire(rows[start].trim()) ?: run {
            if (rows[start].isBlank() || !rows[start].startsWith("     ")) return null
            null
        } ?: continue
        val parts = listOf(m.groupValues[1]) + rows.subList(start + 1, last + 1).map { it.trim() }
        val command = parts.joinToString(" ").replace(CLAUDE_RUN_TIMER, "").trim()
        return command.takeIf { it.isNotEmpty() }?.let { ForegroundRow(it, wrapped = start != last) }
    }
    return null
}

/** Claude Code's background shell count from its mode row, 0 with the row but no count, null without the row. */
internal fun claudeBackgroundShellCount(screen: String): Int? {
    val row = stripAnsi(screen).lines().lastOrNull { CLAUDE_MODE_LINE.matches(it.trimEnd()) } ?: return null
    return CLAUDE_SHELL_COUNT.find(row)?.groupValues?.get(1)?.toIntOrNull() ?: 0
}

/** The footer's explicit background count ("2 shells"), null when the footer shows none: a hidden count is not read as zero (2.2.13). */
internal fun claudeBackgroundShellCountShown(screen: String): Int? {
    val row = stripAnsi(screen).lines().lastOrNull { CLAUDE_MODE_LINE.matches(it.trimEnd()) } ?: return null
    return CLAUDE_SHELL_COUNT.find(row)?.groupValues?.get(1)?.toIntOrNull()
}

/** Masked, cut or visually joined text cannot prove a process identity, even with only one wrapper. */
private fun sameCommand(shown: ForegroundRow, shell: String): Boolean =
    !shown.wrapped && shown.command == shell && "•••" !in shell && '…' !in shell

/**
 * Where each running shell [procs] runs, by pid, only where it is certain (the user, 2026-11-25: "figure
 * out which shell is the foreground shell and be certain, and then mark that"). Claude Code starts
 * every shell the same way (its own session, no terminal; a capture showed no process-group or
 * session difference between a foreground and a background one), so the process tree alone can't
 * tell them apart. The screen can: each foreground command shows with its own hint, and its text
 * must match exactly one shell's command ([ProcInfo.shell], from its command line). The others are
 * in the background only when their number is the background count Claude shows in its mode row.
 * Anything else is unknown. [backgrounded]: shells the app just moved with Ctrl+B, shown in the
 * background at once. Other agents: unknown.
 */
internal fun shellPlaces(agent: String?, screen: String?, procs: List<ProcInfo>, backgrounded: Set<Int> = emptySet()): Map<Int, RunPlace> {
    val unknown = procs.associate { it.pid to RunPlace.UNKNOWN }
    if (!agent.equals("claude", true) || screen.isNullOrBlank() || procs.isEmpty()) return unknown
    val byPid = procs.associateBy { it.pid }
    fun root(p: ProcInfo): ProcInfo? {
        var at = p
        var guard = 0
        while (at.shell == null && guard++ < 16) at = byPid[at.ppid] ?: return null
        return at.takeIf { it.shell != null }
    }
    val shells = procs.filter { it.shell != null && (byPid[it.ppid]?.let { parent -> root(parent) } == null) }
    if (shells.isEmpty()) return unknown
    val place = mutableMapOf<Int, RunPlace>()
    val shown = foregroundRows(screen)
    val fg = mutableSetOf<Int>()
    var certain = true
    for (c in shown) {
        val m = shells.filter { it.pid !in backgrounded && sameCommand(c, it.shell!!) }
        if (m.size == 1) fg += m.single().pid else certain = false
    }
    fg.forEach { place[it] = RunPlace.FOREGROUND }
    val rest = shells.filter { it.pid !in fg }
    val count = claudeBackgroundShellCount(screen)
    if (certain && count != null && rest.size == count) rest.forEach { place[it.pid] = RunPlace.BACKGROUND }
    backgrounded.filter { it in byPid }.forEach { place[it] = RunPlace.BACKGROUND }
    return procs.associate { p -> p.pid to (root(p)?.let { place[it.pid] } ?: RunPlace.UNKNOWN) }
}

/**
 * 2.2.13 ("chat view shows a command running in the foreground, but the shell list does not include it"): the
 * foreground commands Claude's screen shows ([claudeForegroundCommands], the same rows the chat view shows) that no
 * listed shell is certain to run (none, or more than one, matches exactly), so the Running under page lists them from
 * the screen. Empty for other agents, an unread screen, or when each matches exactly one shell.
 *
 * Codex review e662bb31: [ScreenCommand.command] is the screen's own text, kept only to match the running task;
 * the page shows [ScreenCommand.shown], masked by the same rules the computer applies to process command lines
 * ([maskCommandForPhone]), so a value the process list hides is not shown from the screen instead.
 */
internal fun screenOnlyForegroundCommands(agent: String?, screen: String?, procs: List<ProcInfo>): List<ScreenCommand> {
    if (!agent.equals("claude", true) || screen.isNullOrBlank()) return emptyList()
    val shells = procs.mapNotNull { it.shell }
    return foregroundRows(screen).mapIndexedNotNull { index, row ->
        if (shells.count { sameCommand(row, it) } == 1) null
        else ScreenCommand(index, row.command, if (row.wrapped) "Wrapped command" else maskCommandForPhone(row.command))
    }
}

/** A foreground command read from the screen: [command] to match its task, [shown] to display (masked). */
internal data class ScreenCommand(val position: Int, val command: String, val shown: String) {
    val rowKey: String get() = "fg:$position"
    override fun toString() = shown
}

private val SECRET_ARG = Regex("""(?i)(token|secret|passw(or)?d|passwd|api[_-]?key|apikey|auth|bearer|credential|private[_-]?key|cookie|session[_-]?key)""")
private val LONG_RANDOM = Regex("""(?<![/\w.-])[A-Za-z0-9_\-+=]{32,}""")
private val FLAG_ONLY = Regex("""^-{1,2}[\w.-]+$""")
private val FLAG_VALUE = Regex("""^(-{0,2}[\w.-]+)[=:](.+)$""")
private val URL_CREDENTIALS = Regex("""://[^/\s:@]+:[^/\s@]+@""")
private val SHELL_WORD_PART = Regex("""[^\s'"\\]+|'[^']*'|"(?:[^"\\]|\\.)*"|\\.""")
private val SHELL_WORD = Regex("(?:${SHELL_WORD_PART.pattern})++")
private val HEADER_VALUE = Regex("""(?i)([\w-]+):\s*(.*)""")
private val AUTHORIZATION = Regex("""(?i)\bauthorization\s*:""")
private val EMBEDDED_SECRET_FLAG = Regex("""(?:^|\s)(-{1,2}[\w.-]+)(?=[\s=:]|$)""")

/** Mask complete shell arguments before displaying them. Ambiguous shell expansions have no display label. */
internal fun maskCommandForPhone(command: String): String {
    if ('$' in command || '`' in command || '\n' in command || '\r' in command) return "•••"
    val out = StringBuilder()
    var hideNext = false
    var end = 0
    for (word in SHELL_WORD.findAll(command)) {
        val gap = command.substring(end, word.range.first)
        if (gap.any { !it.isWhitespace() }) return "•••"
        out.append(gap)
        end = word.range.last + 1
        val value = SHELL_WORD_PART.findAll(word.value).joinToString("") { part ->
            when (part.value.first()) {
                '\'', '"' -> part.value.substring(1, part.value.lastIndex)
                '\\' -> part.value.substring(1)
                else -> part.value
            }
        }
        if (hideNext) {
            out.append("•••")
            hideNext = false
            continue
        }
        if (FLAG_ONLY.matches(value) && SECRET_ARG.containsMatchIn(value)) {
            out.append(value)
            hideNext = true
            continue
        }
        val kv = FLAG_VALUE.matchEntire(value)
        val header = HEADER_VALUE.matchEntire(value)
        out.append(when {
            header != null && SECRET_ARG.containsMatchIn(header.groupValues[1]) -> {
                if (header.groupValues[2].isBlank()) return "•••"
                header.groupValues[1] + ": •••"
            }
            AUTHORIZATION.containsMatchIn(value) -> "•••"
            kv != null && SECRET_ARG.containsMatchIn(kv.groupValues[1]) -> kv.groupValues[1] + "=•••"
            EMBEDDED_SECRET_FLAG.findAll(value).any { SECRET_ARG.containsMatchIn(it.groupValues[1]) } -> "•••"
            else -> {
                val plain = LONG_RANDOM.replace(URL_CREDENTIALS.replace(value, "://•••@"), "•••")
                if (plain != value) plain else LONG_RANDOM.replace(URL_CREDENTIALS.replace(word.value, "://•••@"), "•••")
            }
        })
    }
    val rest = command.substring(end)
    if (rest.any { !it.isWhitespace() }) return "•••"
    out.append(rest)
    return if (out.length <= 240) out.toString() else out.take(240).toString() + "…"
}

/**
 * Review round 2 (codex): the task a Background row names, as [claudeRunningTasks] identifies it, for [command]
 * (a command [claudeForegroundCommands] read from the same [screen]). Null when the screen doesn't show exactly
 * one task for it. A row's Background sends only while a fresh read still shows this identity.
 */
internal fun claudeTaskForCommand(screen: String, command: String): String? {
    val commands = claudeForegroundCommands(screen)
    val tasks = claudeRunningTasks(screen)
    if (commands.size != tasks.size || commands.count { it == command } != 1) return null
    return tasks[commands.indexOf(command)]
}

/** The one foreground command on [screen] that a listed shell's [shell] command matches exactly, or null. */
internal fun foregroundCommandForShell(screen: String, shell: String): String? =
    foregroundRows(screen).filter { sameCommand(it, shell) }.singleOrNull()?.command
