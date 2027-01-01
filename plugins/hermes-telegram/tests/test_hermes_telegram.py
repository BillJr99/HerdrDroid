"""Tests for the Hermes Telegram pane with fake gateway frames (stdlib only, no Hermes needed)."""
import types
import io
import contextlib
import base64
import hashlib
import json
import os
import socket
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import hermes_telegram as ht  # noqa: E402
from hermes_telegram import App, GatewayError  # noqa: E402
import wsclient  # noqa: E402

SID = "sess-tg-1"
SUB = "sub-1"
CMD = "git push origin main --token=***"


def approval(pid="p1", gen=3, command=CMD, choices=("once", "session", "always", "deny")):
    return {"kind": "approval", "prompt_id": pid, "execution_generation": gen, "command": command,
            "description": "pushes to a remote", "choices": list(choices)}


def clarify(pid="q1", gen=3):
    return {"kind": "clarify", "prompt_id": pid, "execution_generation": gen,
            "question": "Which branch?", "choices": ["main", "dev"], "multi_select": False}


# Hermes's own answer decoder, copied from tools/clarify_tool.py (``strip_recommended`` and
# ``_clean_answer``), so the tests check what Hermes will actually read from our wire format.
RECOMMENDED_LABEL = "(Recommended)"


def hermes_strip_recommended(text):
    stripped = str(text).strip()
    if stripped.casefold().endswith(RECOMMENDED_LABEL.casefold()):
        return stripped[: -len(RECOMMENDED_LABEL)].strip()
    return stripped


def hermes_clean_answer(raw, multi):
    if not multi:
        return hermes_strip_recommended(raw)
    if isinstance(raw, str):
        try:
            parsed = json.loads(raw)
        except json.JSONDecodeError:
            parsed = None
        raw = parsed if isinstance(parsed, list) else [raw]
    return [hermes_strip_recommended(item) for item in raw if str(item).strip()]


class FakeConn:
    """Scripted gateway: ``responses[method]`` is a value, an exception, or a callable(params)."""

    def __init__(self, responses=None, bridge=True):
        self.calls = []
        self.alive = True
        self.responses = {
            ht.BRIDGE_STATUS: {"plugin": "herdr-bridge", "interface": 2, "outside_answers": True, "mark_tokens": True},
            ht.BRIDGE_MARK: lambda p: {"marked": True, "token": p.get("token")}, ht.BRIDGE_UNMARK: {"removed": True},
            "session.list": lambda params: {"sessions": [] if params.get("scope") == "live" else [
                {"session_id": "cli-1", "source": "cli", "title": "local", "started_at": 5},
                {"session_id": SID, "source": "telegram", "title": "Phone chat", "started_at": 1,
                 "last_active_at": 100, "last_reply": "hi"},
                {"session_id": "tg-old", "source": "telegram", "title": "Old chat", "started_at": 1,
                 "last_active_at": 10}]} if params.get("scope") != "live" else {"sessions": [
                {"session_id": SID, "source": "telegram", "title": "Phone chat", "started_at": 1,
                 "last_active_at": 100, "last_reply": "hi", "running": True}]},
            "session.resume": {"session_id": SID, "subscription_id": SUB, "execution_generation": 3,
                               "replay_epoch": "e1", "last_sequence": 7, "running": True,
                               "display_messages": [{"role": "user", "text": "deploy it"},
                                                    {"role": "assistant", "text": "pushing now"}],
                               "prompts": [approval()]},
            "session.detach": {"detached": True},
            "approval.respond": {"status": "resolved", "prompt_id": "p1"},
            "clarify.respond": {"status": "resolved", "prompt_id": "q1"},
            "prompt.submit": {"admission_id": "a1", "status": "queued"},
            "prompt.receipt": {"admission_id": "a1", "status": "started"},
        }
        if not bridge:
            self.responses[ht.BRIDGE_STATUS] = GatewayError("unknown_method", "unknown method", -32601)
        self.responses.update(responses or {})

    def request(self, method, params, timeout=None):
        self.calls.append((method, dict(params)))
        r = self.responses.get(method)
        if callable(r) and not isinstance(r, Exception):
            r = r(params)
        if isinstance(r, Exception):
            raise r
        return r

    def close(self):
        self.alive = False

    def methods(self):
        return [m for m, _ in self.calls]


class EofAfterReadConn(FakeConn):
    """A replacement whose reader hits EOF just after one liveness read: that read still says the
    socket is alive, then it is gone and the real close callback fires, exactly as the reader does."""

    armed = False  # class attribute so the worker's boolean read races no write

    def __init__(self):
        super().__init__()
        self.on_eof = None

    @property
    def alive(self):
        if self._dead:
            return False
        if self.armed:
            self.armed = False
            self._dead = True
            if self.on_eof is not None:
                self.on_eof()
        return True

    @alive.setter
    def alive(self, value):
        self._dead = not value


class Harness(unittest.TestCase):
    def make(self, conn=None, tty=True, asks=(), bridge=True):
        self.conn = conn or FakeConn(bridge=bridge)
        self.lines = []
        self.asks = list(asks)
        self.tmp = tempfile.mkdtemp(prefix="ht-test-")
        app = App(self._connect, out=lambda t="", end="\n": self.lines.append(t),
                  ask=lambda prompt: self.asks.pop(0) if self.asks else "", isatty=lambda: tty,
                  state_dir=self.tmp, sleep=lambda s: None)
        app.reconnect()
        return app

    def _connect(self, on_event, on_close):
        self.conn.alive = True
        return self.conn

    def attached(self, **kw):
        app = self.make(**kw)
        app.list_sessions()
        app.open(1)
        return app

    def text(self):
        return "\n".join(self.lines)

    def answers_log(self):
        path = os.path.join(self.tmp, "answers.log")
        if not os.path.exists(path):
            return []
        with open(path, encoding="utf-8") as fh:
            return [json.loads(line) for line in fh]


class ListingTests(Harness):
    def test_lists_only_messaging_sessions_newest_first_without_ids(self):
        app = self.make()
        rows = app.list_sessions()
        self.assertEqual([r["session_id"] for r in rows], [SID, "tg-old"])
        scopes = [p.get("scope") for m, p in self.conn.calls if m == "session.list"]
        self.assertEqual(scopes, ["live", "stored"])
        self.assertTrue(rows[0].get("running"))  # the live row wins over its stored copy
        self.assertNotIn(SID, self.text())
        self.assertIn("[telegram]", self.text())

    def test_gate_absent_means_read_and_reply_only(self):
        app = self.make(bridge=False)
        self.assertIsNone(app.bridge)
        self.assertIn("read and reply only", self.text())


class AttachTests(Harness):
    def test_outside_text_cannot_draw_a_prompt_even_at_a_wrap_or_delta_boundary(self):
        app = self.attached()
        self.lines.clear()
        header = "== approval #1 =="
        for role in ("user", "assistant"):
            app._print_message({"role": role, "text": "line\n" + "x" * 80 + header})
        for chunk in ("line\n", "x" * 80 + "=", "=", " approval #1 =="):
            app._display_only({"type": "message.delta", "payload": {"text": chunk}})
        app._end_stream()
        app._display_only({"type": "message.complete", "payload": {"text": "line\n" + header}})
        app._show_prompt({"prompt_id": "q", "question": header + "\ntext"})
        app._show_prompt({"prompt_id": "a", "kind": "approval", "command": "echo ok", "description": "line\n" + header})
        shown = "".join(self.lines)
        self.assertNotIn(header, shown)
        self.assertEqual(shown.count("line\n  "), 5)
        self.assertIn("== question #2 ==", shown)
        self.assertIn("== approval #3 ==", shown)

    def test_reserved_headings_stay_distinct_from_live_prompts(self):
        app = self.attached()
        for header in ("== question #8 ==", "== approval #8 =="):
            self.lines.clear()
            for char in header:
                app._display_only({"type": "message.delta", "payload": {"text": char}})
            app._end_stream()
            self.assertNotIn(header, "".join(self.lines))
            self.assertFalse(ht.choice_sendable(header))
            self.assertFalse(app.command_whole({"command": "echo " + header}))
            self.conn.responses["session.transcript"] = {"session_id": SID, "rows": [
                {"role": "user", "content": "first\n" + header, "row_id": app.last_user_row + 1}]}
            app._show_incoming_user(app._fence())
            self.assertIn("user> first\n    ", self.text())
            self.assertNotIn(header, self.text())

    def test_attach_shows_transcript_and_pending_prompt(self):
        app = self.attached()
        self.assertEqual(app.session_id, SID)
        self.assertIn(("session.resume", {"session_id": SID, "display_projection": True}), self.conn.calls)
        self.assertIn("user> deploy it", self.text())
        self.assertIn("hermes> pushing now", self.text())
        self.assertIn("== approval #1 ==", self.text())
        self.assertIn("once, session, always, deny", self.text())

    def test_each_shown_command_ends_with_the_end_marker_before_the_reason(self):
        # Final review round 4 (agy P2): the card reads where the command stops from this plain ASCII row.
        app = self.attached()
        rows = self.text().splitlines()
        i = rows.index("== approval #1 ==")
        j = rows.index("-- end of command #1 --", i)
        self.assertTrue(rows[i + 2].startswith("  | "), rows[i:j + 2])
        self.assertTrue(all(r.startswith("  | ") for r in rows[i + 2:j]), rows[i:j + 2])
        self.assertTrue(rows[j].isascii() and not rows[j].startswith("reason:"))
        self.assertLess(j, next(k for k in range(i, len(rows)) if rows[k].startswith("choices:")))
        app.shutdown()

    def test_plain_detach_never_sends_end_reason(self):
        app = self.attached()
        app.back()
        detaches = [p for m, p in self.conn.calls if m == "session.detach"]
        self.assertEqual(detaches, [{"session_id": SID, "subscription_id": SUB}])
        app.open(1)
        app.shutdown()
        for m, p in self.conn.calls:
            self.assertNotIn("end_reason", p)

    def test_detach_params_has_no_end_reason(self):
        self.assertEqual(set(ht.detach_params("s", "u")), {"session_id", "subscription_id"})

    def test_events_stream_and_dedupe(self):
        app = self.attached()
        n = len(self.lines)
        app.on_event({"type": "message.delta", "session_id": SID, "seq": 8, "payload": {"text": "Done"}})
        app.on_event({"type": "message.delta", "session_id": SID, "seq": 8, "payload": {"text": "Done"}})
        app.on_event({"type": "message.complete", "session_id": SID, "seq": 9, "payload": {"text": "Done"}})
        app.on_event({"type": "message.delta", "session_id": "other", "seq": 10, "payload": {"text": "x"}})
        self.assertEqual(self.lines[n:], ["hermes> ", "Done", ""])

    def test_telegram_typed_message_shown_live_from_transcript(self):
        app = self.attached()
        self.conn.responses["session.transcript"] = {"session_id": SID, "rows": [
            {"role": "user", "content": "old", "row_id": 0},
            {"role": "user", "content": "typed in telegram", "row_id": 9},
            {"role": "assistant", "content": "x", "row_id": 10}]}
        app.on_event({"type": "message.start", "session_id": SID, "seq": 8, "admission_id": "other", "payload": {}})
        for _ in range(100):
            if "user> typed in telegram" in self.lines:
                break
            threading.Event().wait(0.01)
        self.assertIn("user> typed in telegram", self.lines)
        self.assertNotIn("user> old", self.lines)
        n = len(self.lines)
        app.mine.add("own")
        app.on_event({"type": "message.start", "session_id": SID, "seq": 9, "admission_id": "own", "payload": {}})
        threading.Event().wait(0.05)
        self.assertEqual([m for m, _ in self.conn.calls].count("session.transcript"), 1)

    def test_escape_sequences_are_stripped(self):
        app = self.attached()
        app.on_event({"type": "message.complete", "session_id": SID, "seq": 8,
                      "payload": {"text": "a\x1b]0;pwned\x07b\x1b[2Jc"}})
        self.assertIn("hermes> abc", self.lines)

    def test_reconnect_uses_events_since_and_resubscribes(self):
        app = self.attached()
        since = {"events": [{"type": "message.complete", "session_id": SID, "seq": 8,
                             "payload": {"text": "missed reply"}}], "snapshot_required": False}
        self.conn.responses["session.events.since"] = since
        self.conn.responses["session.resume"] = dict(self.conn.responses["session.resume"], last_sequence=8)
        self.conn.alive = False
        app.ensure()
        self.assertIn(("session.resume", {"session_id": SID, "omit_messages": True}), self.conn.calls)
        self.assertIn(("session.events.since", {"session_id": SID, "last_sequence": 7, "replay_epoch": "e1"}),
                      self.conn.calls)
        self.assertIn("hermes> missed reply", self.lines)


