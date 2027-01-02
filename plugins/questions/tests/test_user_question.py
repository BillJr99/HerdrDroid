"""Tests of the question queue, on a made-up home folder: nothing here reads or writes the real one."""
import importlib.util
import json
import io
import os
import stat
import sys
import tempfile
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
resolve_pane = q.current_pane

APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]
PANE = {"occupant": ["helper", "tty1", "session"], "agent": "helper", "pane": "w9:p1", "tab": "w9:t1"}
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
        who = dict(PANE)
        pane = mock.patch.object(q, "current_pane", lambda: dict(who))
        pane.start()
        self.addCleanup(pane.stop)

    # ---- helpers ----

    def run_tool(self, *args, files=None, env=None, names=LOGIN):
        files = files or {}

        def read_file(path):
            self.assertIn(path, files)
            return files[path]
        return q.run(list(args), read_file, env or {}, lambda: names, lambda: self.now)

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
        payload = {"v": 1, "questions": list(questions) or [one()]}
        payload.update(top)
        return self.write("question.json", payload)

    def ask(self, *questions, **top):
        path = self.ask_file(*questions, **top)
        return json.loads(self.run_tool("ask", "--file", path)[1])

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
        return json.loads(self.run_tool("show", ident, "--json")[1])["item"]

    # ---- asking ----

    def testInfoAnswers(self):
        code, out, _ = self.run_tool("info")
        self.assertEqual(0, code)
        said = json.loads(out)
        self.assertEqual(1, said["v"])
        self.assertTrue(said["ok"])
        self.assertEqual("herdrdroid.questions", said["plugin_id"])
        self.assertIn("convention", said["boundary"])
        self.assertIn("approval queue", said["authorization"])

    def testAskWritesOneClosedFilePerQuestion(self):
        said = self.ask(one())
        root = q.folder()
        self.assertEqual(0o700, stat.S_IMODE(os.stat(root).st_mode))
        path = os.path.join(root, said["id"] + ".json")
        self.assertEqual(0o600, stat.S_IMODE(os.stat(path).st_mode))
        with open(path, encoding="utf-8") as f:
            record = json.load(f)
        self.assertEqual(sorted((*q.RECORD_KEYS, "occupant")), sorted(record))
        self.assertEqual("w9:p1", record["pane"])
        self.assertEqual("w9:t1", record["tab"])
        self.assertEqual("helper", record["agent"])
        self.assertEqual("open", record["state"])
        self.assertFalse(record["delivered"])
        self.assertFalse(record["acked"])
        self.assertEqual([], record["answers"])
        self.assertIn("approval queue", said["authorization"])

    def testTheSameQuestionFromTheSamePaneKeepsItsId(self):
        first = self.ask(one())
        second = self.ask(one())
        self.assertEqual(first["id"], second["id"])
        self.assertEqual(1, len(self.records()))

    def testAnotherPaneOrAnotherQuestionGetsAnotherId(self):
        with mock.patch.object(q, "current_pane", lambda: {"agent": "helper", "pane": "w9:p2", "tab": "w9:t2"}):
            other = self.ask(one())
        changed = self.ask(one(text="Different?"))
        self.assertNotEqual(other["id"], changed["id"])

    def testAtMostEightOpenQuestionsPerPane(self):
        for i in range(8):
            self.ask(one(text="Question %d" % i))
            self.now += 1
        self.stopped(q.TROUBLE, "ask", "--file", self.ask_file(one(text="One more")))

    def testAQuesionFileNamesOneToFourQuestions(self):
        empty = self.write("empty.json", {"v": 1, "questions": []})
        self.stopped(q.USAGE, "ask", "--file", empty)
        self.stopped(q.USAGE, "ask", "--file", self.ask_file(*[one()] * 5))

    def testABadQuestionIsRefused(self):
        for bad in (
            {"v": 2, "questions": [one()]},
            {"v": 1, "questions": [one()], "extra": 1},
            {"v": 1, "questions": [one(options=[])]},
            {"v": 1, "questions": [one(default="Missing")]},
            {"v": 1, "questions": [one(label="Approve")]},
            {"v": 1, "questions": [one(label="Not now")]},
            {"v": 1, "questions": [one(options=[{"label": "A", "description": "a"}, {"label": "A", "description": "b"}])]},
            {"v": 1, "questions": [one(multi="yes")]},
            {"v": 1, "questions": [{"header": "", "text": "x", "options": [{"label": "A", "description": "a"}]}]},
            {"v": 1, "questions": [one(recommended="Missing")]},
            {"v": 1, "questions": [one(recommended=["Yes"])]},
            {"v": 1, "questions": [one(recommended="")]},
            {"v": 1, "questions": [one(recommended_reason="")]},
            {"v": 1, "questions": [one(recommended_reason="x" * 401)]},
            {"v": 1, "questions": [one(recommended_reason=7)]},
        ):
            self.stopped(q.USAGE, "ask", "--file", self.write("bad.json", bad))

    def testRecommendedIsAdviceAndTravelsInTheDigest(self):
        plain = self.ask(one(label="Later"))
        said = self.ask(one(label="Later", recommended="Later", recommended_reason="It is the safe way."))
        self.assertNotEqual(plain["digest"], said["digest"])
        row = self.pick(said["id"])
        self.assertEqual("Later", row["questions"][0]["recommended"])
        self.assertEqual("It is the safe way.", row["questions"][0]["recommended_reason"])
        # Advice only: never an answer and never a default on its own.
        self.assertIsNone(row["questions"][0]["default"])
        self.assertEqual([], row["answers"])
        self.assertEqual("open", row["status"])

    def testMultiRecommendedIsAList(self):
        said = self.ask(one(label="Later", multi=True, recommended=["Later"], recommended_reason="Both are fine."))
        row = self.pick(said["id"])
        self.assertEqual(["Later"], row["questions"][0]["recommended"])

    # ---- listing ----

    def testListIsEmptyAndThenShowsTheOpenOnes(self):
        self.assertEqual("Nothing is waiting.", self.run_tool("list")[1])
        said = self.ask(one())
        text = self.run_tool("list")[1]
        self.assertIn(said["id"], text)
        self.assertIn("Question from helper", text)
        self.assertIn("never authorizes anything", text)

    def testShowLeavesTheDigestOfTheWholeQuestion(self):
        said = self.ask(one())
        row = self.pick(said["id"])
        self.assertEqual(said["digest"], row["digest"])
        self.assertEqual("open", row["status"])

    def testAStoredQuestionWithoutRecommendationStillLists(self):
        said = self.ask(one())
        record = self.records()[said["id"]]
        for question in record["questions"]:
            question.pop("recommended", None)
            question.pop("recommended_reason", None)
        with open(os.path.join(q.folder(), said["id"] + ".json"), "w", encoding="utf-8") as f:
            json.dump(record, f)
        row = self.pick(said["id"])
        self.assertIsNone(row["questions"][0].get("recommended"))
        self.assertIsNone(row["questions"][0].get("recommended_reason"))

    # ---- withdrawing and acknowledging ----

    def testOnlyTheAskingPaneCanWithdrawOrAck(self):
        said = self.ask(one())
        with mock.patch.object(q, "current_pane", lambda: {"agent": "other", "pane": "w9:p2", "tab": "w9:t2"}):
            self.stopped(q.LOGIN, "withdraw", said["id"])
        self.run_tool("withdraw", said["id"])
        self.assertEqual("withdrawn", self.records()[said["id"]]["state"])
        self.stopped(q.CLOSED, "withdraw", said["id"])
        answered = self.ask(one())
        self.answer(answered["id"])
        with mock.patch.object(q, "current_pane", lambda: {"agent": "other", "pane": "w9:p2", "tab": "w9:t2"}):
            self.stopped(q.LOGIN, "ack", answered["id"])
        self.run_tool("ack", answered["id"])
        self.assertTrue(self.records()[answered["id"]]["acked"])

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
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file", self.answer_file())
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file(), "--via", "shell", env=APP)

    def testPhoneListAnnouncesCardsAndInfoAdvertisesStdin(self):
        self.run_tool("list", "--json", "--private", env=dict(APP, HERDRDROID_QUESTION_CARDS="1"))
        with q.marker("cards-ready") as fd:
            self.assertEqual(self.now, os.fstat(fd).st_mtime)
        self.assertIs(json.loads(self.run_tool("info")[1])["answer_stdin"], True)

    def testAnswerReadsBoundedStdinAfterLogin(self):
        said = self.ask(one())
        args = ["answer", said["id"], "--digest", self.pick(said["id"])["digest"], "--stdin", "--via", "app"]
        raw = json.dumps({"answers": [{"question": 0, "text": "typed reply"}]}).encode()
        with mock.patch.object(q.sys, "stdin", mock.Mock(buffer=io.BytesIO(raw))) as stream:
            with self.assertRaises(q.Stop):
                self.run_tool(*args)
            self.assertEqual(0, stream.buffer.tell())
            self.assertEqual(0, self.run_tool(*args, env=APP)[0])
        self.assertEqual("typed reply", self.records()[said["id"]]["answers"][0]["text"])

    def testNoInlineAnswersOrOversizedStdin(self):
        said = self.ask(one())
        args = ["answer", said["id"], "--digest", self.pick(said["id"])["digest"], "--via", "app"]
        raw = json.dumps({"answers": [{"question": 0, "label": "Yes"}]})
        self.stopped(q.USAGE, *args, "--answers", raw, env=APP)
        with mock.patch.object(q.sys, "stdin", mock.Mock(buffer=io.BytesIO(raw.encode() + b" " * 65536))):
            self.stopped(q.USAGE, *args, "--stdin", env=APP)
        self.assertEqual("open", self.records()[said["id"]]["state"])

    def testAnAnswerNeedsExactlyOneSource(self):
        said = self.ask(one())
        ident, digest = said["id"], self.pick(said["id"])["digest"]
        both = self.answer_file({"label": "Yes"})
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file", both,
                     "--stdin", "--via", "app", env=APP)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--via", "app", env=APP)

    def testAWrongDigestIsGone(self):
        said = self.ask(one())
        self.stopped(q.GONE, "answer", said["id"], "--digest", "0" * 64, "--file",
                     self.answer_file({"label": "Yes"}), "--via", "app", env=APP)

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

    def testEveryQuestionNeedsAnAnswerOrAnExplicitSkip(self):
        said = self.ask(one(label="A"), one(label="B"))
        ident, digest = said["id"], self.pick(said["id"])["digest"]
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"question": 0, "label": "A"}), "--via", "app", env=APP)
        code, _, _ = self.answer(ident, answers=({"label": "A"}, {"question": 1, "skipped": True}))
        self.assertEqual(0, code)
        record = self.records()[ident]
        self.assertEqual("answered", record["state"])
        self.assertEqual([{"question": 0, "label": "A", "text": None, "skipped": False},
                          {"question": 1, "label": None, "text": None, "skipped": True}], record["answers"])

    def testMultiLabelsAreUniqueAndLimitedToTheOptions(self):
        many = self.ask(one(multi=True, options=[{"label": l, "description": l} for l in ("A", "B", "C")]))
        self.answer(many["id"], answers=({"label": "A"}, {"label": "B"}))
        self.assertEqual(2, len(self.records()[many["id"]]["answers"]))
        again = self.ask(one(multi=True, options=[{"label": l, "description": l} for l in ("A", "B")]))
        ident, digest = again["id"], self.pick(again["id"])["digest"]
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"label": "A"}, {"label": "A"}), "--via", "app", env=APP)
        self.stopped(q.USAGE, "answer", ident, "--digest", digest, "--file",
                     self.answer_file({"label": "A"}, {"label": "C"}), "--via", "app", env=APP)

    def testFreeTextIsRecordedWhenItIsAllowed(self):
        said = self.ask(one(label="Yes"))
        code, _, _ = self.answer(said["id"], answers=({"text": "ship it"},))
        self.assertEqual(0, code)
        record = self.records()[said["id"]]
        self.assertEqual("answered", record["state"])
        self.assertEqual("app", record["decided_by"])
        self.assertEqual([{"question": 0, "label": None, "text": "ship it", "skipped": False}], record["answers"])

    def testAClosedQuestionIsNotAnsweredAgain(self):
        said = self.ask(one())
        self.answer(said["id"])
        self.stopped(q.CLOSED, "answer", said["id"], "--digest", self.pick(said["id"])["digest"],
                     "--file", self.answer_file({"label": "No"}), "--via", "app", env=APP)

    # ---- time and defaults ----

    def testADefaultIsNotAnAnswerAndSaysWhoDecided(self):
        said = self.ask(one(label="Later", default="Later"))
        self.now += 24 * 60 * 60 + 1
        row = self.pick(said["id"])
        self.assertEqual("defaulted", row["status"])
        self.assertEqual("default", row["decided_by"])
        text = self.run_tool("show", said["id"])[1]
        self.assertIn("No answer from the user", text)
        self.assertIn("default", text)
        self.assertIn("Question from helper", text)

    def testADefaultKeepsTheAnswersEmptyInJsonAndSaysWhoDecided(self):
        said = self.ask(one(label="Later", default="Later"))
        self.now += 24 * 60 * 60 + 1
        row = self.pick(said["id"])
        # D1: a consumer that keys on a non-empty answers must not read the agent's own default as the user's answer.
        self.assertEqual("defaulted", row["status"])
        self.assertEqual([], row["answers"])
        self.assertEqual([{"question": 0, "label": "Later"}], row["default_choices"])
        self.assertEqual(False, row["is_user_answer"])
        self.assertIn("default", row["note"].lower())
        # A real answer still carries its label in answers and says so.
        asked = self.ask(one(label="Ship"))
        self.answer(asked["id"], answers=({"label": "Ship"},))
        answered = self.pick(asked["id"])
        self.assertEqual([{"question": 0, "label": "Ship", "text": None, "skipped": False}], answered["answers"])
        self.assertEqual(True, answered["is_user_answer"])
        self.assertEqual([], answered.get("default_choices") or [])

    def testAnsweredAndWithdrawnRecordsCarryNoFalseUserAnswer(self):
        asked = self.ask(one(label="Ship"))
        self.answer(asked["id"], answers=({"text": "go"},))
        row = self.pick(asked["id"])
        self.assertEqual("answered", row["status"])
        self.assertEqual(True, row["is_user_answer"])
        withdrawn = self.ask(one(label="Other"))
        self.run_tool("withdraw", withdrawn["id"], env=APP)
        gone = self.pick(withdrawn["id"])
        self.assertEqual("withdrawn", gone["status"])
        self.assertEqual([], gone["answers"])
        self.assertEqual(False, gone["is_user_answer"])

    def testAskStoresTheOccupantWithoutExposingItsSession(self):
        with mock.patch.object(q, "current_pane", return_value=dict(PANE, occupant=["helper", "tty1", "first"])):
            said = self.ask(one())
            self.assertEqual(["helper", "tty1", "first"], self.records()[said["id"]]["occupant"])
            self.answer(said["id"])
            row = self.pick(said["id"])
            self.assertEqual("answered", row["delivery"])
            self.assertNotIn("occupant", row)
            self.assertNotIn("first", json.dumps(row))

    def testRestartDoesNotReuseAnOpenQuestionOrAllowWithdrawal(self):
        with mock.patch.object(q, "current_pane", return_value=dict(PANE, occupant=["helper", "tty1", "first"])):
            old = self.ask(one())
        new = self.ask(one())
        self.assertNotEqual(old["id"], new["id"])
        self.stopped(q.LOGIN, "withdraw", old["id"])

    def testMissingSessionCannotMatchAnotherMissingSession(self):
        with mock.patch.object(q, "current_pane", return_value=dict(PANE, occupant=None)):
            said = self.ask(one())
            self.assertIsNone(self.records()[said["id"]]["occupant"])
            self.assertNotEqual(said["id"], self.ask(one())["id"])
            self.stopped(q.LOGIN, "withdraw", said["id"])
            self.answer(said["id"])
            self.stopped(q.LOGIN, "ack", said["id"])

    def testTrustedHerdrRequiresThePaneShellInTheParentChain(self):
        tool = self.write("herdr", {})
        os.chmod(tool, 0o700)
        pane = dict(pane_id="p1", tab_id="t1", agent="helper", terminal_id="tty1", agent_session={"value": "first"})
        info = dict(pane_id="p1", shell_pid=42)

        def fake(args, **kwargs):
            self.assertEqual(tool, args[0])
            result = {"process_info": info} if "process-info" in args else {"pane": pane}
            return mock.Mock(stdout=json.dumps({"result": result}))

        with mock.patch.dict(os.environ, {"HERDR_PANE_ID": "p1"}, clear=True), \
                mock.patch.object(q, "SYSTEM", [self.home]), mock.patch.object(q.subprocess, "run", fake), \
                mock.patch.object(q, "ancestors", return_value={42: "shell"}):
            self.assertEqual(["helper", "tty1", "first"], resolve_pane()["occupant"])
            pane["agent_session"] = None
            self.assertIsNone(resolve_pane()["occupant"])
            info["shell_pid"] = 99
            self.assertIsNone(resolve_pane())
            del os.environ["HERDR_PANE_ID"]
            self.assertIsNone(resolve_pane())

    def testUnidentifiedPaneIsRefusedAndNoAgentIsPrivate(self):
        with mock.patch.object(q, "current_pane", return_value=None):
            self.stopped(q.LOGIN, "ask", "--file", self.ask_file(one()))
        with mock.patch.object(q, "current_pane", return_value=dict(PANE, agent="")):
            self.assertTrue(self.pick(self.ask(one())["id"])["private"])

    def testForbiddenWordsDescriptionsAndSkip(self):
        for label in ("Approve.", "Allow once", "Deny-", "Not now please"):
            self.stopped(q.USAGE, "ask", "--file", self.ask_file(one(label=label)))
        for label, desc in (("Yes please", ""), ("Do it", ""), ("Later", "Publish the file")):
            said = self.ask(one(label=label, description=desc, default=label), minutes=1)
            self.now += 61
            self.assertEqual("expired", self.pick(said["id"])["status"])
        said = self.ask(one(multi=True))
        for extra in ({"label": "Yes"}, {"skipped": True}):
            with self.assertRaises(q.Stop):
                self.answer(said["id"], answers=({"skipped": True}, extra))

    def testCapProtectsUnreadAndLimitsEachPane(self):
        records = {}
        for i in range(6):
            key = "QN-%08x" % i
            records[key] = dict(id=key, pane="p1" if i < 4 else "p2", state="withdrawn" if i else "answered",
                                acked=False, decided_at=i+1, expires=100)
        with mock.patch.object(q, "MAX_PER_PANE", 3), mock.patch.object(q, "MAX_RECORDS", 4):
            q.prune(records, 10)
        self.assertEqual(4, len(records))
        self.assertIn("QN-00000000", records)
        self.assertNotIn("QN-00000001", records)

    def testAPartialDefaultOrAnActionWordNeverFires(self):
        partial = self.ask(one(label="Later", default="Later"), one(label="Other"))
        action = self.ask(one(text="Merge the branch?", label="Go"))
        held = self.ask(one(label="Later", default="Later"), holds_work=True)
        self.now += 24 * 60 * 60 + 1
        self.assertEqual("expired", self.pick(partial["id"])["status"])
        self.assertEqual("expired", self.pick(action["id"])["status"])
        self.assertEqual("expired", self.pick(held["id"])["status"])

    def testExpiredAndFinishedRecordsGoAfterAWeek(self):
        old = self.ask(one(label="Later"), minutes=1)
        self.now += 2 * 60
        self.pick(old["id"])
        read = self.ask(one())
        self.answer(read["id"])
        self.run_tool("ack", read["id"])
        unread = self.ask(one())
        self.answer(unread["id"])
        gone = self.ask(one())
        self.run_tool("withdraw", gone["id"])
        keep = self.ask(one())
        self.now += 8 * 86400
        items = self.items()
        self.assertNotIn(old["id"], items)
        self.assertNotIn(read["id"], items)
        self.assertNotIn(gone["id"], items)
        self.assertNotIn(unread["id"], items)
        self.assertIn(keep["id"], items)

    def testTheStoreHasATotalCap(self):
        records = {}
        for i in range(q.MAX_RECORDS + 5):
            ident = "QN-%08x" % i
            records[ident] = {"id": ident, "state": "withdrawn", "expires": 1, "decided_at": 1}
        open_one = {"id": "QN-open01", "state": "open", "expires": 10 ** 9, "decided_at": None}
        records[open_one["id"]] = open_one
        q.prune(records, 10)
        self.assertEqual(q.MAX_RECORDS, len(records))
        self.assertIn("QN-open01", records)

    # ---- privacy and identity ----

    def setup(self, value):
        return self.write("panes.json", value)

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

    def testIdentityComesFromHerdrAndUnresolvedIsPrivate(self):
        row = self.ask(one())
        self.assertFalse(self.records()[row["id"]]["private"])


    def patched_marks(self, value):
        path = self.setup(value)
        real = q.marks
        patcher = mock.patch.object(q, "marks", lambda given=None: real(path))
        patcher.start()
        self.addCleanup(patcher.stop)

    def testPrivacyIsCheckedAgainAtListTime(self):
        said = self.ask(one())
        self.assertFalse(self.items()[said["id"]].get("private"))
        self.patched_marks({"private_panes": ["w9:t1"]})
        row = self.items()[said["id"]]
        self.assertTrue(row["private"])
        self.assertNotIn("questions", row)

    def testAPrivateQuestionIsHiddenUnlessTheAppAsks(self):
        self.patched_marks({"never_open": ["helper"]})
        said = self.ask(one())
        self.assertTrue(self.records()[said["id"]]["private"])
        row = self.items()[said["id"]]
        self.assertTrue(row["private"])
        self.assertNotIn("questions", row)
        self.stopped(q.LOGIN, "list", "--json", "--private", env={"HERDR_PANE_ID": "w9:p1"})
        full = {i["id"]: i for i in json.loads(self.run_tool("list", "--json", "--private", env=APP)[1])["items"]}
        self.assertIn("questions", full[said["id"]])

    def testNoSetupFileMeansEveryPaneIsPublic(self):
        row = self.ask(one())
        self.assertFalse(self.records()[row["id"]]["private"])

    # ---- a bad file does not lock the queue ----

    def testABadFileIsSkippedAndReported(self):
        said = self.ask(one())
        root = q.folder()
        with open(os.path.join(root, "QN-deadbeef.json"), "w", encoding="utf-8") as f:
            f.write("{not a record")
        code, out, err = q.run(["list", "--json"], lambda p: b"", {}, lambda: LOGIN, lambda: self.now)
        self.assertEqual(0, code)
        self.assertIn(said["id"], out)
        self.assertEqual(1, json.loads(out)["skipped"])
        self.assertIn("QN-deadbeef.json", err)

    def testAHardLinkedFileIsSkipped(self):
        said = self.ask(one())
        other = self.ask(one(text="Other"))
        os.chmod(os.path.join(q.folder(), other["id"] + ".json"), 0o644)
        code, out, _ = q.run(["list", "--json"], lambda p: b"", {}, lambda: LOGIN, lambda: self.now)
        self.assertEqual(0, code)
        self.assertIn(said["id"], out)
        self.assertNotIn(other["id"], out)


if __name__ == "__main__":
    unittest.main()
