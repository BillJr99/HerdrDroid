"""Unit tests for the herdr-bridge plugin with fake hook payloads (stdlib only)."""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import bridge  # noqa: E402
from bridge import Bridge, MarkStore, RpcError, note_text  # noqa: E402

COMMAND = "rm -rf /srv/data --token=SECRET123"
SID = "sess-telegram-1"


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


def approval_payload(choice, **extra):
    """The keyword payload tools/approval_gateway_wait.py fires for a gateway approval."""
    kw = {"command": COMMAND, "description": "recursive delete", "pattern_key": "rm_rf",
          "pattern_keys": ["rm_rf"], "session_key": "agent:main:telegram:dm:42", "surface": "gateway",
          "choice": choice, "turn_id": "t1", "tool_call_id": "c1", "session_id": SID}
    kw.update(extra)
    return kw


class Fixture(unittest.TestCase):
    def setUp(self):
        self.posted, self.logged = [], []
        self.clock = Clock()
        self.bridge = Bridge(post=lambda text: self.posted.append(text) or True,
                             log=self.logged.append, store=MarkStore(clock=self.clock))


class StatusTests(Fixture):
    def test_status_is_the_presence_gate(self):
        status = self.bridge.rpc_status({}, session_id=None)
        self.assertEqual(status["plugin"], "herdr-bridge")
        self.assertTrue(status["outside_answers"])
        self.assertEqual(status["approval_choices"], ["once", "session", "always", "deny"])
        self.assertFalse(status["card_settle"])
        self.assertEqual(status["interface"], 2)
        self.assertIs(status["mark_tokens"], True)


class ApprovalNoteTests(Fixture):
    def test_marked_outside_answer_posts_note_without_command(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, ["Approved once from herdr"])
        for text in self.posted + self.logged:
            self.assertNotIn("rm -rf", text)
            self.assertNotIn("SECRET123", text)
            self.assertNotIn(SID, text)
            self.assertNotIn("42", text)

    def test_all_four_choices_and_surfaces(self):
        expected = {"once": "Approved once from HerdrDroid", "session": "Approved for this session from HerdrDroid",
                    "always": "Always approved from HerdrDroid", "deny": "Denied from HerdrDroid"}
        for choice, text in expected.items():
            self.bridge.rpc_mark({"kind": "approval", "choice": choice, "surface": "herdrdroid"}, session_id=SID)
            self.bridge.on_post_approval_response(**approval_payload(choice))
        self.assertEqual(self.posted, list(expected.values()))

    def test_unknown_surface_never_echoed(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "deny", "surface": "<b>evil</b>"}, session_id=SID)
        self.bridge.on_post_approval_response(**approval_payload("deny"))
        self.assertEqual(self.posted, ["Denied from another app"])

    def test_telegram_tap_without_mark_gets_no_note(self):
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, [])

    def test_choice_mismatch_gets_no_note(self):
        # Marked "once" from herdr, but a Telegram tap denied first: the hook reports deny.
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.bridge.on_post_approval_response(**approval_payload("deny"))
        self.assertEqual(self.posted, [])

    def test_other_session_gets_no_note(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id="other")
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, [])

    def test_timeout_and_cancel_get_no_note(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        for choice in ("timeout", "cancelled", "notify_failed"):
            self.bridge.on_post_approval_response(**approval_payload(choice))
        self.assertEqual(self.posted, [])

    def test_non_gateway_and_coalesced_ignored(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.bridge.on_post_approval_response(**approval_payload("once", surface="cli"))
        self.bridge.on_post_approval_response(**approval_payload("once", coalesced=True))
        self.assertEqual(self.posted, [])
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, ["Approved once from herdr"])

    def test_mark_is_consumed_once(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(len(self.posted), 1)

    def test_mark_expires(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.clock.t += bridge.MARK_TTL_S + 1
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, [])

    def test_unmark_after_already_resolved(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.assertTrue(self.bridge.rpc_unmark({"kind": "approval", "choice": "once"}, session_id=SID)["removed"])
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, [])

    def test_session_key_also_matches(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "deny", "surface": "herdr"},
                             session_id="agent:main:telegram:dm:42")
        self.bridge.on_post_approval_response(**approval_payload("deny", session_id="compressed-tip"))
        self.assertEqual(self.posted, ["Denied from herdr"])

    def test_post_failure_is_swallowed_and_logged(self):
        def boom(_text):
            raise RuntimeError("no conversation")
        b = Bridge(post=boom, log=self.logged.append, store=MarkStore(clock=self.clock))
        b.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        b.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.logged, ["outside approval once from herdr: note not posted"])


class TtlTests(Fixture):
    def test_mark_ttl_is_short(self):
        self.assertLessEqual(bridge.MARK_TTL_S, 15.0)
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr"}, session_id=SID)
        self.clock.t += 16
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, [])  # a leaked mark cannot claim a later Telegram tap


