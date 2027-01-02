"""hd-advice-coverage-1231: coverage, fast failover, worker permissions, named reasons, dedup, and stand-in routing."""
import json
from pathlib import Path
import time
import unittest

from test_hd_recommend_worker import FAKE, NAMES, SOURCE, STEP_ERRORS, put
import importlib.util
import shutil
import tempfile

SCREENS_ROOT = Path(__file__).resolve().parents[3] / "app/src/test/resources/screens"

SENDER_EXT = """#!/bin/sh
set -eu
cd "$HOME"
echo "$1" >> targets
printf '%s\\n' "$*" >> sender_args
prev=""
for arg in "$@"; do
    if [ "$prev" = "--text" ]; then
        printf '%s\\n' "$arg" >> notices
        break
    fi
    prev="$arg"
done
"""


class CoverageRig(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.file = self.root / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        self.file.parent.joinpath("private_panes.py").write_text((SOURCE.parent / "private_panes.py").read_text())
        src = src.replace("for d in BINS + SYSTEM", "for d in BINS")
        self.file.write_text(src)
        spec = importlib.util.spec_from_file_location("fixture", self.file)
        self.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.a)
        self.a.STATE.mkdir(mode=0o700, parents=True)
        for name in ("herdr", "queue"):
            f = self.root / "bin" / name
            f.parent.mkdir(exist_ok=True)
            f.write_text(FAKE)
            f.chmod(0o700)
        f = self.root / "bin" / "sender"
        f.write_text(SENDER_EXT)
        f.chmod(0o700)
        self.panes = {
            "lead": self.pane("lead", "claude", "idle"),
            "q": self.pane("q", "writer", "blocked"),
            "perm": self.pane("perm", "opencode", "blocked"),
            "work": self.pane("work", "writer", "working"),
            "appr": self.pane("appr", "writer", "idle"),
        }
        self.screens = {
            "lead": "Ready.\n❯",
            "q": "Which next?\n1. Read\n2. Wait",
            "perm": "△ Permission required\n# Sample task\n$ git status\n Allow once   Always allow   Reject\n",
            "work": "Still working?\n1. Continue\n2. Stop",
            "appr": "Ready.\n❯",
        }
        put(self.a.STARTUP, dict(agents={n: {} for n in NAMES}))
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead", settings=dict(order=NAMES)))
        self.publish()
        put(self.root / "rows", dict(items=[]))
        for name, text in self.screens.items():
            self.screen(name, text)
        self.w = self.new_worker()

    def pane(self, name, agent, status):
        return dict(agent=agent, tab_id=name, pane_id=name, label=name, agent_status=status,
                    revision=1, terminal_id="term-" + name, state_change_seq=1, completion_seq=1)

    def publish(self):
        tabs = [dict(tab_id=self.panes[n]["tab_id"], label=n) for n in NAMES]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))

    def new_worker(self):
        w = self.a.Worker()
        w.queue = self.root / "bin" / "queue"
        w.sender = self.root / "bin" / "sender"
        w.herdr = self.root / "bin" / "herdr"
        return w

    def screen(self, name, text):
        (self.root / ("screen-" + name)).write_text(text)

    def log(self, name):
        f = self.root / name
        return f.read_text() if f.exists() else ""

    def fresh(self):
        shutil.rmtree(self.a.STATE, ignore_errors=True)
        shutil.rmtree(self.a.SUGGESTIONS, ignore_errors=True)
        for name in ("targets", "notices", "reads", "calls", "sender_args"):
            (self.root / name).unlink(missing_ok=True)
        self.a.STATE.mkdir(mode=0o700, parents=True)
        self.w = self.new_worker()

    def round(self, t):
        error = ""
        try:
            self.w.step(1000 + t)
        except STEP_ERRORS:
            error = "Could not check requests, contact Herdr or send the notice."
        self.w.heartbeat(error)

    def clear_queue(self):
        put(self.root / "rows", dict(items=[]))


class Point1OwnAndMenuFailover(CoverageRig):
    def test_lead_own_question_skips_lead_and_asks_next_immediately(self):
        self.fresh()
        self.clear_queue()
        self.a.execute("config", dict(mode="always", agents=["lead", "appr"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "Which option should I pick?\n1. Keep\n2. Drop\n↑/↓ to select")
        self.panes["appr"]["agent_status"] = "idle"
        self.publish()
        self.round(0)
        self.assertEqual(["appr"], self.log("targets").split(), "lead's own question did not go to next adviser at once")
        self.assertIn("Which option should I pick?", self.log("notices"))

    def test_lead_in_menu_for_other_pane_fails_over_in_10s_and_respects_public_only(self):
        self.fresh()
        self.clear_queue()
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "pub", "appr"], public_only=["pub"])))
        self.panes["pub"] = self.pane("pub", "pi", "idle")
        self.screen("pub", "Ready.\n❯")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "q", "pub", "appr"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        self.panes["appr"]["agent_status"] = "idle"
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        # Before 10s, lead is in a menu; by t=10 it fails over to appr, skipping public_only pub.
        for t in range(0, 11):
            self.round(t)
        targets = self.log("targets").split()
        self.assertNotIn("pub", targets, "public_only pane was asked")
        self.assertIn("appr", targets, "did not fail over to next eligible adviser within 10 s")