class BackgroundReconnectTests(Harness):
    """A dropped socket retries in the background: bounded backoff, the input loop keeps running,
    nothing is sent by a reconnect, and the approve and answer paths still refuse."""

    def make(self, failures=0, wait=None, **kw):
        self.failures = failures
        self.attempts = 0
        self.waits = []
        self.later = []
        self.tweak = kw.pop("tweak", None)
        self.conn_factory = kw.pop("conn_factory", FakeConn)
        self.conn = kw.pop("conn", None) or FakeConn()
        self.lines = []
        self.asks = list(kw.pop("asks", ()))
        self.tmp = tempfile.mkdtemp(prefix="ht-test-")
        app = App(self._connect, out=lambda t="", end="\n": self.lines.append(t),
                  ask=lambda prompt: self.asks.pop(0) if self.asks else "", isatty=lambda: True,
                  state_dir=self.tmp, sleep=lambda s: None, wait=wait or self._fake_wait)
        app.reconnect()
        self.app = app
        return app

    def _connect(self, on_event, on_close):
        self.attempts += 1
        if self.attempts == 1:
            self.conn.alive = True
            return self.conn
        if self.attempts - 1 <= self.failures:
            raise GatewayError("connection_lost", "refused")
        conn = self.conn_factory()
        self.later.append(conn)
        if self.tweak is not None:
            self.tweak(conn)
        return conn

    def _fake_wait(self, seconds):
        self.waits.append(seconds)
        return False

    def test_drop_then_background_reconnect_succeeds(self):
        app = self.attached()
        n = len(self.lines)
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(5)
        self.assertFalse(app.reconnect_thread.is_alive())
        self.assertFalse(app.reconnecting)
        self.assertIn("! connection to Hermes lost (socket closed); reconnecting in the background",
                      self.lines[n:])
        self.assertIn("reconnected to Hermes's gateway", self.lines[n:])
        self.assertTrue(app.conn is not self.conn and app.conn.alive)
        # Resubscribed on the new socket, exactly like a reconnect driven by a command.
        self.assertIn(("session.resume", {"session_id": SID, "omit_messages": True}), app.conn.calls)
        self.assertIn("connected", self.lines)  # the startup line is untouched

    def test_repeated_failures_back_off_without_spinning(self):
        app = self.attached(failures=6)
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(10)
        self.assertEqual(self.waits, [2, 5, 10, 30, 60, 60])  # bounded backoff, capped at 60
        self.assertEqual(self.attempts, 8)  # startup plus six failures plus the success
        self.assertTrue(app.conn.alive)
        self.assertFalse(app.reconnecting)
        self.assertIn("reconnected to Hermes's gateway", self.lines)
        # No failure chatter: one line when the connection comes back, none per attempt.
        self.assertNotIn("! reconnect failed (refused)", self.lines)

    def test_input_loop_is_not_blocked_while_retries_wait(self):
        blocker = threading.Event()
        app = self.make(failures=1, wait=lambda seconds: blocker.wait(10))
        app.list_sessions()
        app.open(1)
        self.conn.alive = False
        start = time.monotonic()
        app.on_close("socket closed")  # returns at once; the retries wait in the background
        self.assertLess(time.monotonic() - start, 1)
        self.assertTrue(app.reconnecting)
        blocker.set()
        app.reconnect_thread.join(5)
        self.assertFalse(app.reconnecting)
        self.assertTrue(app.conn.alive)

    def test_approve_and_answer_refuse_while_disconnected_and_never_reconnect(self):
        conn = FakeConn(responses={"session.resume": dict(
            FakeConn().responses["session.resume"], prompts=[approval(), clarify()])})
        app = self.make(conn=conn)
        app.list_sessions()
        app.open(1)
        self.conn.alive = False
        before = self.attempts
        self.assertEqual(app.approve(1, "once"), "changed")
        self.assertIn("the prompt or the connection changed", self.text())
        self.assertEqual(app.answer(2, "main"), "changed")
        self.assertEqual(self.attempts, before)  # the approve and answer path never reconnects
        self.assertEqual(self.later, [])
        for m, _ in self.conn.calls:
            self.assertNotIn(m, (ht.BRIDGE_MARK, "approval.respond", "clarify.respond"))

    def test_nothing_is_sent_on_background_reconnect(self):
        app = self.attached()
        self.conn.responses["prompt.submit"] = GatewayError("timeout", "prompt.submit timed out")
        self.assertEqual(app.reply("are you there?"), "pending")  # kept as unconfirmed
        self.assertEqual(len(app.unsent), 1)
        app.pending_unmarks = {"tok": SID}  # an unmark that could not be delivered earlier
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(5)
        for m in app.conn.methods():
            self.assertNotIn(m, (ht.BRIDGE_MARK, ht.BRIDGE_UNMARK, "approval.respond",
                                 "clarify.respond", "prompt.submit"))
        self.assertEqual(app.pending_unmarks, {"tok": SID})  # still queued for a later ensure()
        self.assertEqual(len(app.unsent), 1)  # never resent from the background

    def test_background_reconnect_does_not_resend_unconfirmed_reply(self):
        app = self.attached()
        self.conn.responses["prompt.submit"] = GatewayError("timeout", "prompt.submit timed out")
        self.assertEqual(app.reply("deploy it now"), "pending")
        n = len(self.lines)
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(5)
        self.assertNotIn("prompt.submit", app.conn.methods())  # nothing was resubmitted
        self.assertEqual([text for _sub, (_sid, text) in app.unsent.items()], ["deploy it now"])
        self.assertTrue(any(line.startswith("  not sent, resend by hand: deploy it now")
                            for line in self.lines[n:]), self.lines[n:])

    def test_second_drop_during_recovery_retries(self):
        def tweak(conn):
            if len(self.later) == 1:  # the first replacement drops during the resume request
                def resume(params):
                    conn.alive = False
                    raise GatewayError("connection_lost", "dropped during resume")
                conn.responses["session.resume"] = resume
        app = self.attached(tweak=tweak)
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(10)
        self.assertFalse(app.reconnect_thread.is_alive())
        self.assertFalse(app.reconnecting)
        self.assertEqual(len(self.later), 2)  # a second replacement was made
        self.assertIs(app.conn, self.later[1])
        self.assertTrue(app.conn.alive)
        self.assertTrue(self.waits)  # a backoff wait sat between the two attempts
        self.assertIn(("session.resume", {"session_id": SID, "omit_messages": True}), self.later[1].calls)
        self.assertIn("reconnected to Hermes's gateway", self.lines)

    def test_queued_unmark_flushed_after_background_reconnect(self):
        app = self.attached()
        app.pending_unmarks = {"tok": SID}
        self.conn.alive = False
        app.on_close("socket closed")
        app.reconnect_thread.join(5)
        self.assertEqual(app.pending_unmarks, {"tok": SID})
        self.assertNotIn(ht.BRIDGE_UNMARK, app.conn.methods())
        app.ensure()  # an eligible foreground action flushes what the reconnect kept
        self.assertIn(ht.BRIDGE_UNMARK, app.conn.methods())
        self.assertEqual(app.pending_unmarks, {})

    def test_late_connect_does_not_publish_after_shutdown(self):
        app = self.attached()
        old = app.conn
        app.closing = True
        with self.assertRaises(GatewayError) as cm:
            app.connect()
        self.assertEqual(cm.exception.reason, "connection_lost")
        self.assertIs(app.conn, old)  # the late socket was never published
        self.assertFalse(self.later[-1].alive)  # and it was closed, not leaked

    def test_close_between_the_last_liveness_read_and_the_exit_reconnects(self):
        """The replacement's reader can hit EOF between the worker's final liveness read and its
        exit. That close finds the worker still flagged live and is discarded, so the worker's own
        retirement has to decide again and start a fresh attempt instead of leaving the pane
        offline until a command reconnects."""
        eof = {}

        def tweak(conn):
            if len(self.later) != 1:
                return
            eof["conn"] = conn
            base = dict(conn.responses["session.resume"])
            conn.responses["session.resume"] = lambda params: dict(base)
            conn.on_eof = lambda: self.app.on_close("socket closed")
        app = self.attached(tweak=tweak, conn_factory=EofAfterReadConn)
        original = app._reattach
        armed = []

        def reattach(conn=None, **kw):
            result = original(conn, **kw)
            target = conn or app.conn
            if not armed and eof.get("conn") is target:
                armed.append(1)
                target.armed = True  # its next liveness read is the worker's final check
            return result
        app._reattach = reattach
        self.conn.alive = False
        app.on_close("socket closed")
        for _ in range(500):
            if not app.reconnecting and len(self.later) == 2 and app.conn.alive:
                break
            threading.Event().wait(0.01)
        self.assertEqual(len(self.later), 2)  # the lost close did not strand the pane
        self.assertIs(app.conn, self.later[1])
        self.assertTrue(app.conn.alive)
        self.assertFalse(app.reconnecting)
        self.assertIn(("session.resume", {"session_id": SID, "omit_messages": True}), self.later[1].calls)
        app.reconnect_thread.join(10)
        self.assertFalse(app.reconnect_thread.is_alive())

    def test_gap_during_background_resume_does_not_resend_a_kept_reply(self):
        """A gap newer than the snapshot, reported while the background resume is in flight, is
        buffered and applied after the snapshot. Its refresh is automatic too, so it must keep the
        reply (shown for a hand resend) exactly like the resume that started it."""
        fired = []

        def tweak(conn):
            if len(self.later) != 1:
                return
            base = dict(conn.responses["session.resume"])

            def resume(params):
                if not fired:
                    fired.append(1)  # a second overflow, newer than the snapshot, while recovering
                    app.on_event({"type": "session.replay_gap", "session_id": SID,
                                  "payload": {"replay_epoch": "e1", "latest_seq": 60}})
                return dict(base)
            conn.responses["session.resume"] = resume
        app = self.attached(tweak=tweak)
        self.conn.responses["prompt.submit"] = GatewayError("timeout", "prompt.submit timed out")
        self.assertEqual(app.reply("deploy it now"), "pending")
        n = len(self.lines)
        self.conn.alive = False
        app.on_close("socket closed")
        for _ in range(500):
            if not app.reconnecting and app.resync is None:
                break
            threading.Event().wait(0.01)
        self.assertTrue(fired)
        self.assertNotIn("prompt.submit", app.conn.methods())  # the automatic refresh never resends
        self.assertEqual([text for _sub, (_sid, text) in app.unsent.items()], ["deploy it now"])
        self.assertTrue(any(line.startswith("  not sent, resend by hand: deploy it now")
                            for line in self.lines[n:]), self.lines[n:])
        self.assertFalse(app.needs_resync)
        self.assertTrue(app.conn.alive)

    def test_shutdown_stops_the_background_retry(self):
        app = self.make(failures=100)
        self.conn.alive = False
        app.on_close("socket closed")
        app.shutdown()
        self.assertFalse(app.reconnect_thread.is_alive())
        self.assertFalse(app.reconnecting)


