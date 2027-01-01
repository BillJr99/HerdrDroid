"""Drive the bundled question tool with the phone's arguments in a temporary home.
Use WRITE_FIXTURES=1 to refresh the Android parser's list fixtures.
"""
import io
import json
import os
from pathlib import Path
import unittest
from unittest import mock

import test_user_question as fixture


class Contract(unittest.TestCase):
    def setUp(self):
        self.store = fixture.Queue()
        self.addCleanup(self.store.doCleanups)
        self.store.setUp()
        private = mock.patch.object(fixture.q, "is_private", return_value=True)
        ids = mock.patch.object(fixture.q.secrets, "token_hex", side_effect=["00000001", "00000002", "00000003"])
        for patch in (private, ids):
            patch.start()
            self.addCleanup(patch.stop)

    def ask(self, minutes=1440, **options):
        prompt = fixture.one("Ship it?", "Later", "go on anyway", **options)
        return self.store.ask(prompt, minutes=minutes)["id"]

    def poll(self, private=True):
        args = ["list", "--json"] + (["--private"] if private else [])
        env = dict(fixture.APP, HERDRDROID_QUESTION_CARDS="1")
        code, body, err = self.store.run_tool(*args, env=env)
        self.assertEqual(0, code, err)
        return json.loads(body)

    def check_fixture(self, name, data):
        folder = Path(__file__).resolve().parents[3] / "app/src/test/resources/questions"
        path = folder / (name + ".json")
        if os.environ.get("WRITE_FIXTURES") == "1":
            folder.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(data, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        # Standalone plugin tests also run without an Android source tree.
        if folder.parents[2].is_dir():
            self.assertEqual(data, json.loads(path.read_text(encoding="utf-8")))

    def testPrivateAndRedactedLists(self):
        ident = self.ask()
        data = self.poll()
        with fixture.q.marker("cards-ready") as fd:
            self.assertEqual(self.store.now, os.fstat(fd).st_mtime)
        self.assertEqual(ident, data["items"][0]["id"])
        self.assertEqual("Ship it?", data["items"][0]["questions"][0]["text"])
        redacted = self.poll(private=False)
        self.assertNotIn("questions", redacted["items"][0])
        self.check_fixture("open-private", data)
        self.check_fixture("open-redacted", redacted)

    def testStdinAnswerRecordedOnce(self):
        info = json.loads(self.store.run_tool("info", env=fixture.APP)[1])
        self.assertIs(info["answer_stdin"], True)
        ident = self.ask()
        digest = self.poll()["items"][0]["digest"]

        def answer():
            body = b'{"answers":[{"question":0,"label":"Later"}]}'
            with mock.patch.object(fixture.q.sys, "stdin", mock.Mock(buffer=io.BytesIO(body))):
                return self.store.run_tool("answer", ident, "--digest", digest, "--stdin", "--via", "app",
                                           env=fixture.APP)

        self.assertEqual(0, answer()[0])
        with self.assertRaises(fixture.q.Stop) as caught:
            answer()
        self.assertEqual(fixture.q.CLOSED, caught.exception.code)
        data = self.poll()
        self.assertTrue(data["items"][0]["is_user_answer"])
        self.check_fixture("answered", data)

    def testWithdrawnExpiredAndDefaulted(self):
        self.store.run_tool("withdraw", self.ask())
        self.store.now += 1
        self.ask(minutes=1)
        self.store.now += 120
        self.ask(minutes=1, default="Later")
        self.store.now += 120
        data = self.poll()
        self.assertEqual(["withdrawn", "expired", "defaulted"], [r["status"] for r in data["items"]])
        self.assertEqual([], data["items"][-1]["answers"])
        self.assertEqual([{"question": 0, "label": "Later"}], data["items"][-1]["default_choices"])
        self.check_fixture("ended", data)
