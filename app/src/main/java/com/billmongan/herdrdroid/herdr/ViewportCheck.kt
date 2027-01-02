package com.billmongan.herdrdroid.herdr

/** Host-side byte compare without sending draft or command text back to the host. */
internal val EXACT_VIEWPORT_CHECK = """
    import hashlib, json, subprocess, sys
    herdr, pane, expected = sys.argv[1:4]
    flags = sys.argv[4:]
    def at_bottom():
        data = json.loads(subprocess.check_output([herdr, 'pane', 'get', pane], timeout=5))
        record = data['result']['pane']
        if record.get('pane_id') != pane:
            return False
        # 2.2.13 (codex REVIEW2213LW bd37b2fd BLOCK 2): with the 'idle' flag the pane's own status is read here too,
        # right before the send, so a transition to Working after the app's read refuses the command.
        if 'idle' in flags and record.get('agent_status') not in ('idle', 'done'):
            return False
        # 2.2.19: 'screenidle' refuses only a pane herdr says is working; a status herdr left at blocked after a
        # dialog was dismissed is judged by the app's fresh read of the screen, which this check byte-compares.
        if 'screenidle' in flags and record.get('agent_status') == 'working':
            return False
        return (record.get('scroll') or {}).get('offset_from_bottom') == 0

    try:
        if flags and not at_bottom():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
        screen = subprocess.check_output(
            [herdr, 'pane', 'read', pane, '--source', 'visible', '--format', 'ansi'],
            timeout=5,
        )
        if flags and not at_bottom():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
    except Exception:
        sys.exit(4)
    if not screen.strip() or b'\x00' in screen:
        sys.exit(4)
    if hashlib.sha256(screen).hexdigest() != expected:
        print('$CARD_REFUSED_MARK', flush=True)
        sys.exit($CARD_CHANGED_EXIT)
""".trimIndent()