class ApprovalTests(Harness):
    def respond_calls(self):
        return [p for m, p in self.conn.calls if m == "approval.respond"]

    def test_approve_once_marks_then_responds_with_exact_ids(self):
        app = self.attached()
        self.assertEqual(app.approve(None, "once"), "resolved")
        methods = self.conn.methods()
        self.assertLess(methods.index(ht.BRIDGE_MARK), methods.index("approval.respond"))
        self.assertEqual(self.respond_calls(), [{"session_id": SID, "execution_generation": 3,
                                                 "prompt_id": "p1", "choice": "once"}])
        self.assertEqual(self.answers_log()[0]["choice"], "once")
        self.assertNotIn("git push", json.dumps(self.answers_log()))
        self.assertEqual(app.prompts, {})

    def test_session_and_always_need_typed_confirmation(self):
        app = self.attached(asks=["yes"])
        self.assertEqual(app.approve(None, "session"), "unconfirmed")
        self.assertEqual(self.respond_calls(), [])
        self.assertIn("rest of this Telegram session", self.text())
        app = self.attached(asks=[ht.CONFIRM_ALWAYS])
        self.assertEqual(app.approve(None, "always"), "resolved")
        self.assertIn("permanent allowlist", self.text())
        self.assertEqual(self.respond_calls()[-1]["choice"], "always")

    def test_session_confirmed(self):
        app = self.attached(asks=["Approve for session"])
        self.assertEqual(app.approve(None, "session"), "resolved")

    def test_deny(self):
        app = self.attached()
        self.assertEqual(app.deny(1), "resolved")
        self.assertEqual(self.respond_calls()[0]["choice"], "deny")

    def test_already_resolved_is_answered_elsewhere_and_unmarked(self):
        conn = FakeConn({"approval.respond": {"status": "already_resolved", "prompt_id": "p1"}})
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(None, "once"), "already_resolved")
        self.assertIn(ht.BRIDGE_UNMARK, conn.methods())
        self.assertIn("already answered elsewhere", self.text())
        self.assertEqual(app.prompts, {})

    def test_stale_generation_is_answered_elsewhere(self):
        conn = FakeConn({"approval.respond": GatewayError("stale_generation", "stale_generation", 4001)})
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(None, "once"), "stale_generation")
        self.assertIn(ht.BRIDGE_UNMARK, conn.methods())
        self.assertIn("already answered elsewhere", self.text())

    def test_truncated_or_overlong_command_is_deny_only(self):
        long_cmd = "x" * (ht.MAX_COMMAND_SHOWN + 1)
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[approval(command=long_cmd)])
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(None, "once"), "refused")
        self.assertIn("deny only", self.text())
        self.assertEqual(app.deny(None), "resolved")

    def test_empty_command_is_deny_only(self):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[approval(command="")])
        app = self.attached(conn=conn)
        self.assertEqual(app.allowed_choices(app.shown[1]), ["deny"])

    def test_choice_not_offered_is_refused(self):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"],
                                                prompts=[approval(choices=("once", "deny"))])
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(None, "always"), "refused")

    def test_no_tty_refuses_approve_and_answer(self):
        app = self.attached(tty=False)
        self.assertEqual(app.approve(None, "once"), "refused")
        self.assertEqual(app.deny(None), "refused")
        self.assertEqual(app.answer(None, "main"), "refused")
        self.assertIn("real terminal", self.text())
        self.assertNotIn("approval.respond", self.conn.methods())
        self.assertNotIn(ht.BRIDGE_MARK, self.conn.methods())

    def test_without_bridge_plugin_refuses_approve(self):
        app = self.attached(bridge=False)
        self.assertEqual(app.approve(None, "once"), "refused")
        self.assertIn("herdr-bridge", self.text())
        self.assertNotIn("approval.respond", self.conn.methods())

    def test_live_request_and_settled_events(self):
        app = self.attached()
        app.on_event({"type": "approval.request", "session_id": SID, "seq": 8, "execution_generation": 4,
                      "payload": approval(pid="p2", gen=4)})
        self.assertIn("p2", app.prompts)
        app.on_event({"type": "approval.settled", "session_id": SID, "seq": 9,
                      "payload": {"prompt_id": "p2", "execution_generation": 4}})
        self.assertNotIn("p2", app.prompts)


class ReviewFixTests(Harness):
    """The blocking review: identity binding, stable numbers, mark checks, replies, projection."""

    def two_prompts(self, **kw):
        conn = FakeConn(kw.pop("responses", None))
        conn.responses["session.resume"] = dict(conn.responses["session.resume"],
                                                prompts=[approval("p1"), approval("p2")])
        conn.responses["approval.respond"] = lambda params: {"status": "resolved", "prompt_id": params["prompt_id"]}
        return self.attached(conn=conn, **kw)

    def respond_ids(self):
        return [p["prompt_id"] for m, p in self.conn.calls if m == "approval.respond"]

    def test_numbered_settlement_cannot_answer_another_open_approval(self):
        app = self.two_prompts()
        app.on_event({"type": "approval.settled", "session_id": SID, "seq": 20,
                      "payload": {"prompt_id": "p2", "execution_generation": 3}})
        self.assertIn("#2 settled", self.text())
        app.approve(2, "once")
        app.deny(2)
        self.assertEqual([], self.respond_ids())
        self.assertEqual("resolved", app.deny(1))
        self.assertEqual(["p1"], self.respond_ids())
        self.assertIn("#1 answered", self.text())

    def test_open_refuses_a_different_returned_session_and_detaches_it(self):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], session_id="someone-else")
        app = self.make(conn=conn)
        app.list_sessions()
        app.open(1)
        self.assertIsNone(app.session_id)
        self.assertIn(("session.detach", {"session_id": "someone-else", "subscription_id": SUB}), conn.calls)
        self.assertIn("different conversation", self.text())
        self.assertEqual(app.prompts, {})

    def test_open_refuses_a_snapshot_without_subscription(self):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], subscription_id=None)
        app = self.make(conn=conn)
        app.list_sessions()
        app.open(1)
        self.assertIsNone(app.session_id)

    def test_reattach_refuses_a_different_returned_session(self):
        app = self.attached()
        self.conn.responses["session.resume"] = dict(self.conn.responses["session.resume"], session_id="other")
        self.conn.alive = False
        app.ensure()
        self.assertIsNone(app.session_id)
        self.assertEqual(app.prompts, {})
        self.assertEqual(app.approve(1, "once"), "none")
        self.assertNotIn("approval.respond", self.conn.methods())

    def test_numbers_never_shift_onto_another_prompt(self):
        app = self.two_prompts()
        app.on_event({"type": "approval.settled", "session_id": SID, "seq": 8,
                      "payload": {"prompt_id": "p1", "execution_generation": 3}})
        self.assertEqual(app.approve(1, "once"), "none")  # #1 settled: refused, not given to p2
        self.assertIn("already settled", self.text())
        self.assertEqual(self.respond_ids(), [])
        self.assertEqual(app.approve(2, "once"), "resolved")
        self.assertEqual(self.respond_ids(), ["p2"])

    def test_default_pick_is_oldest_still_pending(self):
        app = self.two_prompts()
        app.on_event({"type": "approval.settled", "session_id": SID, "seq": 8,
                      "payload": {"prompt_id": "p1", "execution_generation": 3}})
        self.assertEqual(app.deny(None), "resolved")
        self.assertEqual(self.respond_ids(), ["p2"])

    def test_generation_change_after_display_refuses(self):
        app = self.attached()
        app.prompts["p1"] = approval("p1", gen=4)  # same prompt id, new execution
        self.assertEqual(app.approve(1, "once"), "changed")
        self.assertNotIn("approval.respond", self.conn.methods())
        self.assertNotIn(ht.BRIDGE_MARK, self.conn.methods())

    def test_socket_replaced_during_confirmation_refuses(self):
        app = self.attached()
        new = FakeConn()

        def ask(prompt):
            app.conn = new  # a reconnect landed while the user typed the phrase
            return ht.CONFIRM_ALWAYS
        app.ask = ask
        self.assertEqual(app.approve(1, "always"), "changed")
        self.assertNotIn("approval.respond", self.conn.methods() + new.methods())

    def test_prompt_settles_during_mark_refuses_and_unmarks(self):
        app = self.attached()

        def mark(params):
            app.on_event({"type": "approval.settled", "session_id": SID, "seq": 20,
                          "payload": {"prompt_id": "p1", "execution_generation": 3}})
            return {"marked": True, "token": params.get("token")}
        self.conn.responses[ht.BRIDGE_MARK] = mark
        self.assertEqual(app.approve(1, "once"), "changed")
        self.assertNotIn("approval.respond", self.conn.methods())
        unmarks = [p for m, p in self.conn.calls if m == ht.BRIDGE_UNMARK]
        marks = [p for m, p in self.conn.calls if m == ht.BRIDGE_MARK]
        self.assertEqual(unmarks[0]["token"], marks[0]["token"])

    def test_mark_not_confirmed_refuses(self):
        for reply in ({"marked": False}, {}, None, "yes"):
            conn = FakeConn({ht.BRIDGE_MARK: reply})
            app = self.attached(conn=conn)
            self.assertEqual(app.approve(1, "once"), "refused")
            self.assertNotIn("approval.respond", conn.methods())
            self.assertIn(ht.BRIDGE_UNMARK, conn.methods())

    def test_mark_error_unmarks_by_token(self):
        conn = FakeConn({ht.BRIDGE_MARK: GatewayError("timeout", "timed out")})
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(1, "once"), "refused")
        unmark = [p for m, p in conn.calls if m == ht.BRIDGE_UNMARK][0]
        self.assertRegex(unmark["token"], r"^[0-9a-f]{32}$")

    def test_status_reproved_before_answer(self):
        app = self.attached()
        self.conn.responses[ht.BRIDGE_STATUS] = GatewayError("unknown_method", "gone", -32601)
        self.assertEqual(app.approve(1, "once"), "refused")
        self.assertNotIn(ht.BRIDGE_MARK, self.conn.methods())
        self.assertIsNone(app.bridge)

    def test_missing_status_or_foreign_prompt_id_is_unconfirmed(self):
        for reply in ({}, {"prompt_id": "p1"}, {"status": "resolved", "prompt_id": "pX"}, {"status": "weird", "prompt_id": "p1"}):
            conn = FakeConn({"approval.respond": reply})
            app = self.attached(conn=conn)
            self.assertEqual(app.approve(1, "once"), "unconfirmed")
            self.assertIn(ht.BRIDGE_UNMARK, conn.methods())
            self.assertIn("p1", app.prompts)

    def test_no_generation_cannot_be_answered(self):
        conn = FakeConn()
        p = approval()
        p.pop("execution_generation")
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[p])
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(1, "once"), "refused")
        self.assertNotIn(ht.BRIDGE_MARK, conn.methods())

    def test_answer_uses_frozen_identity_not_app_state(self):
        app = self.attached()
        sent = []
        self.conn.responses["approval.respond"] = lambda params: sent.append(dict(params)) or {
            "status": "resolved", "prompt_id": "p1"}
        app.approve(1, "deny")
        self.assertEqual(sent, [{"session_id": SID, "execution_generation": 3, "prompt_id": "p1", "choice": "deny"}])

    def test_altered_clarify_choice_not_sent_by_number(self):
        conn = FakeConn()
        q = clarify()
        q["choices"] = ["sk-p...7890", "use ***", "plain"]
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[q])
        app = self.attached(conn=conn)
        self.assertEqual(app.answer(1, "#1"), "refused")
        self.assertEqual(app.answer(1, "#2"), "refused")
        self.assertNotIn("clarify.respond", conn.methods())
        self.assertIn("altered for display", self.text())
        self.assertEqual(app.answer(1, "#3"), "resolved")
        self.assertEqual([p["answer"] for m, p in conn.calls if m == "clarify.respond"], ["plain"])

    def test_choice_sendable(self):
        self.assertTrue(ht.choice_sendable("main (Recommended)"))
        for bad in ("a***", "«redacted:x»", "[REDACTED", "x\u200by", "", "a\x1b"):
            self.assertFalse(ht.choice_sendable(bad), bad)

    def test_unconfirmed_reply_never_replayed_into_another_session(self):
        conn = FakeConn()
        conn.responses["prompt.submit"] = GatewayError("timeout", "timed out")
        app = self.attached(conn=conn)
        self.assertEqual(app.reply("for session A only"), "pending")
        conn.responses["prompt.submit"] = {"admission_id": "a9", "status": "queued"}
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], session_id="tg-old")
        app.open(2)  # the other chat
        self.assertIn("will not be resent", self.text())
        conn.alive = False
        app.ensure()
        submits = [p for m, p in conn.calls if m == "prompt.submit"]
        self.assertEqual(len(submits), 1)  # only the original attempt, into A
        self.assertEqual(submits[0]["session_id"], SID)
        self.assertEqual(app.unsent, {})

    def test_missing_projection_never_shows_raw_messages(self):
        conn = FakeConn()
        snap = dict(conn.responses["session.resume"])
        snap.pop("display_messages")
        snap["messages"] = [{"role": "user", "content": "raw secret-ish row"}]
        conn.responses["session.resume"] = snap
        self.attached(conn=conn)
        self.assertNotIn("raw secret-ish row", self.text())
        self.assertIn("no display transcript", self.text())

    def test_empty_projection_is_empty(self):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], display_messages=[],
                                                messages=[{"role": "user", "content": "model only row"}])
        self.attached(conn=conn)
        self.assertNotIn("model only row", self.text())
        self.assertNotIn("no display transcript", self.text())

    def test_events_during_snapshot_fetch_are_buffered_and_ordered(self):
        conn = FakeConn()
        app = self.make(conn=conn)
        app.list_sessions()
        base = dict(conn.responses["session.resume"], prompts=[])

        def resume(params):
            app.on_event({"type": "message.complete", "session_id": SID, "seq": 9, "payload": {"text": "after"}})
            app.on_event({"type": "message.complete", "session_id": SID, "seq": 6, "payload": {"text": "before"}})
            app.on_event({"type": "approval.request", "session_id": SID, "seq": 10, "payload": approval("p7", gen=3)})
            return base
        conn.responses["session.resume"] = resume
        app.open(1)
        self.assertIn("hermes> after", self.lines)
        self.assertNotIn("hermes> before", self.lines)  # at or below the snapshot watermark (7)
        self.assertIn("p7", app.prompts)
        self.assertEqual(app.last_seq, 10)

    def test_epoch_change_or_gap_pauses_actions_until_resync(self):
        app = self.attached()
        app.on_event({"type": "message.complete", "session_id": SID, "seq": 8, "replay_epoch": "e2",
                      "payload": {"text": "x"}})
        self.assertTrue(app.needs_resync)
        self.assertEqual(app.approve(1, "once"), "none")
        self.assertNotIn("approval.respond", self.conn.methods())
        app.handle("/pending")  # resyncs on the same socket
        self.assertFalse(app.needs_resync)
        self.assertEqual(app.approve(1, "once"), "none")  # a number from before the resync
        self.assertEqual(app.approve(None, "once"), "resolved")


