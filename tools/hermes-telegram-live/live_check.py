"""Live check of the Hermes Telegram pane + herdr-bridge plugin against a REAL `hermes gateway run`
with the real Telegram adapter pointed at Hermes's own Telegram Bot API stand-in and its fake LLM.
Runs only inside a throwaway container. No real credentials exist here."""
import json
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import time
import traceback
from pathlib import Path

sys.path.insert(0, "/opt/hermes-agent")
sys.path.insert(0, "/work/pane")

from tests.e2e.core.platforms._drv_telegram import TelegramDriver  # noqa: E402
from tests.e2e.core.platforms._helpers import Director, GatewayUnderTest  # noqa: E402
from tests.fakes.fake_llm_provider import FakeLLMServer, Text, ToolCall  # noqa: E402

import hermes_telegram as ht  # noqa: E402

RESULTS = []
EVENT_TYPES = set()
CHAT = "111"


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok), str(detail)[:600]))
    print(("PASS " if ok else "FAIL ") + name + (f" :: {detail}"[:700] if detail else ""), flush=True)


def wait(pred, secs=40, step=0.25):
    end = time.time() + secs
    while time.time() < end:
        try:
            v = pred()
        except Exception:
            v = None
        if v:
            return v
        time.sleep(step)
    return None


def texts(drv):
    import html
    return [re.sub(r"\s+", " ", html.unescape(v.text).replace("\\", "")) for v in drv.visible(CHAT)]


def idle(gw, drv=None):
    """Wait for the gateway to go idle; if a prompt is still open, deny it from Telegram first."""
    try:
        gw.wait_idle(timeout=20)
        return
    except AssertionError:
        pass
    if drv is not None:
        for b in reversed(drv.buttons(CHAT)):
            if str(b.get("callback_data", "")).startswith("ea:deny") and b.get("message_id") is not None:
                drv.click(CHAT, b)
                break
    try:
        gw.wait_idle(timeout=30)
    except AssertionError as exc:
        print("WARN not idle: " + str(exc)[:200], flush=True)


def has_text(drv, needle):
    return any(needle in t for t in texts(drv))


def make_app(gw, lines):
    def attach():
        p = gw.run_cli("gateway", "attach", "--json", timeout=90)
        out = (p.stdout or "").strip().splitlines()
        info = json.loads(out[-1]) if out else {}
        if info.get("state") != "ready":
            raise ht.GatewayError("not_ready", f"attach rc={p.returncode} state={info.get('state')} "
                                               f"reason={info.get('reason_code')} err={(p.stderr or '')[-300:]}")
        return info

    asks = []
    app = ht.App(lambda on_event, on_close: ht.Connection.open(on_event, on_close, attach=attach),
                 out=lambda t="", end="\n": lines.append(t), ask=lambda prompt: asks.pop(0) if asks else "",
                 isatty=lambda: True, state_dir=tempfile.mkdtemp(prefix="ht-state-"), sleep=time.sleep)
    orig = app.on_event

    def rec(params, replay=False):
        if isinstance(params, dict) and params.get("type"):
            t = params["type"]
            if t not in EVENT_TYPES and t in ("message.start", "session.info", "agent.step", "message.complete"):
                pl = params.get("payload") or {}
                print(f"INFO first {t} payload: " + json.dumps({k: (str(v)[:60]) for k, v in pl.items()})[:500], flush=True)
            EVENT_TYPES.add(t)
        return orig(params, replay=replay)

    app.on_event = rec
    app._asks = asks
    return app


def session_row_ids(app):
    return [(r.get("session_id") or r.get("id")) for r in app.listing]


def scan_db_for(db, needle):
    hits = []
    conn = sqlite3.connect(f"file:{db}?mode=ro", uri=True, timeout=30)
    try:
        for (t,) in conn.execute("SELECT name FROM sqlite_master WHERE type='table'"):
            try:
                cols = [r[1] for r in conn.execute(f"PRAGMA table_info('{t}')")]
                for row in conn.execute(f"SELECT * FROM '{t}'"):
                    for c, v in zip(cols, row):
                        if isinstance(v, str) and needle in v:
                            hits.append((t, c, v[:160]))
            except sqlite3.Error:
                pass
    finally:
        conn.close()
    return hits


