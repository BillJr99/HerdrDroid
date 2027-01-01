"""Tests of the question queue, on a made-up home folder: nothing here reads or writes the real one."""
import importlib.util
import json
import os
import stat
import sys
import tempfile
import time
import unittest
from unittest import mock

TOOL = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "user-question")
sys.dont_write_bytecode = True

with open(TOOL, encoding="utf-8") as f:
    SOURCE = f.read()


def load(source=SOURCE):
    module = importlib.util.module_from_spec(importlib.util.spec_from_loader("user_question", loader=None))
    exec(compile(source, TOOL, "exec"), module.__dict__)
    module.SYSTEM = []
    return module


q = load()

APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]
AGENTS = (
    ({}, LOGIN),
    ({"HERDR_PANE_ID": "w9:p1"}, LOGIN),
    ({"TMUX": "x", "SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}, LOGIN),
    ({"STY": "x", "SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}, LOGIN),
    (APP, ["sh", "herdr", "sshd"]),
    (APP, ["sh", "tmux: server", "sshd"]),
    (APP, ["sh", "SCREEN", "sshd"]),
)


def one(text="Continue?", label="Yes", description="Go on.", **more):
    row = {"header": "A choice", "text": text,
           "options": [{"label": label, "description": description}], "multi": False, "free_text": True}
    row.update(more)
    return row


class Queue(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = self.tmp.name
        patch = mock.patch.object(q, "home", lambda: self.home)
        patch.start()
        self.addCleanup(patch.stop)
        self.now = 1_700_000_000

    # ---- helpers ----

    def run_tool(self, *args, files=None, env=None, names=LOGIN):
        files = files or {}

        def read_file(path):
            self.assertIn(path, files)
            return files[path]
        return q.run(list(args), read_file, env or {"HERDR_PANE_ID": "w9:p1"}, lambda: names, lambda: self.now)

    def stopped(self, code, *args, **kw):
        with self.assertRaises(q.Stop) as e:
            self.run_tool(*args, **kw)
        self.assertEqual(code, e.exception.code, str(e.exception))
        return str(e.exception)

    def write(self, name, value):
        path = os.path.join(self.home, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            json.dump(value, f)
        return path

    def ask_file(self, *questions, **top):
        payload = {"v": 1, "agent": "helper", "questions": list(questions) or [one()]}
        payload.update(top)
        return self.write("question.json", payload)

    def ask(self, *questions, env=None, **top):
        path = self.ask_file(*questions, **top)
        out = self.run_tool("ask", "--file", path, env=env)[1]
        return json.loads(out)

    def answer_file(self, *answers):
        rows = [dict(a, question=a.get("question", 0)) for a in answers]
        return self.write("answer.json", {"answers": rows})

    def items(self, full=False):
        args = ["list", "--json"] + (["--private"] if full else [])
        return {i["id"]: i for i in json.loads(self.run_tool(*args, env=APP)[1])["items"]}

    def records(self):
        found = {}
        root = q.folder()
        for name in os.listdir(root):
            if name.endswith(".json"):
                with open(os.path.join(root, name), encoding="utf-8") as f:
                    found[name[:-5]] = json.load(f)
        return found

    def pick(self, ident):
        return self.run_tool("show", ident, "--json")[1] and json.loads(self.run_tool("show", ident, "--json")[1])["item"]

    # ---- asking ----

    def testInfoAnswers(self):
        code, out, _ = self.run_tool("info")
        self.assertEqual(0, code)
        self.assertEqual({"v": 1, "ok": True, "plugin_id": "herdrdroid.questions"}, json.loads(out))

    def testAskWritesOneClosedFilePerQuestion(self):
        said = self.ask(one())
        root = q.folder()
        self.assertEqual(0o700, stat.S_IMODE(os.stat(root).st_mode))
        path = os.path.join(root, said["id"] + ".json")
        self.assertEqual(0o600, stat.S_IMODE(os.stat(path).st_mode))
        with open(path, encoding="utf-8") as f:
            record = json.load(f)
        self.assertEqual(sorted(q.RECORD_KEYS), sorted(record))
        self.assertEqual("QN-", record["id"][:3])
        self.assertEqual(said["digest"], record["digest"])
        self.assertEqual("open", record["state"])
        self.assertFalse(record["delivered"])
        self.assertFalse(record["acked"])
        self.assertEqual([], record["answers"])

    def testTheSameQuestionFromTheSamePaneKeepsItsId(self):
        first = self.ask(one())
        second = self.ask(one())
        self.assertEqual(first["id"], second["id"])
        self.assertEqual(1, len(self.records()))

    def testAnotherPaneOrAnotherQuestionGetsAnotherId(self):
        first = self.ask(one(), env={"HERDR_PANE_ID": "w9:p1"})
        other = self.ask(one(), env={"HERDR_PANE_ID": "w9:p2"})
        changed = self.ask(one(text="Different?"))
        self.assertNotEqual(first["id"], other["id"])
        self.assertNotEqual(first["id"], changed["id"])

    def testAtMostEightOpenQuestionsPerPane(self):
        for _ in range(8):
            self.ask(one(text="Question %d" % self.now))
            self.now += 1
        self.stopped(q.TROUBLE, "ask", "--file", self.ask_file(one(text="One more")))

    def testAQuesionFileNamesOneToFourQuestions(self):
        empty = self.write("empty.json", {"v": 1, "agent": "helper", "questions": []})
        self.stopped(q.USAGE, "ask", "--file", empty)
        self.stopped(q.USAGE, "ask", "--file", self.ask_file(*[one()] * 5))

    def testABadQuestionIsRefused(self):
        for bad in (
            {"v": 2, "questions": [one()]},
            {"v": 1, "questions": [one()], "extra": 1},
            {"v": 1, "questions": [one(options=[])]},
            {"v": 1, "questions": [one(default="Missing")]},
            {"v": 1, "questions": [one(options=[{"label": "A", "description": "a"}, {"label": "A", "description": "b"}])]},
            {"v": 1, "questions": [one(multi="yes")]},
            {"v": 1, "questions": [{"header": "", "text": "x", "options": [{"label": "A", "description": "a"}]}]},
        ):
            self.stopped(q.USAGE, "ask", "--file", self.write("bad.json", bad))

    # ---- listing ----

    def testListIsEmptyAndThenShowsTheOpenOnes(self):
        self.assertEqual("Nothing is waiting.", self.run_tool("list")[1])
        said = self.ask(one())
        text = self.run_tool("list")[1]
        self.assertIn(said["id"], text)
        self.assertIn("A choice", text)
        self.assertIn("Yes", text)

    def testShowLeavesTheDigestOfTheWholeQuestion(self):
        said = self.ask(one())
        row = self.pick(said["id"])
        self.assertEqual(said["digest"], row["digest"])
        self.assertEqual("open", row["status"])

    # ---- withdrawing and acknowledging ----

    def testOnlyTheAskerCanWithdrawAnOpenQuestion(self):
        said = self.ask(one(), env={"HERDR_PANE_ID": "w9:p1"})
        self.stopped(q.LOGIN, "withdraw", said["id"], env={"HERDR_PANE_ID": "w9:p2"})
        self.run_tool("withdraw", said["id"])
        self.assertEqual("withdrawn", self.records()[said["id"]]["state"])
        self.stopped(q.CLOSED, "withdraw", said["id"])

    def testAckNeedsAnAnswerAndTheAskingPane(self):
        said = self.ask(one())
        self.stopped(q.CLOSED, "ack", said["id"])
        self.answer(said["id"])
        self.stopped(q.LOGIN, "ack", said["id"], env={"HERDR_PANE_ID": "w9:p2"})
        self.run_tool("ack", said["id"])
        self.assertTrue(self.records()[said["id"]]["acked"])

    # ---- answering ----

    def answer(self, ident, digest=None, answers=({"label": "Yes"},)):
        path = self.answer_file(*answers)
        return self.run_tool("answer", ident, "--digest", digest or self.pick(ident)["digest"],
                             "--file", path, "--via", "app", env=APP)

    def testAnAgentCanNeverAnswer(self):
        said = self.ask(one())
        path = self.answer_file({"label": "Yes"})
        for env, names in AGENTS:
            with self.subTest(env=env, names=names):
                self.stopped(q.LOGIN, "answer", said["id"], "--digest", self.pick(said["id"])["digest"],
                             "--file", path, "--via", "app", env=env, names=names)

    def testAnswerNeedsTheRightForm(self):
        said = self.ask(one())
        ident, digest = said["id"], self.pick(said["id"])["digest"]
        path = self.answer_file()
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file", path)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file", path, "--via", "shell", env=APP)

    def testAWrongDigestIsGone(self):
        said = self.ask(one())
        path = self.answer_file({"label": "Yes"})
        self.stopped(q.GONE, "answer", said["id"], "--digest", "0" * 64, "--file", path, "--via", "app", env=APP)

    def testAnUnknownOptionOrTextWhereNoneIsAllowedIsRefused(self):
        said = self.ask(one(label="Yes", free_text=False))
        ident, digest = said["id"], self.pick(said["id"])["digest"]
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"label": "No"}), "--via", "app", env=APP)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"text": "maybe"}), "--via", "app", env=APP)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"label": "Yes", "text": "maybe"}), "--via", "app", env=APP)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({}), "--via", "app", env=APP)

    def testFreeTextIsRecordedWhenItIsAllowed(self):
        said = self.ask(one(label="Yes"))
        code, out, _ = self.answer(said["id"], answers=({"text": "ship it"},))
        self.assertEqual(0, code)
        record = self.records()[said["id"]]
        self.assertEqual("answered", record["state"])
        self.assertEqual("app", record["decided_by"])
        self.assertEqual([{"question": 0, "label": None, "text": "ship it"}], record["answers"])

    def testMultiTakesAnyNumberAndOneAnswerTakesOne(self):
        many = self.ask(one(multi=True, options=[{"label": "A", "description": "a"}, {"label": "B", "description": "b"}]))
        self.answer(many["id"], answers=({"label": "A"}, {"label": "B"}))
        self.assertEqual(2, len(self.records()[many["id"]]["answers"]))
        single = self.ask(one(label="A", options=[{"label": "A", "description": "a"}]))
        ident, digest = single["id"], self.pick(single["id"])["digest"]
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"label": "A"}, {"label": "A"}), "--via", "app", env=APP)

    def testAClosedQuestionIsNotAnsweredAgain(self):
        said = self.ask(one())
        self.answer(said["id"])
        self.stopped(q.CLOSED, "answer", said["id"], "--digest", self.pick(said["id"])["digest"],
                     "--file", self.answer_file({"label": "No"}), "--via", "app", env=APP)

    # ---- time and defaults ----

    def testAnExpiredQuestionEndsAndADefaultFiresOnlyWithoutHolds(self):
        plain = self.ask(one(label="Later"))
        held = self.ask(one(label="Later"), env={"HERDR_PANE_ID": "w9:p2"}, holds_work=True)
        later = self.ask(one(label="Later", default="Later"), env={"HERDR_PANE_ID": "w9:p3"})
        self.now += 24 * 60 * 60 + 1
        self.assertEqual("expired", self.pick(plain["id"])["status"])
        self.assertEqual("expired", self.pick(held["id"])["status"])
        self.assertEqual("answered", self.pick(later["id"])["status"])
        chosen = self.records()[later["id"]]
        self.assertEqual("default", chosen["decided_by"])
        self.assertEqual([{"question": 0, "label": "Later", "text": None}], chosen["answers"])

    def testExpiredAndReadAnswersGoAfterAWeek(self):
        old = self.ask(one(label="Later"), env={"HERDR_PANE_ID": "w9:p2"}, minutes=1)
        self.now += 2 * 60
        self.pick(old["id"])
        read = self.ask(one(), env={"HERDR_PANE_ID": "w9:p3"})
        self.answer(read["id"])
        self.run_tool("ack", read["id"], env={"HERDR_PANE_ID": "w9:p3"})
        keep = self.ask(one(), env={"HERDR_PANE_ID": "w9:p4"})
        self.answer(keep["id"])
        self.now += 8 * 86400
        items = self.items()
        self.assertNotIn(old["id"], items)
        self.assertNotIn(read["id"], items)
        self.assertIn(keep["id"], items)

    # ---- privacy ----

    def setup(self, value):
        return self.write("panes.json", value)

    def mark_ask(self, value):
        path = self.setup(value)
        real = q.marks
        patcher = mock.patch.object(q, "marks", lambda given=None: real(path))
        patcher.start()
        self.addCleanup(patcher.stop)

    def testTheSetupFileIsTheOneSourceOfMarks(self):
        self.assertEqual((set(), set(), False), q.marks(os.path.join(self.home, "absent.json")))
        names, panes, server = q.marks(self.setup({"never_open": ["Helper"], "private_panes": ["w9:t8"]}))
        self.assertEqual({"helper"}, names)
        self.assertEqual({"w9:t8"}, panes)
        self.assertFalse(server)
        broken = os.path.join(self.home, "broken.json")
        with open(broken, "w", encoding="utf-8") as f:
            f.write("{not json")
        self.assertTrue(q.marks(broken)[2])

    def testAMarkCoversANameFamilyOrATabAndTheWholeServer(self):
        by_name = self.setup({"never_open": ["helper"]})
        self.assertTrue(q.is_private("w9:p9", "", "helper-x", by_name))
        self.assertFalse(q.is_private("w9:p9", "", "other", by_name))
        by_id = self.setup({"private_panes": ["w9:t8"]})
        self.assertTrue(q.is_private("w9:p8", "w9:t8", "other", by_id))
        self.assertFalse(q.is_private("w9:p7", "w9:t7", "other", by_id))
        everyone = self.setup({"private": True})
        self.assertTrue(q.is_private("w9:p6", "w9:t6", "other", everyone))

    def testAPrivateQuestionIsHiddenUnlessTheAppAsks(self):
        self.mark_ask({"never_open": ["helper"]})
        said = self.ask(one(), env={"HERDR_PANE_ID": "w9:p9", "HERDR_TAB_ID": "w9:t9"})
        self.assertTrue(self.records()[said["id"]]["private"])
        row = self.items()[said["id"]]
        self.assertTrue(row["private"])
        self.assertNotIn("questions", row)
        self.assertNotIn("A choice", json.dumps(row))
        self.stopped(q.LOGIN, "list", "--json", "--private", env={"HERDR_PANE_ID": "w9:p1"})
        full = {i["id"]: i for i in json.loads(self.run_tool("list", "--json", "--private", env=APP)[1])["items"]}
        self.assertIn("A choice", json.dumps(full[said["id"]]))

    def testNoSetupFileMeansEveryPaneIsPublic(self):
        row = self.ask(one())
        self.assertFalse(self.records()[row["id"]]["private"])


if __name__ == "__main__":
    unittest.main()