class AgyReviewTests(Harness):
    def test_reattach_buffers_live_frames_during_resume(self):
        app = self.attached()
        base = dict(self.conn.responses["session.resume"], last_sequence=9, prompts=[approval("p1")])

        def resume(params):
            # live frames racing the snapshot: a new prompt and a settle of the old one
            app.on_event({"type": "approval.request", "session_id": SID, "seq": 10, "replay_epoch": "e1",
                          "payload": approval("p9", gen=3)})
            app.on_event({"type": "approval.settled", "session_id": SID, "seq": 11, "replay_epoch": "e1",
                          "payload": {"prompt_id": "p1", "execution_generation": 3}})
            app.on_event({"type": "message.complete", "session_id": SID, "seq": 9, "payload": {"text": "dup"}})
            return base
        self.conn.responses["session.resume"] = resume
        self.conn.responses["session.events.since"] = {"replay_epoch": "e1", "events": [
            {"type": "message.complete", "session_id": SID, "seq": 8, "payload": {"text": "missed"}}]}
        self.conn.alive = False
        app.ensure()
        self.assertIn("p9", app.prompts)       # not wiped by adopting the snapshot
        self.assertNotIn("p1", app.prompts)    # the racing settle still applied
        self.assertEqual(app.last_seq, 11)
        self.assertIn("hermes> missed", self.lines)
        self.assertNotIn("hermes> dup", self.lines)

    def test_reattach_skips_replay_across_epochs(self):
        app = self.attached()
        self.conn.responses["session.resume"] = dict(self.conn.responses["session.resume"], replay_epoch="e2",
                                                     last_sequence=3)
        self.conn.responses["session.events.since"] = {"events": [
            {"type": "message.complete", "session_id": SID, "seq": 2, "payload": {"text": "old-epoch"}}]}
        self.conn.alive = False
        app.ensure()
        self.assertNotIn("hermes> old-epoch", self.lines)
        self.assertIn("history moved on", self.text())
        self.assertEqual(app.last_seq, 3)

    def clarify_app(self, n=1):
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"],
                                                prompts=[clarify("q1"), clarify("q2")][:n])
        conn.responses["clarify.respond"] = lambda p: {"status": "resolved", "prompt_id": p["prompt_id"]}
        return self.attached(conn=conn), conn

    def sent(self, conn):
        return [(p["prompt_id"], p["answer"]) for m, p in conn.calls if m == "clarify.respond"]

    def test_numeric_answers_are_answers(self):
        app, conn = self.clarify_app(1)
        app.handle("/answer 42")
        self.assertEqual(self.sent(conn), [("q1", "42")])
        app, conn = self.clarify_app(1)
        app.handle("/answer 1")
        self.assertEqual(self.sent(conn), [("q1", "1")])
        app, conn = self.clarify_app(2)
        app.handle("/answer 2 hours")
        self.assertEqual(self.sent(conn), [("q1", "2 hours")])  # never silently sent to question #2

    def test_explicit_selector(self):
        app, conn = self.clarify_app(2)
        app.handle("/answer @2 2 hours")
        self.assertEqual(self.sent(conn), [("q2", "2 hours")])
        app.handle("/skip 1")
        self.assertEqual(self.sent(conn)[-1], ("q1", ""))

    def test_multi_select(self):
        conn = FakeConn()
        q = clarify()
        q["multi_select"] = True
        q["choices"] = ["red", "green", "blue"]
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[q])
        app = self.attached(conn=conn)
        self.assertIn("several choices allowed", self.text())
        app.handle("/answer #1, #3")
        (_pid, wire), = self.sent(conn)
        self.assertEqual(hermes_clean_answer(wire, True), ["red", "blue"])  # two selections, not one typed answer
        self.assertEqual(json.loads(wire), ["red", "blue"])

    def test_multi_select_recommended_label_and_free_text(self):
        conn = FakeConn()
        q = clarify()
        q["multi_select"] = True
        q["choices"] = ["red (Recommended)", "green"]
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[q])
        conn.responses["clarify.respond"] = lambda p: {"status": "resolved", "prompt_id": p["prompt_id"]}
        app = self.attached(conn=conn)
        app.handle("/answer #1,#2")
        self.assertEqual(hermes_clean_answer(self.sent(conn)[0][1], True), ["red", "green"])
        app.prompts = {"q1": q}
        app.handle("/answer something else")
        self.assertEqual(hermes_clean_answer(self.sent(conn)[1][1], True), ["something else"])

    def test_single_select_free_text_is_sent_as_is(self):
        app, conn = self.clarify_app(1)
        app.handle('/answer ["a","b"]')
        self.assertEqual(hermes_clean_answer(self.sent(conn)[0][1], False), '["a","b"]')

    def test_single_select_sends_the_label(self):
        app, conn = self.clarify_app(1)
        app.handle("/answer #2")
        self.assertEqual(hermes_clean_answer(self.sent(conn)[0][1], False), "dev")

    def test_single_select_refuses_several(self):
        app, conn = self.clarify_app(1)
        self.assertEqual(app.answer(None, "#1,#2"), "none")
        self.assertEqual(self.sent(conn), [])

    def test_failed_respond_unmark_is_retried_on_reconnect(self):
        conn = FakeConn({"approval.respond": GatewayError("connection_lost", "lost"),
                         ht.BRIDGE_UNMARK: GatewayError("connection_lost", "lost")})
        app = self.attached(conn=conn)
        self.assertEqual(app.approve(1, "once"), "connection_lost")
        token = [p for m, p in conn.calls if m == ht.BRIDGE_MARK][0]["token"]
        self.assertEqual(app.pending_unmarks, {token: SID})
        conn.responses[ht.BRIDGE_UNMARK] = {"removed": True}
        conn.alive = False
        app.ensure()
        unmarks = [p["token"] for m, p in conn.calls if m == ht.BRIDGE_UNMARK]
        self.assertEqual(unmarks[-1], token)
        self.assertEqual(app.pending_unmarks, {})

    def test_eof_during_confirmation_is_unconfirmed(self):
        app = self.attached()

        def ask(_p):
            raise EOFError
        app.ask = ask
        self.assertEqual(app.approve(1, "always"), "unconfirmed")
        self.assertNotIn(ht.BRIDGE_MARK, self.conn.methods())

    def test_connect_closes_a_still_open_previous_socket(self):
        app = self.attached()
        old = FakeConn()
        app.conn = old
        app.connect()
        self.assertFalse(old.alive)

    def test_outer_generation_copied_into_prompt(self):
        app = self.attached()
        p = approval("p5")
        p.pop("execution_generation")
        app.on_event({"type": "approval.request", "session_id": SID, "seq": 8, "execution_generation": 6,
                      "payload": p})
        self.assertEqual(app.prompts["p5"]["execution_generation"], 6)
        t = app.shown[app.number_of["p5"]]
        self.assertEqual(t.generation, 6)

    def test_request_on_dead_connection_fails_at_once(self):
        class DeadWS:
            def recv(self):
                raise wsclient.ConnectionClosed("gone")

            def send(self, _t):
                raise AssertionError("must not send on a dead connection")

            def close(self):
                pass
        conn = ht.Connection(DeadWS(), lambda p: None, lambda why: None)
        for _ in range(100):
            if not conn.alive:
                break
            threading.Event().wait(0.01)
        with self.assertRaises(GatewayError) as cm:
            conn.request("ping", {}, timeout=5)
        self.assertEqual(cm.exception.reason, "connection_lost")
        self.assertEqual(conn._waiting, {})