def ended_at(db, sid):
    conn = sqlite3.connect(f"file:{db}?mode=ro", uri=True, timeout=30)
    try:
        row = conn.execute("SELECT ended_at, end_reason FROM sessions WHERE id=?", (sid,)).fetchone()
        return row
    except sqlite3.Error as exc:
        return ("db error", str(exc))
    finally:
        conn.close()


def run_approval(app, drv, director, token, command, choice, confirm=None):
    aid = f"A-{token}"
    director.script(token, ToolCall("terminal", {"command": command}), Text(f"[{aid}] done [/{aid}]"))
    n_before = len(app.prompts)
    drv.dm(f"please run it [in:{token}]")
    got = wait(lambda: [p for p in app.prompts.values() if p.get("kind") == "approval"], 45)
    if not got:
        return None, "no approval.request reached the pane"
    payload = got[0]
    if confirm:
        app._asks.append(confirm)
    status = app.approve(None, choice) if choice != "deny" else app.deny(None)
    return status, payload


GAP_FLAG = "/tmp/hd-force-gap"


def patch_fanout_for_forced_gap():
    """Throwaway-container only: while GAP_FLAG exists, Hermes's per-peer fanout backlog limit
    (tui_gateway/transport.py, ``_MAX_PENDING_FRAMES``) drops to 2, so a stalled viewer overflows and
    Hermes itself sends its native ``session.replay_gap``. The limit is untouched otherwise."""
    path = "/opt/hermes-agent/tui_gateway/transport.py"
    src = open(path, encoding="utf-8").read()
    old = "if (len(peer.pending) >= self._MAX_PENDING_FRAMES"
    new = "if (len(peer.pending) >= (2 if os.path.exists(%r) else self._MAX_PENDING_FRAMES)" % GAP_FLAG
    if new not in src:
        assert old in src, "fanout limit line moved"
        open(path, "w", encoding="utf-8").write(src.replace(old, new, 1))


def check_choice_filter():
    """Run Hermes's own clarify-choice projection over labels it alters; the pane must refuse every
    altered one by number."""
    from gateway.run import _redact_approval_command
    raw = ["main", "use branch 2", "pad" + " " * 40 + "end", "a\n\n\n\n\nb", "zero\u200bwidth",
           "many\u200b\u200b\u200b\u200b\u200bzw", "OPENAI_API_KEY=sk-proj-abcdefghijklmnopqrstuvwxyz0123456789",
           "Authorization: Bearer abcdefghijklmnopqrstuvwxyz0123456789", "call +15551234567 now",
           "bidi\u202eevil", "tag\U000e0041x", "bell\x07"]
    bad = []
    for r in raw:
        shown = _redact_approval_command(r)
        if shown != r and ht.choice_sendable(shown):
            bad.append(repr(shown)[:80])
    check("Hermes-altered clarify choices are never sendable by number", not bad, bad)
    check("unaltered labels stay sendable", ht.choice_sendable(_redact_approval_command("main")))


