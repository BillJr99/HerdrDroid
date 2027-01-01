"""Exercise delivery with the Loop plugin's fake Herdr and a temporary question store."""
import fcntl
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
FAKE = ROOT.parent / "loop/tests/fake_herdr.py"
EMPTY = "Earlier output\n──────\n› Ask a follow-up question\n──────\n\n? for shortcuts"


class DeliveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.assertTrue(os.access(FAKE, os.X_OK))
        env = patch.dict(os.environ, HERDR_BIN_PATH=str(FAKE), FAKE_HERDR_HOME=tmp.name)
        env.start()
        self.addCleanup(env.stop)
        spec = importlib.util.spec_from_file_location("delivery", ROOT / "delivery.py")
        self.worker = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.worker)
        self.store = self.worker.store
        self.store.home = lambda: tmp.name
        self.worker.loop.CONFIG = self.home.joinpath(*self.store.CONFIG)
        self.worker.loop.CONFIG.parent.mkdir(parents=True)
        fake = patch.object(self.worker.loop, "herdr_bin", return_value=FAKE)
        fake.start()
        self.addCleanup(fake.stop)
        self.agent = dict(agent="codex", pane_id="p1", tab_id="t1", terminal_id="a",
                          agent_session={"value": "first"}, agent_status="idle")
        self.snapshot()
        self.put("screen.txt", EMPTY)
        self.row = dict(v=1, id="QN-12345678", pane="p1", tab="t1", agent="codex",
                        occupant=["codex", "a", "first"], private=False, card="", holds_work=False,
                        questions=[dict(text="Which color?", header="Color", options=[dict(label="Blue")])],
                        created=100, expires=1000, state="answered", decided_at=110, decided_by="app",
                        answers=[dict(question=0, label="Blue", text=None, skipped=False)],
                        delivered=False, acked=False)
        self.save()

    def put(self, name, text):
        (self.home / name).write_text(text)

    def snapshot(self, **changes):
        snap = dict(tabs=[dict(tab_id="t1", label="Editor")], agents=[dict(self.agent, **changes)])
        self.put("snapshot.json", json.dumps(dict(result=dict(snapshot=snap))))

    def save(self, **changes):
        self.row.update(changes)
        self.row["digest"] = self.store.digest({k: self.row[k] for k in self.store.CORE_KEYS})
        with self.store.queue(120) as rows:
            rows[self.row["id"]] = self.row

    def run_once(self, now=120):
        with patch.object(self.worker.time, "time", return_value=now):
            self.worker.once()
        with self.store.queue(now) as rows:
            return rows[self.row["id"]]

    def sent(self):
        path = self.home / "typed.txt"
        return path.read_text().splitlines() if path.exists() else []

    def test_installed_hook_to_phone_and_back_to_same_pane(self):
        self.save(delivered=True)
        script = ROOT.parents[1] / "app/src/main/assets/question_hooks.py"
        spec = importlib.util.spec_from_file_location("settings_editor", script)
        editor = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(editor)
        self.assertEqual("ok", editor.configure(self.home, "on"))
        settings = json.loads((self.home / ".claude/settings.json").read_bytes())
        entry, = settings["hooks"]["PreToolUse"]
        self.assertEqual("^AskUserQuestion$", entry["matcher"])
        self.assertEqual('exec "$HOME/.local/bin/user-question" hook', entry["hooks"][0]["command"])
        self.snapshot(agent="claude")
        self.put("screen.txt", "Earlier output\n────────\n❯ \n────────\n  claude-3.7\n")
        who = dict(agent="claude", tab="t1", pane="p1", occupant=["claude", "a", "first"])
        event = dict(hook_event_name="PreToolUse", tool_name="AskUserQuestion", tool_input=dict(questions=[
            dict(header="Color", question="Which color?", options=[dict(label="Blue"), dict(label="Red")]),
            dict(header="Size", question="Which size?", options=[dict(label="Large"), dict(label="Small")]),
        ]))
        env = {"SSH_CONNECTION": "test", "HERDRDROID_QUESTION_CARDS": "1"}

        def app(args):
            rc, out, _ = self.store.run(args, None, env, lambda: ["sshd"], lambda: 120)
            self.assertEqual(0, rc)
            return json.loads(out)

        with patch.object(self.worker.time, "time", return_value=120), self.worker.sender_lock() as fd:
            os.write(fd, b"1")
            os.utime(fd, (120, 120))
            app(["list", "--json"])
            with patch.object(self.store, "current_pane", return_value=who):
                result = self.store.question_hook(json.dumps(event).encode(), 120)
            item, = [i for i in app(["list", "--json"])["items"] if i["status"] == "open"]
            self.assertIn(item["id"], result["hookSpecificOutput"]["permissionDecisionReason"])
            self.assertEqual(2, len(item["questions"]))
            self.put("answer.json", json.dumps(dict(answers=[dict(question=0, label="Blue"), dict(question=1, label="Small")])))
            rc, _, _ = self.store.run(["answer", item["id"], "--digest", item["digest"], "--via", "app",
                                       "--file", str(self.home / "answer.json")], None, env, lambda: ["sshd"], lambda: 120)
            self.assertEqual(0, rc)
            self.worker.deliver_pending()
        sent, = self.sent()
        self.assertTrue(sent.startswith("p1\tAnswer to " + item["id"]))
        self.assertIn("Blue", sent)
        self.assertIn("Small", sent)
        self.assertEqual("ok", editor.configure(self.home, "off"))

    def test_delivers_once(self):
        self.run_once()
        row = self.run_once()
        self.assertEqual(["p1\tAnswer to QN-12345678: Which color? = Blue"], self.sent())
        self.assertEqual("delivered", row["delivery"])
        self.assertTrue(row["delivered"])
        self.assertFalse(row["acked"])

    def test_crash_after_prompt(self):
        call = self.worker.loop.call

        def crash(*args, **kwargs):
            result = call(*args, **kwargs)
            if args[:2] == ("agent", "prompt"):
                with open(Path(self.store.folder()) / "QN-12345678.json") as f:
                    self.assertEqual("sent", json.load(f)["delivery"])
                raise SystemExit
            return result

        with patch.object(self.worker.loop, "call", crash), self.assertRaises(SystemExit):
            self.run_once()
        row = self.run_once()
        self.assertEqual("failed", row["delivery"])
        self.assertIn("check", row["delivery_note"].lower())
        self.assertEqual(1, len(self.sent()))

    def test_command_error_never_retries(self):
        self.put("fail_prompt", "")
        self.assertEqual("failed", self.run_once()["delivery"])
        (self.home / "fail_prompt").rename(self.home / "recovered")
        self.run_once()
        self.assertFalse(self.sent())

    def test_waits_for_safe_editor(self):
        for state in ("blocked", "working", "unknown"):
            self.snapshot(agent_status=state)
            self.run_once()
        self.snapshot()
        for screen in ("$ ", "Allow this request? [y/n]", EMPTY.replace("Ask a follow-up question", "draft")):
            self.put("screen.txt", screen)
            self.run_once()
        self.assertFalse(self.sent())
        self.put("screen.txt", EMPTY)
        self.assertTrue(self.run_once()["delivered"])

    def test_late_draft(self):
        self.put("read_after", "2")
        self.put("screen2.txt", EMPTY.replace("Ask a follow-up question", "draft"))
        self.run_once()
        self.assertFalse(self.sent())

    def test_restart_during_check(self):
        self.put("change_after", "2")
        self.put("change_session", "new")
        self.assertEqual("failed", self.run_once()["delivery"])
        self.assertFalse(self.sent())

    def test_reused_or_unidentified_pane(self):
        for changes in (dict(terminal_id="b"), dict(agent="pi"), dict(agent_session=None)):
            self.save()
            self.snapshot(**changes)
            self.assertEqual("failed", self.run_once()["delivery"])
        self.snapshot()
        self.save(occupant=None)
        self.assertEqual("failed", self.run_once()["delivery"])
        self.assertFalse(self.sent())

    def test_closed_private_or_late(self):
        for state in ("withdrawn", "defaulted", "expired", "open"):
            self.save(state=state)
            self.run_once()
        self.save(state="answered", private=True)
        self.run_once()
        self.save(private=False, expires=110)
        self.run_once()
        self.assertFalse(self.sent())

    def test_one_bounded_line(self):
        self.row["questions"][0]["text"] = "Which\ncolor?\x1b\u202e" + "x" * 1800
        self.save(answers=[dict(question=0, text="a\nb\t$(echo sample)\x00", label=None, skipped=False)])
        self.run_once()
        line, = self.sent()
        self.assertTrue(line.split("\t", 1)[1].isprintable())
        self.assertLessEqual(len(line.split("\t", 1)[1]), 1024)
        self.assertIn("a b", line)

    def test_multi_and_skipped(self):
        self.row["questions"].append(dict(text="When?"))
        self.row["answers"].extend([dict(question=0, label="Red", skipped=False),
                                    dict(question=1, skipped=True)])
        self.save()
        self.run_once()
        self.assertEqual(["p1\tAnswer to QN-12345678: Which color? = Blue, Red | When? = (skipped)"], self.sent())

    def test_already_read_or_wrong_source(self):
        self.save(acked=True)
        self.run_once()
        self.save(acked=False, decided_by="default")
        self.run_once()
        self.assertFalse(self.sent())

    def test_private_after_filing(self):
        self.worker.loop.CONFIG.write_text(json.dumps({"private_panes": ["t1"]}))
        row = self.run_once()
        self.assertEqual("failed", row["delivery"])
        self.assertIn("private", row["delivery_note"])
        self.assertFalse(self.sent())
        self.assertFalse((self.home / "reads").exists())

    def test_ack_during_screen_read(self):
        read = self.worker.loop.screen

        def acknowledge(pid):
            self.save(acked=True)
            return read(pid)

        with patch.object(self.worker.loop, "screen", acknowledge):
            self.run_once()
        self.assertFalse(self.sent())

    def test_prompt_controls_in_history_do_not_block_a_clear_editor(self):
        self.put("screen.txt", 'The manual says "Enter to confirm".\n' + EMPTY)
        self.run_once()
        self.assertEqual(1, len(self.sent()))

    def test_current_prompt_controls_still_block_an_idle_editor(self):
        self.put("screen.txt", EMPTY.replace("? for shortcuts", "? for shortcuts   Esc to cancel"))
        self.run_once()
        self.assertFalse(self.sent())

    def test_queue_lock_is_free_while_prompt_is_in_flight(self):
        call = self.worker.loop.call
        free = []

        def inspect(*args, **kwargs):
            if args[:2] == ("agent", "prompt"):
                with open(Path(self.store.folder()) / "lock") as lock:
                    try:
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    except BlockingIOError:
                        free.append(False)
                    else:
                        free.append(True)
                if free[-1]:
                    self.worker.once()
                    with self.store.queue(120) as rows:
                        row = rows[self.row["id"]]
                        self.assertEqual("sent", row["delivery"])
                        row["acked"] = True
            return call(*args, **kwargs)

        with patch.object(self.worker.loop, "call", inspect):
            row = self.run_once()
        self.assertEqual([True], free)
        self.assertTrue(row["acked"])
        self.assertTrue(row["delivered"])
        self.assertEqual(1, len(self.sent()))

    def test_expiry_during_durable_write(self):
        write = self.store.write
        now = [120]

        def delayed(row):
            write(row)
            now[0] = self.row["decided_at"] + 86400

        with patch.object(self.store, "write", delayed), patch.object(self.worker.time, "time", lambda: now[0]):
            self.worker.once()
        self.assertFalse(self.sent())

    def test_busy_agent_gets_timely_answer_after_question_deadline(self):
        self.snapshot(agent_status="working")
        self.run_once()
        self.snapshot()
        self.run_once(7200)
        self.run_once(7205)
        self.assertEqual(["p1\tAnswer to QN-12345678 (after the time limit): Which color? = Blue"], self.sent())

    def test_one_day_from_answer_is_too_late_even_with_long_question_deadline(self):
        self.save(expires=200000)
        row = self.run_once(self.row["decided_at"] + 86400)
        self.assertEqual("failed", row["delivery"])
        self.assertIn("24 hours", row["delivery_note"])
        self.assertFalse(self.sent())

    def test_worker_recovers_after_enable_check_timeout(self):
        with patch.object(self.worker, "enabled", side_effect=[TimeoutError(), True, True, False]), \
                patch.object(self.worker, "time") as clock:
            clock.time.return_value = 120
            self.worker.worker()
        self.assertEqual(3, clock.sleep.call_count)
        self.assertEqual(1, len(self.sent()))

    def test_worker_stops_when_disabled(self):
        with patch.object(self.worker, "enabled", side_effect=[True, False]), patch.object(self.worker.time, "sleep"), \
                patch.object(self.worker.time, "time", return_value=120):
            self.worker.worker()
        self.assertEqual(1, len(self.sent()))

    def test_other_worker_cannot_send_during_screen_read(self):
        read = self.worker.loop.screen

        def race(pid):
            with patch.object(self.worker.loop, "screen", read):
                self.worker.once()
            return read(pid)

        with patch.object(self.worker.loop, "screen", race):
            self.assertTrue(self.run_once()["delivered"])
        self.assertEqual(1, len(self.sent()))

    def test_answer_round_trip(self):
        self.save(acked=True)
        self.put("ask.json", json.dumps(dict(v=1, questions=self.row["questions"])))
        self.put("answer.json", json.dumps(dict(answers=[dict(question=0, label="Blue")])))

        def tool(*args):
            env = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
            return self.store.run(list(args), None, env, lambda: ["sh", "sshd"], lambda: 120)[1]

        who = dict(agent="codex", pane="p1", tab="t1", occupant=self.row["occupant"])
        with patch.object(self.store, "current_pane", return_value=who):
            asked = json.loads(tool("ask", "--file", str(self.home / "ask.json")))
            ident = asked["id"]
            tool("answer", ident, "--digest", asked["digest"], "--file", str(self.home / "answer.json"), "--via", "app")
            self.run_once()
            result = json.loads(tool("show", ident, "--json"))["item"]
            self.assertEqual("delivered", result["delivery"])
            self.assertEqual(["p1\tAnswer to " + ident + ": Which color? = Blue"], self.sent())
            tool("ack", ident)
