package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

internal data class ClaudeBatchResult(
    val ok: Boolean, val row: Int, val keys: Int, val herdrMs: Long, val elapsedMs: Long,
    val viewport: String, val proof: List<Int>,
)

/**
 * Run one verified question visit, with one-based visible rows. The caller matches the
 * review to the confirmed answers before requesting Submit. Only null (unsupported
 * before any key) permits the ordinary path. A lost response never permits a replay.
 */
internal suspend fun Herdr.claudeAnswerBatch(
    paneId: String, connection: Any, permit: WritePermit, guard: CardGuard, shown: Prompt,
    ticks: Map<Int, Boolean> = emptyMap(), pick: Int? = null, text: String? = null,
    next: Boolean = false, submit: Boolean = false, raw: String? = null,
    ask: LoggedAsk? = null, before: Map<Int, Boolean>? = null,
): ClaudeBatchResult? {
    val tabs = shown.shownParts().tabs
    val at = tabs.withIndex().singleOrNull { it.value.current }?.index ?: return null
    if (core || tabs.size < 3 || !tabs.last().submit || shown.terminalReview || shown.readingQuestion ||
        !shown.claudeAsk || shown.clipped || tabs[at].submit != submit ||
        submit && (shown.approvalIdentity.isNullOrBlank() || shown.selected != "1" ||
            shown.choices.map { it.label } != listOf("Submit answers", "Cancel") || tabs.any { !it.submit && !it.done }) ||
        text != null && (text.isBlank() || text.length > 512 || text.any { it.isISOControl() })) return null
    val digest = if (raw != null) {
        if (!cardGuardScreenMatches(raw, guard.screen, "claude")) throw CardChanged()
        sha256Hex(raw.toByteArray())
    } else guard.screen.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
    val wanted = JSONObject()
    ticks.forEach { (row, value) -> wanted.put(row.toString(), value) }
    val plan = JSONObject().put("ticks", wanted).put("pick", pick).put("text", text)
        .put("next", next).put("submit", submit).put("tab", at).put("count", tabs.size - 1)
    val previous = JSONObject()
    before?.forEach { (row, value) -> previous.put(row.toString(), value) }
    plan.put("before", previous)
    if (ask != null) {
        if (ask.questions.size != tabs.size - 1) throw CardChanged()
        val questions = JSONArray()
        for (q in ask.questions) {
            val choices = JSONArray()
            q.labels.forEach { choices.put(JSONObject().put("label", it)) }
            questions.put(JSONObject().put("header", q.header).put("question", q.question)
                .put("multiSelect", q.multi).put("options", choices))
        }
        plan.put("ask", questions)
        if (plan.toString().toByteArray().size > 48_000) return null
    }
    val args = listOf(paneId, guard.occupant, digest, plan.toString()).joinToString(" ") { shq(it) }
    val result = runWriteResult("$PY -c ${shq(CLAUDE_ANSWER_BATCH)} $herdr $args", connection, permit)
    if (result.exit == 126 || result.exit == 127) return null
    if (result.exit != 0 || !result.out.startsWith(CLAUDE_BATCH_MARK)) throw DeliveryUncertain("No receipt for Claude answers.")
    return claudeBatchReceipt(JSONObject(result.out.removePrefix(CLAUDE_BATCH_MARK)), shown, submit)
}

internal fun claudeBatchReceipt(data: JSONObject, shown: Prompt, submit: Boolean): ClaudeBatchResult? {
    val keys = data.getInt("keys")
    if (keys == 0 && data.optBoolean("unsupported")) return null
    val proof = data.getJSONArray("proof")
    val viewport = data.getString("viewport")
    val ok = data.getBoolean("ok") && (!submit || claudeSubmitReceipt(shown, viewport))
    return ClaudeBatchResult(ok, data.getInt("row"), keys, data.getLong("herdrMs"),
        data.getLong("elapsedMs"), viewport, List(proof.length()) { proof.getInt(it) })
}

internal const val CLAUDE_BATCH_MARK = "@@claude-answer-batch@@"