class Point2WorkerPermissions(CoverageRig):
    def test_worker_asks_permission_dialog_with_same_id_and_digest_as_phone(self):
        p = self.pane("perm", "opencode", "blocked")
        text = self.screens["perm"]
        phone_item = self.a.question(p, text, worker=False)
        worker_item = self.a.question(p, text, worker=True)
        self.assertIsNotNone(phone_item)
        self.assertIsNotNone(worker_item, "worker must ask on non-restricted permission dialogs")
        self.assertEqual(phone_item["id"], worker_item["id"])
        self.assertEqual(phone_item["digest"], worker_item["digest"])

    def test_worker_skips_masked_cut_and_secret_permission_with_named_reason(self):
        p = self.pane("perm", "opencode", "blocked")
        secret_text = "△ Permission required\n# Sample\n$ curl -H 'Authorization: Bearer secret123'\n Allow once   Always allow   Reject\n"
        cut_text = "△ Permission required\n# Sample\n$ git commit -m 'very long message...\n Allow once   Always allow   Reject\n"
        why_secret = {}
        self.assertIsNone(self.a.question(p, secret_text, worker=True, why=why_secret))
        self.assertEqual("secret in the text", why_secret.get("reason"))
        why_cut = {}
        self.assertIsNone(self.a.question(p, cut_text, worker=True, why=why_cut))
        self.assertEqual("cut", why_cut.get("reason"))
        self.assertNotIn("secret123", str(why_secret))
        self.assertNotIn("very long message", str(why_cut))


class Point3NamedReasonsAndRejection(CoverageRig):
    def test_named_reasons_never_contain_question_words(self):
        p_done = self.pane("q", "claude", "done")
        secret_prose = "● Should I paste my password=hunter2 here?"
        why = {}
        self.assertIsNone(self.a.question(p_done, secret_prose, worker=True, why=why))
        self.assertEqual("secret in the text", why.get("reason"))
        self.assertNotIn("hunter2", why.get("reason", ""))

        too_long = "● " + ("word " * 250) + "?"
        why_long = {}
        self.assertIsNone(self.a.question(p_done, too_long, worker=True, why=why_long))
        self.assertEqual("too long", why_long.get("reason"))

        req_why = {}
        self.assertIsNone(self.a.request({"status": "closed", "id": "R-1", "digest": "a" * 64}, why=req_why))
        self.assertTrue(req_why.get("reason"))

    def test_auto_reason_limit_matches_the_coordinator_notice(self):
        item = self.a.question(self.pane("q", "writer", "blocked"), self.screens["q"], worker=True)
        row = dict(issued=True, word="same", lead="lead")
        for length in (200, 201, 400, 401):
            with self.subTest(length=length):
                put(self.a.SUGGESTIONS / (item["id"] + ".json"),
                    dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                         question=item["question"], answer=item["options"][0], reason="A" * length,
                         auto_word=row["word"], by=row["lead"]))
                self.assertEqual(item["options"][0] if length <= 400 else None, self.a.auto_advice(item, row)[0])
        self.assertIn("400 characters", self.a.HEADER)

    def test_reason_201_to_400_chars_accepted_and_over_400_rejected(self):
        p = self.pane("q", "writer", "blocked")
        item = self.a.question(p, self.screens["q"], worker=True)
        routes = [self.a.digest("lead")]
        # 250-char reason accepted
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer=item["options"][0], reason="A" * 250, by="lead"))
        why_ok = {}
        self.assertTrue(self.a.answered(item, routes, why=why_ok), f"250-char reason should be accepted: {why_ok}")
        # 401-char reason rejected with named reason
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer=item["options"][0], reason="A" * 401, by="lead"))
        why_bad = {}
        self.assertFalse(self.a.answered(item, routes, why=why_bad))
        self.assertEqual("file rejected (too long reason)", why_bad.get("reason"))

    def test_rejected_file_sends_one_short_correction_at_once(self):
        self.fresh()
        self.clear_queue()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        self.round(0)
        self.assertEqual(["lead"], self.log("targets").split())
        item = self.w.questions["q"]
        # Adviser writes a bad file (wrong option).
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer="Bogus option", reason="Pick bogus.", by="lead"))
        self.round(1)
        targets = self.log("targets").split()
        self.assertEqual(2, len(targets), "rejected file must send one short correction at once")
        notices = self.log("notices")
        self.assertIn("wrong option", notices.lower())
        # Next round with the exact same bad file must NOT spam another correction.
        self.round(2)
        self.assertEqual(2, len(self.log("targets").split()), "same rejected file must not resend correction")
        # info() reports the rejection reason for this item.
        info = self.a.info()
        key = self.a.digest(item["id"] + ":" + item["digest"])
        self.assertEqual("file rejected (wrong option)", info.get("reasons", {}).get(key))


class Point4DeliverPartialBatch(CoverageRig):
    def test_deliver_drops_only_stale_item_and_sends_remaining_batch(self):
        self.fresh()
        self.clear_queue()
        self.panes["q2"] = self.pane("q2", "writer", "blocked")
        self.screen("q2", "Deploy now?\n1. Yes\n2. No")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "q", "q2"]))
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        # Scan both questions into self.w.questions, then make q stale before deliver().
        panes = self.a.snapshot(self.w.herdr)
        cfg = self.a.settings(self.a.read(self.a.STATE / "config", {}))
        setup = self.a.read(self.a.STARTUP)
        self.w.priority = True
        self.w.scan(panes, cfg, setup, 1000)
        self.assertIn("q", self.w.questions)
        self.assertIn("q2", self.w.questions)
        pending = dict(self.w.pending(1000, panes, cfg, setup))
        # Now q's screen changes (stale!), while q2 is still live.
        self.screen("q", "Done working.\n❯")
        self.w.deliver(panes, cfg, setup, pending, 1000)
        notices = self.log("notices")
        self.assertIn("Deploy now?", notices, "stale item cancelled the other live item in the same batch")
        self.assertNotIn("Which next?", notices, "stale item should have been dropped")