class TokenTests(Fixture):
    def test_unmark_by_token_removes_only_that_mark(self):
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr", "token": "tok-aaaaaaaa"},
                             session_id=SID)
        self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr", "token": "tok-bbbbbbbb"},
                             session_id=SID)
        self.assertTrue(self.bridge.rpc_unmark({"token": "tok-aaaaaaaa"}, session_id=SID)["removed"])
        self.assertFalse(self.bridge.rpc_unmark({"token": "tok-aaaaaaaa"}, session_id=SID)["removed"])
        self.assertEqual(len(self.bridge.store), 1)

    def test_mark_echoes_the_exact_token(self):
        r = self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr", "token": "tok-dddddddd"},
                                 session_id=SID)
        self.assertEqual(r, {"marked": True, "ttl_s": bridge.MARK_TTL_S, "token": "tok-dddddddd"})

    def test_retried_mark_with_same_token_is_not_doubled(self):
        for _ in range(2):
            self.bridge.rpc_mark({"kind": "approval", "choice": "deny", "surface": "herdr", "token": "tok-cccccccc"},
                                 session_id=SID)
        self.assertEqual(len(self.bridge.store), 1)

    def test_token_unmark_is_scoped_to_its_session(self):
        for sid in (SID, "other"):
            self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr", "token": "tok-eeeeeeee"},
                                 session_id=sid)
        self.assertTrue(self.bridge.rpc_unmark({"token": "tok-eeeeeeee"}, session_id="other")["removed"])
        self.bridge.on_post_approval_response(**approval_payload("once"))
        self.assertEqual(self.posted, ["Approved once from herdr"])  # SID's mark survived
        with self.assertRaises(RpcError):
            self.bridge.rpc_unmark({"token": "tok-eeeeeeee"}, session_id=None)

    def test_concurrent_retried_marks_leave_exactly_one(self):
        import threading
        barrier = threading.Barrier(16)

        def worker():
            barrier.wait()
            for _ in range(200):
                self.bridge.rpc_mark({"kind": "approval", "choice": "deny", "surface": "herdr",
                                      "token": "tok-ffffffff"}, session_id=SID)
        threads = [threading.Thread(target=worker) for _ in range(16)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(len(self.bridge.store), 1)
        self.assertTrue(self.bridge.rpc_unmark({"token": "tok-ffffffff"}, session_id=SID)["removed"])
        self.assertEqual(len(self.bridge.store), 0)

    def test_concurrent_mark_and_consume_never_double_counts(self):
        import threading
        stop = threading.Event()
        taken = []

        def consumer():
            while not stop.is_set():
                m = self.bridge.store.take((SID,), "approval", "once")
                if m is not None:
                    taken.append(m)
        c = threading.Thread(target=consumer)
        c.start()
        for i in range(bridge.MAX_MARKS - 6):  # under the store cap, so nothing is pruned
            self.bridge.rpc_mark({"kind": "approval", "choice": "once", "surface": "herdr",
                                  "token": f"tok-{i:08d}"}, session_id=SID)
        stop.set()
        c.join()
        leftover = len(self.bridge.store)
        self.assertEqual(len(taken) + leftover, bridge.MAX_MARKS - 6)  # every mark consumed at most once, none lost
        self.assertEqual(len({m.token for m in taken}), len(taken))

    def test_bad_token_refused(self):
        with self.assertRaises(RpcError):
            self.bridge.rpc_mark({"kind": "approval", "choice": "once", "token": "x y"}, session_id=SID)


class ClarifyNoteTests(Fixture):
    def payload(self, outcome):
        return {"kind": "clarify", "request_id": "r1", "session_id": SID, "session_key": "k",
                "platform": "telegram", "prompt": "Which branch?", "outcome": outcome}

    def test_answer_and_skip(self):
        self.bridge.rpc_mark({"kind": "clarify", "choice": "answer", "surface": "herdr"}, session_id=SID)
        self.bridge.on_human_input_resolved(**self.payload("submitted"))
        self.bridge.rpc_mark({"kind": "clarify", "choice": "skip", "surface": "herdrdroid"}, session_id=SID)
        self.bridge.on_human_input_resolved(**self.payload("submitted"))
        self.assertEqual(self.posted, ["Answered from herdr", "Skipped from HerdrDroid"])
        for text in self.posted:
            self.assertNotIn("branch", text)

    def test_unsubmitted_and_other_kinds_ignored(self):
        self.bridge.rpc_mark({"kind": "clarify", "choice": "answer", "surface": "herdr"}, session_id=SID)
        self.bridge.on_human_input_resolved(**self.payload("timed_out"))
        self.bridge.on_human_input_resolved(**{**self.payload("submitted"), "kind": "sudo"})
        self.assertEqual(self.posted, [])


class RpcValidationTests(Fixture):
    def test_refuses_bad_input(self):
        with self.assertRaises(RpcError):
            self.bridge.rpc_mark({"kind": "approval", "choice": "once"}, session_id=None)
        with self.assertRaises(RpcError):
            self.bridge.rpc_mark({"kind": "approval", "choice": "yolo"}, session_id=SID)
        with self.assertRaises(RpcError):
            self.bridge.rpc_mark({"kind": "sudo", "choice": "once"}, session_id=SID)
        self.assertEqual(len(self.bridge.store), 0)

    def test_note_text_table(self):
        self.assertIsNone(note_text("approval", "timeout", "herdr"))
        self.assertEqual(note_text("clarify", "answer", "HERDR"), "Answered from herdr")


class RegisterTests(unittest.TestCase):
    def test_register_wires_rpcs_and_hooks(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location(
            "herdr_bridge_pkg", os.path.join(os.path.dirname(HERE), "__init__.py"))
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)

        class Handle:
            ok = True

        class Ctx:
            def __init__(self):
                self.rpcs, self.hooks, self.posts = {}, {}, []

            def register_rpc(self, name, fn):
                self.rpcs[name] = fn

            def register_hook(self, name, fn):
                self.hooks[name] = fn

            def post_message(self, text):
                self.posts.append(text)
                return Handle()

        ctx = Ctx()
        mod.register(ctx)
        self.assertEqual(sorted(ctx.rpcs), ["mark", "status", "unmark"])
        self.assertEqual(sorted(ctx.hooks), ["on_human_input_resolved", "post_approval_response"])
        ctx.rpcs["mark"]({"kind": "approval", "choice": "always", "surface": "herdr"}, session_id=SID)
        ctx.hooks["post_approval_response"](**approval_payload("always"))
        self.assertEqual(ctx.posts, ["Always approved from herdr"])


if __name__ == "__main__":
    unittest.main()
