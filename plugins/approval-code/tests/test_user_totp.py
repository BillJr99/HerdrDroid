import contextlib
import importlib.machinery
import importlib.util
import json
import os
import pwd
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

TOOL = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "user-totp")
sys.dont_write_bytecode = True
loader = importlib.machinery.SourceFileLoader("user_totp", TOOL)
totp = importlib.util.module_from_spec(importlib.util.spec_from_loader("user_totp", loader))
loader.exec_module(totp)
real_home = totp.home

APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]


class UserTotp(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        self.addCleanup(self.home.cleanup)
        patch = mock.patch.object(totp, "home", lambda: self.home.name)
        patch.start()
        self.addCleanup(patch.stop)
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
        self.assertEqual({"v": 1, "code": "set", "id": made["id"], "answer_signed": 1}, self.run_tool("status", "--json"))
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
        for command in (["create"], ["replace"], ["confirm", "x"], ["export"], ["import"], ["forget"]):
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

    def test_a_linked_or_open_key_file_is_not_used(self):
        self.set_up()
        path = os.path.join(totp.folder(), "state.json")
        os.chmod(path, 0o644)
        self.stopped(totp.TROUBLE, "status")
        os.rename(path, path + ".real")
        os.chmod(path + ".real", 0o600)
        os.symlink(path + ".real", path)
        with self.assertRaises(OSError):
            self.run_tool("status")
        os.rename(totp.folder(), totp.folder() + ".real")
        os.symlink(totp.folder() + ".real", totp.folder())
        self.stopped(totp.TROUBLE, "status")

    def test_info_touches_nothing(self):
        self.assertEqual({"v": 1, "ok": True, "plugin_id": "herdrdroid.approval-code", "copies": True}, self.run_tool("info"))
        self.assertEqual([], os.listdir(self.home.name))

    def test_a_callers_own_home_and_key_do_not_count(self):
        real = self.set_up()
        with tempfile.TemporaryDirectory() as other:
            with mock.patch.object(totp, "home", lambda: other):
                own = self.set_up()
            env = {"HOME": other, "XDG_STATE_HOME": os.path.join(other, ".local", "state")}
            with mock.patch.dict(os.environ, env):
                self.stopped(totp.WRONG, "check", typed=self.code(own["key"]))
                self.run_tool("check", typed=self.code(real["key"]))

    def test_the_home_is_the_one_in_the_password_database(self):
        with mock.patch.dict(os.environ, {"HOME": "/elsewhere", "XDG_STATE_HOME": "/elsewhere"}):
            self.assertEqual(pwd.getpwuid(os.getuid()).pw_dir, real_home())

    def test_what_is_not_six_plain_digits_is_a_wrong_code(self):
        made = self.set_up()
        for typed in ("", "12345", "1234567", "12345a", "\u0661\u0662\u0663\u0664\u0665\u0666"):
            self.stopped(totp.WRONG, "check", typed=typed)
        self.stopped(totp.LOCKED, "check", typed=self.code(made["key"]))

    def test_the_callers_path_does_not_choose_the_programs(self):
        with mock.patch.dict(os.environ, {"PATH": self.home.name}):
            self.assertTrue(totp.parents())
        with open(TOOL, encoding="utf-8") as f:
            self.assertEqual("#!/usr/bin/python3 -I\n", f.readline())

    # ---- one key on several servers ----

    @contextlib.contextmanager
    def other_server(self):
        with tempfile.TemporaryDirectory() as other, mock.patch.object(totp, "home", lambda: other):
            yield other

    def saved(self):
        with open(os.path.join(totp.folder(), "state.json"), encoding="utf-8") as f:
            return json.load(f)

    def test_a_key_leaves_only_for_a_right_code(self):
        self.stopped(totp.GONE, "export", typed="000000")
        made = self.set_up()
        for typed in ("", "12345", self.wrong(made["key"])):
            self.stopped(totp.WRONG, "export", typed=typed)
        good = self.code(made["key"])
        self.assertEqual({"v": 1, "key": made["key"]}, self.run_tool("export", typed=good))
        self.stopped(totp.WRONG, "export", typed=good)
        self.stopped(totp.WRONG, "check", typed=good)

    def test_a_key_that_is_not_confirmed_never_leaves(self):
        made = self.run_tool("create")
        self.stopped(totp.GONE, "export", typed=self.code(made["key"]))

    def test_export_and_check_count_wrong_codes_together(self):
        made = self.set_up()
        for command in ("export", "check", "export", "check", "export"):
            self.stopped(totp.WRONG, command, typed=self.wrong(made["key"]))
        self.stopped(totp.LOCKED, "export", typed=self.code(made["key"]))
        self.stopped(totp.LOCKED, "check", typed=self.code(made["key"]))
        self.now += 601
        self.run_tool("export", typed=self.code(made["key"]))

    def test_a_copied_key_works_only_after_a_fresh_code(self):
        key = self.set_up()["key"]
        with self.other_server():
            got = self.run_tool("import", typed=key)
            self.assertNotIn("key", got)
            self.assertEqual("pending", self.run_tool("status", "--json")["code"])
            self.stopped(totp.GONE, "check", typed=self.code(key))
            self.stopped(totp.GONE, "export", typed=self.code(key))
            self.stopped(totp.WRONG, "confirm", got["id"], typed=self.wrong(key))
            self.run_tool("confirm", got["id"], typed=self.code(key))
            self.assertEqual({"v": 1, "code": "set", "id": got["id"], "answer_signed": 1}, self.run_tool("status", "--json"))
            self.assertEqual(0o700, stat.S_IMODE(os.stat(totp.folder()).st_mode))
            for name in os.listdir(totp.folder()):
                self.assertEqual(0o600, stat.S_IMODE(os.stat(os.path.join(totp.folder(), name)).st_mode))
        self.run_tool("check", typed=self.code(key))

    def test_the_code_that_gave_the_key_away_confirms_the_copy_while_it_is_current(self):
        key = self.set_up()["key"]
        code = self.code(key)
        self.assertEqual(key, self.run_tool("export", typed=code)["key"])
        with self.other_server():
            got = self.run_tool("import", typed=key)
            self.now += 90
            self.stopped(totp.WRONG, "confirm", got["id"], typed=code)
            self.now -= 90
            self.run_tool("confirm", got["id"], typed=code)
            self.stopped(totp.WRONG, "check", typed=code)
        self.stopped(totp.WRONG, "check", typed=code)

    def test_a_server_that_has_a_key_takes_no_other(self):
        key = self.set_up()["key"]
        with self.other_server():
            own = self.set_up()
            before = self.saved()
            self.stopped(totp.SET, "import", typed=key)
            self.assertEqual(before, self.saved())
            # A stopped replacement is no reason to take one either.
            self.run_tool("replace", typed=self.code(own["key"]))
            before = self.saved()
            self.stopped(totp.SET, "import", typed=key)
            self.assertEqual(before, self.saved())

    def test_only_a_key_of_this_tool_is_taken(self):
        for typed in ("", "A" * 31, "A" * 33, "a" * 32, "A" * 31 + "1", "\u0391" * 32, "A" * 16 + " " + "A" * 15):
            self.stopped(totp.TROUBLE, "import", typed=typed)
        self.assertEqual("none", self.run_tool("status", "--json")["code"])

    def test_guesses_against_a_copied_key_are_counted(self):
        key = self.set_up()["key"]
        with self.other_server():
            got = self.run_tool("import", typed=key)
            for _ in range(5):
                self.stopped(totp.WRONG, "confirm", got["id"], typed=self.wrong(key))
            self.stopped(totp.LOCKED, "confirm", got["id"], typed=self.code(key))
            again = self.run_tool("import", typed=key)
            self.stopped(totp.LOCKED, "confirm", again["id"], typed=self.code(key))

    def test_a_copy_that_was_stopped_leaves_no_key(self):
        key = self.set_up()["key"]
        with self.other_server():
            got = self.run_tool("import", typed=key)
            self.run_tool("forget")
            self.assertNotIn(key, json.dumps(self.saved()))
            self.stopped(totp.GONE, "confirm", got["id"], typed=self.code(key))
            self.run_tool("import", typed=key)
            self.now += 601
            self.run_tool("status", "--json")
            self.assertNotIn(key, json.dumps(self.saved()))

    def test_forget_leaves_every_other_key(self):
        self.run_tool("forget")
        own = self.run_tool("create")
        self.run_tool("forget")
        self.run_tool("confirm", own["id"], typed=self.code(own["key"]))
        self.now += 90
        self.run_tool("forget")
        self.run_tool("check", typed=self.code(own["key"]))

    def test_a_copy_follows_no_link(self):
        key = self.set_up()["key"]
        with self.other_server() as other, tempfile.TemporaryDirectory() as mine:
            os.makedirs(os.path.dirname(totp.folder()))
            os.symlink(mine, totp.folder())
            self.stopped(totp.TROUBLE, "import", typed=key)
            self.assertEqual([], os.listdir(mine))
            os.unlink(totp.folder())
            os.mkdir(totp.folder(), 0o700)
            target = os.path.join(mine, "target")
            with open(target, "w", encoding="utf-8") as f:
                f.write("{}")
            os.chmod(target, 0o600)
            for name in ("lock", "state.json", "state.json.new"):
                os.symlink(target, os.path.join(totp.folder(), name))
                with self.assertRaises(OSError):
                    self.run_tool("import", typed=key)
                os.unlink(os.path.join(totp.folder(), name))
            with open(target, encoding="utf-8") as f:
                self.assertEqual("{}", f.read())

    def test_no_refusal_names_a_key_or_a_code(self):
        key = self.set_up()["key"]
        wrong = self.wrong(key)
        for args, typed in ((["export"], wrong), (["import"], key), (["import"], key + "A"), (["import", key], "")):
            with self.assertRaises(totp.Stop) as e:
                self.run_tool(*args, typed=typed)
            self.assertNotIn(key, str(e.exception))
            self.assertNotIn(wrong, str(e.exception))

    queue_id = "01" * 16
    decisions = [["yes", "Q-1", "a" * 64], ["no", "Q-2", "b" * 64]]

    def phone(self, action, **fields):
        return self.run_tool("phone-" + action, "--json" if action == "list" else "-",
                             typed=json.dumps({"tool_id": self.queue_id, **fields}))

    def add_phone(self, key):
        return self.phone("add", v=1, name="Sample phone", code=self.code(key))

    def proof(self, pair, key, purpose, offset=0):
        at = self.now + offset
        items = self.decisions if purpose == "answer" else []
        mac = totp.phone_mac(totp.base64.b64decode(pair[key]), purpose, self.queue_id, pair["phone"], key, at, items)
        return dict(v=1, phone=pair["phone"], key=key, at=at, mac=mac)

    def both(self, pair, purpose="confirm"):
        return dict(v=1, phone=pair["phone"], routine=self.proof(pair, "routine", purpose),
                    override=self.proof(pair, "override", purpose))

    def verify(self, pair, key="routine", offset=0):
        return json.dumps(dict(tool_id=self.queue_id, proof=self.proof(pair, key, "answer", offset),
                               decisions=self.decisions))

    def test_phone_keys_never_written_to_an_open_temporary_file(self):
        key = self.set_up()["key"]
        path = os.path.join(totp.folder(), "state.json.new")
        with open(path, "w") as f:
            f.write("unchanged")
        os.chmod(path, 0o644)
        with self.assertRaises(totp.Stop) as error:
            self.add_phone(key)
        self.assertEqual(totp.TROUBLE, error.exception.code)
        with open(path) as f:
            self.assertEqual("unchanged", f.read())

    def test_shared_phone_vectors(self):
        with open(os.path.join(os.path.dirname(__file__), "phone-vectors.json")) as f:
            rows = json.load(f)
        self.assertEqual(6, len(rows))
        for r in rows:
            actual = totp.phone_mac(bytes(range(r["K"], r["K"] + 32)), r["purpose"], r["tool_id"],
                                    r["phone"], r["key"], r["at"], r["decisions"])
            self.assertEqual(r["mac"], actual)

    def test_pair_requires_both_keys_and_the_right_purpose(self):
        key = self.set_up()["key"]
        pair = self.add_phone(key)
        self.assertEqual({"v", "tool_id", "phone", "routine", "override", "expires"}, set(pair))
        self.assertEqual(self.now + 600, pair["expires"])
        self.assertNotEqual(pair["routine"], pair["override"])
        for which in ("routine", "override"):
            self.assertEqual(32, len(totp.base64.b64decode(pair[which], validate=True)))
        self.assertEqual([], self.phone("list")["phones"])
        self.stopped(totp.GONE, "phone-verify", "-", typed=self.verify(pair))
        self.stopped(totp.WRONG, "phone-add", "-",
                     typed=json.dumps(dict(v=1, tool_id=self.queue_id, code=self.code(key), name="second")))
        bad = self.both(pair)
        bad["override"] = self.proof(pair, "override", "test")
        self.stopped(totp.WRONG, "phone-confirm", "-", typed=json.dumps(dict(tool_id=self.queue_id, **bad)))
        self.assertEqual([], self.phone("list")["phones"])
        self.phone("confirm", **self.both(pair))
        self.assertEqual([dict(name="Sample phone", phone=pair["phone"], created=self.now)], self.phone("list")["phones"])
        self.assertTrue(self.phone("test", **self.both(pair, "test"))["ok"])
        for which in ("routine", "override"):
            self.assertEqual(dict(v=1, ok=True), self.run_tool("phone-verify", "-", typed=self.verify(pair, which)))
        self.stopped(totp.GONE, "phone-confirm", "-", typed=json.dumps(dict(tool_id=self.queue_id, **self.both(pair))))

    def test_expiry_and_per_installation_pairing(self):
        key = self.set_up()["key"]
        expired = self.add_phone(key)
        self.now += 600
        self.stopped(totp.GONE, "phone-confirm", "-", typed=json.dumps(dict(tool_id=self.queue_id, **self.both(expired))))
        pair = self.add_phone(key)
        self.phone("confirm", **self.both(pair))
        with mock.patch.object(self, "queue_id", "02" * 16):
            self.assertEqual([], self.phone("list")["phones"])
            self.stopped(totp.GONE, "phone-verify", "-", typed=self.verify(pair))
            self.phone("remove", v=1, phone=pair["phone"])
        self.assertEqual(1, len(self.phone("list")["phones"]))
        self.now += 90
        second = self.add_phone(key)
        self.phone("confirm", **self.both(second))
        for _ in range(2):
            self.phone("remove", v=1, phone=pair["phone"])
        self.stopped(totp.GONE, "phone-verify", "-", typed=self.verify(pair))
        self.assertTrue(self.run_tool("phone-verify", "-", typed=self.verify(second))["ok"])
        self.now += 90
        replacement = self.run_tool("replace", typed=self.code(key))
        self.run_tool("confirm", replacement["id"], typed=self.code(replacement["key"]))
        self.assertEqual([], self.phone("list")["phones"])
        self.stopped(totp.GONE, "phone-verify", "-", typed=self.verify(second))

    def test_clock_error_only_for_a_valid_mac_and_wrong_mac_counts_toward_code_lock(self):
        key = self.set_up()["key"]
        pair = self.add_phone(key)
        self.phone("confirm", **self.both(pair))
        for offset in (-120, 120):
            self.assertTrue(self.run_tool("phone-verify", "-", typed=self.verify(pair, offset=offset))["ok"])
        for offset in (-121, 121):
            self.stopped(8, "phone-verify", "-", typed=self.verify(pair, offset=offset))
        self.assertEqual([], self.saved()["wrong"])
        for i in range(5):
            bad = json.loads(self.verify(pair, offset=121))
            bad["decisions"].reverse()
            self.stopped(totp.WRONG, "phone-verify", "-", typed=json.dumps(bad))
        self.stopped(totp.LOCKED, "phone-verify", "-", typed=self.verify(pair))
        self.now += 90
        self.stopped(totp.LOCKED, "check", typed=self.code(key))

    def test_phone_commands_require_ssh_and_strict_json(self):
        pair = self.add_phone(self.set_up()["key"])
        self.phone("confirm", **self.both(pair))
        good = self.verify(pair)
        for name in ("add", "confirm", "test", "remove", "list", "verify"):
            self.stopped(totp.LOGIN, "phone-" + name, "--json" if name == "list" else "-", typed=good, env={})
        for bad in (good + "\n{}", good.replace('"v": 1', '"v": 1, "v": 1'), good.replace('"v": 1', '"v": true'),
                    good.replace('"v": 1', '"v": 1, "x": 0'), good.replace('Q-2', 'Q-1'), good.replace('"yes"', '"allow"')):
            self.stopped(totp.USAGE, "phone-verify", "-", typed=bad)

    def test_as_a_program(self):
        # The real file's main(), with the made-up home put in.
        start = ("import importlib.machinery as m, importlib.util as u, sys\nl = m.SourceFileLoader('t', sys.argv[1])\n"
                 "t = u.module_from_spec(u.spec_from_loader('t', l)); l.exec_module(t)\n"
                 "home = sys.argv[2]; t.home = lambda: home; sys.argv = sys.argv[2:]; sys.exit(t.main())")

        def go(*args):
            return subprocess.run([sys.executable, "-I", "-B", "-c", start, TOOL, self.home.name, *args], input="", capture_output=True, text=True,
                                  env={"HERDR_PANE_ID": "1"})
        self.assertEqual((0, '{"v": 1, "code": "none"}\n'), (go("status", "--json").returncode, go("status", "--json").stdout))
        self.assertEqual(2, go("show-key").returncode)
        with open(os.path.join(self.home.name, ".local/state/user-totp/state.json"), "w") as f:
            f.write("SECRET")
        os.chmod(f.name, 0o600)
        broken = go("status")
        self.assertEqual((1, ""), (broken.returncode, broken.stdout))
        self.assertNotIn("SECRET", broken.stderr)
        os.unlink(f.name)
        refused = go("create")
        self.assertEqual((5, ""), (refused.returncode, refused.stdout))


if __name__ == "__main__":
    unittest.main()
