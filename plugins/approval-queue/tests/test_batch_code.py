"""One code for a whole batch. Made-up requests, a made-up store and a made-up code check only."""
import importlib.machinery
import importlib.util
import json
import os
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.join(os.path.dirname(HERE), "user-ask-queue")
spec = importlib.util.spec_from_loader("queue_tool", importlib.machinery.SourceFileLoader("queue_tool", TOOL))
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)
APP = {"SSH_CONNECTION": "made up"}
LOGIN = ["sh", "sshd"]
GOOD = "123456"


class Batch(unittest.TestCase):
    def setUp(self):
        box = tempfile.TemporaryDirectory(dir=HERE)
        self.addCleanup(box.cleanup)
        kept = (q.home, q.code_needed, q.check_code)
        self.addCleanup(lambda: (setattr(q, "home", kept[0]), setattr(q, "code_needed", kept[1]), setattr(q, "check_code", kept[2])))
        self.codes, self.reads, self.now = [], 0, 1000.0
        q.home = lambda: box.name
        q.code_needed = lambda: True
        q.check_code = self.check

    def check(self, code):
        self.codes.append(code)
        if code != GOOD or self.codes.count(code) > 1:
            raise q.Stop(q.CODE, "the code was not accepted")

    def tool(self, *args, typed=GOOD, command="make publish", env=APP, names=LOGIN):
        def read():
            self.reads += 1
            return typed
        return q.run(list(args), lambda: command, read, env, lambda: names, False, lambda: self.now)

    def file(self, command="make publish"):
        made = json.loads(self.tool("request", "--reason", "why", command=command)[1])
        return made["id"], made["digest"]

    def status(self, ident):
        with q.queue() as requests:
            return requests[ident]["status"]

    def stopped(self, code, *args, **kw):
        with self.assertRaises(q.Stop) as stop:
            self.tool(*args, **kw)
        self.assertEqual(code, stop.exception.code)

    def listing(self):
        return json.loads(self.tool("list", "--json")[1])

    def test_the_list_says_that_one_code_covers_a_batch(self):
        self.assertIs(True, self.listing()["batch_code"])

    def test_without_a_code_set_up_the_list_says_no(self):
        q.code_needed = lambda: False
        self.assertIs(False, self.listing()["batch_code"])

    def test_a_broken_code_tool_still_lists_and_asks_for_a_code(self):
        def broken():
            raise q.Stop(q.TROUBLE, "broken")
        q.code_needed = broken
        self.assertIs(True, self.listing()["batch_code"])

    def test_one_code_is_read_and_checked_once_for_all(self):
        rows = [self.file("make %d" % n) for n in range(4)]
        words = ["yes"] + ["%s:%s" % r for r in rows[:3]] + ["no", "%s:%s" % rows[3]]
        code, out, err = self.tool("answer", "-", *words)
        self.assertEqual((0, ""), (code, err))
        self.assertEqual(4, len(out.splitlines()))
        self.assertEqual((1, [GOOD]), (self.reads, self.codes))
        self.assertEqual(["approved"] * 3 + ["denied"], [self.status(i) for i, _ in rows])

    def test_a_changed_request_is_skipped_and_the_rest_go(self):
        one, two = self.file("make one"), self.file("make two")
        with q.queue() as requests:
            requests[one[0]]["command"] = "make other"
        code, out, err = self.tool("answer", "-", "yes", "%s:%s" % one, "%s:%s" % two)
        self.assertEqual(q.GONE, code)
        self.assertIn("NOT answered: " + one[0], err)
        self.assertIn(two[0] + " approved", out)
        self.assertEqual(["open", "approved"], [self.status(one[0]), self.status(two[0])])
        self.assertIn(one[0], [i["id"] for i in self.listing()["items"] if i["status"] == "open"])

    def test_a_wrong_code_decides_nothing(self):
        rows = [self.file("make one"), self.file("make two")]
        self.stopped(q.CODE, "answer", "-", "yes", *["%s:%s" % r for r in rows], typed="000000")
        self.assertEqual(["open", "open"], [self.status(i) for i, _ in rows])

    def test_a_code_covers_only_one_batch(self):
        one, two = self.file("make one"), self.file("make two")
        self.tool("answer", "-", "yes", "%s:%s" % one)
        self.stopped(q.CODE, "answer", "-", "yes", "%s:%s" % two)
        self.assertEqual("open", self.status(two[0]))

    def test_a_yes_without_a_code_is_refused(self):
        ident, digest = self.file()
        self.stopped(q.LOGIN, "decide", ident, "approve", "--digest", digest, "--via", "app")
        self.assertEqual("open", self.status(ident))

    def test_a_no_takes_no_code_over_the_login(self):
        ident, digest = self.file()
        self.assertEqual(0, self.tool("decide", ident, "deny", "--digest", digest, "--via", "app")[0])
        self.assertEqual(("denied", 0), (self.status(ident), self.reads))

    def test_an_agents_shell_can_not_deny(self):
        ident, digest = self.file()
        for env, names in ((dict(APP, HERDR_PANE_ID="p"), LOGIN), (APP, ["sh", "herdr", "sshd"]), ({}, LOGIN)):
            self.stopped(q.LOGIN, "decide", ident, "deny", "--digest", digest, env=env, names=names)
        self.assertEqual("open", self.status(ident))


if __name__ == "__main__":
    unittest.main()
