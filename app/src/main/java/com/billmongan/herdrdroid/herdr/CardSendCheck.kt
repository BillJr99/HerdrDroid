package com.billmongan.herdrdroid.herdr

/**
 * 2.2.7 (the user, "check right before send"): run on the computer just before a card's keys, in the
 * same command. Reads the pane's occupant, its visible screen and its occupant again; exits 0 only
 * when both occupant reads and the screen match the digests the card was checked against, 3 when
 * anything changed, 4 when it couldn't read. Takes no prompt text: only the pane id and two digests.
 */
internal val CARD_SEND_CHECK = """
    import hashlib, json, re, subprocess, sys
    herdr, pane, occupant, screen = sys.argv[1:5]
    def call(*args):
        return subprocess.check_output([herdr, 'pane', *args])
    def v(x):
        if isinstance(x, str):
            b = x.encode('utf-8')
        elif type(x) is int:
            b = str(x).encode('ascii')
        else:
            return b'-\n'
        return str(len(b)).encode('ascii') + b':' + b + b'\n'
    # 2.2.8: a screen digest of '-' checks the occupant only, wherever the pane is scrolled.
    ANYSCROLL = screen == '-'
    # The pane's agent as herdr names it, from the last occupant read (Hermes's composer rule only for 'hermes').
    SEEN = {}
    def identity():
        p = json.loads(call('get', pane))['result']['pane']
        if p.get('pane_id') != pane or (not ANYSCROLL and (p.get('scroll') or {}).get('offset_from_bottom') != 0):
            return None
        s = p.get('agent_session')
        s = s if isinstance(s, dict) else {}
        f = [p.get(k) for k in ('pane_id', 'tab_id', 'workspace_id', 'agent', 'foreground_cwd', 'cwd', 'terminal_id')]
        f += [s.get(k) for k in ('kind', 'agent', 'value')]
        SEEN['agent'] = p.get('agent')
        return hashlib.sha256(b''.join(v(x) for x in f)).hexdigest()
    # Only the agent's own timer line (cardTimerLine in Herdr.kt): its last (Ns), nothing else.
    ARROWS = '\u2191/\u2193'.encode('utf-8')
    HINTS = (b'(?:(type [0-9/]+, or )?' + ARROWS + b' to select, enter to confirm|' + ARROWS +
             b' to select, enter to lock, tab next question|type your answer and press enter)')
    TIMER_LINE = re.compile(b'^' + HINTS + rb'[ \t\r\x0b\x0c]*\([0-9]+s\)$')
    # Hermes's composer under a live prompt (hermesComposerRows in Herdr.kt): its top rule and footer only.
    HERMES_HINT = re.compile(b'^' + HINTS + rb'(?:[ \t\r\x0b\x0c]*\([0-9]+s\))?$')
    RULE = '\u2500'.encode('utf-8')
    HERMES_RULE = re.compile(b'^' + RULE + RULE + b'.*(?:' + RULE + rb'|\.\.\.|' + '\u2026'.encode('utf-8') + b')$')
    HERMES_INPUT = re.compile(b'^(?:' + b'|'.join(re.escape(c.encode('utf-8')) for c in ('\u26a0', '?', '\u270e', '\U0001f510', '\U0001f511', '\u2699')) +
                              b')(?:' + '\ufe0f'.encode('utf-8') + b')?[ \t]*(?:' + '\u276f'.encode('utf-8') + b'|' + '\u203a'.encode('utf-8') + b')(?:[ \t].*)?$')
    HERMES_BOTTOM = re.compile(b'^(?:' + RULE + b')+$')
    HERMES_FOOTER = re.compile('^\u2624 [^ ]+ \u00b7 ~?[0-9][0-9.,]*[km]?/[0-9][0-9.,]*[km]?(?: \u00b7 .*)?$'.encode('utf-8'))
    OMP_STATUS = re.compile(rb'^[^ ]+ ([^ ]+ )?> (.* > )?' + '\U0001f4c1'.encode('utf-8') + rb' [^ ]+ (> .* )?' + '\u25b6\u2500'.encode('utf-8') + rb'.*$')
    OMP_ASK_TOP = re.compile(r'^╭(?:─)+[ \t]*ask([ \t]*·[ \t]*[0-9]+[ \t]+of[ \t]+[0-9]+[ \t]+answered)?([ \t]*\([0-9]+s\))?[ \t]*(?:─)*╮$'.encode('utf-8'))
    OMP_ASK_STATUS = re.compile(r'^❓ [0-9]+[hms]( ?[0-9]+[hms]){0,2} > ((⬢|⦸|◑) [^>]+ > )?📁 [^ \t]+ ▶─(─|[0-9.%kKmM]|╎|┃)*$'.encode('utf-8'))
    ELAPSED_ROW = re.compile('\u2570'.encode('utf-8') + b'(?:' + '\u2500'.encode('utf-8') + rb')+ elapsed [0-9hms.]+ (?:' +
                             '\u2500'.encode('utf-8') + b')+' + '\u256f'.encode('utf-8') + b'$')
    # Oh My Pi's approval box (cardScreenRows in Herdr.kt): its rows count as they are.
    BOX_TOP = re.compile(('\u256d\u2500 allow tool: ').encode('utf-8') + b'.*' + '\u256e'.encode('utf-8') + b'$')
    BOX_BOTTOM = re.compile('\u2570'.encode('utf-8') + b'(?:' + '\u2500'.encode('utf-8') + b')+' + '\u256f'.encode('utf-8') + b'$')
    def shown(line):
        return re.sub(rb'\x1b\[[0-9;?]*[ -/]*[@-~]', b'', line).lower().strip(b' \t\r\x0b\x0c')
    DIGIT = re.compile(rb'[0-9]')
    GLYPH = re.compile(rb'\xe2[\xa0-\xa3][\x80-\xbf]|' + b'|'.join(re.escape(c.encode('utf-8')) for c in
                       '\u00b7\u2722\u2733\u2736\u273b\u273d\u25d0\u25d3\u25d1\u25d2\u25c6\u25c7\u25c8\u2022'))
    SPIN = rb'\xe2[\xa0-\xa3][\x80-\xbf]'
    def alt(cs):
        return b'|'.join(re.escape(c.encode('utf-8')) for c in cs)
    # cardUnderRow's CARD_STATUS_ROW in Herdr.kt: Grok's, Claude's / Codex's / Antigravity's, Hermes's.
    STATUS = re.compile(rb'^(?:(?:' + SPIN + b'|' + alt('\u25c6\u25c7\u25c8') + rb') .*\[stop\]$|(?:' + SPIN + b'|' +
                        alt('\u273b\u2736\u2733\u2722\u00b7\u273d\u25c7\u25c6\u2022') + rb') .*\(.*esc to interrupt\)$|' +
                        b'(?:' + '\u2500'.encode('utf-8') + b')+ ' + SPIN + b' Working)')
    CSI = re.compile(rb'\x1b\[[0-9;?]*[ -/]*[@-~]')
    COUNTER = re.compile(rb'(?:' + alt('\u21e3\u2193') + rb') ?[0-9]+(\.[0-9]+)?[kKM]?')
    RUNTIME = re.compile(rb'([0-9]+h ?)?([0-9]+m ?)?[0-9]+(\.[0-9]+)?[smh]')
    WORD = b'0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ'
    def tokens(t, rx, before, to):
        # cardTokens in Herdr.kt: one left-to-right scan, a match only where it stands on its own.
        out = b''
        i = 0
        while True:
            m = rx.search(t, i)
            if m is None:
                return out + t[i:]
            st, en = m.start(), m.end()
            ok = (en == len(t) or t[en] not in WORD) and (not before or st == 0 or not (t[st - 1] in WORD or t[st - 1:st] == b'.'))
            if ok:
                out += t[i:st] + to(m.group(0))
                i = en
            else:
                out += t[i:st + 1]
                i = st + 1
    QUEUE_AGE = re.compile(rb'^(\? [1-9][0-9]* questions?)(?: ' + '\u00b7'.encode('utf-8') + rb' (?:[0-9]+[dhms] ?)+)?$')
    QUEUE_WORKING = re.compile(rb'^((?:' + alt('\u2022\u25e6') + rb') .+ \()(?:[0-9]+h )?(?:[0-9]+m )?[0-9]+s( ' +
                               '\u2022'.encode('utf-8') + rb' esc to interrupt\) ' + '\u00b7'.encode('utf-8') +
                               rb' [0-9]+ background terminals? running ' + '\u00b7'.encode('utf-8') + rb' /ps to view ' +
                               '\u00b7'.encode('utf-8') + rb' /stop to close)$')
    def shape(line, agent):
        # cardUnderRow in Herdr.kt: a running status row's moving parts as tokens, every other byte as it is.
        x = line.strip(b' \t\r\x0b\x0c')
        shown = CSI.sub(b'', x).strip(b' \t\r\x0b\x0c')
        queue_age = QUEUE_AGE.fullmatch(shown) if agent == 'codex' else None
        if queue_age:
            return queue_age.group(1)
        queue_clock = QUEUE_WORKING.fullmatch(shown) if agent == 'codex' else None
        if queue_clock:
            return queue_clock.group(1) + b'T' + queue_clock.group(2)
        if not STATUS.search(shown):
            return x
        out = b''
        spun = False
        for k, seg in enumerate(re.split(rb'(\x1b\[[0-9;?]*[ -/]*[@-~])', x)):
            if k % 2:
                out += seg
                continue
            if not spun:
                g = GLYPH.search(seg)
                if g:
                    seg = seg[:g.start()] + b'*' + seg[g.end():]
                    spun = True
            seg = tokens(seg, COUNTER, False, lambda v: re.match(rb'[^0-9]*', v).group(0) + b'N')
            seg = tokens(seg, RUNTIME, True, lambda v: b'T')
            out += seg
        return out
    def timer(line, t):
        return re.sub(rb'(?s)^(.*)\([0-9]+s\)', rb'\1(Ns)', line, count=1) if TIMER_LINE.match(t) else line
    V = '\u2502'.encode('utf-8')
    T = '\u251c'.encode('utf-8')
    TL = '\u256d'.encode('utf-8')
    BL = '\u2570'.encode('utf-8')
    def region(t):
        # The one proven approval box (ompApprovalRegion in Herdr.kt), or None.
        tops = [i for i, x in enumerate(t) if BOX_TOP.match(x)]
        if len(tops) != 1:
            return None
        top = tops[0]
        bottom = -1
        for i in range(top + 1, len(t)):
            if BOX_BOTTOM.match(t[i]):
                bottom = i
                break
            if not (t[i].startswith(V) or t[i].startswith(T)):
                return None
        if bottom < 0 or any(BOX_BOTTOM.match(x) for x in t[bottom + 1:]):
            return None
        elapsed = -1
        for i in range(top - 1, max(0, top - 3) - 1, -1):
            if ELAPSED_ROW.match(t[i]):
                elapsed = i
                break
            if t[i].startswith((TL, BL, V, T)):
                break
        if elapsed >= 0:
            j = elapsed - 1
            while j >= 0 and t[j].startswith(V):
                j -= 1
            if j < 0 or not t[j].startswith(TL):
                elapsed = -1
        return top, bottom, elapsed
    def omp_ask_status(t, corner):
        if corner < 4 or t[corner] != '╰─'.encode('utf-8') or not OMP_ASK_STATUS.match(t[corner - 1]) or not t[corner - 2].startswith('⎋ '.encode('utf-8')):
            return -1
        bottom = corner - 3
        while bottom >= 0 and not t[bottom]:
            bottom -= 1
        if bottom < 2 or not BOX_BOTTOM.match(t[bottom]):
            return -1
        top = bottom - 1
        while top >= 0 and t[top].startswith(V) and t[top].endswith(V):
            top -= 1
        return corner - 1 if top >= 0 and top < bottom - 1 and OMP_ASK_TOP.match(t[top]) else -1
    # OpenCode's hint rows (openCodeUnderStart in Herdr.kt): every row under the last one is one fixed row.
    OC_HINT = re.compile(('(?:\u21c6|\u2190\u2192)[ \t]+select[ \t]+enter[ \t]+confirm$|enter[ \t]+(?:submit|confirm|toggle)[ \t]+esc[ \t]+dismiss$').encode('utf-8'))
    # OpenCode's positively identified chrome under the hint (openCodeChromeRow in Herdr.kt); every other row stays as it is.
    OC_FOOTER = re.compile(rb'^(?:~(?:/[^ ]*)?|/[^ /]+/[^ ]*)(?: +[0-9][0-9.,]*[km]?(?: \([0-9]+%\))?)? +ctrl\+p commands$')
    OC_SIDE = re.compile(rb'^(?:[0-9][0-9.,]*[km]? tokens|[0-9]+% used|\$[0-9][0-9.,]* spent)$')
    OC_SPIN = re.compile(rb'^\xe2[\xa0-\xa3][\x80-\xbf] .', re.S)
    def oc_chrome(line, x):
        c = x[3:] if x.startswith('\u2503'.encode('utf-8')) else x
        c = c.lstrip(b' \t\r\x0b\x0c')
        if c == b'' or OC_FOOTER.match(c):  # a footer needs the native hint on its row; a bare path is not chrome
            return b'<opencode-quiet>'
        if c == b'press ctrl+b to move running work to the background':
            return b'<opencode-bg>'
        if OC_SIDE.match(c):
            return b'<opencode-side>'
        if OC_SPIN.match(c):
            return re.sub(rb'\xe2[\xa0-\xa3][\x80-\xbf]', b'*', line, count=1)
        return None
    def rows(lines, agent):
        t = [shown(line) for line in lines]
        oc_under = -1
        if isinstance(agent, str) and (agent == 'opencode' or agent.startswith('opencode-')):
            hints = [i for i, x in enumerate(t) if OC_HINT.search(x)]
            oc_under = hints[-1] + 1 if hints else -1
        r = region(t)
        f = max((i for i, x in enumerate(t) if x), default=-1)
        hermes = (f - 3, f) if agent == 'hermes' and f >= 4 and HERMES_FOOTER.match(t[f]) and HERMES_BOTTOM.match(t[f - 1]) and \
            HERMES_INPUT.match(t[f - 2]) and HERMES_RULE.match(t[f - 3]) and HERMES_HINT.match(t[f - 4]) else (-1, -1)
        omp_ask = omp_ask_status(t, f) if agent == 'omp' else -1
        out = []
        for i, line in enumerate(lines):
            if i == hermes[0]:
                out.append(b'<hermes-rule>')
            elif i == hermes[1]:
                out.append(b'<hermes-footer>')
            elif i == omp_ask:
                out.append(b'<omp-ask-status>')
            elif oc_under >= 0 and i >= oc_under and oc_chrome(line, t[i]) is not None:
                out.append(oc_chrome(line, t[i]))
            elif r is None:
                out.append(timer(line, t[i]))
            elif r[0] <= i <= r[1]:
                out.append(line)
            elif i == r[2]:
                out.append(re.sub(rb'elapsed [0-9hms.]+', b'elapsed N', line, count=1))
            elif i == r[1] + 1 and OMP_STATUS.match(t[i]):
                rest = t[i].partition(b' ')[2]
                if not rest.startswith(b'> '):
                    rest = rest.partition(b' ')[2]
                out.append(b'<status> ' + re.sub(b'(?:' + RULE + b')+', RULE, rest))
            else:
                out.append(timer(line, t[i]))
        return out
    codex = re.fullmatch(r'c:([0-9]{1,6}):([0-9a-f]{64})', screen)
    CODEX_WORKING = re.compile(r'(?:•|◦) Working \(([0-9]+h )?([0-9]+m )?[0-9]+s • esc to interrupt\)(.*)'.encode())
    # 2.2.8: "r:<rows under>:<rows>:<digest>" compares the dialog's rows only (cardGuardScreen).
    REGION = None
    m = re.fullmatch(r'r:([0-9]{1,6}):([1-9][0-9]{0,5}):([0-9a-f]{64})', screen)
    if m:
        REGION = (int(m.group(1)), int(m.group(2)), m.group(3))
    if screen == '-':
        # 2.2.8: the occupant only (a message queued behind a question): 0, 5 when it changed, 4.
        try:
            before = identity()
            after = identity()
        except Exception:
            sys.exit(4)
        if before is not None and before == after == occupant:
            sys.exit(0)
        print('@@herdrdroid-occupant-refused@@', flush=True)
        sys.exit(5)
    try:
        before = identity()
        visible = call('read', pane, '--source', 'visible', '--format', 'ansi')
        after = identity()
        if b'\x00' in visible:
            print('@@herdrdroid-card-refused@@', flush=True)
            sys.exit(3)  # a NUL never matches (the shell check can't hold one); as cardScreenDigest
        if codex is not None:
            lines = visible.split(b'\n')
            if visible.endswith(b'\n'):
                lines.pop()
            at = len(lines) - 1 - int(codex.group(1))
            tick = at >= 0 and CODEX_WORKING.fullmatch(
                re.sub(rb'\x1b\[[0-9;?]*[ -/]*[@-~]', b'', lines[at]).rstrip(b' \t\r\v\f')
            )
            if tick and SEEN.get('agent') == 'codex':
                lines[at] = b'<codex-working>' + tick.group(3)
                seen = hashlib.sha256(b'\n'.join(lines) + b'\n').hexdigest()
                if before == after == occupant and seen == codex.group(2):
                    sys.exit(0)
            print('@@herdrdroid-card-refused@@', flush=True)
            sys.exit(3)
        if REGION is not None:
            # 2.2.8: the dialog's rows only, each with only its ends trimmed (cardRegionDigest in Herdr.kt).
            below, count, want = REGION
            lines = visible.split(b'\n')
            if visible.endswith(b'\n'):
                lines = lines[:-1]
            r = rows(lines, SEEN.get('agent'))
            start = len(r) - below - count
            seen = None
            if start >= 0:
                seg = r[start:len(r) - below]
                # Codex's review 4B: the rows under the dialog by their shape (cardUnderRow in Herdr.kt).
                under = r[len(r) - below:]
                seen = hashlib.sha256(b''.join(x.strip(b' \t\r\x0b\x0c') + b'\n' for x in seg) + b'@@under@@\n' +
                                      b''.join(shape(x, SEEN.get('agent')) + b'\n' for x in under)).hexdigest()
            if before == after == occupant and seen == want:
                sys.exit(0)
            # The dialog's rows changed or aren't there: refused, as the whole-screen check refuses.
            print('@@herdrdroid-card-refused@@', flush=True)
            sys.exit(3)
        visible = b'\n'.join(rows(visible.split(b'\n'), SEEN.get('agent')))
        if visible and not visible.endswith(b'\n'):
            visible += b'\n'
        seen = hashlib.sha256(visible).hexdigest()
    except Exception:
        sys.exit(4)
    if before == after == occupant and seen == screen:
        sys.exit(0)
    # 2.2.8 (Codex's re-review 6): the refusal says so, so a failed key write is never taken for it.
    print('@@herdrdroid-card-refused@@', flush=True)
    sys.exit(3)
""".trimIndent()