class Point5ProseQuestions(CoverageRig):
    def test_quoted_survey_inside_an_update_is_not_an_ask(self):
        pane = self.pane("q", "claude", "done")
        item = """- HerdrDroid: Claude's "How is Claude doing this session?" survey will no longer count as a question waiting for you. I've read that fix and it's right. It still needs a full test run before it merges."""
        update = "● Two updates. - The build passed.\n" + item
        self.assertIsNone(self.a.question(pane, update, worker=True))
        self.assertIsNone(self.a._last_question_sentence(item))
        for quote in ('“Ready?”', "'Ready?'", '‘Ready?’', '`Ready?`'):
            self.assertIsNone(self.a._last_question_sentence(f"The {quote} label stays."))

    def test_closing_question_keeps_the_quoted_words(self):
        pane = self.pane("q", "claude", "done")
        ask = 'Should I hide the "How is Claude doing this session?" survey?'
        self.assertEqual(ask, self.a.question(pane, "● " + ask, worker=True)["question"])
        ask = 'Should I keep "Ready? Go!" in the title?'
        self.assertEqual(ask, self.a._last_question_sentence("Done. " + ask + " I can wait."))


    def test_prose_question_up_to_1000_chars_and_trailing_sentence(self):
        p = self.pane("q", "claude", "done")
        # Trailing sentence after '?'
        text = "● I finished the migration and ran the tests. Should I merge the branch into main now? I can push the tag right after."
        got = self.a.question(p, text, worker=True)
        self.assertIsNotNone(got, "prose question with trailing sentence was missed")
        self.assertEqual("Should I merge the branch into main now?", got["question"])

        # Long question > 300 chars and <= 1000 chars
        long_q = "● " + ("This is context about the build pipeline. " * 10) + "Should we enable the faster cache for all branches?"
        self.assertGreater(len(long_q), 300)
        self.assertLess(len(long_q), 1000)
        got_long = self.a.question(p, long_q, worker=True)
        self.assertIsNotNone(got_long, "prose question between 300 and 1000 chars was missed")

        # Guards against code blocks and lists still hold
        code_text = "● Here is a snippet:\n```python\nprint('why?')\n```\nDone."
        self.assertIsNone(self.a.question(p, code_text, worker=True))
        list_text = "● - Should we check item one?"
        self.assertIsNone(self.a.question(p, list_text, worker=True))


