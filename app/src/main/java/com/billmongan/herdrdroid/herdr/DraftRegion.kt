package com.billmongan.herdrdroid.herdr

/*
 * 2.2.15 (the user, 2026-12-04: "It said the message changed at the computer when trying to send vibe and I had to use
 * terminal view. That's a lie."). Two causes, both seen live in a Vibe 3.2.1 probe:
 *  1. Vibe wraps a long draft again when it redraws (a cursor move, a resize, its own redraws while it works): the
 *     same text breaks at other words ("citing file" / "and line" becomes "citing file and" / "line"). The draft
 *     reader keeps each screen row as a line, so two reads of the same draft differed and Send draft said "the draft
 *     changed". Drafts are now compared by their words ([sameDraftText]); only different words are a change.
 *  2. Send draft's last check on the computer compared the whole screen byte for byte with the app's read
 *     ([EXACT_VIEWPORT_CHECK]), so anything else that moved on screen in between (a running timer, a spinner, the
 *     usage gauge) refused Enter the same way. The check now reads only the input box ([DRAFT_REGION_CHECK]): the
 *     rows between the box's two edges, by their words, with the same edges, near where the app saw them.
 * A real change (other words, text added or removed, another box) still refuses, and the note says what changed.
 */

private val REGION_ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
private val REGION_SPACE = Regex("[ \\t\\r\u00A0]+")
private val EDGE_RULE = Regex("[\u2500-\u257F]{3}")
private val REGION_RULE = Regex("[\u2500\u2501]+")

/**
 * [rows] as words: styles dropped, every run of spaces (and the row breaks) one space, and a box rule of any length
 * one rule character (Vibe draws its box a column wider or narrower from one redraw to the next). As [DRAFT_REGION_CHECK] does.
 */
internal fun regionWords(rows: List<String>): String =
    rows.joinToString(" ") { it.replace(REGION_ANSI, "") }.replace(REGION_RULE, "\u2500").split(REGION_SPACE).filter { it.isNotEmpty() }.joinToString(" ")

/** A drawn rule row's box characters only, each run of rule lines one character: the text written into it is dropped. */
internal fun ruleShape(row: String): String =
    row.replace(REGION_ANSI, "").filter { it in '\u2500'..'\u257F' }.replace(REGION_RULE, "\u2500")

/** Blank rows allowed between the draft and its box's edge. */
private const val EDGE_GAP = 2

/** The rows of [viewport] (split as the computer splits them) from the edge above [agent]'s draft to the edge below, or null. */
internal fun draftRegion(viewport: String, agent: String?): IntRange? {
    val draft = paneDraftOf(viewport, agent)?.text ?: return null
    val lines = draft.lines().map { it.trim() }.dropLastWhile { it.isEmpty() }
    if (lines.isEmpty()) return null
    val plain = viewport.split('\n').map { it.replace(REGION_ANSI, "").trim() }
    // Where the draft's rows read in order: its first line ends a row, the rest are whole rows, with a drawn edge
    // (not a blank row) above and below, past at most [EDGE_GAP] blank rows inside the box (Vibe leaves one under a
    // short draft). Only one such place: two (the same words in the transcript, or a short draft that also ends a
    // footer row) is ambiguous, and the caller falls back to the whole-screen check.
    fun edge(from: Int, step: Int): Int? = (0..EDGE_GAP).map { from + it * step }
        .firstOrNull { it !in plain.indices || plain[it].isNotEmpty() }?.takeIf { it in plain.indices }
    val at = plain.indices.mapNotNull { i ->
        if (i + lines.size > plain.size || !plain[i].endsWith(lines[0]) ||
            !(1 until lines.size).all { k -> plain[i + k] == lines[k] }) return@mapNotNull null
        val top = edge(i - 1, -1) ?: return@mapNotNull null
        val bottom = edge(i + lines.size, 1) ?: return@mapNotNull null
        top..bottom
    }
    return at.singleOrNull()
}

