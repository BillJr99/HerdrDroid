"""Approvals plugin: no answer without a code, the code only on stdin, one result for each request."""

import importlib.util
import json
import re
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

FOLDER = Path(__file__).resolve().parents[1]
SCRIPT = FOLDER / "approvals.py"
SPEC = importlib.util.spec_from_file_location("approvals", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

# An invented queue tool with a throwaway store. Its "decide" takes any caller at its word, as a tool whose check of the
# caller was fooled would. "answer -" reads a code from stdin and uses it up before it looks at the rows.
TOOL = '''#!%s
import json, os, sys
store = os.path.join(os.path.dirname(os.path.realpath(__file__)), "store.json")
s = json.load(open(store))
s["calls"].append(sys.argv[1:])
def end(code):
    json.dump(s, open(store, "w"))
    sys.exit(code)
if sys.argv[1] == "decide":
    s["rows"][sys.argv[2]]["status"] = "approved"
    end(0)
if sys.argv[1] == "list":
    print(json.dumps({"v": 1, "now": 1, "items": [{"id": k, "command": "touch secret-name", **v} for k, v in s["rows"].items()]}))
    end(0)
assert sys.argv[1:3] == ["answer", "-"]
code = sys.stdin.readline().strip()
if code not in s["codes"]:
    print("the code was not accepted", file=sys.stderr)
    end(7)
s["codes"].remove(code)
yes, worst = None, 0
for w in sys.argv[3:]:
    if w in ("yes", "no"):
        yes = w == "yes"
        continue
    ident, digest = w.split(":")
    row = s["rows"].get(ident)
    if row is None or not row["digest"].startswith(digest):
        print("NOT answered: %%s has changed or is gone. Look at the list again. %%s" %% (ident, code), file=sys.stderr)
        worst = worst or 3
    elif row["status"] != "open":
        print("NOT answered: %%s is already decided: %%s" %% (ident, row["status"]), file=sys.stderr)
        worst = worst or 4
    else:
        row["status"] = "approved" if yes else "denied"
        print("%%s %%s: %%s, worker. Does it." %% (ident, row["status"], ident))
end(worst)
''' % sys.executable
A, B, C = "a" * 64, "b" * 64, "c" * 64


class ApprovalsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.home = Path(folder.name)
        self.bin = self.home / ".local/bin"
        self.bin.mkdir(parents=True)
        self.config = self.home / "config"
        self.config.mkdir()
        self.tool = self.install(self.bin / "fixture-ask-queue")
        self.save({"rows": {k: {"status": "open", "digest": d} for k, d in (("Q-1", A), ("Q-2", B), ("Q-3", C))},
                   "codes": ["123456"], "calls": []})

    def install(self, path):
        path.write_text(TOOL)
        path.chmod(path.stat().st_mode | stat.S_IXUSR)
        return path

    def save(self, value):
        (self.bin / "store.json").write_text(json.dumps(value))

    def store(self):
        return json.loads((self.bin / "store.json").read_text())

    def call(self, command, data=None, **env):
        done = subprocess.run([sys.executable, "-I", "-B", str(SCRIPT), command], input=json.dumps(data or {}),
                              capture_output=True, text=True, timeout=30,
                              env={"HOME": str(self.home), "PATH": "/usr/bin:/bin", "HERDR_PLUGIN_CONFIG_DIR": str(self.config), **env})
        self.assertEqual("", done.stderr)
        reply = json.loads(done.stdout)
        self.assertEqual(reply["ok"], done.returncode == 0)
        return reply

    @staticmethod
    def row(ident, digest, approve=True):
        return {"id": ident, "digest": digest, "approve": approve}

    def statuses(self):
        return {k: v["status"] for k, v in self.store()["rows"].items()}

    def test_the_generic_name_comes_first_and_any_other_name_still_works(self):
        for name in ("ask-queue", "user-ask-queue"):
            self.assertNotEqual(name, self.found())
            self.install(self.bin / name)
            self.assertEqual(name, self.found())
        (self.config / "config.json").write_text(json.dumps({"tool": str(self.tool)}))
        self.assertEqual("fixture-ask-queue", self.found(), "the name set for this server wins")
        (self.config / "config.json").write_text(json.dumps({"tool": "user-ask-queue"}))
        self.assertEqual("user-ask-queue", self.found(), "a bare name is found in the user's own folders")

    def test_the_app_can_name_the_tool_and_a_wrong_name_runs_no_other(self):
        self.assertTrue(self.call("wait", {"tool": "fixture-ask-queue"})["ok"])
        self.assertEqual("no_tool", self.call("wait", {"tool": "user-ask-queue"})["error"]["code"])
        before = self.store()["calls"]
        for bad in ("-x", "a b", "a;b", "~/x", 7):
            self.assertEqual("bad_request", self.call("wait", {"tool": bad})["error"]["code"], bad)
        self.assertEqual(before, self.store()["calls"])

    def found(self):
        code = ("import importlib.util as u, os, sys; s = u.spec_from_file_location('a', sys.argv[1]); m = u.module_from_spec(s); "
                "s.loader.exec_module(m); print(os.path.basename(m.find_tool(m.settings())))")
        return subprocess.run([sys.executable, "-I", "-B", "-c", code, str(SCRIPT)], capture_output=True, text=True, check=True,
                              env={"HOME": str(self.home), "PATH": "/usr/bin:/bin", "HERDR_PLUGIN_CONFIG_DIR": str(self.config)}).stdout.strip()

    def test_an_agent_without_a_code_cannot_approve(self):
        rows = [self.row("Q-1", A)]
        for extra in ({}, {"code": None}, {"code": ""}, {"code": "-"}, {"code": 123456}, {"code": "yes"}, {"via": "app"}, {"force": True}):
            reply = self.call("answer", {"answers": rows, **extra}, HERDR_PLUGIN_ACTION_ID="info", HERDR_ENV="1")
            self.assertEqual("code_needed", reply["error"]["code"], extra)
        self.assertEqual([], self.store()["calls"], "the tool must not even be asked")
        self.assertEqual({"open"}, set(self.statuses().values()))

    def test_no_command_decides_or_shows_a_request(self):
        for command in ("decide", "list", "show", "approve", "startup"):
            self.assertEqual("bad_request", self.call(command, {"answers": [self.row("Q-1", A)]})["error"]["code"])
        self.assertEqual([], self.store()["calls"])
        self.assertNotIn("secret-name", json.dumps(self.call("wait")) + json.dumps(self.call("info")))

    def test_herdr_can_start_only_info(self):
        manifest = (FOLDER / "herdr-plugin.toml").read_text()
        self.assertEqual(["[[actions]]"], re.findall(r"^[ \t]*\[.*", manifest, re.M))
        self.assertEqual(['command = ["python3", "-I", "-B", "approvals.py", "info"]'], re.findall(r"^\s*command.*", manifest, re.M))

    def test_a_batch_with_one_changed_request(self):
        reply = self.call("answer", {"code": "123 456", "answers": [self.row("Q-1", A), self.row("Q-2", C), self.row("Q-3", C, False)]})
        self.assertEqual(["approved", "refused", "denied"], [r["outcome"] for r in reply["results"]])
        self.assertIn("Q-2 has changed", reply["results"][1]["text"])
        self.assertEqual({"Q-1": "approved", "Q-2": "open", "Q-3": "denied"}, self.statuses())
        self.assertEqual(1, len(self.store()["calls"]), "one call for the whole batch")

    def test_the_code_is_never_an_argument_nor_in_the_reply(self):
        reply = self.call("answer", {"code": "123456", "answers": [self.row("Q-1", B), self.row("Q-3", C)]})
        self.assertNotIn("123456", json.dumps(reply) + json.dumps(self.store()["calls"]))
        self.assertEqual([], [p for p in self.home.rglob("*") if p.is_file() and p != self.tool and "123456" in p.read_text()])

    def test_a_wrong_code_changes_nothing_and_is_not_tried_again(self):
        reply = self.call("answer", {"code": "000000", "answers": [self.row("Q-1", A)]})
        self.assertEqual("code_refused", reply["error"]["code"])
        self.assertEqual({"open"}, set(self.statuses().values()))
        self.assertEqual(1, len(self.store()["calls"]))

    def test_a_code_works_once(self):
        self.call("answer", {"code": "123456", "answers": [self.row("Q-1", A)]})
        self.assertEqual("code_refused", self.call("answer", {"code": "123456", "answers": [self.row("Q-2", B)]})["error"]["code"])
        self.assertEqual("open", self.statuses()["Q-2"])

    def test_answers_that_cannot_be_read_use_up_no_code(self):
        good = self.row("Q-1", A)
        for rows in ([], None, [good, good], [{"id": "Q-1", "approve": True}], [self.row("Q-1", "short")], [self.row("--help", A)],
                     [{**good, "approve": "yes"}], [self.row("Q-1 yes", A)], ["Q-1"], [self.row("Q-%d" % n, A) for n in range(51)]):
            self.assertEqual("bad_request", self.call("answer", {"code": "123456", "answers": rows})["error"]["code"], rows)
        self.assertEqual([], self.store()["calls"])

    def test_a_tool_that_takes_no_codes(self):
        self.tool.write_text("#!/bin/sh\ncat >/dev/null\necho usage >&2\nexit 2\n")
        reply = self.call("answer", {"code": "123456", "answers": [self.row("Q-1", A)]})
        self.assertEqual("tool", reply["error"]["code"])

    def test_no_word_about_a_request_is_unknown_not_done(self):
        self.tool.write_text("#!/bin/sh\ncat >/dev/null\necho 'Q-1 approved: Q-1, worker.'\nexit 1\n")
        reply = self.call("answer", {"code": "123456", "answers": [self.row("Q-1", A), self.row("Q-2", B)]})
        self.assertEqual(["approved", "unknown"], [r["outcome"] for r in reply["results"]])

    def test_wait_tells_that_something_changed_and_not_what(self):
        first = self.call("wait")
        self.assertFalse(first["changed"])
        same = self.call("wait", {"mark": first["mark"], "seconds": 1})
        self.assertEqual((first["mark"], False), (same["mark"], same["changed"]))
        value = self.store()
        value["rows"]["Q-4"] = {"status": "open", "digest": A}
        self.save(value)
        after = self.call("wait", {"mark": first["mark"], "seconds": 40})
        self.assertTrue(after["changed"])
        self.assertEqual({"ok", "mark", "changed"}, set(after))

    def test_wait_looks_again_until_it_changes(self):
        marks = iter(["one", "one", "two"])
        slept = []
        self.addCleanup(setattr, MODULE, "mark_of", MODULE.mark_of)
        MODULE.mark_of = lambda *_: next(marks)
        self.assertEqual({"mark": "two", "changed": True}, MODULE.wait({"mark": "one", "seconds": 40}, {}, "tool", slept.append))
        self.assertEqual([3, 3], slept)

    def test_the_tool_and_its_arguments_come_from_the_config(self):
        other = self.home / "elsewhere"
        other.mkdir()
        self.install(other / "gate")
        self.tool.rename(self.home / "not-a-tool")
        self.assertFalse(self.call("info")["tool"])
        self.assertEqual("no_tool", self.call("wait")["error"]["code"])
        (other / "store.json").write_text((self.bin / "store.json").read_text())
        (self.config / "config.json").write_text(json.dumps({"tool": str(other / "gate"), "list": ["list", "--json", "--all"]}))
        self.assertTrue(self.call("info")["tool"])
        self.call("wait")
        self.assertEqual(["list", "--json", "--all"], json.loads((other / "store.json").read_text())["calls"][-1])
        (self.config / "config.json").write_text('{"tool": 3}')
        self.assertEqual("config", self.call("info")["error"]["code"])


if __name__ == "__main__":
    unittest.main()