class CodexReReviewTests(Harness):
    def test_numbers_are_monotonic_across_reconnect(self):
        app = self.attached()
        self.conn.responses["approval.respond"] = lambda p: {"status": "resolved", "prompt_id": p["prompt_id"]}
        self.assertEqual(app.number_of["p1"], 1)
        self.conn.responses["session.resume"] = dict(self.conn.responses["session.resume"],
                                                     prompts=[approval("p2")])
        self.conn.alive = False
        app.ensure()
        self.assertEqual(app.number_of["p2"], 2)  # never 1 again
        self.assertEqual(app.approve(1, "once"), "none")
        self.assertIn("from before a reconnect", self.text())
        self.assertNotIn("approval.respond", self.conn.methods())
        self.assertEqual(app.approve(2, "once"), "resolved")

    def test_deliberate_close_is_not_reported_as_a_lost_connection(self):
        class LiveWS:
            def __init__(self):
                self.closed = threading.Event()

            def recv(self):
                self.closed.wait(5)
                raise wsclient.ConnectionClosed("gone")

            def send(self, _t):
                pass

            def close(self):
                self.closed.set()
        why = []
        conn = ht.Connection(LiveWS(), lambda p: None, why.append)
        conn.close()  # our own close: never reported, so no background retry is started
        for _ in range(100):
            if not conn.alive:
                break
            threading.Event().wait(0.01)
        self.assertFalse(conn.alive)
        self.assertEqual(why, [])
        # A real drop still is reported, so the suppression is only for a close we asked for.
        lost = []

        def die():
            raise wsclient.ConnectionClosed("gone")
        dead = type("DeadWS", (), {"recv": staticmethod(die), "send": lambda s, t: None,
                                   "close": lambda s: None})()
        conn2 = ht.Connection(dead, lambda p: None, lost.append)
        for _ in range(100):
            if lost:
                break
            threading.Event().wait(0.01)
        self.assertEqual(len(lost), 1)

    def test_changed_body_same_id_and_generation_retires_the_number(self):
        app = self.attached()
        app.on_event({"type": "approval.request", "session_id": SID, "seq": 8,
                      "payload": approval("p1", gen=3, command="x" * (ht.MAX_COMMAND_SHOWN + 5))})
        self.assertEqual(app.number_of["p1"], 2)
        self.assertEqual(app.approve(1, "once"), "none")
        self.assertEqual(app.approve(2, "once"), "refused")  # the new body is deny-only
        self.assertNotIn("approval.respond", self.conn.methods())
        self.assertEqual(app.deny(2), "resolved")

    def test_body_swap_between_pick_and_send_is_refused(self):
        app = self.attached()

        def ask(_p):
            app.prompts["p1"] = approval("p1", gen=3, command="rm -rf /something-else")
            return ht.CONFIRM_ALWAYS
        app.ask = ask
        self.assertEqual(app.approve(1, "always"), "changed")
        self.assertNotIn("approval.respond", self.conn.methods())

    def test_hermes_display_substitutions_are_never_sent_by_number(self):
        altered = ["a ⟨+30 whitespace chars⟩ b", "x\n⟨+3 blank lines⟩\ny", "x\\u200by", "⟨\\u200b ×5⟩",
                   "tok sk-abc...wxyz", "+12****34", "[redacted: nesting limit]", "«redacted-secret»",
                   "key [REDACTED PRIVATE KEY]", "a\\U000e0100b", "a\\x7f", "trail…"]
        for label in altered:
            self.assertFalse(ht.choice_sendable(label), label)
        for label in ("main (Recommended)", "dev", "use branch 2", "café"):
            self.assertTrue(ht.choice_sendable(label), label)

    def test_unsequenced_control_frames_ignored(self):
        conn = FakeConn()
        app = self.make(conn=conn)
        app.list_sessions()
        base = dict(conn.responses["session.resume"], prompts=[approval("p1")])

        def resume(params):
            app.on_event({"type": "approval.request", "session_id": SID, "payload": approval("ghost")})
            app.on_event({"type": "approval.settled", "session_id": SID, "payload": {"prompt_id": "p1"}})
            return base
        conn.responses["session.resume"] = resume
        app.open(1)
        self.assertNotIn("ghost", app.prompts)
        self.assertIn("p1", app.prompts)
        app.on_event({"type": "approval.settled", "payload": {"prompt_id": "p1"}, "seq": 30})  # no session id
        app.on_event({"type": "approval.request", "session_id": SID, "seq": 31,
                      "payload": dict(approval("p8"), kind="clarify")})  # kind does not match the frame
        self.assertIn("p1", app.prompts)
        self.assertNotIn("p8", app.prompts)

    def test_transcript_read_fenced_by_socket_subscription_and_epoch(self):
        app = self.attached()
        self.conn.responses["session.transcript"] = {"session_id": SID, "rows": [
            {"role": "user", "content": "late row", "row_id": 50}]}
        fence = app._fence()
        with app.lock:
            app._new_epoch()  # a same-session reattach happened meanwhile
        app._show_incoming_user(fence)
        self.assertNotIn("user> late row", self.lines)
        self.conn.responses["session.transcript"] = {"rows": [{"role": "user", "content": "no id", "row_id": 51}]}
        app._show_incoming_user(app._fence())
        self.assertNotIn("user> no id", self.lines)
        self.conn.responses["session.transcript"] = {"session_id": SID, "rows": [
            {"role": "user", "content": "fresh row", "row_id": 52}]}
        app._show_incoming_user(app._fence())
        self.assertIn("user> fresh row", self.lines)

    def test_bad_receipts_keep_reply_unconfirmed(self):
        for submit, receipt in (({}, None), ({"admission_id": "a1", "status": "queued",
                                               "ref": {"session_id": "other"}}, None),
                                ({"admission_id": "a1", "status": "bogus"}, None),
                                ({"admission_id": "a1", "status": "queued"}, {"admission_id": "zz", "status": "started"}),
                                ({"admission_id": "a1", "status": "queued"}, GatewayError("not_found", "x"))):
            conn = FakeConn({"prompt.submit": submit})
            if receipt is not None:
                conn.responses["prompt.receipt"] = receipt
            app = self.attached(conn=conn)
            n = len(self.lines)
            self.assertEqual(app.reply("hello"), "unconfirmed")
            self.assertEqual(len(app.unsent), 1)
            self.assertFalse(any(l.startswith("Sent") for l in self.lines[n:]))

    def test_unconfirmed_reply_confirmed_by_exact_retry_receipt(self):
        # Hermes answers an exact retry (same id, same text) with the original admission's receipt.
        conn = FakeConn({"prompt.submit": {}, "session.events.since": {"events": []}})
        app = self.attached(conn=conn)
        self.assertEqual(app.reply("hello"), "unconfirmed")
        conn.responses["prompt.submit"] = {"admission_id": "a1", "status": "queued"}
        conn.alive = False
        app.ensure()
        self.assertEqual(app.unsent, {})
        self.assertIn("Sent (started)", self.lines)
        ids = [p["submission_id"] for m, p in conn.calls if m == "prompt.submit"]
        self.assertEqual(len(set(ids)), 1)

    def test_admission_conflict_is_not_called_sent(self):
        conn = FakeConn({"prompt.submit": GatewayError("admission_conflict", "admission_conflict")})
        app = self.attached(conn=conn)
        self.assertEqual(app.reply("hello"), "conflict")
        self.assertFalse(any(l.startswith("Sent") or "already sent" in l for l in self.lines))
        self.assertIn("not confirmed", self.text())
        self.assertEqual(app.unsent, {})


class MarkTokenContractTests(Harness):
    def test_status_without_mark_tokens_is_read_and_reply_only(self):
        for status in ({"plugin": "herdr-bridge", "interface": 1, "outside_answers": True},
                       {"plugin": "herdr-bridge", "interface": 2, "outside_answers": True},
                       {"plugin": "herdr-bridge", "interface": 1, "outside_answers": True, "mark_tokens": True},
                       {"plugin": "herdr-bridge", "interface": 2, "outside_answers": True, "mark_tokens": "yes"}):
            conn = FakeConn({ht.BRIDGE_STATUS: status})
            app = self.attached(conn=conn)
            self.assertIsNone(app.bridge, status)
            self.assertEqual(app.approve(None, "once"), "refused")
            self.assertNotIn(ht.BRIDGE_MARK, conn.methods())

    def test_status_with_mark_tokens_enables_answers(self):
        app = self.attached()
        self.assertTrue(app.bridge["mark_tokens"])
        self.assertEqual(app.approve(None, "once"), "resolved")

    def test_mark_echo_mismatch_refused(self):
        for reply in ({"marked": True}, {"marked": True, "token": None}, {"marked": True, "token": "someone-elses"}):
            conn = FakeConn({ht.BRIDGE_MARK: reply})
            app = self.attached(conn=conn)
            self.assertEqual(app.approve(None, "once"), "refused")
            self.assertNotIn("approval.respond", conn.methods())
            self.assertIn(ht.BRIDGE_UNMARK, conn.methods())


class ReplayGapTests(Harness):
    def native_gap(self, latest, epoch="e1"):
        # Exactly what gateway/session_events.py:93-100 sends: no top-level seq or epoch.
        return {"type": "session.replay_gap", "session_id": SID,
                "payload": {"replay_epoch": epoch, "latest_seq": latest}}

    def wait_for(self, pred):
        for _ in range(200):
            if pred():
                return True
            threading.Event().wait(0.01)
        return False

    def test_native_gap_pauses_actions_and_resubscribes(self):
        app = self.attached()
        self.conn.responses["session.resume"] = dict(self.conn.responses["session.resume"], last_sequence=40,
                                                     prompts=[approval("p4")])
        n_resumes = self.conn.methods().count("session.resume")
        app.on_event(self.native_gap(40))
        self.assertIn("event subscription overflowed", self.text())
        self.assertTrue(self.wait_for(lambda: self.conn.methods().count("session.resume") > n_resumes
                                      and not app.needs_resync))
        resumes = [p for m, p in self.conn.calls if m == "session.resume"]
        self.assertEqual(resumes[-1], {"session_id": SID, "omit_messages": True})
        self.assertIn("p4", app.prompts)
        self.assertEqual(app.approve(1, "once"), "none")  # #1 is from before the gap

    def test_gap_without_seq_is_not_dropped_by_the_sequence_gate(self):
        app = self.attached()
        with app.lock:
            app.resync = {"conn": app.conn, "sid": SID, "again": False}  # a worker "running": hold the refresh
            app._apply_event(self.native_gap(3))
        self.assertTrue(app.needs_resync)
        self.assertEqual(app.deny(None), "none")
        self.assertNotIn("approval.respond", self.conn.methods())

    def test_gap_for_another_session_ignored(self):
        app = self.attached()
        app.on_event(dict(self.native_gap(99), session_id="other"))
        self.assertFalse(app.needs_resync)

    def test_buffered_old_gap_covered_by_new_snapshot_is_ignored(self):
        conn = FakeConn()
        app = self.make(conn=conn)
        app.list_sessions()
        base = dict(conn.responses["session.resume"])

        def resume(params):
            app.on_event(self.native_gap(5))  # older than the snapshot watermark (7)
            return base
        conn.responses["session.resume"] = resume
        app.open(1)
        self.assertFalse(app.needs_resync)
        self.assertEqual(app.approve(1, "once"), "resolved")


class RecoveryPinTests(Harness):
    def test_late_snapshot_after_back_and_open_elsewhere_is_discarded(self):
        app = self.attached()  # session A
        conn = self.conn
        b_snap = dict(conn.responses["session.resume"], session_id="tg-old", subscription_id="sub-B",
                      prompts=[approval("pB")], last_sequence=3)
        a_late = dict(conn.responses["session.resume"], subscription_id="sub-A-late", prompts=[approval("pA")],
                      last_sequence=50)

        def resume(params):
            if params.get("omit_messages"):
                # While A's refresh is in flight the user leaves A and opens B.
                conn.responses["session.resume"] = lambda p: b_snap
                app.back()
                app.open(2)
                return a_late
            return b_snap
        conn.responses["session.resume"] = resume
        app._reattach(conn)
        self.assertEqual(app.session_id, "tg-old")
        self.assertEqual(app.subscription_id, "sub-B")
        self.assertEqual(set(app.prompts), {"pB"})
        self.assertEqual(app.last_seq, 3)
        self.assertIn(("session.detach", {"session_id": SID, "subscription_id": "sub-A-late"}), conn.calls)
        self.assertIn("superseded", self.text())

    def test_late_error_after_back_does_not_touch_new_state(self):
        app = self.attached()
        conn = self.conn

        def resume(params):
            app.back()
            raise GatewayError("timeout", "slow")
        conn.responses["session.resume"] = resume
        self.assertFalse(app._reattach(conn))
        self.assertIsNone(app.session_id)
        self.assertFalse(app.needs_resync)
        self.assertNotIn("could not reattach", self.text())

    def test_newer_gap_during_inflight_resync_refreshes_again(self):
        app = self.attached()
        conn = self.conn
        calls = {"n": 0}
        base = dict(conn.responses["session.resume"], last_sequence=20)

        def resume(params):
            calls["n"] += 1
            if calls["n"] == 1:
                # a second overflow while the first refresh is in flight (buffered: recovering)
                app.on_event({"type": "session.replay_gap", "session_id": SID,
                              "payload": {"replay_epoch": "e1", "latest_seq": 99}})
            return base
        conn.responses["session.resume"] = resume
        app.on_event({"type": "session.replay_gap", "session_id": SID,
                      "payload": {"replay_epoch": "e1", "latest_seq": 10}})
        for _ in range(300):
            if calls["n"] >= 2 and not app.resync_running:
                break
            threading.Event().wait(0.01)
        self.assertGreaterEqual(calls["n"], 2)
        self.assertFalse(app.needs_resync)
        self.assertEqual(app.session_id, SID)

    def test_json_looking_free_text_stays_one_typed_answer(self):
        conn = FakeConn()
        q = clarify()
        q["multi_select"] = True
        q["choices"] = ["a", "b"]
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], prompts=[q])
        conn.responses["clarify.respond"] = lambda p: {"status": "resolved", "prompt_id": p["prompt_id"]}
        app = self.attached(conn=conn)
        for typed in ('["a","b"]', '[1, 2]', '[]', '"quoted"', 'plain'):
            app.prompts = {"q1": q}
            app.handle(f"/answer {typed}")
            wire = [p["answer"] for m, p in conn.calls if m == "clarify.respond"][-1]
            self.assertEqual(hermes_clean_answer(wire, True), [typed], typed)