/**
 * What [DRAFT_REGION_CHECK] is given for [region] of [viewport]: the digests of the box's words (rule characters as
 * typed), its top edge and its bottom edge, the edges' rows and the screen's row count.
 */
internal fun draftRegionArgs(viewport: String, region: IntRange): List<String> {
    val rows = viewport.split('\n')
    // Inside the box a rule was typed, so its length counts; only the edges are redrawn a column wider or narrower.
    val inner = rows.subList(region.first + 1, region.last).joinToString(" ") { it.replace(REGION_ANSI, "") }
        .split(REGION_SPACE).filter { it.isNotEmpty() }.joinToString(" ")
    // An edge that is not a drawn rule (Codex's "Working (12s)" line, a footer) may tick: it is compared by its words
    // without digits ("d:"), so a timer or gauge moving passes and another line there refuses (review r4).
    // A drawn rule is compared by its box characters only ("r:", [ruleShape]): Vibe writes its model name (and other
    // live text) into the top rule, and that text changing is not the box changing (2.2.15 integration, to-do d).
    fun edge(row: String) = if (EDGE_RULE.containsMatchIn(row.replace(REGION_ANSI, ""))) "r:" + sha256Hex(ruleShape(row).toByteArray(Charsets.UTF_8))
        else "d:" + sha256Hex(regionWords(listOf(row)).filterNot(Char::isDigit).toByteArray(Charsets.UTF_8))
    return listOf(
        sha256Hex(inner.toByteArray(Charsets.UTF_8)), edge(rows[region.first]), edge(rows[region.last]),
        region.first.toString(), region.last.toString(), rows.size.toString(),
    )
}

/**
 * On the computer, right before the key (review r2): the pane is at the bottom and not waiting on a question
 * (herdr's `pane get` before and after the read: scroll offset 0, status not "blocked"), the live screen has the same
 * row count, and the same rows the app saw hold the same edges with exactly the draft's words between them, however
 * they wrap. Exit 3 with the refusal mark otherwise, 4 when the pane can't be read.
 */
internal val DRAFT_REGION_CHECK = """
    import hashlib, json, re, subprocess, sys
    herdr, pane, inner, top, bottom, first, last, count = sys.argv[1:9]
    first, last, count = int(first), int(last), int(count)
    ANSI = re.compile(r'\x1b\[[0-9;?]*[ -/]*[@-~]')
    SPACE = re.compile('[ \t\r\u00a0]+')
    RULE = re.compile('[\u2500\u2501]+')
    def joined(rows):
        return ' '.join(ANSI.sub('', r) for r in rows)
    def spaced(text):
        return ' '.join(w for w in SPACE.split(text) if w)
    def words(rows):
        return spaced(RULE.sub('\u2500', joined(rows)))
    def digest(rows):
        return hashlib.sha256(spaced(joined(rows)).encode('utf-8')).hexdigest()
    def same_edge(arg, row):
        if arg.startswith('r:'):
            shape = RULE.sub('\u2500', ''.join(c for c in ANSI.sub('', row) if '\u2500' <= c <= '\u257f'))
            return arg[2:] == hashlib.sha256(shape.encode('utf-8')).hexdigest()
        if arg.startswith('d:'):
            return arg[2:] == hashlib.sha256(''.join(c for c in words([row]) if not c.isdecimal()).encode('utf-8')).hexdigest()
        return arg == hashlib.sha256(words([row]).encode('utf-8')).hexdigest()
    def settled():
        record = json.loads(subprocess.check_output([herdr, 'pane', 'get', pane], timeout=5))['result']['pane']
        return record.get('pane_id') == pane and (record.get('scroll') or {}).get('offset_from_bottom') == 0 and \
            record.get('agent_status') != 'blocked'
    try:
        if not settled():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
        raw = subprocess.check_output([herdr, 'pane', 'read', pane, '--source', 'visible', '--format', 'ansi'], timeout=5)
        if not settled():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
    except SystemExit:
        raise
    except Exception:
        sys.exit(4)
    if not raw.strip() or b'\x00' in raw:
        sys.exit(4)
    rows = raw.decode('utf-8', 'replace').split('\n')
    ok = len(rows) == count and 0 < first + 1 < last < count and \
        same_edge(top, rows[first]) and same_edge(bottom, rows[last]) and digest(rows[first + 1:last]) == inner
    if not ok:
        print('$CARD_REFUSED_MARK', flush=True)
        sys.exit($CARD_CHANGED_EXIT)
""".trimIndent()

