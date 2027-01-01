"""Contract with the app's two commands, run against the real user-question program in this folder.

The app calls `user-question list --json --private` with HERDRDROID_QUESTION_CARDS=1 in front, and answers with
`user-question answer ID --digest D --file F --via app`, the choices in a private temporary file whose path never
leaves the server. These tests drive the same argv and environment through the program's own `run`, so what passes
here is what the phone sends. With WRITE_FIXTURES=1 they also write the JSON the Kotlin parser tests read.
"""
import importlib.util
import json
import os
import sys
import tempfile
import time
import unittest
from unittest import mock

TOOL = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "user-question")
sys.dont_write_bytecode = True
with open(TOOL, encoding="utf-8") as f:
    SOURCE = f.read()


def load():
    module = importlib.util.module_from_spec(importlib.util.spec_from_loader("user_question_contract", loader=None))
    exec(compile(SOURCE, TOOL, "exec"), module.__dict__)
    return module


q = load()

# The app's shell is an SSH login with none of Herdr's own variables set.
APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]
PANE = {"agent": "helper", "pane": "w9:p1", "tab": "w9:t1",
        "occupant": ["helper", "w9-term-1", "sess-1"]}


class Contract(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = self.tmp.name
        patch = mock.patch.object(q, "home", lambda: self.home)
        patch.start()
        self.addCleanup(patch.stop)
        who = dict(PANE)
        pane = mock.patch.object(q, "current_pane", lambda deadline=None: dict(who))
        pane.start()
        self.addCleanup(pane.stop)
        # The server marks this tab private, so the redacted list can be seen too.
        conf = "." + "config"
        setup = os.path.join(self.home, conf, "herdr", "agent-startup.json")
        os.makedirs(os.path.dirname(setup), exist_ok=True)
        with open(setup, "w", encoding="utf-8") as f:
            json.dump({"private_panes": ["w9:t1"]}, f)
        self.now = 1_700_000_000
        self.fixtures = {}

    def run_tool(self, *args, env=None, names=LOGIN):
        return q.run(list(args), lambda p: b"", env or dict(APP), lambda: names, lambda: self.now)

    def write(self, name, value):
        path = os.path.join(self.home, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            json.dump(value, f)
        return path

    def fixture(self, name, data):
        """With WRITE_FIXTURES=1, save what the real tool printed for the Kotlin parser tests."""
        if os.environ.get("WRITE_FIXTURES") != "1":
            return
        root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
        out = os.path.join(root, "app", "src", "test", "resources", "questions")
        os.makedirs(out, exist_ok=True)
        with open(os.path.join(out, name + ".json"), "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2, sort_keys=True)
            f.write("\n")

    def ask(self, state="open", **top):
        payload = {"v": 1, "questions": [dict(header="A choice", text="Ship it?",
            options=[{"label": "Later", "description": "go on anyway"}], multi=False, free_text=True)],
            "minutes": top.pop("minutes", 1440)}
        payload.update(top)
        if state == "defaulted":
            payload["questions"][0]["default"] = "Later"
        path = self.write("ask.json", payload)
        said = json.loads(self.run_tool("ask", "--file", path)[1])
        return said["id"]

    def answer(self, ident, digest):
        body = {"answers": [{"question": 0, "label": "Later"}]}
        path = self.write("answer.json", body)
        return self.run_tool("answer", ident, "--digest", digest, "--file", path, "--via", "app")

    def testListCarriesTheCardsMarkerAndPrivateWords(self):
        ident = self.ask()
        with_private = self.run_tool("list", "--json", "--private", env={**APP, "HERDRDROID_QUESTION_CARDS": "1"})
        self.assertEqual(0, with_private[0], with_private[2])
        data = json.loads(with_private[1])
        self.assertEqual(ident, data["items"][0]["id"])
        self.assertTrue(os.path.exists(os.path.join(q.folder(), "cards-ready")), "the phone poll marks cards-ready")
        self.fixture("open-private", data)
        plain = json.loads(self.run_tool("list", "--json")[1])
        self.assertNotIn("questions", plain["items"][0])
        self.assertTrue(plain["items"][0]["private"])
        self.fixture("open-redacted", plain)

    def testAnswerUsesAFileAndIsNotAnsweredTwice(self):
        ident = self.ask()
        listed = json.loads(self.run_tool("list", "--json", "--private")[1])["items"][0]
        first = self.answer(ident, listed["digest"])
        self.assertEqual(0, first[0], first[2])
        with self.assertRaises(q.Stop):
            self.answer(ident, listed["digest"])
        after = json.loads(self.run_tool("list", "--json", "--private")[1])["items"][0]
        self.assertEqual("answered", after["status"])
        self.assertEqual("app", after["decided_by"])
        self.fixture("answered", {"items": [after]})

    def testWithdrawnTimedOutAndDefaultedRows(self):
        withdrawn = self.ask()
        self.run_tool("withdraw", withdrawn)
        short = self.ask(minutes=1)
        self.now += 120
        defaulted = self.ask(state="defaulted", minutes=1)
        self.now += 120
        rows = json.loads(self.run_tool("list", "--json", "--private")[1])["items"]
        by_id = {r["id"]: r for r in rows}
        self.assertEqual("withdrawn", by_id[withdrawn]["status"])
        self.assertEqual("expired", by_id[short]["status"])
        self.assertEqual("defaulted", by_id[defaulted]["status"])
        self.assertEqual([], by_id[defaulted]["answers"])
        self.assertEqual([{"question": 0, "label": "Later"}], by_id[defaulted]["default_choices"])
        self.fixture("ended", {"items": [by_id[withdrawn], by_id[short], by_id[defaulted]]})


if __name__ == "__main__":
    unittest.main()