/** Share the card guard's exact occupant framing. A redraw must match the expected single edit. */
internal val CLAUDE_ANSWER_BATCH by lazy {
    val identity = CARD_SEND_CHECK.substringBefore("# Only the agent's own timer line").trimEnd()
    identity + "\n" + """
        import time
        plan = json.loads(sys.argv[5])
        started = time.monotonic()
        result = dict(ok=False, keys=0, row=0, proof=[], viewport='', herdrMs=0)
        def call(*args):
            start = time.monotonic()
            try:
                return subprocess.check_output([herdr, 'pane', *args], timeout=3, stderr=subprocess.DEVNULL)
            finally:
                result['herdrMs'] += round(1000 * (time.monotonic() - start))
        def require(ok):
            if not ok:
                raise ValueError()
        def read():
            require(identity() == occupant and SEEN['agent'] == 'claude')
            data = call('read', pane, '--source', 'visible', '--format', 'ansi')
            require(identity() == occupant and b'\0' not in data)
            result['viewport'] = data.decode()
            return data

        style = re.compile(r'\x1b\[[0-9;]*m')
        active = re.compile(r'\x1b\[(?:[0-9;]*;)?48;(?:2;\d+;\d+;\d+|5;\d+)m')
        option = re.compile(r'([❯› ] )([1-9]\d?)\. (?:\[([ xX✓✔])\] )?(.+)')
        # ClaudeCompactAsk.view: prove one logged question, an ordered subset of
        # its numbered rows and one focused row. Hidden rows supply no checked state.
        ask = plan.get('ask')
        before = {int(i): value for i, value in plan.get('before', {}).items()}
        more = re.compile(r'[↑↓] [1-9]\d* more')
        indicator = re.compile(r'(?:[↑↓] [1-9]\d* more lines?\s*·\s*)?\+[1-9]\d* more options?(?:\s*·\s*Options? .+ selected)?')
        part = re.compile(r'(?:  )?(?:([❯›↑↓]) |  )([1-9]\d?)\. (?:\[([ xX✓✔])\] ?)?(.*)')
        def folded(value):
            return ''.join(x for x in value if x.isalnum())
        def header(raw):
            mark, = re.finditer(r'\x1b\[(?:1;)?7m',raw)
            selected = style.sub('', raw[mark.end():].split('\x1b[',1)[0]).strip()
            fields = re.split(' {2,}',style.sub('',raw).strip())[1:]
            at, = [i for i, field in enumerate(fields) if field == selected]
            done = [field.endswith(' ✔') for field in fields[:-1]]
            titles = [field[:-2] if field.endswith(' ✔') else field for field in fields]
            require(len(titles) == plan['count']+1 and titles[-1]=='Submit')
            return at, done, titles
        def compact(raw, lines, edge):
            require(ask and len(ask) == plan['count'])
            rule = max((i for i in range(edge) if re.fullmatch('─{4,}', lines[i])), default=-1)
            start = rule + 1
            while start < edge and not lines[start]: start += 1
            titles = [q.get('header') for q in ask] + ['Submit']
            marked, done = None, None
            if start < edge and lines[start].startswith('  Ask  '):
                marked, done, shown = header(raw[start])
                require(titles == shown)
                start += 1
            body = lines[start:edge]
            while body and not body[-1]: body.pop()
            action = re.fullmatch(r'\s*([❯›])?\s*(Next|Submit)', body[-1]) if body else None
            if action: body.pop()
            first = next(i for i,x in enumerate(body) if part.fullmatch(x) or more.fullmatch(x.strip()))
            lead = folded(''.join(body[:first]))
            rows = [part.fullmatch(x) for x in body[first:] if part.fullmatch(x)]
            ids = [int(m[2]) for m in rows]
            require(ids == sorted(set(ids)))
            def fits(q):
                words = folded(q['question'])
                if not (words == lead if rule >= 0 or marked is not None else words.endswith(lead)): return False
                typed = len(q['options']) + 1
                if not lead and not any(n < typed for n in ids): return False
                if q['multiSelect'] != bool(action): return False
                for n, m in zip(ids, rows):
                    if n > typed or bool(m[3]) != bool(action): return False
                    if n < typed:
                        label = folded(m[4])
                        if not label or not folded(q['options'][n-1]['label']).startswith(label): return False
                return True
            at, = [i for i,q in enumerate(ask) if fits(q)]
            require(marked is None or marked == at)
            labels = [o['label'] for o in ask[at]['options']]
            typed = len(labels)+1
            labels.append('Type something else')
            focus = [int(m[2]) for m in rows if m[1] in ('❯','›')]
            if action and action[1]: focus.append(typed+1)
            require(len(focus) == 1)
            if typed in ids:
                pos = next(i for i,x in enumerate(body) if part.fullmatch(x) and int(part.fullmatch(x)[2]) == typed)
                value = ' '.join([rows[-1][4]] + [x.strip() for x in body[pos+1:] if x.strip() and not more.fullmatch(x.strip())])
                if value not in ('Type something', 'Type something.', 'Type something else'):
                    labels[-1] = value
            return dict(at=at, titles=titles, labels=labels, done=done, focus=focus[0],
                        checks={int(m[2]): m[3]!=' ' for m in rows if m[3]},
                        action=action[2] if action else None, compact=True)
        def dialog(data):
            raw = data.decode().rstrip().splitlines()
            lines = [style.sub('', x).rstrip() for x in raw]
            footer = re.compile('(?:↑/↓ to navigate · )?(?:←/→ to switch · )?'
                '(?:enter to (?:select|submit|confirm)|space to toggle)'
                '(?: · ctrl\\+g to edit in Vim)? · esc to cancel')
            for edge in range(len(lines)-1, max(0,len(lines)-5),-1):
                if not footer.fullmatch(' '.join(x.strip() for x in lines[edge:])): continue
                bottom = max((i for i in range(edge) if lines[i].strip()), default=0)
                if indicator.fullmatch(lines[bottom].strip()):
                    return compact(raw, lines, bottom)
                if any(more.fullmatch(x.strip()) for x in lines[:edge]):
                    return compact(raw, lines, edge)
                break
            return whole(raw, lines)

        def whole(raw, lines):
            top, = [i for i, x in enumerate(lines) if
                    (x.startswith('←') and x.endswith('→') and '✔ Submit' in x) or
                    (x.startswith('  Ask  ') and x.endswith(' Submit'))]
            require(top and re.fullmatch('─{4,}', lines[top-1]))
            bar = lines[top]
            modern = bar.startswith('  Ask  ')
            body = lines[top+1:]
            if modern:
                at, done, titles = header(raw[top])
                require(all(not x or x.startswith('  ') for x in body))
                body = [x[2:] for x in body]
                footer = body.pop()
                require(re.fullmatch('(?:↑/↓ to navigate · )?(?:←/→ to switch · )?'
                    '(?:enter to (?:select|submit|confirm)|space to toggle)'
                    '(?: · ctrl\\+g to edit in Vim)? · esc to cancel', footer))
                while body and not body[-1]: body.pop()
            else:
                mark, = active.finditer(raw[top])
                at = len(re.findall('[☐☒✔]', style.sub('',raw[top][:mark.start()])))
                done = [c == '☒' for c in bar if c in '☐☒']
                titles = [x.strip() for x in re.split('[☐☒✔]', bar)[1:]]
                require(len(titles) == plan['count'] + 1 and titles[-1] == 'Submit  →')
            if at == plan['count']:
                require(all(done) and (modern or 'Review your answers' in body) and
                        body[-2:] == ['❯ 1. Submit answers', '  2. Cancel'])
                return dict(at=at, titles=titles, review=body)
            if not modern:
                edge, = [i for i, x in enumerate(body) if re.fullmatch('─{4,}',x)]
                after = body[edge+1:]
                require(after and re.fullmatch(r'  \d+\. Chat about this', after[0]))
                footer = ' '.join(s.strip() for s in after[1:] if s.strip())
                require(footer.replace('ctrl+g to edit in Vim · ', '') ==
                        'Enter to select · Tab/Arrow keys to navigate · Esc to cancel')
                body = body[:edge]
            focus, labels, checks, fixed, action = [], [], {}, [], None
            for x in body:
                m = option.fullmatch(x)
                if m:
                    n = int(m[2])
                    require(n == len(labels)+1 and not action)
                    labels.append(m[4])
                    if m[3] is not None: checks[n] = m[3] != ' '
                    if m[1] != '  ': focus.append(n)
                    fixed.append(None)
                elif re.fullmatch('[❯› ]    (Next|Submit)', x):
                    require(not action)
                    action = x[5:]
                    if x[0] != ' ': focus.append(len(labels)+1)
                else:
                    require(not re.search(r'[❯›]|[↑↓] \d+ more', x))
                    fixed.append(x)
            require(len(labels) >= 3 and len(focus) == 1 and
                    (modern or int(after[0].split('.')[0]) == len(labels)+1))
            require((not checks and not action) or
                    (len(checks) == len(labels) and action == ('Next' if modern or at+1 < plan['count'] else 'Submit')))
            return dict(at=at, titles=titles, fixed=fixed, labels=labels, checks=checks,
                        done=done, focus=focus[0], action=action)

        # A row first seen after a scroll must still have the value on the
        # phone, if known. Previously confirmed rows may not change off-screen.
        def check_values(state, edits):
            for row, value in state['checks'].items():
                expected = edits.get(row, before.get(row, value))
                if value != expected:
                    result['row'] = row
                    raise ValueError()
                before[row] = value
            require(all(state['checks'].get(i) == b for i,b in edits.items()))

        def send(current, expected, key, literal=False):
            # The verified read that starts or finishes the previous step is also
            # the guard for this key. No network round trip between them.
            require(time.monotonic() - started < 15)
            previous = style.sub('',result['viewport'])
            result['keys'] += 1
            call('send-text' if literal else 'send-keys', pane, key)
            end = time.monotonic() + 1
            while time.monotonic() < end:
                data = read()
                if 'review' in current:
                    if b"Answered Claude's questions:" in data and b'Submit answers' not in data:
                        receipt = style.sub('',data.decode()).rsplit("Answered Claude's questions:",1)[-1]
                        arrows = [x.split(" → ",1)[1].strip() for x in receipt.splitlines() if " → " in x]
                        if len(arrows) == plan['count'] and all(arrows):
                            require(receipt.strip().split('\n\n')[0] not in previous)
                            return None
                seen = dialog(data)
                if seen != current:
                    if expected is None:
                        require(seen['titles'] == current['titles'] and seen['at'] == current['at']+1)
                        require('review' in seen or seen['done'] and seen['done'][current['at']])
                    elif current.get('compact') or seen.get('compact'):
                        require(seen['at'] == current['at'] and seen['titles'] == current['titles'])
                        require(seen['focus'] == expected['focus'] and seen['labels'] == expected['labels'])
                        require(seen['action'] == expected['action'])
                        edits = {i:b for i,b in expected['checks'].items() if current['checks'].get(i) != b}
                        if current['done'] and seen['done']:
                            for i, done in enumerate(current['done']):
                                if i != current['at'] or not edits: require(seen['done'][i] == done)
                        check_values(seen, edits)
                    else:
                        require(seen == expected)
                    return seen
                time.sleep(.02)
            raise TimeoutError()

        def move(state, target):
            while state['focus'] != target:
                delta = 1 if target > state['focus'] else -1
                state = send(state, dict(state, focus=state['focus']+delta), 'down' if delta > 0 else 'up')
            return state

        def run():
            data = read()
            require(hashlib.sha256(data).hexdigest() == screen)
            try:
                state = dialog(data)
            except (ValueError, StopIteration):
                result['unsupported'] = True
                return
            require(state['at'] == plan['tab'])
            ticks = {int(i): value for i, value in plan['ticks'].items()}
            pick, text, nxt = plan.get('pick'), plan.get('text'), plan.get('next')
            if plan.get('submit'):
                require('review' in state and not (ticks or pick or text or nxt))
                send(state, None, 'enter')
                result['ok'] = True
                return
            check_values(state, {})
            labels = state['labels']
            typed = len(labels)
            if labels[-1] not in ('Type something.', 'Type something', 'Type something else'):
                result['unsupported'] = True
                return
            require(not ticks or state['action'] and all(0 < i < typed for i in ticks))
            require(not pick or (not state['checks'] and not text and 0 < pick < typed))
            require(not nxt or state['action'])
            require(ticks or pick or text or nxt)
            for row, wanted in sorted(ticks.items()):
                result['row'] = row
                if state['checks'].get(row) != wanted:
                    state = move(state, row)
                    require(row in state['checks'])
                if state['checks'][row] != wanted:
                    checks = dict(state['checks'])
                    checks[row] = wanted
                    done = list(state['done'] or [False]*plan['count'])
                    done[state['at']] = any(checks.values())
                    state = send(state, dict(state, checks=checks, done=done), 'space')
                result['proof'].append(row)
            if text:
                result['row'] = typed
                state = move(state, typed)
                require(state['labels'][-1] in ('Type something.', 'Type something', 'Type something else'))
                state = send(state, dict(state, labels=labels[:-1]+[text]), text, True)
                if state['checks']:
                    checks = dict(state['checks'])
                    checks[typed] = True
                    done = list(state['done'] or [False]*plan['count'])
                    done[state['at']] = True
                    state = send(state, dict(state, checks=checks, done=done, focus=typed+1), 'enter')
                else:
                    state = send(state, None, 'enter')
                result['proof'].append(typed)
            if pick or nxt:
                row = pick or typed+1
                result['row'] = row
                state = move(state, row)
                send(state, None, 'enter')
                if pick: result['proof'].append(row)
            result['ok'] = True
        try:
            run()
        except Exception:
            pass
        result['elapsedMs'] = round((time.monotonic()-started)*1000)
        print('$CLAUDE_BATCH_MARK' + json.dumps(result))
    """.trimIndent()
}