def main():
    check_choice_filter()
    patch_fanout_for_forced_gap()
    root = Path(tempfile.mkdtemp(prefix="hd", dir="/tmp"))
    drv = TelegramDriver()
    drv.start()
    director = Director()
    llm = FakeLLMServer(director)
    llm.start()
    cfg = drv.gateway_config()
    cfg.update({"plugins": {"isolation": "in_process", "enabled": ["herdr-bridge"]}})
    gw = GatewayUnderTest(root, llm_base_url=llm.base_url, config=cfg, env=drv.gateway_env(), ready=drv.connected)
    plugdir = gw.hermes_home / "plugins" / "herdr-bridge"
    shutil.copytree("/work/herdr-bridge", plugdir, ignore=shutil.ignore_patterns("tests", "__pycache__"))
    lst = gw.run_cli("plugins", "list")
    check("plugins list shows herdr-bridge", "herdr-bridge" in lst.stdout, lst.stdout[-400:])
    lines = []
    try:
        gw.start(timeout=120)
        check("gateway started with Telegram stand-in", gw.alive())

        # B. a Telegram conversation exists
        director.script("hello", Text("[A-hello] hi there [/A-hello]"))
        drv.dm("hello [in:hello]")
        check("telegram turn answered", wait(lambda: has_text(drv, "A-hello"), 60), texts(drv)[-3:])
        idle(gw, drv)

        # C. gate with plugin loaded
        app = make_app(gw, lines)
        try:
            app.reconnect(attempts=3)
        except Exception as exc:
            check("pane connects through gateway attach", False, repr(exc) + "\n" + gw.tail(3000))
            raise
        check("pane connects through gateway attach (same-user ticket)", app.conn.alive)
        check("gate: plugin.herdr-bridge.status answers when loaded", bool(app.bridge), app.bridge)

        # D. list and resume the messaging session
        rows = app.list_sessions()
        tg = [r for r in rows if r.get("source") == "telegram"]
        check("session.list shows the telegram session", bool(tg), [(r.get("source"), r.get("title")) for r in rows])
        sid_before = (tg[0].get("session_id") or tg[0].get("id")) if tg else None
        app.open(1)
        check("session.resume of the messaging session (same-user ticket)", app.session_id == sid_before
              and bool(app.subscription_id), f"sid match={app.session_id == sid_before} sub={bool(app.subscription_id)}")
        check("transcript shown on attach", any("hi there" in l for l in lines), lines[-6:])

        # E. reply via prompt.submit
        director.script("rep", Text("[A-rep] got your pane reply [/A-rep]"))
        n = len(lines)
        status = app.reply("from the pane [in:rep]")
        check("prompt.submit accepted with submission_id + receipt", status in ("queued", "started", "terminal")
              and any(l.startswith("Sent (") for l in lines[n:]), (status, lines[n:]))
        check("reply's answer delivered to Telegram", wait(lambda: has_text(drv, "A-rep"), 60), texts(drv)[-3:])
        check("pane saw the streamed answer", wait(lambda: "got your pane reply" in "".join(lines[n:]), 20),
              "".join(lines[n:])[-200:])
        echoed = has_text(drv, "from the pane")
        print(f"INFO outside user text echoed into Telegram: {echoed}", flush=True)
        idle(gw, drv)

        # F. approvals from a Telegram-originated turn, all four choices
        cases = [("ap1", "rm -rf /tmp/hdlive-one", "once", None, "Approved once from herdr"),
                 ("ap2", "chmod -R 777 /tmp/hdlive-two", "session", ht.CONFIRM_SESSION,
                  "Approved for this session from herdr"),
                 ("ap4", "rm -rf /tmp/hdlive-four", "deny", None, "Denied from herdr")]
        for token, cmd, choice, confirm, note in cases:
            status, payload = run_approval(app, drv, director, token, cmd, choice, confirm)
            if status is None:
                check(f"approval {choice}: approval.request reached pane", False, payload)
                idle(gw, drv)
                continue
            check(f"approval {choice}: approval.request reached pane",
                  True, {k: payload.get(k) for k in ("kind", "choices", "execution_generation")})
            check(f"approval {choice}: approval.respond resolved", status == "resolved", status)
            if status != "resolved":
                idle(gw, drv)
                continue
            check(f"approval {choice}: herdr-bridge note in Telegram", wait(lambda: has_text(drv, note), 30),
                  texts(drv)[-4:])
            for t in texts(drv):
                if note in t and ("hdlive" in t or "rm -rf" in t):
                    check(f"approval {choice}: note has no command", False, t)
            wait(lambda: has_text(drv, f"A-{token}"), 40)
            idle(gw, drv)
        btns = [b for b in drv.buttons(CHAT) if str(b.get("callback_data", "")).startswith("ea:")]
        print(f"INFO approval buttons still attached in Telegram after outside answers: {len(btns)}", flush=True)

        check("pane shows Telegram-typed messages live", any(l.startswith("user> please run it") for l in lines),
              [l for l in lines if l.startswith("user>")][-3:])

        # G. clarify answered and skipped
        for token, how, note in (("cl1", "answer", "Answered from herdr"), ("cl2", "skip", "Skipped from herdr")):
            director.script(token, ToolCall("clarify", {"questions": [{"question": "Which branch?",
                                                                        "choices": ["main", "dev"]}]}),
                            Text(f"[A-{token}] thanks [/A-{token}]"))
            drv.dm(f"ask me [in:{token}]")
            got = wait(lambda: [p for p in app.prompts.values() if p.get("kind") == "clarify"], 45)
            check(f"clarify {how}: clarify.request reached pane", bool(got), lines[-5:])
            if got:
                st = app.answer(None, "#2") if how == "answer" else app.answer(None, "", skip=True)
                check(f"clarify {how}: clarify.respond resolved", st == "resolved", st)
                check(f"clarify {how}: herdr-bridge note in Telegram", wait(lambda: has_text(drv, note), 30),
                      texts(drv)[-4:])
            wait(lambda: has_text(drv, f"A-{token}"), 40)
            idle(gw, drv)

        # G2. multi-select: two choices must reach the agent as two selections
        director.script("cl3", ToolCall("clarify", {"questions": [{"question": "Which colors?", "multi_select": True,
                                                                    "choices": ["red", "green", "blue"]}]}),
                        Text("[A-cl3] thanks [/A-cl3]"))
        drv.dm("pick colors [in:cl3]")
        got = wait(lambda: [p for p in app.prompts.values() if p.get("kind") == "clarify"], 45)
        check("multi-select: clarify.request reached pane with multi_select", bool(got) and bool(got[0].get("multi_select")),
              got[0] if got else lines[-4:])
        if got:
            st = app.answer(None, "#1,#3")
            check("multi-select: clarify.respond resolved", st == "resolved", st)
            wait(lambda: has_text(drv, "A-cl3"), 40)
            reqs = director.requests.get("cl3") or []
            tool_msgs = [m for r in reqs for m in r.get("messages", []) if m.get("role") == "tool"]
            content = str(tool_msgs[-1].get("content")) if tool_msgs else ""
            try:
                result = json.loads(content)
                picked = result["responses"][0].get("user_response")
            except Exception:
                picked = content[:200]
            check("multi-select: the agent received two separate selections", picked == ["red", "blue"], picked)
        idle(gw, drv)

        # G4. JSON-looking free text on a multi-select question stays ONE typed answer
        director.script("cl4", ToolCall("clarify", {"questions": [{"question": "Which colors?", "multi_select": True,
                                                                    "choices": ["red", "green", "blue"]}]}),
                        Text("[A-cl4] thanks [/A-cl4]"))
        drv.dm("pick colors again [in:cl4]")
        got = wait(lambda: [p for p in app.prompts.values() if p.get("kind") == "clarify"], 45)
        if got:
            st = app.answer(None, '["red","blue"]')
            check("multi-select free text: clarify.respond resolved", st == "resolved", st)
            wait(lambda: has_text(drv, "A-cl4"), 40)
            reqs = director.requests.get("cl4") or []
            tool_msgs = [m for r in reqs for m in r.get("messages", []) if m.get("role") == "tool"]
            try:
                picked = json.loads(str(tool_msgs[-1].get("content")))["responses"][0].get("user_response")
            except Exception:
                picked = None
            check("multi-select free text: the agent received one typed answer, not selections",
                  picked == ['["red","blue"]'], picked)
        else:
            check("multi-select free text: clarify.request reached pane", False, lines[-4:])
        idle(gw, drv)

        # H. already_resolved: Telegram tap first, then the pane
        token = "ap5"
        director.script(token, ToolCall("terminal", {"command": "rm -rf /tmp/hdlive-five"}), Text("[A-ap5] ok [/A-ap5]"))
        drv.dm(f"again [in:{token}]")
        got = wait(lambda: [p for p in app.prompts.values() if p.get("kind") == "approval"], 45)
        btn = wait(lambda: [b for b in drv.buttons(CHAT) if str(b.get("callback_data", "")).startswith("ea:deny")
                            and b.get("message_id") is not None][-1:], 30)
        if got and btn:
            drv.click(CHAT, btn[0])
            wait(lambda: has_text(drv, "A-ap5"), 40)
            app.prompts = {got[0]["prompt_id"]: got[0]}  # the pane may have dropped it on settle; keep a stale copy
            st = app.approve(None, "once")
            check("tap first, then pane: already_resolved or stale_generation", st in ("already_resolved", "stale_generation"), st)
            check("no herdr note for a Telegram tap", not has_text(drv, "Approved once from herdr") or
                  sum("Approved once from herdr" in t for t in texts(drv)) == 1, texts(drv)[-4:])
        else:
            check("tap-first scenario set up", False, f"prompt={bool(got)} button={bool(btn)}")
        idle(gw, drv)

        # F2. always, last (it allowlists the pattern permanently in this throwaway home)
        status, payload = run_approval(app, drv, director, "ap3", "rm -rf /tmp/hdlive-three", "always", ht.CONFIRM_ALWAYS)
        check("approval always: approval.request reached pane", status is not None, payload if status is None else "")
        check("approval always: approval.respond resolved", status == "resolved", status)
        check("approval always: herdr-bridge note in Telegram", wait(lambda: has_text(drv, "Always approved from herdr"), 30),
              texts(drv)[-3:])
        wait(lambda: has_text(drv, "A-ap3"), 40)
        idle(gw, drv)
        btns = [b for b in drv.buttons(CHAT) if str(b.get("callback_data", "")).startswith("ea:")]
        print(f"INFO approval button entries recorded in Telegram calls after outside answers: {len(btns)}", flush=True)

        # I/J. plain detach: no close, no fence, route not reset
        sub = app.subscription_id
        app.back()
        det = [l for l in lines if "detached" in l]
        check("plain detach sent (no end_reason)", bool(det) and app.session_id is None, det[-2:])
        time.sleep(2)
        hits = scan_db_for(gw.db_path, "viewer_close") + scan_db_for(gw.db_path, "resumed_other")
        check("no stored viewer close after plain detach", not hits, hits[:3])
        grep_close = gw.grep(r"viewer_close|Stored close|close_viewer")
        check("no viewer close in gateway log after plain detach", not grep_close, grep_close[-400:])
        director.script("after", Text("[A-after] still here [/A-after]"))
        drv.dm("after detach [in:after]")
        check("telegram still answered after detach", wait(lambda: has_text(drv, "A-after"), 60))
        idle(gw, drv)
        app.list_sessions()
        tg_now = [r for r in app.listing if r.get("source") == "telegram"]
        sid_after = (tg_now[0].get("session_id") or tg_now[0].get("id")) if tg_now else None
        check("route not reset: same telegram session after detach", sid_after == sid_before,
              f"same={sid_after == sid_before} count={len(tg_now)}")
        print(f"INFO session row after plain detach (ended_at, end_reason): {ended_at(gw.db_path, sid_before)}", flush=True)
        reqs = director.requests.get("after") or []
        prior = [m for m in (reqs[0]["messages"] if reqs else []) if m.get("role") == "user"]
        check("route not reset: next Telegram turn kept the history",
              any("[in:hello]" in str(m.get("content")) for m in prior), f"user messages in request: {len(prior)}")

        # K. contrast: detach WITH end_reason (what the classic CLI's /resume does)
        app.open(1)
        # G3. forced replay gap: stall the pane's reader while Hermes streams a long reply
        import threading as _t
        stall = _t.Event()
        inner = app.on_event

        gaps = {"n": 0}
        other_sid = {"v": None}
        # a second Telegram chat (another allowlisted user) to switch to while a refresh is in flight
        director.script("other", Text("[A-other] other chat [/A-other]"))
        drv.dm("hello from another chat [in:other]", user_id="112")
        wait(lambda: any("A-other" in re.sub(r"\\", "", v.text) for v in drv.visible("112")), 60)
        idle(gw, drv)

        def switch_away():
            app.back()
            app.list_sessions()
            ids = session_row_ids(app)
            others = [i for i, x in enumerate(ids, 1) if x != sid_before]
            if others:
                other_sid["v"] = ids[others[0] - 1]
                app.open(others[0])
        switcher = {"t": None}

        def stalled(params, replay=False):
            stall.wait(20)
            if isinstance(params, dict) and params.get("type") == "session.replay_gap":
                gaps["n"] += 1
                r = inner(params, replay=replay)
                if gaps["n"] == 1:
                    # Hold the reader: the refresh's session.resume reply is now in flight. Meanwhile the
                    # user leaves this chat and opens the other one; the late snapshot must be discarded.
                    in_flight = wait(lambda: app.recovering and app.pending_sid == sid_before, 5, 0.01)
                    print(f"INFO forced gap: refresh resume in flight before the switch: {bool(in_flight)}", flush=True)
                    switcher["t"] = _t.Thread(target=switch_away, daemon=True)
                    switcher["t"].start()
                    time.sleep(4)
                return r
            return inner(params, replay=replay)
        app.on_event = stalled
        app.conn.on_event = stalled
        open(GAP_FLAG, "w").write("1")
        director.script("gap", Text("[A-gap] " + "word " * 600 + "[/A-gap]", chunk_chars=20))
        drv.dm("long one [in:gap]")
        wait(lambda: has_text(drv, "A-gap"), 60)
        stall.set()
        wait(lambda: gaps["n"] >= 1, 30)
        if switcher["t"] is not None:
            switcher["t"].join(60)
        os.unlink(GAP_FLAG)
        app.on_event = inner
        app.conn.on_event = inner
        check("forced gap: Hermes's native session.replay_gap reached the pane",
              wait(lambda: any("event subscription overflowed" in l for l in lines), 30),
              [l for l in lines if "overflow" in l or "missed" in l][-2:])
        check("forced gap: a refresh in flight across Back and Open elsewhere was discarded",
              any("superseded" in l for l in lines) and app.session_id == other_sid["v"] and other_sid["v"] is not None,
              f"now_on_other={app.session_id == other_sid['v']} superseded={any('superseded' in l for l in lines)}")
        n = len(lines)
        director.script("leak", Text("[A-leak] first chat only [/A-leak]"))
        drv.dm("only for the first chat [in:leak]")
        wait(lambda: has_text(drv, "A-leak"), 60)
        idle(gw, drv)
        check("forced gap: the discarded snapshot left no view of the first chat",
              "first chat only" not in "".join(lines[n:]), "".join(lines[n:])[-160:])
        # back to the first chat for the remaining checks
        app.back()
        app.list_sessions()
        ids = session_row_ids(app)
        if sid_before in ids:
            app.open(ids.index(sid_before) + 1)
        check("forced gap: the pane is attached and prompt actions are live again",
              wait(lambda: not app.needs_resync and app.session_id == sid_before, 40),
              f"needs_resync={app.needs_resync}")
        idle(gw, drv)
        director.script("aftergap", Text("[A-aftergap] live again [/A-aftergap]"))
        n = len(lines)
        drv.dm("after the gap [in:aftergap]")
        check("forced gap: live events flow again after the resync",
              wait(lambda: "live again" in "".join(lines[n:]), 60), "".join(lines[n:])[-200:])
        idle(gw, drv)

        sid, sub = app.session_id, app.subscription_id
        r = app.conn.request("session.detach", {"session_id": sid, "subscription_id": sub, "end_reason": "resumed_other"})
        app.session_id = None
        time.sleep(3)
        print(f"INFO detach end_reason=resumed_other result: {r}", flush=True)
        print(f"INFO after end_reason detach: stored closes={scan_db_for(gw.db_path, 'resumed_other')[:3]}", flush=True)
        print(f"INFO after end_reason detach: row (ended_at,end_reason)={ended_at(gw.db_path, sid)}", flush=True)
        print("INFO gateway log on close: " + gw.grep(r"viewer_close|Stored close|close_viewer|not ended|resumed_other")[-800:],
              flush=True)
        director.script("contrast", Text("[A-contrast] after close [/A-contrast]"))
        drv.dm("after a closing detach [in:contrast]")
        print(f"INFO telegram answered after end_reason detach: {bool(wait(lambda: has_text(drv, 'A-contrast'), 60))}",
              flush=True)
        idle(gw, drv)
        app.list_sessions()
        tg_c = [r for r in app.listing if r.get("source") == "telegram"]
        print(f"INFO same telegram session after end_reason detach: "
              f"{bool(tg_c) and (tg_c[0].get('session_id') or tg_c[0].get('id')) == sid_before}", flush=True)
        # K2. contrast: end_reason new_session (the classic CLI's /new)
        app.open(1)
        sid, sub = app.session_id, app.subscription_id
        r = app.conn.request("session.detach", {"session_id": sid, "subscription_id": sub, "end_reason": "new_session"})
        app.session_id = None
        time.sleep(3)
        print(f"INFO detach end_reason=new_session: row={ended_at(gw.db_path, sid)}", flush=True)
        director.script("contrast2", Text("[A-contrast2] after new_session [/A-contrast2]"))
        drv.dm("after new_session detach [in:contrast2]")
        wait(lambda: has_text(drv, "A-contrast2"), 60)
        idle(gw, drv)
        reqs = director.requests.get("contrast2") or []
        prior = [m for m in (reqs[0]["messages"] if reqs else []) if m.get("role") == "user"]
        print(f"INFO after new_session detach, next Telegram turn kept history: "
              f"{any('[in:hello]' in str(m.get('content')) for m in prior)} (user msgs {len(prior)})", flush=True)
        app.list_sessions()
        tg_c = [r for r in app.listing if r.get("source") == "telegram"]
        print(f"INFO telegram sessions after new_session detach: {len(tg_c)}, first is original: "
              f"{bool(tg_c) and (tg_c[0].get('session_id') or tg_c[0].get('id')) == sid_before}", flush=True)
        app.shutdown()

        # L. plugin not loaded
        gw.stop()
        import hermes_yaml as yaml
        cfgp = gw.hermes_home / "config.yaml"
        data = yaml.safe_load(cfgp.read_text())
        data.setdefault("plugins", {})["enabled"] = []
        data["plugins"]["disabled"] = ["herdr-bridge"]
        cfgp.write_text(yaml.safe_dump(data, sort_keys=False), encoding="utf-8")
        lst = gw.run_cli("plugins", "list")
        print("INFO plugins list after disable: " + " ".join(l.strip() for l in lst.stdout.splitlines() if "herdr" in l)[:300], flush=True)
        gw.start(timeout=120)
        lines2 = []
        app2 = make_app(gw, lines2)
        app2.reconnect(attempts=8)
        check("gate: status absent when plugin not loaded -> read and reply only", app2.bridge is None,
              [l for l in lines2 if "connected" in l])
        app2.list_sessions()
        app2.open(1)
        director.script("ap6", ToolCall("terminal", {"command": "dd if=/dev/zero of=/tmp/hdlive-six bs=1 count=1"}), Text("[A-ap6] ok [/A-ap6]"))
        drv.dm("one more [in:ap6]")
        got = wait(lambda: [p for p in app2.prompts.values() if p.get("kind") == "approval"], 90)
        if not got:
            print("DIAG texts: " + repr(texts(drv)[-4:])[:600], flush=True)
            print("DIAG lines2: " + repr(lines2[-8:])[:600], flush=True)
            print("DIAG log: " + gw.tail(2500)[-2500:].replace("\n", " | ")[-1500:], flush=True)
        st = app2.approve(None, "once") if got else "no prompt"
        check("without plugin: approve refused in pane", st == "refused", st)
        btn = wait(lambda: [b for b in drv.buttons(CHAT) if str(b.get("callback_data", "")).startswith("ea:deny")][-1:], 20)
        if btn:
            drv.click(CHAT, btn[0])
        app2.shutdown()
    except Exception:
        traceback.print_exc()
        check("live run completed without exception", False, traceback.format_exc()[-500:])
    finally:
        print("INFO event types seen: " + ", ".join(sorted(EVENT_TYPES)), flush=True)
        print("--- bridge log lines ---", flush=True)
        print(gw.grep(r"outside (approval|clarify)"), flush=True)
        gw.stop()
        llm.stop()
        drv.stop()
    fails = [r for r in RESULTS if not r[1]]
    print(f"SUMMARY {len(RESULTS) - len(fails)}/{len(RESULTS)} passed", flush=True)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