class RecoveryCleanupTests(Harness):
    def b_snapshot(self, conn):
        return dict(conn.responses["session.resume"], session_id="tg-old", subscription_id="sub-B",
                    prompts=[approval("pB")], last_sequence=3)

    def test_mismatch_cleanup_during_back_and_open_leaves_new_session(self):
        app = self.attached()  # A
        conn = self.conn
        b_snap = self.b_snapshot(conn)

        def resume(params):
            if params.get("omit_messages"):
                return dict(b_snap, session_id="someone-else", subscription_id="sub-X")  # A's refresh: mismatch
            return b_snap

        def detach(params):
            if params.get("subscription_id") == "sub-X":
                # the mismatch detach is slow; meanwhile the user leaves A and opens B
                app.back()
                app.open(2)
            return {"detached": True}
        conn.responses["session.resume"] = resume
        conn.responses["session.detach"] = detach
        self.assertFalse(app._reattach(conn))
        self.assertEqual(app.session_id, "tg-old")
        self.assertEqual(app.subscription_id, "sub-B")
        self.assertEqual(set(app.prompts), {"pB"})
        self.assertNotIn("reattached a different conversation", self.text())
        detached = [p for m, p in conn.calls if m == "session.detach"]
        self.assertNotIn({"session_id": "tg-old", "subscription_id": "sub-B"}, detached)

    def test_error_after_back_and_open_does_not_pause_new_session(self):
        app = self.attached()
        conn = self.conn
        b_snap = self.b_snapshot(conn)

        def resume(params):
            if params.get("omit_messages"):
                conn.responses["session.resume"] = lambda p: b_snap
                app.back()
                app.open(2)
                raise GatewayError("timeout", "slow")
            return b_snap
        conn.responses["session.resume"] = resume
        self.assertFalse(app._reattach(conn))
        self.assertEqual(app.session_id, "tg-old")
        self.assertFalse(app.needs_resync)
        conn.responses["approval.respond"] = lambda p: {"status": "resolved", "prompt_id": p["prompt_id"]}
        self.assertEqual(app.deny(None), "resolved")  # B is not paused
        self.assertEqual([p["prompt_id"] for m, p in conn.calls if m == "approval.respond"], ["pB"])

    def gap(self, sid=SID, latest=50):
        return {"type": "session.replay_gap", "session_id": sid, "payload": {"replay_epoch": "e1", "latest_seq": latest}}

    def wait_for(self, pred, n=400):
        for _ in range(n):
            if pred():
                return True
            threading.Event().wait(0.01)
        return False

    def test_gap_racing_worker_exit_still_refreshes(self):
        app = self.attached()
        calls = {"n": 0}
        original = app._reattach

        def reattach(conn=None, **kw):
            calls["n"] += 1
            r = original(conn, **kw)
            if calls["n"] == 1:
                app.on_event(self.gap(latest=60))  # lands while the worker is finishing its refresh
            return r
        app._reattach = reattach
        app.on_event(self.gap())
        self.assertTrue(self.wait_for(lambda: calls["n"] >= 2 and app.resync is None))
        self.assertEqual(calls["n"], 2)
        self.assertFalse(app.needs_resync)

    def test_gap_after_worker_cleared_starts_a_new_worker(self):
        app = self.attached()
        app.on_event(self.gap())
        self.assertTrue(self.wait_for(lambda: app.resync is None))
        n = self.conn.methods().count("session.resume")
        app.on_event(self.gap(latest=70))
        self.assertTrue(self.wait_for(lambda: self.conn.methods().count("session.resume") > n and app.resync is None))

    def test_gap_on_new_session_while_old_worker_is_retiring(self):
        app = self.attached()  # A
        conn = self.conn
        b_snap = self.b_snapshot(conn)
        release = threading.Event()
        seen = []

        def resume(params):
            seen.append(params["session_id"])
            if params.get("omit_messages") and params["session_id"] == SID:
                release.wait(5)  # A's refresh hangs
                return dict(conn.responses_base, last_sequence=80)
            return b_snap
        conn.responses_base = dict(conn.responses["session.resume"])
        conn.responses["session.resume"] = resume
        app.on_event(self.gap())  # A's worker starts and hangs in resume
        self.assertTrue(self.wait_for(lambda: SID in seen))
        app.back()
        app.open(2)  # B
        app.on_event(self.gap(sid="tg-old", latest=90))  # B's own gap while A's worker still runs
        self.assertTrue(self.wait_for(lambda: seen.count("tg-old") >= 2))  # B open + B refresh
        release.set()
        self.assertTrue(self.wait_for(lambda: app.resync is None))
        self.assertEqual(app.session_id, "tg-old")
        self.assertEqual(app.subscription_id, "sub-B")
        self.assertFalse(app.needs_resync)


class WorkerFailureTests(Harness):
    def gap(self, latest=50):
        return {"type": "session.replay_gap", "session_id": SID, "payload": {"replay_epoch": "e1", "latest_seq": latest}}

    def wait_for(self, pred, n=400):
        for _ in range(n):
            if pred():
                return True
            threading.Event().wait(0.01)
        return False

    def setUp(self):
        import logging
        logging.getLogger("hermes_telegram").disabled = True  # the expected traceback stays out of the test log

    def tearDown(self):
        import logging
        logging.getLogger("hermes_telegram").disabled = False

    def test_decode_failure_releases_slot_and_retries_once(self):
        app = self.attached()
        original, fails = app._adopt, {"n": 0}

        def adopt(snap):
            if fails["n"] == 0:
                fails["n"] += 1
                raise ValueError("bad snapshot")
            return original(snap)
        app._adopt = adopt
        app.on_event(self.gap())
        self.assertTrue(self.wait_for(lambda: app.resync is None and not app.needs_resync and fails["n"] == 1))
        self.assertIn("(retrying the refresh once)", self.lines)
        self.assertFalse(app.recovering)

    def test_repeated_failure_pauses_then_a_later_gap_still_refreshes(self):
        app = self.attached()
        original = app._adopt
        app._adopt = lambda snap: (_ for _ in ()).throw(ValueError("bad snapshot"))
        app.on_event(self.gap())
        self.assertTrue(self.wait_for(lambda: app.resync is None and any("failed again" in l for l in self.lines)))
        self.assertTrue(app.needs_resync)
        self.assertFalse(app.recovering)
        self.assertEqual(app.deny(None), "none")  # paused
        app._adopt = original
        n = self.conn.methods().count("session.resume")
        app.on_event(self.gap(latest=60))  # the slot was released: a later gap refreshes again
        self.assertTrue(self.wait_for(lambda: self.conn.methods().count("session.resume") > n
                                      and app.resync is None and not app.needs_resync))

    def test_failure_never_clears_a_newer_recovery_of_the_same_session(self):
        app = self.attached()
        newer = {}

        def adopt(snap):
            newer["gen"] = app._begin_recovery(SID)  # a newer recovery for the same session began meanwhile
            raise ValueError("bad snapshot")
        app._adopt = adopt
        with app.lock:
            app._start_resync(app.conn, SID, retries=0)  # no retry, so the end state is the handler's alone
        self.assertTrue(self.wait_for(lambda: app.resync is None and "gen" in newer))
        threading.Event().wait(0.05)
        self.assertTrue(app.recovering)              # the newer recovery was not cleared
        self.assertEqual(app.pending_sid, SID)
        self.assertEqual(app.recovery_gen, newer["gen"])

    def test_cleanup_completes_even_if_output_raises(self):
        app = self.attached()

        real_out = app.out

        def broken(text="", end="\n"):
            if "retrying" in text or "failed" in text:  # the failure handler's own notes
                raise BrokenPipeError("terminal gone")
            return real_out(text, end=end)
        app._adopt = lambda snap: (_ for _ in ()).throw(ValueError("bad snapshot"))
        app.out = broken
        app.on_event(self.gap())
        self.assertTrue(self.wait_for(lambda: app.resync is None))
        threading.Event().wait(0.2)
        self.assertIsNone(app.resync)
        self.assertTrue(app.needs_resync)
        self.assertFalse(app.recovering)

    def test_error_is_logged_to_the_state_dir_without_message_text(self):
        app = self.attached()
        app._adopt = lambda snap: (_ for _ in ()).throw(ValueError(f"secret-ish {SID} text"))
        app.on_event(self.gap())
        path = os.path.join(self.tmp, "errors.log")
        self.assertTrue(self.wait_for(lambda: os.path.exists(path) and app.resync is None))
        with open(path, encoding="utf-8") as fh:
            rows = [json.loads(l) for l in fh]
        self.assertGreaterEqual(len(rows), 1)
        self.assertEqual(rows[0]["type"], "ValueError")
        self.assertEqual(rows[0]["where"], "replay-gap refresh")
        with open(path, encoding="utf-8") as fh:
            raw = fh.read()
        self.assertNotIn(SID, raw)
        self.assertNotIn("secret-ish", raw)
        self.assertEqual(oct(os.stat(path).st_mode & 0o777), "0o600")

    def test_failure_of_an_old_worker_never_touches_a_newer_slot(self):
        app = self.attached()
        newer = {"conn": app.conn, "sid": SID, "again": False}
        release = threading.Event()
        original = app._adopt

        def adopt(snap):
            release.wait(5)
            with app.lock:
                app.resync = newer  # a newer worker took the slot meanwhile
            raise ValueError("bad snapshot")
        app._adopt = adopt
        app.on_event(self.gap())
        release.set()
        self.assertTrue(self.wait_for(lambda: app.resync is newer))
        threading.Event().wait(0.1)
        self.assertIs(app.resync, newer)
        app._adopt = original


class WsUrlTests(unittest.TestCase):
    def test_loopback_only(self):
        for ok in ("ws://127.0.0.1:1/x", "ws://localhost:2/", "ws://[::1]:3/a"):
            wsclient.parse_ws_url(ok)
        for bad in ("ws://10.1.2.3:1/x", "ws://example.invalid:1/", "ws://[2001:db8::1]:1/"):
            with self.assertRaises(ValueError):
                wsclient.parse_ws_url(bad)

    def test_crlf_rejected(self):
        for bad in ("ws://127.0.0.1:1/x\r\nX: y", "ws://127.0.0.1:1/x\nY", "ws://127.0.0.1:1/\x00"):
            with self.assertRaises(ValueError):
                wsclient.parse_ws_url(bad)
        ws = wsclient.WebSocket(socket.socket())
        try:
            with self.assertRaises(wsclient.HandshakeError):
                ws._handshake("127.0.0.1", 1, "/x", ["hermes-gateway-v1", "evil\r\nX-Injected: 1"])
        finally:
            ws.sock.close()


class ClarifyTests(Harness):
    def setUp(self):
        self.c = FakeConn()
        self.c.responses["session.resume"] = dict(self.c.responses["session.resume"], prompts=[clarify()])

    def test_answer_by_choice_and_text_and_skip(self):
        app = self.attached(conn=self.c)
        self.assertEqual(app.answer(None, "#2"), "resolved")
        calls = [p for m, p in self.c.calls if m == "clarify.respond"]
        self.assertEqual(calls[0], {"session_id": SID, "execution_generation": 3, "prompt_id": "q1", "answer": "dev"})
        marks = [p for m, p in self.c.calls if m == ht.BRIDGE_MARK]
        self.assertEqual(marks[0]["kind"], "clarify")
        self.assertEqual(marks[0]["choice"], "answer")
        app.prompts = {"q1": clarify()}
        app.answer(None, "", skip=True)
        calls = [p for m, p in self.c.calls if m == "clarify.respond"]
        self.assertEqual(calls[-1]["answer"], "")
        self.assertNotIn("dev", json.dumps(self.answers_log()))

    def test_handle_parses_answer_text(self):
        app = self.attached(conn=self.c)
        app.handle("/answer @1 the dev branch please")
        calls = [p for m, p in self.c.calls if m == "clarify.respond"]
        self.assertEqual(calls[0]["answer"], "the dev branch please")


class ReplyTests(Harness):
    def test_reply_sends_uuid_submission_and_shows_sent(self):
        app = self.attached()
        app.handle("hello from the pane")
        submits = [p for m, p in self.conn.calls if m == "prompt.submit"]
        self.assertEqual(submits[0]["text"], "hello from the pane")
        self.assertRegex(submits[0]["submission_id"], r"^[0-9a-f-]{36}$")
        self.assertIn("Sent (started)", self.lines)

    def test_retry_reuses_submission_id(self):
        state = {"n": 0}

        def submit(params):
            state["n"] += 1
            if state["n"] == 1:
                raise GatewayError("connection_lost", "lost")
            return {"admission_id": "a1", "status": "queued"}

        conn = FakeConn({"prompt.submit": submit, "session.events.since": {"events": []}})
        app = self.attached(conn=conn)
        self.assertEqual(app.reply("again"), "pending")
        conn.alive = False
        app.ensure()
        ids = [p["submission_id"] for m, p in conn.calls if m == "prompt.submit"]
        self.assertEqual(len(ids), 2)
        self.assertEqual(ids[0], ids[1])
        self.assertEqual(app.unsent, {})

    def test_not_attached(self):
        app = self.make()
        self.assertIsNone(app.reply("x"))


