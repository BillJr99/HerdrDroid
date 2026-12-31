"""The program behind "Undo to here" (app/src/main/assets/checkpoint.py), on real git repositories made for each test."""
import hashlib
import json
import os
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest

PROGRAM = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "assets", "checkpoint.py")
REFS = "refs/herdrdroid/checkpoints/"


class Repository(unittest.TestCase):
    """A repository of its own for each test."""

    def setUp(self):
        self.tmp = os.path.realpath(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.home = os.path.join(self.tmp, "home")
        os.mkdir(self.home)
        self.env = {"PATH": os.environ["PATH"], "HOME": self.home, "GIT_CONFIG_NOSYSTEM": "1",
                    "GIT_AUTHOR_NAME": "A", "GIT_AUTHOR_EMAIL": "a@example.com",
                    "GIT_COMMITTER_NAME": "A", "GIT_COMMITTER_EMAIL": "a@example.com"}
        self.root = os.path.join(self.tmp, "repo")
        self.git("init", "-q", "-b", "main", self.root, cwd=self.tmp)

    # -- helpers

    def git(self, *args, cwd=None, ok=True):
        p = subprocess.run(["git"] + list(args), cwd=cwd or self.root, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if ok:
            self.assertEqual(0, p.returncode, p.stderr)
        return p.stdout.decode("utf-8", "surrogateescape")

    def path(self, name):
        return os.path.join(self.root, name)

    def write(self, name, text="x\n", mode=None):
        full = self.path(name)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "wb") as f:
            f.write(text if isinstance(text, bytes) else text.encode())
        if mode is not None:
            os.chmod(full, mode)

    def read(self, name):
        with open(self.path(name), "rb") as f:
            return f.read().decode()

    def there(self, name):
        return os.path.lexists(self.path(name))

    def commit(self, text="c"):
        self.git("add", "-A")
        self.git("commit", "-q", "-m", text)
        return self.git("rev-parse", "HEAD").strip()

    def run_it(self, op, folder=None, **ask):
        ask.update(op=op, folder=folder or self.root)
        ask.setdefault("limit", 30)
        # As over SSH: without the variables that point git at a repository.
        env = {k: v for k, v in self.env.items() if not k.startswith("GIT_")}
        p = subprocess.run([sys.executable, "-I", PROGRAM, json.dumps(ask)], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(b"", p.stderr)
        self.assertEqual(0, p.returncode)
        return json.loads(p.stdout.decode())

    def make(self, folder=None):
        r = self.run_it("make", folder)
        self.assertTrue(r["ok"], r)
        return r["id"]

    def look(self, name, folder=None):
        r = self.run_it("look", folder, id=name)
        self.assertTrue(r["ok"], r)
        return r

    def undo(self, name, folder=None, clean=True):
        r = self.run_it("undo", folder, id=name, plan=self.look(name, folder)["plan"])
        self.assertTrue(r["ok"], r)
        if clean:
            self.assertEqual([], r["failed"])
        return r

    def refs(self, where=REFS):
        return self.git("for-each-ref", "--format=%(refname)", where).split()

    def left(self, look):
        return dict(map(tuple, look["left"]["names"]))

    def kept(self, name):
        ref = [r for r in self.refs() if r.endswith("/" + name)][0]
        return self.git("ls-tree", "-r", "-z", "--name-only", ref + ":files").split("\0")[:-1]

    def everything_git_has(self):
        """What an undo must never touch: HEAD, branches, tags, the stash, reflogs, the index, config and hooks."""
        out = {}
        for folder, _, names in os.walk(self.path(".git")):
            for n in names:
                full = os.path.join(folder, n)
                rel = os.path.relpath(full, self.path(".git"))
                if rel.startswith(("objects/", "herdrdroid/", "refs/herdrdroid/")):
                    continue
                with open(full, "rb") as f:
                    out[rel] = f.read()
        return out


class Checkpoint(Repository):
    # -- going back

    def test_changed_deleted_and_new_files(self):
        self.write("a", "one\n")
        self.write("d/gone", "gone\n")
        self.commit()
        self.write("untracked", "mine\n")
        name = self.make()
        self.write("a", "two\n")
        self.write("untracked", "changed\n")
        shutil.rmtree(self.path("d"))
        self.write("new/deep/file", "new\n")
        look = self.look(name)
        self.assertEqual(["a", "untracked"], look["changed"]["names"])
        self.assertEqual(["d/gone"], look["deleted"]["names"])
        self.assertEqual({"n": 1, "names": ["new/deep/file"]}, look["new"])
        self.assertEqual("two\n", self.read("a"), "looking changes nothing")
        r = self.undo(name)
        self.assertEqual((3, 1), (r["restored"], r["removed"]))
        self.assertEqual(("one\n", "mine\n", "gone\n"), (self.read("a"), self.read("untracked"), self.read("d/gone")))
        self.assertFalse(self.there("new"))

    def test_lfs_working_bytes_are_restored_without_changing_the_pointer(self):
        # Simulate an LFS checkout without a local LFS installation or a network fetch.
        data = b"original\x00\xff\r\n"
        pointer = ("version https://git-lfs.github.com/spec/v1\n"
                   f"oid sha256:{hashlib.sha256(data).hexdigest()}\nsize {len(data)}\n")
        self.write(".gitattributes", "*.bin filter=lfs diff=lfs merge=lfs -text\n")
        self.write("asset.bin", pointer)
        self.commit()
        self.write("asset.bin", data)
        index = self.git("ls-files", "--stage", "asset.bin")
        name = self.make()
        self.write("asset.bin", b"replacement")
        self.undo(name)
        with open(self.path("asset.bin"), "rb") as f:
            self.assertEqual(data, f.read())
        self.assertEqual(index, self.git("ls-files", "--stage", "asset.bin"))
        self.assertEqual(pointer, self.git("show", ":asset.bin"))
        self.assertEqual(pointer, self.git("show", "HEAD:asset.bin"))

    def test_undo_the_undo(self):
        self.write("a", "one\n")
        self.commit()
        name = self.make()
        self.write("a", "two\n")
        self.write("new", "new\n")
        before = self.undo(name)["before"]
        self.assertEqual("one\n", self.read("a"))
        self.undo(before)
        self.assertEqual(("two\n", "new\n"), (self.read("a"), self.read("new")))

    def test_nothing_of_git_changes(self):
        self.write("a", "one\n")
        self.commit()
        self.write("a", "stashed\n")
        self.git("stash")
        self.write("a", "staged\n")
        self.git("add", "a")
        self.git("tag", "t")
        self.git("config", "core.logAllRefUpdates", "always")
        self.git("config", "core.splitIndex", "false")
        self.write(".git/hooks/post-commit", "#!/bin/sh\n", 0o755)
        was = self.everything_git_has()
        name = self.make()
        self.write("a", "two\n")
        self.write("b", "b\n")
        self.undo(self.undo(name)["before"])
        self.assertEqual(was, self.everything_git_has())
        self.assertEqual("staged\n", self.git("show", ":a"))

    def test_beside_a_git_that_holds_the_index_lock(self):
        self.write("a", "one\n")
        self.commit()
        self.write(".git/index.lock", "")
        name = self.make()
        self.write("a", "two\n")
        self.undo(name)
        self.assertEqual("one\n", self.read("a"))
        self.assertTrue(self.there(".git/index.lock"))

    def test_while_the_agent_commits(self):
        for i in range(40):
            self.write("f%d" % i, "0\n")
        self.commit()
        script = "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do echo $i > f1; git add -A && git commit -q -m c$i || exit 1; done"
        agent = subprocess.Popen(["sh", "-c", script], cwd=self.root, env=self.env, stderr=subprocess.PIPE)
        made = 0
        while agent.poll() is None:
            made += self.run_it("make")["ok"]
        self.assertEqual((0, b""), (agent.returncode, agent.communicate()[1]))
        self.assertGreater(made, 0)
        self.assertEqual("13", self.git("rev-list", "--count", "HEAD").strip())
        self.git("fsck", "--strict")

    def test_commits_made_since_stay(self):
        self.write("a", "one\n")
        self.commit()
        name = self.make()
        self.write("a", "two\n")
        self.write("b", "b\n")
        head = self.commit()
        look = self.look(name)
        self.assertEqual((1, False), (look["commits"], look["moved"]))
        self.undo(name)
        self.assertEqual(head, self.git("rev-parse", "HEAD").strip())
        self.assertEqual("one\n", self.read("a"))
        self.assertFalse(self.there("b"))
        self.git("checkout", "-q", "-f", "-b", "other")
        self.assertTrue(self.look(name)["moved"])

    def test_no_commit_yet(self):
        self.write("a", "one\n")
        name = self.make()
        self.write("a", "two\n")
        self.commit()
        self.assertEqual(1, self.look(name)["commits"])
        self.undo(name)
        self.assertEqual("one\n", self.read("a"))

    def test_an_empty_repository(self):
        name = self.make()
        self.write("a")
        self.undo(name)
        self.assertFalse(self.there("a"))

    # -- what is not kept, and never touched (secrets: test_checkpoint_secrets.py)

    def test_ignored_files_stay_also_when_the_rules_change(self):
        self.write(".gitignore", "build/\n*.log\n")
        self.write("build/out", "1\n")
        self.write("x.log", "1\n")
        self.write("later", "1\n")
        self.commit()
        name = self.make()
        self.assertEqual([".gitignore", "later"], self.kept(name))
        # No longer ignored: it was there before, so it is not "new". The other is ignored only now.
        self.write(".gitignore", "later\n")
        self.write("build/out", "2\n")
        self.write("later", "2\n")
        look = self.look(name)
        self.assertEqual([[], [".gitignore", "later"]], [look["new"]["names"], look["changed"]["names"]])
        before = self.undo(name)["before"]
        self.assertEqual(("2\n", "1\n", "1\n"), (self.read("build/out"), self.read("x.log"), self.read("later")))
        self.undo(before)
        self.assertEqual("2\n", self.read("later"))

    def test_large_files(self):
        self.write("big", b"\0" * (20 * 1024 * 1024 + 1))
        self.write("grows", "small\n")
        name = self.make()
        self.assertEqual(["grows"], self.kept(name))
        self.write("big", "small now\n")
        self.write("grows", b"\0" * (20 * 1024 * 1024 + 1))
        look = self.look(name)
        self.assertEqual({"big": "larger than 20 MB", "grows": "larger than 20 MB"}, self.left(look))
        self.assertEqual([0, 0, 0], [look[k]["n"] for k in ("changed", "deleted", "new")])
        self.undo(name)
        self.assertEqual("small now\n", self.read("big"))
        self.assertGreater(os.path.getsize(self.path("grows")), 1000)

    def test_submodules_and_other_repositories(self):
        other = os.path.join(self.tmp, "other")
        self.git("init", "-q", other, cwd=self.tmp)
        with open(other + "/f", "w") as f:
            f.write("1\n")
        self.git("add", "f", cwd=other)
        self.git("commit", "-q", "-m", "c", cwd=other)
        self.git("-c", "protocol.file.allow=always", "submodule", "--quiet", "add", other, "sub")
        self.git("clone", "-q", other, self.path("inner"))
        self.write("a", "one\n")
        self.git("add", "a")
        self.git("commit", "-q", "-m", "c")
        name = self.make()
        self.write("sub/f", "2\n")
        self.write("inner/f", "2\n")
        self.write("inner/new", "2\n")
        self.write("a", "two\n")
        look = self.look(name)
        self.assertEqual({"sub/": "another git repository", "inner/": "another git repository"}, self.left(look))
        self.assertEqual((["a"], 0), (look["changed"]["names"], look["new"]["n"]))
        shutil.rmtree(self.path("inner/.git"))
        self.assertEqual(0, self.look(name)["new"]["n"], "they were there before")
        self.undo(name)
        self.assertEqual(("one\n", "2\n", "2\n", "2\n"), (self.read("a"), self.read("sub/f"), self.read("inner/f"), self.read("inner/new")))

    def test_a_folder_that_became_a_repository(self):
        self.write("d/f", "1\n")
        self.commit()
        name = self.make()
        self.git("init", "-q", self.path("d"))
        self.write("d/f", "2\n")
        self.assertIn("d/", self.left(self.look(name)))
        self.undo(name)
        self.assertEqual("2\n", self.read("d/f"))

    # -- kinds of files

    def test_links_modes_and_odd_names(self):
        odd = ["with space", "new\nline", "quote\"d", "back\\slash", "tab\there", "\u00fcml\u00e4ut", "bad\udcff", "-dash", ":(top)x", "*"]
        for n in odd:
            with open(os.fsencode(self.path(n)), "w") as f:
                f.write("1\n")
        self.write("run.sh", "#!/bin/sh\n", 0o755)
        self.write("private", "1\n", 0o600)
        os.symlink("with space", self.path("link"))
        os.symlink("/nowhere", self.path("broken"))
        name = self.make()
        self.assertEqual(sorted(odd + ["run.sh", "private", "link", "broken"]), sorted(self.kept(name)))
        for n in odd:
            with open(os.fsencode(self.path(n)), "w") as f:
                f.write("2\n")
        os.chmod(self.path("run.sh"), 0o644)
        for n in ("private", "link", "broken"):
            os.unlink(self.path(n))
        self.write("link", "a file now\n")
        self.undo(name)
        for n in odd:
            with open(os.fsencode(self.path(n))) as f:
                self.assertEqual("1\n", f.read())
        self.assertEqual(0o755, stat.S_IMODE(os.stat(self.path("run.sh")).st_mode))
        self.assertEqual(0o600, stat.S_IMODE(os.stat(self.path("private")).st_mode))
        self.assertEqual(("with space", "/nowhere"), (os.readlink(self.path("link")), os.readlink(self.path("broken"))))

    def test_a_link_in_place_of_a_folder_is_not_followed(self):
        outside = os.path.join(self.tmp, "outside")
        os.mkdir(outside)
        with open(outside + "/f", "w") as f:
            f.write("not ours\n")
        self.write("d/f", "1\n")
        self.commit()
        name = self.make()
        shutil.rmtree(self.path("d"))
        os.symlink(outside, self.path("d"))
        self.undo(name)
        self.assertEqual("1\n", self.read("d/f"))
        self.assertFalse(os.path.islink(self.path("d")))
        with open(outside + "/f") as f:
            self.assertEqual("not ours\n", f.read())

    def test_a_file_and_a_folder_change_places(self):
        self.write("a", "file\n")
        self.write("b/c", "in folder\n")
        name = self.make()
        os.unlink(self.path("a"))
        self.write("a/x/y")
        shutil.rmtree(self.path("b"))
        self.write("b", "file now\n")
        self.undo(name)
        self.assertEqual(("file\n", "in folder\n"), (self.read("a"), self.read("b/c")))

    def test_an_unreadable_file_is_named(self):
        self.write("a", "1\n")
        self.write("m", "1\n", 0)
        self.write("z", "1\n")
        if os.access(self.path("m"), os.R_OK):
            self.skipTest("root reads everything")
        name = self.make()
        self.assertEqual(["a", "z"], self.kept(name))
        self.assertEqual({"m": "couldn't be read"}, self.left(self.look(name)))
        os.chmod(self.path("m"), 0o644)
        self.assertEqual(0, self.look(name)["new"]["n"])

    # -- the repository's own programs

    def test_no_program_of_the_repository_runs(self):
        mark = os.path.join(self.tmp, "ran")
        trap = "sh -c 'echo x >> %s; cat'" % mark
        self.write("a.txt", "one\n")
        self.commit()
        self.write(".gitattributes", "*.txt filter=f diff=f text eol=crlf\n")
        for key in ("filter.f.clean", "filter.f.smudge", "filter.f.process", "diff.f.textconv", "diff.f.command", "core.fsmonitor",
                    "core.pager", "core.sshCommand", "gpg.program", "core.editor"):
            self.git("config", key, trap)
        self.git("config", "filter.f.required", "true")
        self.git("config", "commit.gpgSign", "true")
        self.git("config", "log.showSignature", "true")
        hooks = os.path.join(self.tmp, "hooks")
        os.mkdir(hooks)
        for h in ("reference-transaction", "post-index-change", "pre-commit", "post-checkout", "fsmonitor-watchman"):
            with open(hooks + "/" + h, "w") as f:
                f.write("#!/bin/sh\necho hook >> %s\n" % mark)
            os.chmod(hooks + "/" + h, 0o755)
        self.git("config", "core.hooksPath", hooks)
        name = self.make()
        self.write("a.txt", "two\n")
        self.undo(name)
        self.assertEqual("one\n", self.read("a.txt"), "byte for byte, without the line ending rule")
        self.assertFalse(os.path.exists(mark))

    # -- repositories of other shapes

    def test_worktrees_have_their_own(self):
        self.write("a", "one\n")
        self.commit()
        tree = os.path.join(self.tmp, "tree")
        self.git("worktree", "add", "-q", tree)
        name = self.make(tree)
        with open(tree + "/a", "w") as f:
            f.write("two\n")
        self.write("a", "main changed\n")
        self.assertFalse(self.run_it("look", id=name)["ok"], "one folder's checkpoint is not the other's")
        self.undo(name, tree)
        with open(tree + "/a") as f:
            self.assertEqual("one\n", f.read())
        self.assertEqual("main changed\n", self.read("a"))
        self.git("worktree", "remove", tree)

    def test_a_folder_inside_the_repository(self):
        self.write("a", "one\n")
        self.write("in/b", "one\n")
        name = self.make(self.path("in"))
        self.write("a", "two\n")
        os.unlink(self.path("in/b"))
        self.write("in/c")
        self.undo(name, self.path("in"))
        self.assertEqual(("one\n", "one\n"), (self.read("a"), self.read("in/b")))
        os.mkdir(self.path("empty"))
        name = self.make(self.path("empty"))
        self.write("empty/new")
        self.undo(name, self.path("empty"))
        self.assertTrue(self.there("empty"), "the agent's own folder stays")

    def test_sparse_checkout(self):
        self.write("in/a", "one\n")
        self.write("out/b", "one\n")
        self.commit()
        self.git("sparse-checkout", "set", "in")
        self.assertFalse(self.there("out/b"))
        name = self.make()
        self.write("in/a", "two\n")
        look = self.look(name)
        self.assertEqual((1, 0, 0), (look["changed"]["n"], look["deleted"]["n"], look["new"]["n"]))
        self.undo(name)
        self.assertFalse(self.there("out/b"))
        self.git("sparse-checkout", "disable")
        self.assertEqual(0, self.look(name)["new"]["n"], "it came with the wider checkout")
        name = self.make()
        self.git("sparse-checkout", "set", "in")
        look = self.look(name)
        self.assertEqual((0, {"out/b": "outside the sparse checkout"}), (look["deleted"]["n"], self.left(look)))

    def test_assumed_unchanged_files_are_read(self):
        self.write("a", "one\n")
        self.commit()
        self.git("update-index", "--assume-unchanged", "a")
        self.write("a", "two\n")
        name = self.make()
        self.write("a", "three\n")
        self.undo(name)
        self.assertEqual("two\n", self.read("a"))

    def test_in_the_middle_of_a_merge(self):
        self.write("a", "one\n")
        self.commit()
        self.git("checkout", "-q", "-b", "x")
        self.write("a", "x\n")
        self.commit()
        self.git("checkout", "-q", "main")
        self.write("a", "main\n")
        self.commit()
        self.git("merge", "x", ok=False)
        conflict = self.read("a")
        self.assertIn("<<<<", conflict)
        name = self.make()
        self.write("a", "solved\n")
        self.undo(name)
        self.assertEqual(conflict, self.read("a"))
        self.assertEqual(3, len(self.git("ls-files", "-u").splitlines()))

    def test_places_without_a_checkpoint(self):
        plain = os.path.join(self.tmp, "plain")
        os.mkdir(plain)
        self.assertIn("not in a git repository", self.run_it("make", plain)["why"])
        self.assertIn("not there", self.run_it("make", self.tmp + "/none")["why"])
        self.assertIn("not a git work tree", self.run_it("make", self.path(".git"))["why"])
        self.write(".gitignore", "build/\n")
        os.mkdir(self.path("build"))
        self.assertIn("ignored", self.run_it("make", self.path("build"))["why"])
        self.git("init", "-q", self.home)
        self.assertIn("home folder", self.run_it("make", self.home)["why"])

    # -- safety of the undo itself

    def test_a_folder_that_changed_since_the_look(self):
        self.write("a", "one\n")
        name = self.make()
        self.write("a", "two\n")
        seen = self.look(name)["plan"]
        self.write("a", "three\n")
        r = self.run_it("undo", id=name, plan=seen)
        self.assertFalse(r["ok"])
        self.assertIn("changed since you looked", r["why"])
        self.assertEqual("three\n", self.read("a"))

    def test_a_missing_part_changes_nothing(self):
        self.write("a", "one\n")
        self.write("b", "one b\n")
        name = self.make()
        self.write("a", "two\n")
        self.write("b", "two b\n")
        plan = self.look(name)["plan"]
        sha = self.git("rev-parse", self.refs()[0] + ":files/b").strip()
        os.unlink(self.path(".git/objects/%s/%s" % (sha[:2], sha[2:])))
        r = self.run_it("undo", id=name, plan=plan)
        self.assertFalse(r["ok"])
        self.assertEqual(("two\n", "two b\n"), (self.read("a"), self.read("b")))

    def test_a_name_that_is_no_checkpoint(self):
        self.make()
        for bad in ("../../heads/main", "", "1-00000000", "*"):
            self.assertFalse(self.run_it("look", id=bad)["ok"], bad)

    # -- upkeep

    def test_the_same_state_is_kept_once(self):
        self.write("a")
        self.assertEqual(self.make(), self.make())
        self.assertEqual(1, len(self.refs()))

    def old(self, name, days):
        """Gives the checkpoint another time."""
        ref = [r for r in self.refs() if r.endswith(name)][0]
        self.env["GIT_COMMITTER_DATE"] = "%d +0000" % (time.time() - days * 86400)
        sha = self.git("commit-tree", "-m", "x", ref + "^{tree}").strip()
        del self.env["GIT_COMMITTER_DATE"]
        self.git("update-ref", ref, sha)

    def test_old_ones_go(self):
        self.write("a", "0\n")
        old = self.make()
        self.write("a", "1\n")
        young = self.make()
        self.old(old, 15)
        self.old(young, 13)
        self.write("a", "2\n")
        new = self.make()
        self.assertEqual({young, new}, {r.rpartition("/")[2] for r in self.refs()})

    def test_only_the_last_fifty_stay_and_the_one_in_use(self):
        self.write("a", "0\n")
        first = self.make()
        ref = self.refs()[0]
        for i in range(1, 50):
            self.write("a", "%d\n" % i)
            os.utime(self.path("a"), (i, i))
            tree = self.git("rev-parse", ref + "^{tree}").strip()
            self.git("update-ref", "%s/%d-%08x" % (ref.rpartition("/")[0], int(first.split("-")[0]) + i, i),
                     self.git("commit-tree", "-m", "x", tree).strip())
        self.assertEqual(50, len(self.refs()))
        self.write("a", "now\n")
        r = self.undo(first)
        left = {x.rpartition("/")[2] for x in self.refs()}
        self.assertIn(first, left)
        self.assertIn(r["before"], left)
        self.write("a", "again\n")
        self.make()
        self.assertEqual(50, len(self.refs()))

    def test_a_push_does_not_send_them(self):
        bare = os.path.join(self.tmp, "bare")
        self.git("init", "-q", "--bare", bare, cwd=self.tmp)
        self.git("remote", "add", "origin", bare)
        self.write("a")
        self.commit()
        self.make()
        for how in (["origin", "main"], ["--all", "origin"], ["--tags", "origin"], ["origin"]):
            self.git("-c", "push.default=current", "push", "-q", *how)
            self.assertEqual("", self.git("for-each-ref", "refs/herdrdroid", cwd=bare))
        self.git("push", "-q", "--mirror", "origin")
        self.assertNotEqual("", self.git("for-each-ref", "refs/herdrdroid", cwd=bare), "README says that a mirror push sends them")

    def test_git_may_drop_what_the_cache_still_names(self):
        self.write("a", "one\n")
        os.utime(self.path("a"), (1, 1))
        time.sleep(2.1)
        self.make()
        self.assertTrue(self.there(".git/herdrdroid/cache.json"))
        for r in self.refs():
            self.git("update-ref", "-d", r)
        self.git("gc", "-q", "--prune=now")
        name = self.make()
        self.write("a", "two\n")
        self.undo(name)
        self.assertEqual("one\n", self.read("a"))

    def test_a_large_folder_is_late_once(self):
        for i in range(6000):
            self.write("d%d/f%d" % (i % 60, i), "%d\n" % i)
        time.sleep(2.1)
        began = time.monotonic()
        r = self.run_it("make", limit=0.15)
        self.assertFalse(r["ok"])
        self.assertIn("next message", r["why"])
        self.assertLess(time.monotonic() - began, 5)
        self.assertEqual([], self.refs())
        until = time.monotonic() + 60
        while time.monotonic() < until and not self.there(".git/herdrdroid/cache.json"):
            time.sleep(0.1)
        r = self.run_it("make")
        self.assertTrue(r["ok"], r)
        print("6000 files, with what is known: %d ms" % r["ms"], file=sys.stderr)

    def test_nothing_is_left_lying_about(self):
        self.write("a", "one\n")
        os.symlink("a", self.path("l"))
        name = self.make()
        self.write("a", "two\n")
        self.undo(name)
        self.assertEqual({".git", "a", "l"}, set(os.listdir(self.root)))
        self.assertLessEqual(set(os.listdir(self.path(".git/herdrdroid"))), {"cache.json", "undo.lock"})


if __name__ == "__main__":
    unittest.main()
