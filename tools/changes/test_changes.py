"""The program behind the Changes screen (app/src/main/assets/changes.py), run on real Git folders."""
import base64
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unittest

PROGRAM = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "assets", "changes.py")


def b64(raw):
    return base64.b64encode(raw).decode()


class Folder(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = os.path.realpath(tmp.name)
        self.home = os.path.join(self.base, "home")
        os.mkdir(self.home)
        self.env = {"PATH": os.environ["PATH"], "HOME": self.home, "GIT_CONFIG_NOSYSTEM": "1",
                    "GIT_AUTHOR_NAME": "Dev", "GIT_AUTHOR_EMAIL": "dev@example.com",
                    "GIT_COMMITTER_NAME": "Dev", "GIT_COMMITTER_EMAIL": "dev@example.com"}
        self.dir = self.repo("work")

    def repo(self, name):
        path = os.path.join(self.base, name)
        os.mkdir(path)
        self.git("init", "-q", "-b", "main", at=path)
        return path

    def git(self, *args, at=None, **env):
        return subprocess.run(["git", "-c", "protocol.file.allow=always", *args], cwd=at or self.dir, env=dict(self.env, **env),
                              check=True, stdin=subprocess.DEVNULL, capture_output=True).stdout

    def write(self, name, text, at=None):
        path = os.path.join(os.fsencode(at or self.dir), os.fsencode(name))
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(text if isinstance(text, bytes) else text.encode())
        return path

    def commit(self, at=None):
        self.git("add", "-A", at=at)
        self.git("commit", "-q", "-m", "start", at=at)

    def ask(self, mode, cwd=None, **more):
        r = subprocess.run([sys.executable, "-I", PROGRAM, mode, json.dumps(dict(more, cwd=cwd or self.dir))],
                           env=self.env, stdin=subprocess.DEVNULL, capture_output=True, timeout=60)
        self.assertEqual(b"", r.stderr)
        return json.loads(r.stdout)

    def list(self, cwd=None):
        r = self.ask("list", cwd)
        self.assertTrue(r["ok"], r)
        return r

    def diff(self, f, cwd=None):
        return self.ask("diff", cwd, **{k: f[k] for k in ("id", "part", "from", "repo") if k in f})

    def one(self, part, path, r=None):
        r = r or self.list()
        found = [f for f in r["files"] if f["part"] == part and f["path"] == path]
        self.assertEqual(1, len(found), r)
        return found[0]


class Listing(Folder):
    def test_staged_changed_and_new_files_with_their_line_counts(self):
        self.write("a.txt", "1\n2\n3\n")
        self.write("both.txt", "x\n")
        self.commit()
        self.write("a.txt", "1\ntwo\n3\n4\n")
        self.write("both.txt", "x\ny\n")
        self.git("add", "both.txt")
        self.write("both.txt", "y\n")
        self.write("new.txt", "1\n2")
        r = self.list()
        self.assertEqual("main", r["branch"])
        self.assertEqual(self.dir, r["root"])
        self.assertEqual([("staged", "both.txt", 1, 0), ("changed", "a.txt", 2, 1), ("changed", "both.txt", 0, 1), ("untracked", "new.txt", 2, 0)],
                         [(f["part"], f["path"], f["add"], f["del"]) for f in r["files"]])
        self.assertFalse(r["more"])

    def test_a_clean_folder(self):
        self.write("a", "1")
        self.commit()
        self.assertEqual([], self.list()["files"])

    def test_no_commits_yet(self):
        self.write("a.txt", "1\n")
        self.write("b.txt", "1\n")
        self.git("add", "a.txt")
        r = self.list()
        self.assertEqual(("", "main"), (r["commit"], r["branch"]))
        self.assertEqual(1, self.one("staged", "a.txt", r)["add"])
        self.one("untracked", "b.txt", r)
        self.assertEqual([["@", 0, 0, "@@ -0,0 +1 @@"], ["+", 0, 1, "1"]], self.diff(self.one("staged", "a.txt"))["lines"])

    def test_not_a_git_folder_and_no_folder(self):
        r = self.ask("list", self.home)
        self.assertEqual((False, "This folder is not a Git repository, so there is no list of changes."), (r["ok"], r["why"]))
        self.assertIn("not there any more", self.ask("list", self.base + "/gone")["why"])
        self.git("init", "-q", "--bare", os.path.join(self.base, "bare"))
        self.assertIn("no files of its own", self.ask("list", self.base + "/bare")["why"])

    def test_names_with_spaces_line_breaks_quotes_and_broken_bytes(self):
        names = (b"a b.txt", b"line\nbreak.txt", b'q"uote\t.txt', b"bad\xff.txt", b"-n", b":(top)x", b"*")
        for name in names:
            self.write(name, "old\n")
        self.commit()
        for name in names:
            self.write(name, "new\n")
        self.write(b"new\nfile", "z\n")
        r = self.list()
        self.assertEqual({"a b.txt", "line\\nbreak.txt", 'q"uote\\t.txt', "bad\\xff.txt", "-n", ":(top)x", "*", "new\\nfile"},
                         {f["path"] for f in r["files"]})
        for f in r["files"]:
            want = [["+", 0, 1, "z"]] if f["part"] == "untracked" else [["@", 0, 0, "@@ -1 +1 @@"], ["-", 1, 0, "old"], ["+", 0, 1, "new"]]
            self.assertEqual(want, self.diff(f)["lines"], f)

    def test_a_staged_rename_with_a_later_edit(self):
        self.write("old name.txt", "".join("%d\n" % i for i in range(20)))
        self.commit()
        self.git("mv", "old name.txt", "new name.txt")
        self.write("new name.txt", "".join("%d\n" % i for i in range(21)))
        f = self.one("staged", "new name.txt")
        self.assertEqual(("R", "old name.txt", 0, 0), (f["code"], f["was"], f["add"], f["del"]))
        self.assertEqual([], self.diff(f)["lines"])
        self.assertEqual(1, self.one("changed", "new name.txt")["add"])

    def test_binary_deleted_mode_and_empty_files(self):
        self.write("b.bin", b"\0\1")
        self.write("gone.txt", "1\n")
        run = self.write("run.sh", "x\n")
        self.commit()
        self.write("b.bin", b"\0\2")
        os.remove(os.path.join(self.dir, "gone.txt"))
        os.chmod(run, 0o755)
        self.write("n.bin", b"\0")
        self.write("empty", "")
        r = self.list()
        for f in (self.one("changed", "b.bin", r), self.one("untracked", "n.bin", r)):
            self.assertEqual("binary", f["kind"])
            self.assertTrue(self.diff(f)["binary"])
        gone = self.one("changed", "gone.txt", r)
        self.assertEqual(("D", 1), (gone["code"], gone["del"]))
        d = self.diff(self.one("changed", "run.sh", r))
        self.assertEqual(("100644", "100755", []), (d["mode_old"], d["mode_new"], d["lines"]))
        self.assertEqual([], self.diff(self.one("untracked", "empty", r))["lines"])

    def test_a_conflict(self):
        self.write("a", "1\n")
        self.commit()
        self.git("checkout", "-q", "-b", "side")
        self.write("a", "side\n")
        self.commit()
        self.git("checkout", "-q", "main")
        self.write("a", "main\n")
        self.commit()
        with self.assertRaises(subprocess.CalledProcessError):
            self.git("merge", "side")
        self.assertIn(["+", 0, 4, "side"], self.diff(self.one("conflict", "a"))["lines"])

    def test_from_a_folder_inside_and_from_a_worktree(self):
        self.write("sub/a", "1\n")
        self.write("b", "1\n")
        self.commit()
        self.write("b", "2\n")
        self.assertEqual(["b"], [f["path"] for f in self.list(self.dir + "/sub")["files"]])
        tree = os.path.join(self.base, "tree")
        self.git("worktree", "add", "-q", "-b", "other", tree)
        self.write("sub/a", "2\n", at=tree)
        r = self.list(tree)
        self.assertEqual((tree, "other", ["sub/a"]), (r["root"], r["branch"], [f["path"] for f in r["files"]]))
        self.assertEqual(3, len(self.diff(r["files"][0], tree)["lines"]))

    def test_changes_inside_a_submodule(self):
        lib = self.repo("lib")
        self.write("l.txt", "1\n", at=lib)
        self.commit(at=lib)
        self.git("submodule", "--quiet", "add", lib, "deps/lib")
        self.commit()
        inside = os.path.join(self.dir, "deps/lib")
        self.write("l.txt", "2\n", at=inside)
        f = self.one("changed", "deps/lib/l.txt")
        self.assertEqual((1, 1), (f["add"], f["del"]))
        self.assertEqual(["+", 0, 1, "2"], self.diff(f)["lines"][-1])
        self.commit(at=inside)
        r = self.list()
        self.assertEqual([("deps/lib", "submodule")], [(f["path"], f["kind"]) for f in r["files"]])
        self.assertIn("Subproject commit", self.diff(r["files"][0])["lines"][-1][3])

    def test_another_repository_and_a_link(self):
        self.write("a", "1\n")
        self.commit()
        inner = os.path.join(self.dir, "inner")
        os.mkdir(inner)
        self.git("init", "-q", at=inner)
        self.write("x", "1", at=inner)
        os.symlink(self.home, os.path.join(self.dir, "ln"))
        r = self.list()
        f = self.one("untracked", "inner/", r)
        self.assertEqual("repo", f["kind"])
        self.assertIn("another Git repository", self.diff(f)["why"])
        self.assertEqual("Link to " + self.home, self.diff(self.one("untracked", "ln", r))["lines"][0][3])


class Bounds(Folder):
    def test_a_huge_diff_says_that_it_is_cut(self):
        self.write("a", "")
        self.commit()
        self.write("a", "".join("line %d\n" % i for i in range(9000)))
        self.write("new", "x\n" * 9000)
        r = self.list()
        for part, path in (("changed", "a"), ("untracked", "new")):
            f = self.one(part, path, r)
            d = self.diff(f)
            self.assertEqual((9000, 3000, True), (f["add"], len(d["lines"]), d["cut"]))
        self.write("a", "y" * 2_000_000)
        self.assertTrue(self.diff(self.one("changed", "a"))["cut"])
        self.write("a", "y" * 5000 + "\n")
        d = self.diff(self.one("changed", "a"))
        self.assertTrue(d["lines"][-1][3].endswith(" […]"))
        self.assertLess(len(json.dumps(d)), 5000)

    def test_many_files_say_that_there_are_more(self):
        for i in range(1100):
            self.write("n%04d" % i, "1\n")
        r = self.list()
        self.assertEqual((1000, True), (len(r["files"]), r["more"]))

    def test_a_line_can_not_be_turned_round(self):
        self.write("a", "x\u202ey\x1b[31m\r\n")
        self.assertEqual("x\\u202ey\\u001b[31m", self.diff(self.one("untracked", "a"))["lines"][0][3])


class Outside(Folder):
    def test_a_path_outside_is_refused(self):
        self.write("a", "1")
        self.write("other", "marker", at=self.home)
        os.symlink(self.home, os.path.join(self.dir, "ln"))
        for raw in (b"../other", b"/other", b"ln/other", b"a\0b", b""):
            self.assertFalse(self.ask("diff", id=b64(raw), part="untracked")["ok"], raw)
        self.assertFalse(self.ask("diff", id=b64(b"other"), part="untracked", repo=b64(b"ln"))["ok"])


class ReadOnly(Folder):
    def state(self):
        seen = {}
        for top, _, files in os.walk(self.dir):
            for name in files:
                path = os.path.join(top, name)
                about = os.lstat(path)
                with open(path, "rb") as f:
                    seen[path] = (about.st_mtime_ns, about.st_ino, hashlib.sha256(f.read()).hexdigest())
        return seen

    def test_no_program_of_the_folder_runs_and_nothing_changes(self):
        mark = os.path.join(self.base, "ran")
        bad = self.write("bad.sh", "#!/bin/sh\necho \"$0 $*\" >> '%s'\ncat\n" % mark, at=self.home).decode()
        os.chmod(bad, 0o755)
        lib = self.repo("lib")
        self.write("s.txt", "1\n", at=lib)
        self.commit(at=lib)
        self.write("a.txt", "1\n")
        self.write("same.txt", "1\n")
        self.write(".gitattributes", "*.txt filter=evil.one diff=evil\n")
        self.git("submodule", "--quiet", "add", lib, "lib")
        self.commit()
        inside = os.path.join(self.dir, "lib")
        self.write(".gitattributes", "*.txt filter=evil\n", at=inside)
        for at in (self.dir, inside):
            for key, value in (("filter.evil.one.clean", bad), ("filter.evil.one.process", bad), ("filter.evil.one.required", "true"),
                               ("filter.evil.clean", bad), ("filter.evil.required", "true"), ("diff.evil.textconv", bad),
                               ("diff.evil.command", bad), ("diff.external", bad), ("core.fsmonitor", bad), ("core.pager", bad),
                               ("pager.diff", bad), ("pager.status", bad), ("core.hooksPath", self.home), ("diff.orderFile", self.home + "/none"),
                               ("color.ui", "always"), ("diff.noprefix", "true"), ("status.submoduleSummary", "true"),
                               ("diff.submodule", "log"), ("log.showSignature", "true"), ("gpg.program", bad), ("core.sshCommand", bad)):
                self.git("config", key, value, at=at)
        os.symlink(bad, os.path.join(self.home, "post-index-change"))
        self.write("a.txt", "2\n")
        self.write("s.txt", "2\n", at=inside)
        os.utime(os.path.join(self.dir, "same.txt"), (1, 1))
        if os.path.exists(mark):
            os.remove(mark)
        before = self.state()
        r = self.list()
        self.assertTrue(self.one("changed", "a.txt", r)["filter"])
        for f in r["files"]:
            self.assertTrue(self.diff(f)["ok"], f)
        self.assertEqual(["-", "+"], [x[0] for x in self.diff(self.one("changed", "a.txt", r))["lines"][1:]])
        self.one("changed", "lib/s.txt", r)
        self.assertFalse(os.path.exists(mark), "a program of the folder ran")
        self.assertEqual(before, self.state())
        # The same folder read plainly does run it, so the trap works.
        self.git("-c", "diff.orderFile=/dev/null", "-c", "filter.evil.one.required=false", "status")
        self.assertTrue(os.path.exists(mark))

    def test_a_filter_that_can_not_be_turned_off_stops_the_read(self):
        self.write("a", "1")
        with open(os.path.join(self.dir, ".git", "config"), "a") as f:
            f.write('[filter "a=b"]\n\tclean = false\n')
        self.assertIn("can't turn off", self.ask("list")["why"])

    def test_no_download_from_a_partial_clone(self):
        far, near = self.repo("far"), os.path.join(self.base, "near")
        self.write("a", "1\n", at=far)
        self.commit(at=far)
        self.git("config", "uploadpack.allowFilter", "true", at=far)
        self.git("clone", "-q", "--no-checkout", "--filter=blob:none", "file://" + far, near)
        self.git("reset", "-q", at=near)
        self.write("a", "2\n", at=near)
        objects = os.path.join(near, ".git", "objects")
        before = sorted((top, tuple(sorted(files))) for top, _, files in os.walk(objects))
        self.ask("list", near)
        self.ask("diff", near, id=b64(b"a"), part="changed")
        self.assertEqual(before, sorted((top, tuple(sorted(files))) for top, _, files in os.walk(objects)))


if __name__ == "__main__":
    unittest.main()
