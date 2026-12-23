package com.billmongan.herdrdroid.herdr

/*
 * 2.3.0 (the user: "Phantom draft reported in omp"): Oh My Pi draws its own suggestion in an empty box, often the last
 * message again. Its colour can't prove the box empty, because a theme may draw typed text in the same colour
 * ([AgentComposers.line]). What does prove it: a suggestion goes as soon as one character is typed and comes back when
 * that character is deleted, while typed text stays beside it. So a send that finds only suggestion-coloured text types
 * one character, reads the box and deletes the character ([Herdr.withoutProvenSuggestion]). Only a box that read
 * exactly that character was empty; anything else is held as a draft, as before.
 */

/** Characters a probe may type: plain letters, which submit, answer and complete nothing. One not in the box is taken. */
private const val PROBE_CHARS = "zqxjkvwZQXJKVW"

internal fun probeChar(box: String): Char? = PROBE_CHARS.firstOrNull { it !in box }

/** The box's text as [SUGGESTION_PROBE] compares it: without any whitespace, so a new wrap is no change. */
internal fun probeDigest(box: String): String = sha256Hex(box.filterNot(Char::isWhitespace).toByteArray(Charsets.UTF_8))

/** The most a probe may take, slow server included. */
internal const val PROBE_SECONDS = 30L

/** How long the same text is not probed again after a probe that did not prove it a suggestion. */
internal const val PROBE_AGAIN_MS = 60_000L

/** How long a pane is not probed at all after its probe character could not be seen deleted. */
internal const val PROBE_LEFT_MS = 10 * 60_000L

/** What one probe of a box holding [box] showed. */
internal enum class ProbeVerdict {
    /** The box read exactly the probe character, and then the suggestion again (or nothing). */ SUGGESTION,
    /** The text stayed, or something else was read. The character is gone again. */ HELD,
    /** The character was not seen, or not seen deleted. */ UNSURE,
}

/** Judges the two screens a probe with [key] read: [seen] with the character typed, [after] once it was deleted. */
internal fun judgeProbe(box: String, key: Char, seen: String?, after: String?): ProbeVerdict {
    if (seen == null || after == null) return ProbeVerdict.UNSURE
    val back = AgentComposers.line(after, "omp") ?: return ProbeVerdict.HELD
    return if (AgentComposers.line(seen, "omp") == key.toString() && (back.isBlank() || sameDraftText(back, box))) ProbeVerdict.SUGGESTION
    else ProbeVerdict.HELD
}

/**
 * The whole probe, in one run on the computer, so a link lost in the middle can't leave the character behind. It types
 * only while the box holds the text the app read, twice 0.4 s apart (nobody is typing), with the pane at the bottom
 * and not blocked. It presses Backspace once, only after it saw the character in the box. Prints the two styled screens
 * as JSON for [judgeProbe]. Exit 3 with the refusal mark when the box or pane changed, 4 when it can't be read;
 * nothing was typed then.
 */
internal val SUGGESTION_PROBE = """
    import hashlib, json, re, signal, subprocess, sys, time
    herdr, pane, key, expected = sys.argv[1:5]
    signal.signal(signal.SIGHUP, signal.SIG_IGN)
    ANSI = re.compile(r'\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)')
    def run(*args):
        return subprocess.check_output([herdr, 'pane'] + list(args), stderr=subprocess.DEVNULL, timeout=5)
    def settled():
        record = json.loads(run('get', pane))['result']['pane']
        return record.get('pane_id') == pane and (record.get('scroll') or {}).get('offset_from_bottom') == 0 and \
            record.get('agent_status') != 'blocked'
    def read():
        return run('read', pane, '--source', 'visible', '--format', 'ansi').decode('utf-8', 'replace')
    def box(raw):
        rows = [ANSI.sub('', r).rstrip() for r in raw.split('\n')]
        while rows and not rows[-1]:
            rows.pop()
        for i in range(len(rows) - 1, max(0, len(rows) - 32), -1):
            if rows[i].startswith('\u2570\u2500'):
                more = rows[i + 1:]
                if ' > ' not in rows[i - 1] or any(r and not r.startswith('   ') for r in more):
                    return None
                return ''.join(''.join([rows[i][2:]] + more).split())
        return None
    def unchanged():
        text = box(read())
        return text is not None and hashlib.sha256(text.encode('utf-8')).hexdigest() == expected and settled()
    def look(ok, times):
        for _ in range(times):
            time.sleep(0.2)
            try:
                raw = read()
                text = box(raw)
                if text is not None and ok(text) and settled():
                    return raw
            except Exception:
                pass
        return None
    try:
        for wait in (0.4, 0):
            if not unchanged():
                print('$CARD_REFUSED_MARK', flush=True)
                sys.exit($CARD_CHANGED_EXIT)
            time.sleep(wait)
    except SystemExit:
        raise
    except Exception:
        sys.exit(4)
    seen = after = None
    try:
        run('send-text', pane, key)
    except Exception:
        pass  # it may be in the box all the same
    # Read twice: the first frame with the character can be half drawn.
    if look(lambda t: key in t, 20):
        seen = look(lambda t: key in t, 5)
    if seen:
        try:
            run('send-keys', pane, 'backspace')
        except Exception:
            pass
        after = look(lambda t: key not in t, 15)
    print(json.dumps({'seen': seen, 'after': after}), flush=True)
""".trimIndent()
