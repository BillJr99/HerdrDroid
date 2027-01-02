"""Isolated queue and code tool. Neither looks up a program or account on this host."""
import json
import tempfile
import unittest
from pathlib import Path
import runpy


class Signed(unittest.TestCase):
    def setUp(self):
        self.q = runpy.run_path(str(Path(__file__).resolve().parents[1] / "user-ask-queue"))["run"].__globals__
        box = tempfile.TemporaryDirectory()
        self.addCleanup(box.cleanup)
        self.now = 1800000000
        self.env = {"SSH_CONNECTION": "fixture"}
        self.calls = []
        self.exit = 0
        self.support = True
        self.proof = dict(v=1, phone="03"*16, key="routine", at=self.now, mac="c"*64)
        self.q.update(home=lambda: box.name, code_tool=lambda: "/fixture/tool", ask_code_tool=self.forward)

    def forward(self, tool, args, typed="", *rest, **kw):
        if args == ["status", "--json"]:
            return 0, json.dumps(dict(v=1, code="set", **({"answer_signed": 1} if self.support else {})))
        self.calls.append((args, json.loads(typed)))
        return self.exit, json.dumps({"v": 1, "ok": True}) if not self.exit else "private output"

    def tool(self, *args, text=""):
        return self.q["run"](list(args), lambda: text, lambda: self.fail("unexpected code prompt"),
                             self.env, lambda: ["sh", "sshd"], clock=lambda: self.now)

    def file(self, override=True, command="make check"):
        ident = json.loads(self.tool("request", "--reason", "routine", text=command)[1])["id"]
        with self.q["queue"]() as rows:
            record = rows[ident]
            self.assertIs(record.get("override"), True)
            if override is None:
                record.pop("override")
            else:
                record["override"] = override
            return ident + ":" + self.q["digest"](record)

    def send(self, *words, text=None):
        return self.tool("answer-signed", "-", *words, text=json.dumps(self.proof) if text is None else text)

    def listing(self):
        return json.loads(self.tool("list", "--json")[1])

    def test_flags_and_stable_tool_id(self):
        first = self.listing()
        self.assertEqual(1, first["answer_signed"])
        self.assertRegex(first["tool_id"], "^[0-9a-f]{32}$")
        self.assertEqual(first["tool_id"], self.listing()["tool_id"])
        self.support = False
        self.assertNotIn("answer_signed", self.listing())
        self.assertTrue(self.listing()["batch_code"])

    def test_order_and_replay(self):
        one, two = self.file(False), self.file(False)
        self.assertEqual(0, self.send("yes", one, "no", two)[0])
        args, payload = self.calls[-1]
        self.assertEqual(["phone-verify", "-"], args)
        self.assertEqual(payload, dict(proof=self.proof, tool_id=self.listing()["tool_id"],
                                       decisions=[["yes", *one.split(":")], ["no", *two.split(":")]]))
        self.assertEqual(self.q["DECIDED"], self.send("yes", one, "no", two)[0])

    def test_untrusted_or_missing_override_blocks_entire_routine_group(self):
        with self.assertRaises(self.q["Stop"]):
            self.tool("request", "--override", "false", "--reason", "ok", text="make")
        for flag in (True, None, 0, "false"):
            one, two = self.file(False), self.file(flag)
            with self.assertRaises(self.q["Stop"]):
                self.send("yes", one, "no", two)
        self.assertTrue(all(r["status"] == "open" for r in self.listing()["items"]))
        self.proof["key"] = "override"
        self.assertEqual(0, self.send("yes", one, "no", two)[0])

    def test_stale_digest_and_flag_never_inherit_a_tap(self):
        one, two = self.file(False), self.file(False)
        with self.q["queue"]() as rows:
            rows[one.split(":")[0]]["override"] = True
        self.assertEqual(self.q["GONE"], self.send("yes", one, two)[0])
        states = {r["id"]: r["status"] for r in self.listing()["items"]}
        self.assertEqual(["open","approved"], [states[t.split(":")[0]] for t in (one,two)])

    def test_clock_wrong_mac_and_lock_never_settle_or_echo(self):
        row = self.file(False)
        for self.exit in (8, 7, 9):
            with self.assertRaises(self.q["Stop"]) as got:
                self.send("yes", row)
            self.assertEqual(self.exit, got.exception.code)
            self.assertNotIn("private output", str(got.exception))
        self.assertEqual("open", self.listing()["items"][0]["status"])

    def test_no_partial_or_duplicate_inputs(self):
        row = self.file(False)
        for words in (("yes",row,"no"),("yes",row,row),("no","yes",row)):
            with self.assertRaises(self.q["Stop"]):
                self.send(*words)
        valid = json.dumps(self.proof)
        for text in (valid+"\n{}",valid.replace("{", '{"key":"override",'),valid.replace("{",'{"extra":1,')):
            with self.assertRaises(self.q["Stop"]):
                self.send("yes", row, text=text)
        self.assertFalse(self.calls)

    def test_pairing_and_signed_answers_require_login_and_correct_tool(self):
        row = self.file(False)
        tool = self.listing()["tool_id"]
        self.tool("phone-list", "--json")
        self.assertEqual(tool, self.calls[-1][1]["tool_id"])
        with self.assertRaises(self.q["Stop"]):
            self.tool("phone-remove", "-", text=json.dumps(dict(v=1,tool_id="ff"*16,phone=self.proof["phone"])))
        self.env["TMUX"] = "fixture"
        with self.assertRaises(self.q["Stop"]):
            self.send("yes", row)
        with self.assertRaises(self.q["Stop"]):
            self.tool("phone-list", "--json")
        self.assertEqual(1, len(self.calls))