class Point6CoverageAndTiming(CoverageRig):
    def test_all_captured_dialogs_return_item_or_named_reason(self):
        by_agent = {}
        reasoned = []
        for exp in sorted(SCREENS_ROOT.rglob("*.expect")):
            txt = exp.with_suffix(".txt")
            if not txt.is_file():
                continue
            kv = {}
            for line in exp.read_text(errors="replace").splitlines():
                if ": " in line:
                    k, v = line.split(": ", 1)
                    kv[k.strip()] = v.strip()
            if "options" not in kv:
                continue
            rel = exp.relative_to(SCREENS_ROOT)
            agent = rel.parts[0]
            screen_txt = txt.read_text(errors="replace")
            p_blk = dict(agent=agent, tab_id="t", pane_id="p", label="p", agent_status="blocked",
                         revision=1, terminal_id="term1", state_change_seq=1)
            why = {}
            got = self.a.question(p_blk, screen_txt, worker=True, why=why)
            if got is None:
                p_done = dict(p_blk, agent_status="done")
                why_done = {}
                got = self.a.question(p_done, screen_txt, worker=True, why=why_done)
                if got is None:
                    reason = why.get("reason") or why_done.get("reason") or ""
                    self.assertTrue(reason, f"{rel}: returned None with no named reason")
                    reasoned.append((str(rel), reason))
            st = by_agent.setdefault(agent, [0, 0])
            st[0] += 1
            if got is not None:
                st[1] += 1
        print("\nCAPTURED DIALOG COVERAGE (worker=True):")
        for ag, (tot, hit) in sorted(by_agent.items()):
            print(f"  {ag:18s}: {hit:3d}/{tot:3d}")
        print(f"Reasoned drops ({len(reasoned)}):")
        for rel, reason in reasoned[:40]:
            print(f"  {rel}: {reason}")
        self.assertGreater(sum(hit for _, hit in by_agent.values()), 100)

    def test_seen_to_sent_under_one_second_when_adviser_free(self):
        from unittest.mock import patch
        self.fresh()
        self.clear_queue()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.panes = {"lead": self.panes["lead"], "q": self.panes["q"]}
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        snap_json = json.dumps(dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        screens = {"lead": self.screens["lead"], "q": self.screens["q"]}
        sent_targets = []

        def fake_call(prog, *args, **_kw):
            if args[:2] == ("api", "snapshot"):
                return snap_json
            if args[:2] == ("pane", "read"):
                return screens[args[2]]
            return json.dumps(dict(items=[]))

        def fake_submit(args, _hb):
            sent_targets.append(args[1])
            return True

        self.w.listed_at = 1000
        with patch.object(self.a, "call", side_effect=fake_call), patch.object(self.a, "submit", side_effect=fake_submit):
            began = time.monotonic()
            self.round(0)
            elapsed = time.monotonic() - began
        self.assertEqual(["lead"], sent_targets)
        item = self.w.questions["q"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        seen_t, sent_t, _ = self.w.times[key]
        self.assertLess(sent_t - seen_t, 1, "seen to sent exceeded 1 s in worker times")
        self.assertLess(elapsed, 1.0, f"seen to sent took {elapsed:.3f}s (>= 1.0s)")


class Point7DedupWorkerAndPhone(CoverageRig):
    def test_same_pane_and_question_deduplicated_across_worker_and_phone_files(self):
        p = self.pane("q", "claude", "done")
        text = "● Should we push the release branch now?"
        item = self.a.question(p, text, worker=True)
        self.assertIsNotNone(item)
        # Phone previously asked with a 32-hex id and v=1, options Yes/No, and adviser answered it.
        phone_id = "227ed051" + "0" * 24
        put(self.a.SUGGESTIONS / (phone_id + ".json"),
            dict(v=1, id=phone_id, digest="b" * 64, pane=item["pane"],
                 question=item["question"], answer="Yes", reason="CI is green.", by="lead"))
        self.assertTrue(self.a.answered(item, [self.a.digest("lead")]),
                        "valid phone suggestion for same pane+question must satisfy worker item")

    def test_prose_question_naming_q_id_belongs_to_that_request_one_notice(self):
        self.fresh()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.panes["q"] = self.pane("q", "claude", "done")
        self.screen("q", "● Filed approval request Q-8b05ef88 to prepare the draft. Do you approve preparing that draft?\n❯")
        put(self.root / "rows", dict(items=[
            dict(pane="q", tab="q", agent="claude", id="Q-8b05ef88", digest="c" * 64,
                 command="prepare-draft", status="open", cut=False, masked=False)
        ]))
        self.publish()
        why = {}
        self.assertIsNone(self.a.question(self.panes["q"], (self.root / "screen-q").read_text(), worker=True, why=why))
        self.assertEqual("covered by approval request", why.get("reason"))
        self.round(0)
        notices = self.log("notices")
        self.assertIn("Q-8b05ef88", notices, "the Q- request itself must still be sent")
        self.assertNotIn("Do you approve preparing that draft?", notices,
                         "prose question naming Q-8b05ef88 must not send a second notice")


class Point8LeadInMenuStandIn(CoverageRig):
    def test_lead_in_menu_with_busy_standin_asks_standin_via_queue(self):
        self.fresh()
        self.clear_queue()
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "agy", "codex"])))
        self.panes["agy"] = self.pane("agy", "agy", "working")
        self.panes["codex"] = self.pane("codex", "codex", "working")
        self.screen("agy", "Working...\n❯")
        self.screen("codex", "Working...\n❯")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "q", "agy", "codex"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        for t in range(0, 11):
            self.round(t)
        self.assertIn("agy", self.log("targets").split(), "busy stand-in was not asked when lead in menu")
        self.assertIn("--queue", self.log("sender_args"), "busy non-claude stand-in must use --queue")
        info = self.a.info()
        item = self.w.questions["q"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        self.assertEqual("agy", info.get("asked_by", {}).get(key))

    def test_lead_in_menu_when_standin_is_asker_skips_asker_to_next_adviser(self):
        self.fresh()
        self.clear_queue()
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "agy", "codex"])))
        self.panes["agy"] = self.pane("agy", "agy", "blocked")
        self.panes["codex"] = self.pane("codex", "codex", "working")
        self.screen("agy", "Which strategy?\n1. Fast\n2. Safe\n↑/↓ to select")
        self.screen("codex", "Working...\n❯")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "agy", "codex"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        for t in range(0, 11):
            self.round(t)
        targets = self.log("targets").split()
        self.assertNotIn("agy", targets, "asker itself must never be asked")
        self.assertIn("codex", targets, "next adviser after asker stand-in was not asked")

    def test_lead_in_menu_when_all_others_held_records_named_reason(self):
        self.fresh()
        self.clear_queue()
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "agy"])))
        self.panes["agy"] = self.pane("agy", "agy", "idle")
        self.panes["agy"]["quota_hold"] = True
        self.screen("agy", "Ready.\n❯")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "q", "agy"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        for t in range(0, 11):
            self.round(t)
        self.assertEqual("", self.log("targets").strip())
        info = self.a.info()
        item = self.w.questions["q"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        self.assertEqual("waiting for coordinator", info.get("reasons", {}).get(key))

    def test_lead_returns_and_unanswered_item_asks_lead_immediately(self):
        self.fresh()
        self.clear_queue()
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "agy"])))
        self.panes["agy"] = self.pane("agy", "agy", "working")
        self.screen("agy", "Working...\n❯")
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}))
        self.a.execute("config", dict(mode="always", agents=["lead", "q", "agy"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        for t in range(0, 11):
            self.round(t)
        self.assertEqual(["agy"], self.log("targets").split())
        # Lead finishes its menu and returns; item still has no file -> ask lead at once!
        self.panes["lead"]["agent_status"] = "idle"
        self.screen("lead", "Ready.\n❯")
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        self.round(12)
        self.assertEqual(["agy", "lead"], self.log("targets").split(), "returning lead was not asked at once")


class EventSocketM2M3(CoverageRig):
    def test_m2_failed_subscribe_retries_with_growing_backoff_up_to_60s(self):
        import os
        import socket
        import threading
        self.fresh()
        self.clear_queue()
        path = self.root / "late-herdr.sock"
        os.environ["HERDR_SOCKET_PATH"] = str(path)
        self.addCleanup(lambda: os.environ.pop("HERDR_SOCKET_PATH", None))
        # First failure at t=0 sets backoff 2s (retry at 1002); t=1 skips; t=2 fails (backoff 4s, retry at 1006).
        self.round(0)
        self.assertIsNone(self.w.events)
        self.assertEqual(1002, self.w.event_retry_at)
        self.assertEqual(4, self.w.event_backoff)
        self.round(1)
        self.assertEqual(1002, self.w.event_retry_at)
        self.round(2)
        self.assertEqual(1006, self.w.event_retry_at)
        self.assertEqual(8, self.w.event_backoff)
        # Now start the server before t=6; same panes, no pane change, worker reconnects on retry!
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(server.close)
        server.bind(str(path))
        server.listen(1)

        def serve():
            conn, _ = server.accept()
            conn.recv(6000)
            conn.sendall(b'{"result":{}}\n')
            time.sleep(0.3)
            conn.close()

        thread = threading.Thread(target=serve, daemon=True)
        thread.start()
        self.round(6)
        self.assertIsNotNone(self.w.events, "worker did not retry subscribe after backoff with unchanged panes")
        self.assertEqual(2, self.w.event_backoff, "backoff did not reset after successful subscribe")
        self.w.events.close()
        thread.join(2)

    def test_m3_event_socket_drains_in_one_go_and_wakes_at_most_once_per_second(self):
        import socket
        left, right = socket.socketpair()
        self.addCleanup(left.close)
        self.addCleanup(right.close)
        self.w.events = left
        self.w.event_panes = set(self.panes)
        self.w.rechecks = {"q": [time.time() + 5]}
        self.w.wait_for = None
        # Flood > 65536 bytes of events in one burst.
        burst = b'{"event":{"type":"pane.agent_status_changed"}}\n' * 2000
        right.setblocking(False)
        try:
            right.sendall(burst)
        except BlockingIOError:
            pass
        # First wait drains the entire buffer in one go.
        self.w.wait()
        import select as _select
        ready, _, _ = _select.select([left], [], [], 0)
        self.assertEqual([], ready, "socket was not drained in one go")
        # Send another event immediately: second wait must rate-limit to ~1 s.
        right.sendall(b'{"event":{"type":"pane.agent_status_changed"}}\n')
        began = time.monotonic()
        self.w.wait()
        elapsed = time.monotonic() - began
        self.assertGreaterEqual(elapsed, 0.85, f"noisy socket woke too fast ({elapsed:.3f}s < 1s)")


class Point9MultiQuestionSets(CoverageRig):
    def _write_claude_session(self, sid, call_id, questions, answered=False):
        path = self.root / ".claude" / "projects" / "proj" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        records = [
            {"message": {"role": "assistant", "content": [
                {"type": "tool_use", "id": call_id, "name": "AskUserQuestion", "input": {"questions": questions}}
            ]}}
        ]
        if answered:
            records.append({"message": {"role": "user", "content": [
                {"type": "tool_result", "tool_use_id": call_id, "content": "done"}
            ]}})
        path.write_text("\n".join(json.dumps(r) for r in records) + "\n")
        return path

    def _four_questions(self):
        return [
            {"header": "Q1", "question": "Keep existing config?", "multiSelect": False,
             "options": [{"label": "Yes"}, {"label": "No"}]},
            {"header": "Q2", "question": "Run migration now?", "multiSelect": False,
             "options": [{"label": "Yes"}, {"label": "No"}]},
            {"header": "Q3", "question": "Which targets?", "multiSelect": True,
             "options": [{"label": "Linux"}, {"label": "macOS"}, {"label": "Android"}]},
            {"header": "Q4", "question": "What tag name should we use?", "multiSelect": False,
             "options": []},
        ]

    def test_four_questions_one_notice_four_files_q3_cached_before_open(self):
        self.fresh()
        self.clear_queue()
        self.panes["q"] = dict(self.pane("q", "claude", "blocked"), session_id="sess-multi-1")
        self.screen("q", "Keep existing config?\n1. Yes\n2. No\n↑/↓ to select")
        self._write_claude_session("sess-multi-1", "toolu_01", self._four_questions())
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        self.round(0)
        # Exactly ONE notice sent to lead containing all 4 questions.
        self.assertEqual(["lead"], self.log("targets").split())
        items = self.w.question_sets["q"]
        self.assertEqual(4, len(items))
        self.assertEqual(4, len({it["digest"] for it in items}), "same-option questions must have distinct digests")
        notices = self.log("notices")
        for it in items:
            self.assertIn(it["id"], notices)
        # Adviser writes 4 files; Q3 (index 2, never opened on screen!) is valid and cached.
        routes = [self.a.digest("lead")]
        answers = ["Yes", "No", ["Linux", "Android"], "v2.3.23"]
        for it, ans in zip(items, answers):
            put(self.a.SUGGESTIONS / (it["id"] + ".json"),
                dict(v=2, id=it["id"], digest=it["digest"], pane=it["pane"],
                     question=it["question"], answer=ans, reason="Clear choice.", by="lead"))
        self.assertTrue(self.a.answered(items[2], routes), "Q3 advice not valid before Q3 is opened")
        self.assertTrue(self.a.answered(items[3], routes), "free-text Q4 advice not valid")

    def test_answer_to_q1_while_q2_to_q4_pending_and_clears_on_result(self):
        self.fresh()
        self.clear_queue()
        self.panes["q"] = dict(self.pane("q", "claude", "blocked"), session_id="sess-multi-2")
        self.screen("q", "Keep existing config?\n1. Yes\n2. No\n↑/↓ to select")
        self._write_claude_session("sess-multi-2", "toolu_02", self._four_questions())
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        self.round(0)
        items = self.w.question_sets["q"]
        routes = [self.a.digest("lead")]
        # Answer only Q1 while Q2-Q4 stay pending.
        put(self.a.SUGGESTIONS / (items[0]["id"] + ".json"),
            dict(v=2, id=items[0]["id"], digest=items[0]["digest"], pane=items[0]["pane"],
                 question=items[0]["question"], answer="Yes", reason="Safe default.", by="lead"))
        self.assertTrue(self.a.answered(items[0], routes))
        self.assertFalse(self.a.answered(items[1], routes))
        self.assertFalse(self.a.answered(items[2], routes))
        self.assertFalse(self.a.answered(items[3], routes))
        # Once tool_result lands in the transcript, session_questions returns None (record verified before answer).
        self._write_claude_session("sess-multi-2", "toolu_02", self._four_questions(), answered=True)
        self.assertIsNone(self.a.session_questions(self.panes["q"]))

    def test_same_question_in_two_different_sets_gets_distinct_digests(self):
        p = dict(self.pane("q", "claude", "blocked"), session_id="sess-sets")
        qs = [{"header": "Q1", "question": "Proceed?", "multiSelect": False,
               "options": [{"label": "Yes"}, {"label": "No"}]}]
        self._write_claude_session("sess-sets", "toolu_setA", qs)
        first = self.a.session_questions(p)
        self._write_claude_session("sess-sets", "toolu_setB", qs)
        second = self.a.session_questions(p)
        self.assertNotEqual(first[0]["digest"], second[0]["digest"])
        self.assertNotEqual(first[0]["id"], second[0]["id"])

    def test_screen_only_agent_caches_each_question_as_seen_and_drops_on_close(self):
        self.fresh()
        self.clear_queue()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.screen("q", "First question?\n1. Alpha\n2. Beta")
        self.publish()
        self.round(0)
        self.assertEqual(1, len(self.w.question_sets["q"]))
        # User advances to question 2 on screen; worker caches Q2 alongside Q1 without pressing keys.
        self.panes["q"]["state_change_seq"] = 2
        self.screen("q", "Second question?\n1. Alpha\n2. Beta")
        self.publish()
        self.round(1)
        self.assertEqual(2, len(self.w.question_sets["q"]))
        # Pane finishes dialog -> cache dropped.
        self.panes["q"]["agent_status"] = "done"
        self.panes["q"]["state_change_seq"] = 3
        self.screen("q", "Done.\n❯")
        self.publish()
        self.round(2)
        self.assertNotIn("q", self.w.question_sets)

    def test_submit_page_gets_no_advice(self):
        p = self.pane("q", "claude", "blocked")
        screen_txt = "Review your answers\n1. Submit answers\n2. Cancel\nEnter to select"
        why = {}
        self.assertIsNone(self.a.question(p, screen_txt, worker=True, why=why))
        self.assertTrue(why.get("reason"))

    def test_lead_own_multi_question_set_goes_to_next_adviser_as_a_whole(self):
        self.fresh()
        self.clear_queue()
        self.panes["lead"] = dict(self.pane("lead", "claude", "blocked"), session_id="sess-lead-multi")
        self.screen("lead", "Keep existing config?\n1. Yes\n2. No\n↑/↓ to select")
        self._write_claude_session("sess-lead-multi", "toolu_lead", self._four_questions()[:3])
        self.panes["appr"]["agent_status"] = "idle"
        self.a.execute("config", dict(mode="always", agents=["lead", "appr"]))
        self.publish()
        self.round(0)
        self.assertEqual(["appr"], self.log("targets").split())
        notices = self.log("notices")
        for it in self.w.question_sets["lead"]:
            self.assertIn(it["id"], notices)

    def test_private_pane_is_skipped_before_transcript_is_opened(self):
        from unittest.mock import patch
        self.fresh()
        self.clear_queue()
        self.panes["q"] = dict(self.pane("q", "claude", "blocked"), session_id="sess-private-1")
        self.screen("q", "Keep existing config?\n1. Yes\n2. No\n↑/↓ to select")
        self._write_claude_session("sess-private-1", "toolu_priv", self._four_questions())
        put(self.a.STARTUP, dict(agents={n: {} for n in list(self.panes)}, never_open=["q"]))
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        with patch.object(self.a, "_read_jsonl_tail", side_effect=AssertionError("transcript opened for private pane")):
            self.round(0)
        self.assertNotIn("q", self.w.question_sets)
        self.assertEqual("", self.log("targets").strip())


class ReviewFixH1H2M1M4L1(CoverageRig):
    def _real_pane(self, name, agent, status, sid):
        p = self.pane(name, agent, status)
        p["agent_session"] = dict(agent=agent, kind="session_id", source="transcript", value=sid)
        return p

    def test_h1_real_herdr_agent_session_value_reads_claude_question_set(self):
        self.fresh()
        self.clear_queue()
        sid = "sess-real-h1"
        p = self._real_pane("q", "claude", "blocked", sid)
        self.panes["q"] = p
        self.screen("q", "First color?\n1. Red\n2. Blue\n↑/↓ to select")
        path = self.root / ".claude" / "projects" / "proj" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        rec = {"type": "assistant", "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "toolu_h1", "name": "AskUserQuestion", "input": {"questions": [
                {"question": "First color?", "options": [{"label": "Red"}, {"label": "Blue"}]},
                {"question": "Second color?", "options": [{"label": "Red"}, {"label": "Blue"}]},
            ]}}
        ]}}
        path.write_text(json.dumps(rec) + "\n")
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        self.round(0)
        self.assertEqual(2, len(self.w.question_sets.get("q", [])), "H1: agent_session.value not read")
        self.assertIn(sid, self.a.auto_identity(p), "H1: auto_identity must use agent_session.value")

    def test_h2_codex_and_omp_real_record_layouts_and_no_fake_roots(self):
        self.assertNotIn("opencode", self.a.SESSION_ROOTS)
        self.assertNotIn("agy", self.a.SESSION_ROOTS)
        # Codex real layout: type=response_item, payload={type: function_call, name, arguments, call_id}
        codex_sid = "codex-real-1"
        codex_p = self._real_pane("c", "codex", "blocked", codex_sid)
        cpath = self.root / ".codex" / "sessions" / f"{codex_sid}.jsonl"
        cpath.parent.mkdir(parents=True, exist_ok=True)
        c_rec = {"type": "response_item", "payload": {
            "type": "function_call", "name": "request_user_input", "call_id": "call_c1",
            "arguments": json.dumps({"questions": [
                {"question": "Pick target?", "options": [{"label": "A"}, {"label": "B"}]},
                {"question": "Run tests?", "options": [{"label": "Yes"}, {"label": "No"}]},
            ]})
        }}
        cpath.write_text(json.dumps(c_rec) + "\n")
        c_items = self.a.session_questions(codex_p, "Pick target?\n1. A\n2. B")
        self.assertEqual(2, len(c_items or []), "H2: codex response_item.payload not parsed")

        # omp real layout: message.content toolCall + role toolResult with toolCallId
        omp_sid = "omp-real-1"
        omp_p = self._real_pane("o", "omp", "blocked", omp_sid)
        opath = self.root / ".omp" / "agent" / "sessions" / f"{omp_sid}.jsonl"
        opath.parent.mkdir(parents=True, exist_ok=True)
        o_use = {"message": {"role": "assistant", "content": [
            {"type": "toolCall", "id": "omp_c1", "name": "ask", "arguments": {"questions": [
                {"question": "Which mode?", "options": ["Fast", "Safe"]},
                {"question": "Keep logs?", "options": ["Yes", "No"]},
            ]}}
        ]}}
        opath.write_text(json.dumps(o_use) + "\n")
        o_items = self.a.session_questions(omp_p, "Which mode?\n○ Fast\n○ Safe")
        self.assertEqual(2, len(o_items or []), "H2: omp toolCall not parsed")
        # Once role=toolResult with toolCallId lands, it is answered and returns None.
        o_res = {"message": {"role": "toolResult", "toolCallId": "omp_c1", "content": "ok"}}
        opath.write_text(json.dumps(o_use) + "\n" + json.dumps(o_res) + "\n")
        self.assertIsNone(self.a.session_questions(omp_p, "Which mode?\n○ Fast\n○ Safe"))

    def test_m1_abandoned_question_and_permission_on_screen_wins(self):
        sid = "sess-abandoned"
        p = self._real_pane("q", "claude", "blocked", sid)
        path = self.root / ".claude" / "projects" / "proj" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        old_q = {"type": "assistant", "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "t1", "name": "AskUserQuestion", "input": {"questions": [
                {"question": "Old question?", "options": [{"label": "Red"}, {"label": "Blue"}]}
            ]}}
        ]}}
        later_user = {"type": "user", "message": {"role": "user", "content": "never mind"}}
        later_bash = {"type": "assistant", "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "t2", "name": "Bash", "input": {"command": "ls"}}
        ]}}
        path.write_text("\n".join(json.dumps(r) for r in (old_q, later_user, later_bash)) + "\n")
        perm_screen = "Bash command\nls\nDo you want to proceed?\n1. Yes\n2. No\nEsc to cancel"
        self.assertIsNone(self.a.session_questions(p, perm_screen),
                          "M1: abandoned question followed by later turns must not be returned")
        # Even without later turns, a permission dialog on screen always wins.
        path.write_text(json.dumps(old_q) + "\n")
        self.assertIsNone(self.a.session_questions(p, perm_screen),
                          "M1: permission dialog on screen must win over session set")

    def test_m2_q_id_in_earlier_paragraph_does_not_drop_final_question(self):
        p = self.pane("q", "claude", "idle")
        text = "● Q-0e23aece locks the folder. Nothing is deleted.\n\n  Should I change the downloader script?\n\n"
        why = {}
        got = self.a.question(p, text, worker=True, why=why)
        self.assertIsNotNone(got, f"M2: earlier Q- id dropped unrelated final question: {why}")
        self.assertEqual("Should I change the downloader script?", got["question"])

    def test_m3_on_screen_question_kept_in_questions_for_auto_answer(self):
        self.fresh()
        self.clear_queue()
        sid = "sess-auto-m3"
        p = self._real_pane("q", "claude", "blocked", sid)
        self.panes["q"] = p
        self.screen("q", "Which color?\n1. Red\n2. Blue\nEnter to select")
        path = self.root / ".claude" / "projects" / "proj" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        rec = {"type": "assistant", "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "t_m3", "name": "AskUserQuestion", "input": {"questions": [
                {"question": "First offscreen?", "options": [{"label": "Yes"}, {"label": "No"}]},
                {"question": "Which color?", "options": [{"label": "Red"}, {"label": "Blue"}]},
            ]}}
        ]}}
        path.write_text(json.dumps(rec) + "\n")
        self.a.execute("config", dict(mode="always", agents=["lead", "q"], auto_answer_questions=True))
        self.publish()
        self.round(0)
        self.assertEqual(2, len(self.w.question_sets["q"]))
        # worker.questions["q"] must match the on-screen question ("Which color?"), not the off-screen first item!
        self.assertEqual("Which color?", self.w.questions["q"]["question"])
        self.assertEqual(self.a.question(p, (self.root / "screen-q").read_text(), worker=True), self.w.questions["q"])

    def test_m4_shared_source_key_published_for_all_set_questions(self):
        self.fresh()
        self.clear_queue()
        sid = "sess-m4"
        p = self._real_pane("q", "claude", "blocked", sid)
        self.panes["q"] = p
        self.screen("q", "First color?\n1. Red\n2. Blue\n↑/↓ to select")
        path = self.root / ".claude" / "projects" / "proj" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        rec = {"type": "assistant", "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "t_m4", "name": "AskUserQuestion", "input": {"questions": [
                {"question": "First color?", "options": [{"label": "Red"}, {"label": "Blue"}]},
                {"question": "Which targets?", "options": [{"label": "Linux"}, {"label": "macOS"}]},
            ]}}
        ]}}
        path.write_text(json.dumps(rec) + "\n")
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        self.round(0)
        info = self.a.info()
        # Shared fixture: phone computes sha256("q:Which targets?")
        source_hash = self.a.digest("q:Which targets?")
        self.assertIn(source_hash, info["keys"], "M4: phone sourceKey hash missing from info.keys for Q2")
        item_key = info["keys"][source_hash]
        self.assertIn(item_key, info["times"], "M4: times missing for Q2 item key")
        self.assertEqual("lead", info["asked_by"].get(item_key))

    def test_l1_asked_by_and_lead_asked_pruned_after_7_days(self):
        self.fresh()
        self.clear_queue()
        old_key = self.a.digest("old:item")
        self.w.sent[old_key] = [1, 100]
        self.w.routes[old_key] = [self.a.digest("lead")]
        self.w.asked_by[old_key] = "lead"
        self.w.lead_asked.add(old_key)
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.publish()
        # Run a step > 7 days later (100 + 8 * 86400)
        self.w.step(100 + 8 * 86400)
        self.assertNotIn(old_key, self.w.asked_by, "L1: asked_by not pruned after 7 days")
        self.assertNotIn(old_key, self.w.lead_asked, "L1: lead_asked not pruned after 7 days")

    def test_h1b_omp_kind_path_finds_questions_and_rejects_escape_paths(self):
        import os
        from unittest.mock import patch
        # Real omp session path form: <home>/.omp/agent/sessions/<folder>/<time>_<uuid>.jsonl
        omp_dir = self.root / ".omp" / "agent" / "sessions" / "work"
        omp_dir.mkdir(parents=True, exist_ok=True)
        omp_file = omp_dir / "20261231_omp-uuid-1.jsonl"
        o_use = {"message": {"role": "assistant", "content": [
            {"type": "toolCall", "id": "omp_p1", "name": "ask", "arguments": {"questions": [
                {"question": "Which mode?", "options": ["Fast", "Safe"]},
                {"question": "Keep logs?", "options": ["Yes", "No"]},
            ]}}
        ]}}
        omp_file.write_text(json.dumps(o_use) + "\n")
        omp_p = self.pane("o", "omp", "blocked")
        omp_p["agent_session"] = dict(agent="omp", kind="path", source="omp", value=str(omp_file))
        with patch("os.walk", side_effect=AssertionError("kind=path must not walk folders")):
            items = self.a.session_questions(omp_p, "Which mode?\n○ Fast\n○ Safe")
        self.assertEqual(2, len(items or []), "H1b: omp kind=path did not find both questions")
        self.assertEqual("20261231_omp-uuid-1", self.a.session_value(omp_p))
        self.assertIn("20261231_omp-uuid-1", self.a.auto_identity(omp_p))

        # 1) Path outside root -> None
        outside = self.root / "outside.jsonl"
        outside.write_text(json.dumps(o_use) + "\n")
        bad_out = dict(omp_p, agent_session=dict(agent="omp", kind="path", source="omp", value=str(outside)))
        self.assertIsNone(self.a.session_questions(bad_out, "Which mode?\n○ Fast\n○ Safe"))
        self.assertEqual("", self.a.session_value(bad_out))

        # 2) Symlink inside root pointing outside root -> None
        sym = omp_dir / "escape.jsonl"
        os.symlink(outside, sym)
        bad_sym = dict(omp_p, agent_session=dict(agent="omp", kind="path", source="omp", value=str(sym)))
        self.assertIsNone(self.a.session_questions(bad_sym, "Which mode?\n○ Fast\n○ Safe"))
        self.assertEqual("", self.a.session_value(bad_sym))

        # 3) Missing file -> None
        bad_miss = dict(omp_p, agent_session=dict(agent="omp", kind="path", source="omp", value=str(omp_dir / "missing.jsonl")))
        self.assertIsNone(self.a.session_questions(bad_miss, "Which mode?\n○ Fast\n○ Safe"))
        self.assertEqual("", self.a.session_value(bad_miss))

        # 4) Claude path passed on omp pane -> None
        claude_file = self.root / ".claude" / "projects" / "proj" / "c1.jsonl"
        claude_file.parent.mkdir(parents=True, exist_ok=True)
        claude_file.write_text(json.dumps(o_use) + "\n")
        bad_claude = dict(omp_p, agent_session=dict(agent="omp", kind="path", source="omp", value=str(claude_file)))
        self.assertIsNone(self.a.session_questions(bad_claude, "Which mode?\n○ Fast\n○ Safe"))
        self.assertEqual("", self.a.session_value(bad_claude))

    def test_l_session_file_lookup_is_cached_and_dropped_when_removed(self):
        from unittest.mock import patch
        sid = "sess-cache-1"
        p = self._real_pane("q", "claude", "blocked", sid)
        path = self.root / ".claude" / "projects" / "nested" / f"{sid}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("{}\n")
        found1 = self.a._find_session_file(p)
        self.assertEqual(path, found1)
        # Second lookup uses cache without walking the directory.
        with patch("os.walk", side_effect=AssertionError("second lookup must use cached path")):
            found2 = self.a._find_session_file(p)
        self.assertEqual(path, found2)
        # Removing the file drops the cache entry and returns None.
        path.unlink()
        self.assertIsNone(self.a._find_session_file(p))


if __name__ == "__main__":
    unittest.main()