# ---------------------------------------------------------------------------------------------
# A fake gateway on a real loopback socket: handshake, subprotocol, framing, decline of srq.
# ---------------------------------------------------------------------------------------------
def _server_frame(text):
    data = text.encode()
    n = len(data)
    head = bytes([0x81]) + (bytes([n]) if n < 126 else bytes([126]) + struct.pack("!H", n))
    return head + data


def _read_client_frame(conn):
    def read(n):
        buf = b""
        while len(buf) < n:
            chunk = conn.recv(n - len(buf))
            if not chunk:
                raise EOFError
            buf += chunk
        return buf
    b1, b2 = read(2)
    n = b2 & 0x7F
    if n == 126:
        n = struct.unpack("!H", read(2))[0]
    elif n == 127:
        n = struct.unpack("!Q", read(8))[0]
    mask = read(4)
    data = bytes(b ^ mask[i % 4] for i, b in enumerate(read(n)))
    return b1 & 0x0F, data


class LoopbackGatewayTests(unittest.TestCase):
    def test_connection_roundtrip(self):
        srv = socket.socket()
        srv.bind(("127.0.0.1", 0))
        srv.listen(1)
        port = srv.getsockname()[1]
        seen = {}

        def serve():
            conn, _ = srv.accept()
            head = b""
            while b"\r\n\r\n" not in head:
                head += conn.recv(4096)
            text = head.decode()
            seen["head"] = text
            key = [l.split(":", 1)[1].strip() for l in text.split("\r\n") if l.lower().startswith("sec-websocket-key")][0]
            accept = base64.b64encode(hashlib.sha1((key + wsclient._GUID).encode()).digest()).decode()
            conn.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                          f"Sec-WebSocket-Accept: {accept}\r\nSec-WebSocket-Protocol: hermes-gateway-v1\r\n\r\n").encode())
            conn.sendall(_server_frame(json.dumps({"jsonrpc": "2.0", "method": "event",
                                                   "params": {"type": "gateway.ready", "payload": {}}})))
            # A server request the pane must decline.
            conn.sendall(_server_frame(json.dumps({"jsonrpc": "2.0", "id": "srq-1", "method": "sudo",
                                                   "params": {"session_id": SID}})))
            # The decline (reader thread) and the request (main thread) may arrive in either order.
            for _ in range(2):
                op, data = _read_client_frame(conn)
                frame = json.loads(data)
                seen["decline" if frame.get("id") == "srq-1" else "req"] = frame
            req = seen["req"]
            conn.sendall(_server_frame(json.dumps({"jsonrpc": "2.0", "id": req["id"],
                                                   "error": {"code": -32601, "message": "unknown method",
                                                             "data": {"reason": "unknown_method"}}})))
            conn.sendall(_server_frame(json.dumps({"jsonrpc": "2.0", "method": "event", "params": {
                "type": "message.delta", "session_id": SID, "seq": 1, "payload": {"text": "hi"}}})))
            try:
                _read_client_frame(conn)  # close frame
            except EOFError:
                pass
            conn.close()

        t = threading.Thread(target=serve, daemon=True)
        t.start()
        events, closed = [], threading.Event()
        attach = lambda: {"state": "ready", "url": f"ws://127.0.0.1:{port}/api/ws",
                          "protocols": ["hermes-gateway-v1", "hermes-gateway-ticket.TEST"]}
        conn = ht.Connection.open(events.append, lambda why: closed.set(), attach=attach)
        with self.assertRaises(GatewayError) as cm:
            conn.request(ht.BRIDGE_STATUS, {})
        self.assertEqual(cm.exception.reason, "unknown_method")
        for _ in range(50):
            if events:
                break
            threading.Event().wait(0.02)
        conn.close()
        t.join(5)
        srv.close()
        self.assertIn("Sec-WebSocket-Protocol: hermes-gateway-v1, hermes-gateway-ticket.TEST", seen["head"])
        self.assertNotIn("Origin:", seen["head"])
        self.assertIn("error", seen["decline"])
        self.assertEqual(seen["decline"]["id"], "srq-1")
        self.assertEqual(seen["req"]["method"], ht.BRIDGE_STATUS)
        self.assertEqual(events[0]["payload"]["text"], "hi")

    def test_parse_ws_url(self):
        self.assertEqual(wsclient.parse_ws_url("ws://127.0.0.1:8642/api/ws"), ("127.0.0.1", 8642, "/api/ws"))
        self.assertEqual(wsclient.parse_ws_url("ws://[::1]:9/x?y=1"), ("::1", 9, "/x?y=1"))
        with self.assertRaises(ValueError):
            wsclient.parse_ws_url("wss://example.invalid/")


class StateDirHarness(Harness):
    """A pane process over one state directory (run_tui's reconnect, then attach_last or a command)."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ht-startup-attach-")
        self.lines = []

    def start(self, conn=None):
        self.conn = conn or FakeConn()
        app = App(self._connect, out=lambda t="", end="\n": self.lines.append(t),
                  ask=lambda prompt: "", isatty=lambda: True, state_dir=self.tmp,
                  sleep=lambda s: None)
        app.reconnect()
        return app

    def attached(self):
        app = self.start()
        app.list_sessions()
        app.open(1)
        return app

    def sends(self):
        return {m for m in self.conn.methods()
                if m in ("prompt.submit", "approval.respond", "clarify.respond", ht.BRIDGE_MARK, ht.BRIDGE_UNMARK)}


class LastChatStateTests(StateDirHarness):
    """The remembered chat lives in the plugin's own state dir: the id only, written atomically."""

    def path(self):
        return os.path.join(self.tmp, "last-chat.json")

    def test_open_saves_the_chat_id_only(self):
        self.attached()
        with open(self.path(), encoding="utf-8") as fh:
            raw = fh.read()
        self.assertEqual(json.loads(raw), {"session_id": SID})
        self.assertNotIn("deploy it", raw)  # no message text
        self.assertNotIn("pushing now", raw)
        self.assertNotIn("tg-old", raw)
        self.assertEqual(os.stat(self.path()).st_mode & 0o777, 0o600)
        self.assertEqual(sorted(os.listdir(self.tmp)), ["last-chat.json"])

    def test_save_is_atomic_and_leaves_no_temp_file(self):
        app = self.make()
        self.assertTrue(app.last_chat.save(SID))
        self.assertTrue(app.last_chat.save("tg-old"))
        self.assertEqual(app.last_chat.load(), "tg-old")
        self.assertEqual(sorted(os.listdir(self.tmp)), ["last-chat.json"])

    def test_detach_command_clears_the_file(self):
        app = self.attached()
        self.assertTrue(os.path.exists(self.path()))
        app.back()
        self.assertFalse(os.path.exists(self.path()))

    def test_shutdown_keeps_the_file_so_the_next_start_reattaches(self):
        app = self.attached()
        app.shutdown()
        self.assertTrue(os.path.exists(self.path()))
        with open(self.path(), encoding="utf-8") as fh:
            self.assertEqual(json.load(fh), {"session_id": SID})

    def test_unreadable_and_corrupt_files_load_as_none(self):
        chat = ht.LastChat(self.tmp)
        with open(self.path(), "w", encoding="utf-8") as fh:
            fh.write("{not json")
        self.assertIsNone(chat.load())
        self.attached()
        self.assertEqual(chat.load(), SID)
        os.chmod(self.path(), 0o000)
        self.assertIsNone(chat.load())

    def test_no_state_dir_only_costs_the_convenience(self):
        chat = ht.LastChat(None)
        self.assertFalse(chat.save(SID))
        self.assertIsNone(chat.load())
        self.assertFalse(chat.clear())

    def test_save_never_raises_when_the_directory_is_unwritable(self):
        blocked = os.path.join(self.tmp, "blocked")
        os.makedirs(blocked)
        os.chmod(blocked, 0o500)
        try:
            self.assertFalse(ht.LastChat(blocked).save(SID))
        finally:
            os.chmod(blocked, 0o700)


class StartupAttachTests(StateDirHarness):
    """A start reattaches to the last chat; a missing, corrupt or opted-out state lists instead."""

    def remember(self, sid=SID):
        self.assertTrue(ht.LastChat(self.tmp).save(sid))

    def test_start_reattaches_to_the_last_chat_and_sends_nothing(self):
        self.remember()
        app = self.start()
        app.attach_last()
        self.assertEqual(app.session_id, SID)
        self.assertIn(("session.resume", {"session_id": SID, "display_projection": True}), self.conn.calls)
        self.assertIn("reattached to Phone chat (the chat the pane was on last); /list to switch", self.text())
        self.assertNotIn(" 1. [telegram]", self.text())  # a quiet lookup, not the list
        self.assertEqual(self.sends(), set())

    def test_attach_after_a_successful_open_survives_a_restart(self):
        first = self.attached()
        first.shutdown()
        self.assertNotIn("reattached", "\n".join(self.lines))  # a user open, not a reattach
        restarted = self.start()
        restarted.attach_last()
        self.assertEqual(restarted.session_id, SID)
        self.assertIn("reattached to Phone chat (the chat the pane was on last); /list to switch", "\n".join(self.lines))
        self.assertEqual(self.sends(), set())

    def test_a_failed_switch_keeps_the_previous_chat_remembered(self):
        app = self.attached()
        self.conn.responses["session.resume"] = GatewayError("unavailable", "gateway busy")
        with self.assertRaises(GatewayError):
            app.open(2)
        self.assertEqual(ht.LastChat(self.tmp).load(), SID)

    def test_missing_chat_falls_back_to_the_newest_telegram_chat(self):
        self.remember("tg-gone")
        app = self.start()
        app.attach_last()
        self.assertEqual(app.session_id, SID)
        self.assertIn("the chat the pane was on last is gone; picking another", self.text())
        self.assertIn("attached to Phone chat (newest Telegram chat); /list to switch", self.text())
        self.assertNotIn(" 1. [telegram]", self.text())
        self.assertEqual(self.sends(), set())

    def test_corrupt_file_falls_back_to_the_newest_telegram_chat(self):
        with open(os.path.join(self.tmp, "last-chat.json"), "w", encoding="utf-8") as fh:
            fh.write("\x00garbage")
        app = self.start()
        app.attach_last()
        self.assertEqual(app.session_id, SID)
        self.assertIn("attached to Phone chat (newest Telegram chat); /list to switch", self.text())
        self.assertNotIn("is gone", self.text())

    def test_opt_out_skips_the_reattach(self):
        self.remember()
        app = self.start()
        self.assertFalse(ht.attach_enabled(no_attach=True))
        app.attach_last(enabled=False)
        self.assertIsNone(app.session_id)
        self.assertNotIn("session.resume", self.conn.methods())
        self.assertIn("[telegram]", self.text())

    def test_env_variable_opts_out(self):
        self.assertFalse(ht.attach_enabled(environ={"HERMES_TELEGRAM_NO_ATTACH": "1"}))
        for value in ("true", "YES", "on", " 1 "):
            self.assertFalse(ht.attach_enabled(environ={"HERMES_TELEGRAM_NO_ATTACH": value}), value)
        self.assertTrue(ht.attach_enabled(environ={}))
        self.assertTrue(ht.attach_enabled(environ={"HERMES_TELEGRAM_NO_ATTACH": "0"}))
        self.assertTrue(ht.attach_enabled(no_attach=True, environ={"HERMES_TELEGRAM_NO_ATTACH": "1"}) is False)

    def test_a_gateway_that_cannot_list_at_start_reports_and_does_not_crash(self):
        self.remember()
        conn = FakeConn({"session.list": GatewayError("unavailable", "gateway busy")})
        app = self.start(conn=conn)
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertIn("No messaging sessions.", self.text())
        self.assertNotIn("is gone", self.text())  # nothing was listed, so nothing is known to be gone
        self.assertEqual(self.sends(), set())

    def test_reattach_that_cannot_resume_lists_instead_of_failing(self):
        self.remember()
        conn = FakeConn({"session.resume": GatewayError("unavailable", "gateway busy")})
        app = self.start(conn=conn)
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertIn("could not attach to Phone chat (unavailable); trying the next", self.text())
        # The remembered chat, then the older Telegram chat the default list also holds (round 3), each tried once.
        self.assertEqual([p["session_id"] for m, p in self.conn.calls if m == "session.resume"], [SID, "tg-old"])
        self.assertIn(" 1. [telegram]", self.text())  # every candidate failed: the picker, not a /list hint
        self.assertEqual(self.sends(), set())

    def test_a_refused_snapshot_at_start_shows_the_picker_instead_of_a_detached_pane(self):
        self.remember()
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], session_id="someone-else")
        app = self.start(conn=conn)
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertIn("different conversation", self.text())
        self.assertIn(" 1. [telegram]", self.text())
        self.assertNotIn("reattached", self.text())
        self.assertEqual(self.sends(), set())

    def test_a_start_with_a_snapshot_missing_its_subscription_shows_the_picker(self):
        self.remember()
        conn = FakeConn()
        conn.responses["session.resume"] = dict(conn.responses["session.resume"], subscription_id=None)
        app = self.start(conn=conn)
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertIn(" 1. [telegram]", self.text())

    def test_a_chat_that_vanishes_between_listing_and_resume_shows_the_picker(self):
        self.remember()
        app = self.start()
        gone = GatewayError("not_found", "session sess-tg-1 no longer exists")
        self.conn.responses["session.resume"] = gone
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertIn("could not attach to Phone chat", self.text())
        self.assertIn(" 1. [telegram]", self.text())
        self.assertNotIn("reattached", self.text())

    def test_back_in_a_detached_pane_forgets_the_chat(self):
        self.remember()
        app = self.start()
        app.attach_last(enabled=False)  # the --no-attach start: the id is on disk, nothing is open
        self.assertIsNone(app.session_id)
        app.back()
        self.assertIn("Not attached.", self.text())
        self.assertIsNone(ht.LastChat(self.tmp).load())
        self.start().attach_last()
        self.assertNotIn("reattached", self.text())
        self.assertIn("attached to Phone chat (newest Telegram chat); /list to switch", self.text())



