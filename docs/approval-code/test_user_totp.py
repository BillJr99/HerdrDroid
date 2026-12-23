import importlib.machinery
import importlib.util
import os
import stat
import subprocess
import sys
import tempfile
import unittest

TOOL = os.path.join(os.path.dirname(os.path.abspath(__file__)), "user-totp")
sys.dont_write_bytecode = True
loader = importlib.machinery.SourceFileLoader("user_totp", TOOL)
totp = importlib.util.module_from_spec(importlib.util.spec_from_loader("user_totp", loader))
loader.exec_module(totp)

APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]


class UserTotp(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        self.addCleanup(self.home.cleanup)
        old = os.environ.get("XDG_STATE_HOME")
        os.environ["XDG_STATE_HOME"] = self.home.name
        self.addCleanup(lambda: os.environ.pop("XDG_STATE_HOME") if old is None else os.environ.update(XDG_STATE_HOME=old))
        self.now = 1_700_000_000

    def run_tool(self, *args, typed="", env=APP, names=LOGIN, tty=False):
        return totp.run(list(args), lambda prompt="": typed, self.now, env, lambda: names, tty)

    def stopped(self, code, *args, **kw):
        with self.assertRaises(totp.Stop) as e:
            self.run_tool(*args, **kw)
        self.assertEqual(code, e.exception.code)

    def code(self, key, ahead=0):
        return totp.code_at(key, self.now // 30 + ahead)

    def wrong(self, key):
        return next(c for c in ("000000", "111111", "222222", "333333") if c not in [self.code(key, n) for n in (-1, 0, 1)])

    def set_up(self):
        made = self.run_tool("create")
        self.run_tool("confirm", made["id"], typed=self.code(made["key"]))
        self.now += 90
        return made

    def test_the_codes_are_the_ones_of_the_standard(self):
        key = totp.base64.b32encode(b"12345678901234567890").decode()
        self.assertEqual("287082", totp.code_at(key, 59 // 30))
        self.assertEqual("081804", totp.code_at(key, 1111111109 // 30))

    def test_only_a_right_code_makes_a_key_active(self):
        self.assertEqual("none", self.run_tool("status", "--json")["code"])
        made = self.run_tool("create")
        self.assertRegex(made["key"], "^[A-Z2-7]{32}$")
        self.assertEqual("pending", self.run_tool("status", "--json")["code"])
        self.stopped(totp.GONE, "check", typed=self.code(made["key"]))
        self.stopped(totp.WRONG, "confirm", made["id"], typed=self.wrong(made["key"]))
        self.assertEqual("pending", self.run_tool("status", "--json")["code"])
        good = self.code(made["key"])
        self.run_tool("confirm", made["id"], typed=good)
        self.assertEqual({"v": 1, "code": "set", "id": made["id"]}, self.run_tool("status", "--json"))
        self.stopped(totp.WRONG, "check", typed=good)

    def test_a_stopped_setup_leaves_nothing_active(self):
        made = self.run_tool("create")
        self.now += 601
        self.stopped(totp.GONE, "confirm", made["id"], typed=self.code(made["key"]))
        self.assertEqual("none", self.run_tool("status", "--json")["code"])

    def test_a_second_create_ends_the_first_and_never_replaces_a_key(self):
        first, second = self.run_tool("create"), self.run_tool("create")
        self.stopped(totp.GONE, "confirm", first["id"], typed=self.code(first["key"]))
        self.run_tool("confirm", second["id"], typed=self.code(second["key"]))
        self.stopped(totp.SET, "create")
        self.now += 90
        self.run_tool("check", typed=self.code(second["key"]))

    def test_replace_needs_a_code_and_keeps_the_old_key_until_the_new_one_works(self):
        old = self.set_up()
        self.stopped(totp.WRONG, "replace", typed=self.wrong(old["key"]))
        new = self.run_tool("replace", typed=self.code(old["key"]))
        self.assertEqual(old["id"], self.run_tool("status", "--json")["id"])
        self.now += 90
        self.run_tool("check", typed=self.code(old["key"]))
        self.run_tool("confirm", new["id"], typed=self.code(new["key"]))
        self.now += 90
        self.stopped(totp.WRONG, "check", typed=self.code(old["key"]))
        self.run_tool("check", typed=self.code(new["key"]))

    def test_five_wrong_codes_close_it_for_ten_minutes(self):
        made = self.set_up()
        for _ in range(5):
            self.stopped(totp.WRONG, "check", typed=self.wrong(made["key"]))
        self.stopped(totp.LOCKED, "check", typed=self.code(made["key"]))
        self.stopped(totp.LOCKED, "replace", typed=self.code(made["key"]))
        self.now += 601
        self.run_tool("check", typed=self.code(made["key"]))

    def test_an_agent_is_refused(self):
        for command in (["create"], ["replace"], ["confirm", "x"]):
            for env, names in (
                ({}, LOGIN), (APP, ["sh", "bash", "systemd"]),
                ({**APP, "HERDR_PANE_ID": "1"}, LOGIN), ({**APP, "TMUX": "x"}, LOGIN), ({**APP, "STY": "x"}, LOGIN),
                (APP, ["sh", "herdr", "sshd"]), (APP, ["sh", "tmux: server", "sshd"]), (APP, ["sh", "SCREEN", "sshd"]),
            ):
                self.stopped(totp.LOGIN, *command, env=env, names=names)
        self.assertEqual("none", self.run_tool("status", "--json")["code"])

    def test_a_lost_phone_is_a_matter_for_a_terminal(self):
        self.set_up()
        self.stopped(totp.LOGIN, "reset", typed="reset")
        self.stopped(totp.LOGIN, "reset", typed="reset", tty=True, names=["bash", "herdr"])
        self.stopped(totp.USAGE, "reset", typed="yes", tty=True, env={}, names=["bash", "login"])
        self.assertEqual("set", self.run_tool("status", "--json")["code"])
        self.run_tool("reset", typed="reset", tty=True, env={}, names=["bash", "login"])
        self.assertEqual("none", self.run_tool("status", "--json")["code"])

    def test_the_files_are_for_this_user_only(self):
        self.set_up()
        self.assertEqual(0o700, stat.S_IMODE(os.stat(totp.folder()).st_mode))
        for name in os.listdir(totp.folder()):
            self.assertEqual(0o600, stat.S_IMODE(os.stat(os.path.join(totp.folder(), name)).st_mode))

    def test_as_a_program(self):
        def go(*args):
            return subprocess.run([sys.executable, "-I", TOOL, *args], input="", capture_output=True, text=True,
                                  env={"PATH": os.environ["PATH"], "XDG_STATE_HOME": self.home.name, "HERDR_PANE_ID": "1"})
        self.assertEqual((0, '{"v": 1, "code": "none"}\n'), (go("status", "--json").returncode, go("status", "--json").stdout))
        self.assertEqual(2, go("show-key").returncode)
        refused = go("create")
        self.assertEqual((5, ""), (refused.returncode, refused.stdout))


if __name__ == "__main__":
    unittest.main()