/** [PaneDraftAction.lastChange] when the draft on a fresh read is the one shown: only something else moved. */
internal const val DRAFT_UNCHANGED = "unchanged"

/** Two reads of a draft that say the same thing: the same words, however the box wrapped them ([regionWords]). */
internal fun sameDraftText(a: String, b: String): Boolean = regionWords(a.lines()) == regionWords(b.lines())

private const val DRAFT_BLANKS = " \t\u000B\u000C\r\u00A0"
/** A row break or a cursor cell: what was there, a space or nothing, can't be read. */
private const val DRAFT_UNKNOWABLE = "\n\u2588\u258C\u2590\u2595\u258F"

/** [text]'s characters, and before each but the first: true for a space, false for none, null when it can't be told. */
private fun charsAndGaps(text: String): Pair<String, List<Boolean?>> {
    val chars = StringBuilder()
    val gaps = ArrayList<Boolean?>()
    var space = false
    var unknowable = false
    for (c in text) {
        when (c) {
            in DRAFT_UNKNOWABLE -> unknowable = true
            in DRAFT_BLANKS -> space = true
            else -> {
                if (chars.isNotEmpty()) gaps.add(if (unknowable) null else space)
                chars.append(c)
                space = false
                unknowable = false
            }
        }
    }
    return chars.toString() to gaps
}

/**
 * The text on screen is the text the card showed, apart from how it is drawn: wrapping, spacing or a cursor block
 * (2.2.32). A space added or taken out inside a row is an edit; where either read has a row break or a cursor cell,
 * a space and none can't be told apart, so that passes. A "…" is a character like any other: someone can type it.
 */
internal fun sameShownDraft(shown: String, now: String): Boolean {
    val (a, gapsA) = charsAndGaps(shown)
    val (b, gapsB) = charsAndGaps(now)
    return a == b && gapsA.indices.all { gapsA[it] == null || gapsB[it] == null || gapsA[it] == gapsB[it] }
}

/**
 * What changed between the draft shown and the one on screen now, in a few words, for the refusal: where the words
 * first differ and how they read now (or that the box is empty, or text was added or removed at the end).
 */
internal fun draftChangeNote(shown: String, now: String?): String {
    if (now.isNullOrBlank()) return "the input box is empty now"
    val a = regionWords(shown.lines()).split(' ')
    val b = regionWords(now.lines()).split(' ')
    val at = a.indices.firstOrNull { it >= b.size || a[it] != b[it] }
    return when {
        at == null && b.size > a.size -> "text was added at the end: \"${b.drop(a.size).take(8).joinToString(" ")}\""
        at == null -> "it reads the same"
        at >= b.size -> "it ends earlier now, after \"${b.takeLast(6).joinToString(" ")}\""
        else -> "word ${at + 1} on now reads \"${b.drop(at).take(8).joinToString(" ")}\""
    }
}

/** Share the server sender's per-tab lock across the final viewport check and Enter on every phone. */
internal val DRAFT_SEND_LOCK = """
    import fcntl, os, pwd, re, stat, sys
    label, command = sys.argv[1:]
    if not re.fullmatch(r'[A-Za-z0-9_.:-]+', label):
        sys.exit(3)
    user = pwd.getpwuid(os.getuid()).pw_name
    path = '/tmp/' + user + '-pane-send.' + label + '.lock'
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    info = os.fstat(fd)
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid():
        sys.exit(3)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        sys.exit(3)
    os.set_inheritable(fd, True)
    os.execl('/bin/sh', 'sh', '-c', command)
""".trimIndent()