def _rows_conn(rows, fail=()):
    """A gateway listing exactly ``rows`` (stored scope) whose resume attaches the asked id, except
    the ids in ``fail``, which raise not_found."""
    conn = FakeConn()
    base = dict(conn.responses["session.resume"], prompts=[])

    def listing(params):
        return {"sessions": [] if params.get("scope") == "live" else [dict(r) for r in rows]}

    def resume(params):
        sid = params["session_id"]
        if sid in fail:
            return GatewayError("not_found", f"session {sid} no longer exists")
        return dict(base, session_id=sid)

    conn.responses["session.list"] = listing
    conn.responses["session.resume"] = resume
    return conn


class StartupDefaultSessionTests(StateDirHarness):
    """With no usable remembered chat the pane still attaches: newest Telegram, else newest
    messaging session; a failed attach falls through, and only an empty or all-failed list shows
    the picker. Every branch is viewer-only."""

    TG_NEW = {"session_id": "tg-new", "source": "telegram", "title": "New phone chat", "last_active_at": 50}
    TG_OLD = {"session_id": "tg-old", "source": "telegram", "title": "Old phone chat", "last_active_at": 10}
    SLACK = {"session_id": "slack-1", "source": "slack", "title": "Slack thread", "last_active_at": 90}
    LOCAL = {"session_id": "local-1", "source": "local", "title": "Local chat", "last_active_at": 95}
    CLI = {"session_id": "cli-1", "source": "cli", "title": "terminal", "last_active_at": 99}

    def resumed(self):
        return [p["session_id"] for m, p in self.conn.calls if m == "session.resume"]

    def test_no_remembered_chat_attaches_the_newest_telegram_chat(self):
        app = self.start(conn=_rows_conn([self.SLACK, self.TG_OLD, self.TG_NEW, self.CLI]))
        app.attach_last()
        self.assertEqual(app.session_id, "tg-new")
        self.assertEqual(self.resumed(), ["tg-new"])
        self.assertIn("attached to New phone chat (newest Telegram chat); /list to switch", self.text())
        self.assertNotIn(" 1. [", self.text())  # no picker
        self.assertEqual(self.sends(), set())
        self.assertEqual(ht.LastChat(self.tmp).load(), "tg-new")  # remembered for the next start

    def test_remembered_chat_wins_over_a_newer_telegram_chat(self):
        self.assertTrue(ht.LastChat(self.tmp).save("tg-old"))
        app = self.start(conn=_rows_conn([self.TG_NEW, self.TG_OLD]))
        app.attach_last()
        self.assertEqual(app.session_id, "tg-old")
        self.assertEqual(self.resumed(), ["tg-old"])
        self.assertIn("reattached to Old phone chat (the chat the pane was on last); /list to switch", self.text())

    def test_without_telegram_the_newest_messaging_session_is_picked(self):
        app = self.start(conn=_rows_conn([self.SLACK, self.LOCAL, self.CLI]))
        app.attach_last()
        self.assertEqual(app.session_id, "local-1")
        self.assertIn("attached to Local chat (newest messaging session); /list to switch", self.text())
        self.assertEqual(self.sends(), set())

    def test_a_failed_remembered_chat_falls_through_to_the_newest_telegram_chat(self):
        self.assertTrue(ht.LastChat(self.tmp).save("tg-old"))
        app = self.start(conn=_rows_conn([self.TG_NEW, self.TG_OLD], fail={"tg-old"}))
        app.attach_last()
        self.assertEqual(self.resumed(), ["tg-old", "tg-new"])
        self.assertEqual(app.session_id, "tg-new")
        self.assertIn("could not attach to Old phone chat (not_found); trying the next", self.text())
        self.assertIn("attached to New phone chat (newest Telegram chat); /list to switch", self.text())
        self.assertNotIn(" 1. [", self.text())

    def test_a_failed_telegram_chat_falls_through_to_the_newest_messaging_session(self):
        app = self.start(conn=_rows_conn([self.SLACK, self.TG_NEW], fail={"tg-new"}))
        app.attach_last()
        self.assertEqual(self.resumed(), ["tg-new", "slack-1"])
        self.assertEqual(app.session_id, "slack-1")
        self.assertIn("attached to Slack thread (newest messaging session); /list to switch", self.text())

    def test_newest_telegram_failing_tries_an_older_telegram_chat(self):
        # codex final review round 3, P2: the newest Telegram chat was also the newest overall, so nothing older was tried.
        app = self.start(conn=_rows_conn([self.TG_NEW, self.TG_OLD, self.SLACK], fail={"tg-new"}))
        app.attach_last()
        self.assertEqual(self.resumed(), ["tg-new", "tg-old"])
        self.assertEqual(app.session_id, "tg-old")
        self.assertIn("attached to Old phone chat (an older Telegram chat); /list to switch", self.text())
        self.assertNotIn(" 1. [", self.text())
        self.assertEqual(self.sends(), set())

    def test_a_long_run_of_failures_stops_at_the_cap_and_shows_the_list(self):
        rows = [dict(self.TG_NEW, session_id="t%d" % n, last_active_at=100 - n) for n in range(8)]
        app = self.start(conn=_rows_conn(rows, fail={r["session_id"] for r in rows}))
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertEqual(len(self.resumed()), 5)
        self.assertIn(" 1. [telegram]", self.text())
        self.assertEqual(self.sends(), set())

    def test_every_candidate_failing_shows_the_list(self):
        self.assertTrue(ht.LastChat(self.tmp).save("tg-old"))
        app = self.start(conn=_rows_conn([self.SLACK, self.TG_NEW, self.TG_OLD],
                                         fail={"tg-old", "tg-new", "slack-1"}))
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertEqual(self.resumed(), ["tg-old", "tg-new", "slack-1"])  # each tried once
        self.assertIn(" 1. [slack]", self.text())
        self.assertNotIn("attached to", self.text())
        self.assertEqual(self.sends(), set())

    def test_no_messaging_sessions_lists_and_resumes_nothing(self):
        app = self.start(conn=_rows_conn([self.CLI]))
        app.attach_last()
        self.assertIsNone(app.session_id)
        self.assertEqual(self.resumed(), [])
        self.assertIn("No messaging sessions.", self.text())

    def test_no_attach_lists_without_attaching_even_with_telegram_chats(self):
        app = self.start(conn=_rows_conn([self.TG_NEW, self.SLACK]))
        app.attach_last(enabled=ht.attach_enabled(environ={"HERMES_TELEGRAM_NO_ATTACH": "1"}))
        self.assertIsNone(app.session_id)
        self.assertEqual(self.resumed(), [])
        self.assertIn(" 1. [slack]", self.text())
        self.assertIn(" 2. [telegram]", self.text())

    def test_candidates_are_ordered_and_never_repeat(self):
        rows = [self.SLACK, self.TG_NEW, self.TG_OLD]
        self.assertEqual(App.startup_candidates(rows, "tg-old"), [
            (3, "the chat the pane was on last"), (2, "newest Telegram chat"), (1, "newest messaging session")])
        self.assertEqual(App.startup_candidates(rows, "tg-new"), [
            (2, "the chat the pane was on last"), (3, "an older Telegram chat"), (1, "newest messaging session")])
        self.assertEqual(App.startup_candidates([self.TG_NEW], None), [(1, "newest Telegram chat")])
        self.assertEqual(App.startup_candidates(rows, "gone"), [
            (2, "newest Telegram chat"), (3, "an older Telegram chat"), (1, "newest messaging session")])
        many = [dict(self.TG_NEW, session_id="t%d" % n) for n in range(9)]
        self.assertEqual(len(App.startup_candidates(many, None)), 5)
        self.assertEqual(App.startup_candidates([], "tg-old"), [])


class StartupTests(unittest.TestCase):
    def test_startup_respects_quit_flag(self):
        tmp = tempfile.mkdtemp(prefix="ht-startup-")
        old = os.environ.get("HERDR_PLUGIN_STATE_DIR")
        os.environ["HERDR_PLUGIN_STATE_DIR"] = tmp
        calls = []
        orig_open, orig_check = ht.open_pane, ht.pane_is_open
        ht.open_pane = lambda: calls.append("open") or 0
        ht.pane_is_open = lambda: False
        try:
            with open(os.path.join(tmp, "closed-by-user"), "w") as fh:
                fh.write("1")
            ht.run_startup()
            self.assertEqual(calls, [])
            os.unlink(os.path.join(tmp, "closed-by-user"))
            ht.run_startup()
            self.assertEqual(calls, ["open"])
            ht.pane_is_open = lambda: True
            ht.run_startup()
            self.assertEqual(calls, ["open"])
        finally:
            ht.open_pane, ht.pane_is_open = orig_open, orig_check
            if old is None:
                os.environ.pop("HERDR_PLUGIN_STATE_DIR", None)
            else:
                os.environ["HERDR_PLUGIN_STATE_DIR"] = old

    def test_initialize_opens_once_and_close_takes_only_plugin_panes(self):
        tmp = tempfile.mkdtemp(prefix="ht-initialize-")
        flag = os.path.join(tmp, "closed-by-user")
        with open(flag, "w") as fh:
            fh.write("1")
        calls, panes = [], []

        def herdr(*args, timeout=20):
            calls.append(args)
            owned = args[:3] != ("plugin", "pane", "close") or args[3] == "w1:p1"
            return types.SimpleNamespace(returncode=0 if owned else 1, stdout=json.dumps({"result": {"panes": panes}}))

        out = io.StringIO()
        with mock.patch.dict(os.environ, {"HERDR_PLUGIN_STATE_DIR": tmp}), mock.patch.object(ht, "_herdr", herdr), \
                contextlib.redirect_stdout(out):
            self.assertEqual(ht.main(["initialize"]), 0)
            self.assertFalse(os.path.exists(flag))
            self.assertEqual(calls[-1][:3], ("plugin", "pane", "open"))
            panes += [{"pane_id": "w1:p1", "title": "Hermes Telegram"}, {"pane_id": "w1:p2", "label": "Hermes Telegram"},
                      {"pane_id": "w1:p3", "title": "other"}]
            calls.clear()
            self.assertEqual(ht.main(["initialize"]), 0)
            self.assertEqual(calls, [("pane", "list")])
            self.assertEqual(ht.main(["info"]), 0)
            self.assertEqual(ht.main(["close"]), 0)
        said = [json.loads(line) for line in out.getvalue().splitlines()]
        self.assertEqual(said, [{"ok": True, "plugin_id": ht.PLUGIN_ID}, {"ok": True, "closed": 1}])
        self.assertNotIn(("plugin", "pane", "close", "w1:p3"), calls)


if __name__ == "__main__":
    unittest.main()
