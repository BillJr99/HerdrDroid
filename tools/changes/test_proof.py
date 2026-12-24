"""What Git shows under a finished turn (app/src/main/assets/changes.py proof), on real folders."""
import os
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_changes import Folder  # noqa: E402

BEFORE, START, NOW = 1_800_000_000, 1_800_000_100, 1_800_000_200


class Proof(Folder):
    def save(self, name, at=NOW, *args, author=None):
        self.write(name, name + str(at))
        self.git("add", "-A")
        return self.do(at, "commit", "-q", "-m", "Add " + name, *args, author=author)

    def do(self, at, *args, author=None):
        self.git(*args, GIT_COMMITTER_DATE="@%d +0000" % at, GIT_AUTHOR_DATE="@%d +0000" % (author or at))

    def proof(self, since=START, until=0):
        r = self.ask("proof", since=since * 1000, until=until * 1000)
        self.assertTrue(r["ok"], r)
        return r

    def names(self, r):
        return [c["subject"] for c in r["commits"]]

    def test_only_commits_of_the_turn_newest_first_and_the_files_left(self):
        self.save("old", BEFORE)
        self.save("one", START)
        self.save("two", NOW)
        self.write("two", "changed")
        self.write("new/a", "")
        self.write("new/b", "")
        r = self.proof()
        self.assertEqual(["Add two", "Add one"], self.names(r))
        self.assertEqual((3, "none", False), (r["files"], r["remote"], r["more"]))
        r = self.proof(BEFORE, START - 1)
        self.assertEqual(["Add old"], self.names(r))
        self.assertNotIn("files", r)
        self.assertNotIn("commits", self.proof(0))

    def test_a_rename_is_one_file(self):
        self.save("a", BEFORE)
        self.git("mv", "a", "b")
        self.write("c", "")
        self.assertEqual(2, self.proof()["files"])

    def test_a_switch_a_reset_and_an_amended_commit_are_not_commits_of_the_turn(self):
        self.save("old", BEFORE)
        self.do(BEFORE, "checkout", "-q", "-b", "side")
        self.save("side", BEFORE)
        self.do(NOW, "checkout", "-q", "main")
        self.do(NOW, "merge", "-q", "--ff-only", "side")
        self.save("first", NOW)
        self.do(NOW, "commit", "-q", "--amend", "-m", "Second try")
        self.save("gone", NOW)
        self.do(NOW, "reset", "-q", "--hard", "HEAD~1")
        self.assertEqual(["Second try"], self.names(self.proof()))

    def test_a_rebase_counts_only_what_was_first_written_in_the_turn(self):
        self.save("base", BEFORE)
        self.do(BEFORE, "checkout", "-q", "-b", "side")
        self.save("mine", BEFORE)
        self.save("fresh", NOW)
        self.do(BEFORE, "checkout", "-q", "main")
        self.save("other", BEFORE)
        self.do(BEFORE, "checkout", "-q", "side")
        # The author date stays through a rebase.
        self.git("rebase", "-q", "main", GIT_COMMITTER_DATE="@%d +0000" % NOW)
        self.assertEqual(["Add fresh"], self.names(self.proof()))

    def test_a_merge_is_one_commit(self):
        self.save("base", BEFORE)
        self.do(BEFORE, "checkout", "-q", "-b", "side")
        self.save("side", BEFORE)
        self.do(BEFORE, "checkout", "-q", "main")
        self.save("main", BEFORE)
        self.do(NOW, "merge", "-q", "--no-edit", "side")
        self.assertEqual(["Merge branch 'side'"], self.names(self.proof()))

    def test_pushed_only_when_a_remote_branch_holds_it(self):
        self.save("old", BEFORE)
        far = os.path.join(self.base, "far.git")
        self.git("init", "-q", "--bare", far)
        self.git("remote", "add", "origin", far)
        self.save("one", NOW)
        self.git("push", "-q", "origin", "main")
        self.save("two", NOW)
        r = self.proof()
        self.assertEqual([("Add two", False), ("Add one", True)], [(c["subject"], c["pushed"]) for c in r["commits"]])
        self.assertEqual("known", r["remote"])
        self.git("config", "--unset-all", "remote.origin.fetch")
        self.assertEqual("unknown", self.proof()["remote"])

    def test_no_commits_yet_and_no_log(self):
        self.write("a", "1")
        r = self.proof()
        self.assertEqual(([], 1), (r["commits"], r["files"]))
        self.git("config", "core.logAllRefUpdates", "false")
        self.save("a", NOW)
        r = self.proof()
        self.assertNotIn("commits", r)
        self.assertIn("no log", r["why"])

    def test_many_commits_are_cut_and_it_says_so(self):
        for i in range(22):
            self.save("f%d" % i)
        r = self.proof()
        self.assertEqual((20, True), (len(r["commits"]), r["more"]))

    def test_not_a_git_folder(self):
        r = self.ask("proof", self.home, since=int(time.time() * 1000), until=0)
        self.assertEqual((False, "This folder is not a Git repository, so there is no list of changes."), (r["ok"], r["why"]))


if __name__ == "__main__":
    unittest.main()
