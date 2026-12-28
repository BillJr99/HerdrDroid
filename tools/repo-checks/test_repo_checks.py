"""Unit tests for repo_checks.py. Run: python3 -I tools/repo-checks/test_repo_checks.py

Every leak-shaped string below is assembled at run time, so this file passes its own checks."""
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
KIT = os.path.join(HERE, "repo_checks.py")
HOOK_INSTALL = os.path.join(HERE, "install-hook.sh")
ROOT = os.path.dirname(os.path.dirname(HERE))
EM = chr(0x2014)
AT = "@"
ENV = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t" + AT + "example.com",
           GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t" + AT + "example.com",
           GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
ENV.pop("REPO_CHECKS_PATTERNS", None)


def ip(*parts):
    return ".".join(str(p) for p in parts)


def home(user):
    return "/ho" + "me/" + user


def sh(cwd, *cmd, env=None):
    return subprocess.run(cmd, cwd=cwd, env=env or ENV, capture_output=True, text=True)


def write(d, files):
    for p, c in files.items():
        fp = os.path.join(d, p)
        os.makedirs(os.path.dirname(fp), exist_ok=True)
        with open(fp, "w", encoding="utf-8") as f:
            f.write(c)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="repo-checks-test-")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def repo(self, files, cfg=None):
        d = tempfile.mkdtemp(dir=self.tmp, prefix="fx-")
        sh(d, "git", "init", "-q")
        write(d, files)
        if cfg is not None:
            write(d, {".repo-checks.json": json.dumps(cfg)})
        sh(d, "git", "add", "-A")
        return d

    def kit(self, d, *args, patterns=None):
        pf = patterns or os.path.join(self.tmp, "no-such-patterns.txt")
        return sh(d, sys.executable, "-I", KIT, "--patterns-file", pf, *args)

    def patterns(self, text):
        pf = os.path.join(self.tmp, "patterns.txt")
        write(self.tmp, {"patterns.txt": text})
        return pf


class GradleRetry(Base):
    def test_retry_scoping_matches_across_workflows(self):
        # The retry gate is duplicated in build.yml and lane-gate.yml; a fix
        # in one copy must land in the other. Compare the gate lines stripped
        # of YAML indentation so a drift in either copy fails here.
        gates = {}
        for workflow in ("build.yml", "lane-gate.yml"):
            with open(os.path.join(ROOT, ".github", "workflows", workflow), encoding="utf-8") as f:
                gates[workflow] = sorted(
                    line.strip() for line in f.read().splitlines()
                    if "MavenArtifactFetcher" in line or "Could not (resolve|download|GET|HEAD)" in line
                )
        self.assertEqual(gates["build.yml"], gates["lane-gate.yml"])

    def run_tests_step(self, workflow, first_output, first_status=23, retry_status=0):
        with open(os.path.join(ROOT, ".github", "workflows", workflow), encoding="utf-8") as f:
            step = re.search(r"(?m)^      - name: Tests\n(?:^        \#[^\n]*\n)*^        run: \|\n((?:^          [^\n]*\n|^\n)+)",
                             f.read()).group(1)
        d = tempfile.mkdtemp(dir=self.tmp)
        write(d, {
            "gradlew": "#!/bin/bash\n"
                       "if [[ -f calls ]]; then echo retry >> calls; exit " + str(retry_status) + "; fi\n"
                       "echo first > calls\ncat first.log\nexit " + str(first_status) + "\n",
            "first.log": first_output,
        })
        os.chmod(os.path.join(d, "gradlew"), 0o755)
        result = sh(d, "bash", "-c", "sleep() { :; }\n" + textwrap.dedent(step))
        with open(os.path.join(d, "calls"), encoding="utf-8") as f:
            return result, f.read().splitlines()

    def test_retry_requires_a_transient_download_failure(self):
        assertion = "ComposerTest > preservesText FAILED\n    java.lang.AssertionError at ComposerTest.kt:42\n"
        fetcher = (
            "ScreenTest > opens FAILED\n"
            "    java.lang.AssertionError at MavenArtifactFetcher.java:129\n"
        )
        robolectric = fetcher + "        Caused by: java.net.SocketTimeoutException at NioSocketImpl.java:288\n"
        column0 = (
            "ScreenTest > opens FAILED\n"
            "java.lang.AssertionError at MavenArtifactFetcher.java:129\n"
            "        Caused by: java.net.SocketTimeoutException at NioSocketImpl.java:288\n"
        )
        gradle = (
            "> Task :app:compileDebugKotlin FAILED\n"
            "   > Could not download library.jar\n"
            "      > Could not GET the dependency. Received status code 503 from server\n"
        )
        resolve = "   > Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.\n"
        timeout = resolve + "      > java.net.SocketTimeoutException: Read timed out\n"
        cases = [
            ("resolution timeout", timeout, 23, 0, 0, ["first", "retry"]),
            ("resolution without timeout", resolve, 23, 0, 23, ["first"]),
            ("resolution with assertion", timeout + assertion, 23, 0, 23, ["first"]),
            ("unrelated timeout", "java.net.SocketTimeoutException\n", 23, 0, 23, ["first"]),
            ("pass", "", 0, 0, 0, ["first"]),
            ("assertion", assertion, 23, 0, 23, ["first"]),
            ("mixed", robolectric + assertion, 23, 0, 23, ["first"]),
            ("mixed without test header", robolectric + "    java.lang.AssertionError at ComposerTest.kt:42\n",
             23, 0, 23, ["first"]),
            ("column-0 fetcher assertion", column0, 23, 0, 0, ["first", "retry"]),
            ("assertion first", assertion + robolectric, 23, 0, 23, ["first"]),
            ("fetcher alone", fetcher, 23, 0, 23, ["first"]),
            ("permanent", gradle.replace("503", "404"), 23, 0, 23, ["first"]),
            ("robolectric", robolectric, 23, 0, 0, ["first", "retry"]),
            ("gradle", gradle, 23, 0, 0, ["first", "retry"]),
            ("retry fails", robolectric, 23, 17, 17, ["first", "retry"]),
        ]
        for workflow in ("build.yml", "lane-gate.yml"):
            for name, output, status, retry_status, expected_exit, expected_calls in cases:
                with self.subTest(workflow=workflow, case=name):
                    result, calls = self.run_tests_step(workflow, output, status, retry_status)
                    # stdout contains synthetic network failures that can misclassify this CI job.
                    self.assertEqual(calls, expected_calls, result.stderr)
                    self.assertEqual(result.returncode, expected_exit, result.stderr)


class Rules(Base):
    def test_clean(self):
        d = self.repo({"a.txt": "hello\n"})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_generic_rules_are_found_and_masked(self):
        tok = "gh" + "p_" + "A" * 30
        akia = "AK" + "IA" + "B" * 16
        body = "\n".join(["ip " + ip(192, 168, 1, 5), "mail bob" + AT + "corp.org", "path " + home("alice") + "/x",
                          "-----BEGIN RSA PRIVATE" + " KEY-----", "t " + tok, "k " + akia])
        d = self.repo({"a.md": body})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1)
        for rule in ("ip", "email", "home-path", "private-key", "token"):
            self.assertIn("[%s/" % rule, r.stdout)
        self.assertNotIn(tok, r.stdout)
        self.assertNotIn(akia, r.stdout)
        self.assertNotIn("alice", r.stdout)

    def test_safe_shapes_pass(self):
        body = "\n".join([
            "noreply" + AT + "x.com 1234+5" + AT + "users.noreply.github.com logo" + AT + "2x.png",
            "a" + AT + "example.test b" + AT + "host.example.invalid c" + AT + "example.org",
            "this" + AT + "AppViewModel.linkLost return" + AT + "Outer.value",
            home("user") + "/y " + home("runner") + "/z",
        ])
        d = self.repo({"a.kt": body})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_config_allows_home_users_and_ips(self):
        body = home("lab") + "/x\nhost " + ip(10, 0, 2, 2) + "\n"
        d = self.repo({"a.txt": body})
        self.assertEqual(self.kit(d, "--staged").returncode, 1)
        write(d, {".repo-checks.json": json.dumps({"home_users_allow": ["lab"], "ip_allow": [ip(10, 0, 2, 2)]})})
        sh(d, "git", "add", "-A")
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_em_dash(self):
        d = self.repo({"a.txt": "x " + EM + " y\n"})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1)
        self.assertIn("a.txt:1: [em-dash/", r.stdout)

    def test_readme_paths(self):
        d = self.repo({"README.md": "[ok](docs/a.md) [bad](docs/zz.md) [web](https://x.io/a.md) "
                       "`src/real.py` `src/gone.py` `foo bar/x.py`\n```\n`src/in_fence.py`\n```\n",
                       "docs/a.md": "x\n", "src/real.py": "1\n"})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(r.stdout.count("[readme-path/"), 2, r.stdout)
        self.assertIn("README.md:1: [readme-path/link]", r.stdout)

    def test_env_files_never_read(self):
        p = chr(46) + "en" + "v"
        d = self.repo({p: "ip " + ip(10, 1, 1, 1) + "\n", p + ".local": ip(10, 2, 2, 2) + "\n", p + ".example": "a=1\n"})
        sh(d, "git", "add", "-A", "-f")
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("2 env-style file(s) skipped", r.stdout)

    def test_checks_can_be_disabled(self):
        d = self.repo({"a.txt": "x " + EM + " y\n"}, {"checks": {"em-dash": False}})
        self.assertEqual(self.kit(d, "--staged").returncode, 0)


class Private(Base):
    def test_patterns_file_outside_repo(self):
        d = self.repo({"a.txt": "see MyHost99 here\n", "b.txt": "fine\n"})
        pf = self.patterns("# c\nhost :: (?i)myhost\\d+\n")
        r = self.kit(d, "--staged", patterns=pf)
        self.assertEqual(r.returncode, 1)
        self.assertIn("a.txt:1: [private-pattern/host]", r.stdout)
        self.assertNotIn("MyHost99", r.stdout)
        r2 = self.kit(d, "--staged")
        self.assertEqual(r2.returncode, 0)
        self.assertIn("generic rules only", r2.stderr)
        self.assertEqual(sh(d, sys.executable, "-I", KIT, "--staged", "--generic-only",
                            "--patterns-file", pf).returncode, 0)

    def test_patterns_from_env_and_git_info(self):
        d = self.repo({"a.txt": "zzsecretname\n"})
        pf = self.patterns("n :: zzsecret\\w+\n")
        env = dict(ENV, REPO_CHECKS_PATTERNS=pf)
        self.assertEqual(sh(d, sys.executable, "-I", KIT, "--staged", env=env).returncode, 1)
        self.assertEqual(sh(d, sys.executable, "-I", KIT, "--staged").returncode, 0)
        write(os.path.join(d, ".git", "info"), {"repo-checks-patterns.txt": "n :: zzsecret\\w+\n"})
        self.assertEqual(sh(d, sys.executable, "-I", KIT, "--staged").returncode, 1)

    def test_exempt_span_blanks_only_that_span(self):
        pf = self.patterns("s :: (?i)zzowner\n")
        cfg = {"exempt_spans": [{"regex": "com[./][a-z]+[./]app\\b", "reason": "package id"}]}
        d = self.repo({"a.kt": "package com.zzowner.app\nimport Lcom/zzowner/app/X\n"}, cfg)
        self.assertEqual(self.kit(d, "--staged", patterns=pf).returncode, 0)
        write(d, {"a.kt": "package com.zzowner.app // by zzowner\n"})
        sh(d, "git", "add", "-A")
        r = self.kit(d, "--staged", patterns=pf)
        self.assertEqual(r.returncode, 1)
        self.assertIn("a.kt:1: [private-pattern/s]", r.stdout)


class Allowlist(Base):
    def test_needs_reason_and_named_rules(self):
        for bad in ({"paths": ["a.txt"], "rules": ["em-dash"]},
                    {"paths": ["a.txt"], "rules": ["*"], "reason": "x"},
                    {"paths": ["a.txt"], "reason": "x"},
                    {"rules": ["em-dash"], "reason": "x"}):
            d = self.repo({"a.txt": "x " + EM + " y\n"}, {"allowlist": [bad]})
            self.assertEqual(self.kit(d, "--staged").returncode, 2, bad)

    def test_path_entry_suppresses(self):
        d = self.repo({"fx/a.txt": "x " + EM + " y\n"},
                      {"allowlist": [{"paths": ["fx/"], "rules": ["em-dash"], "reason": "captured text"}]})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("1 allowlisted", r.stdout)

    def test_tokens_need_fingerprints(self):
        tok = "gh" + "p_" + "C" * 30
        d = self.repo({"t.kt": "val s = \"" + tok + "\"\n"},
                      {"allowlist": [{"paths": ["t.kt"], "rules": ["token"], "reason": "fixture"}]})
        self.assertEqual(self.kit(d, "--staged").returncode, 2)

    def test_fingerprint_is_exact_occurrence(self):
        tok = "gh" + "p_" + "D" * 30
        d = self.repo({"t.kt": "\n\nval s = \"" + tok + "\"\n"})
        s = self.kit(d, "--staged", "--suggest")
        self.assertEqual(s.returncode, 1)
        entries = json.loads(s.stdout)
        self.assertEqual(len(entries), 1)
        self.assertNotIn(tok, s.stdout)
        entries[0]["reason"] = "fake fixture"
        write(d, {".repo-checks.json": json.dumps({"allowlist": entries})})
        sh(d, "git", "add", "-A")
        self.assertEqual(self.kit(d, "--staged").returncode, 0)
        # Moving the line keeps it allowed; a second token on another line is caught.
        write(d, {"t.kt": "val s = \"" + tok + "\"\nval t = \"" + tok + "x\"\n"})
        sh(d, "git", "add", "-A")
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1)
        self.assertIn("t.kt:2: [token/", r.stdout)
        self.assertNotIn("t.kt:1:", r.stdout)

    def test_stale_fingerprint_reported(self):
        d = self.repo({"a.txt": "fine\n"}, {"checks": {"test-idle-rule": False}, "allowlist": [
            {"paths": ["a.txt"], "rules": ["em-dash"], "lines": ["0123456789abcdef"], "reason": "old"}]})
        pf = self.patterns("# none\n")
        r = self.kit(d, "--all", patterns=pf)
        self.assertEqual(r.returncode, 0)
        self.assertIn("stale", r.stderr)


class SizeAndModes(Base):
    def test_size_budget_and_override(self):
        d = self.repo({"big.txt": "a" * 3000, "pkg/x.bin": "b" * 3000}, {"size_budget_kb": 1})
        r = self.kit(d, "--staged")
        self.assertEqual(r.stdout.count("[size-budget/"), 2, r.stdout)
        write(d, {".repo-checks.json": json.dumps({"size_budget_kb": 1, "size_budgets": [
            {"paths": ["pkg/*"], "kb": 0, "reason": "artifacts"},
            {"paths": ["big.txt"], "kb": 4, "reason": "known"}]})})
        sh(d, "git", "add", "-A")
        self.assertEqual(self.kit(d, "--staged").returncode, 0)

    def test_large_blob_counts_but_is_not_read(self):
        big = ("x " + EM + "\n") * (1200 * 1024 // 4)
        d = self.repo({"huge.txt": big}, {"size_budget_kb": 0, "checks": {"test-idle-rule": False}})
        self.assertEqual(self.kit(d, "--all").returncode, 1)  # under 2 MB: read
        sh(d, "git", "commit", "-qm", "one")
        self.assertEqual(self.kit(d, "--all", "--rev", "HEAD").returncode, 1)  # under 2 MB: read
        write(d, {"huge.txt": big * 2})
        sh(d, "git", "add", "-A")
        self.assertEqual(self.kit(d, "--staged").returncode, 0)  # over 2 MB: not text-scanned

    def test_staged_reads_index_not_worktree(self):
        d = self.repo({"a.txt": "clean\n"})
        write(d, {"a.txt": "ip " + ip(10, 9, 9, 9) + "\n"})
        self.assertEqual(self.kit(d, "--staged").returncode, 0)
        sh(d, "git", "add", "-A")
        self.assertEqual(self.kit(d, "--staged").returncode, 1)

    def test_range_and_all_rev(self):
        d = self.repo({"a.txt": "clean\n"}, {"checks": {"test-idle-rule": False}})
        sh(d, "git", "commit", "-qm", "one")
        write(d, {"b.txt": "ip " + ip(10, 3, 3, 3) + "\n"})
        sh(d, "git", "add", "-A")
        sh(d, "git", "commit", "-qm", "two")
        self.assertEqual(self.kit(d, "--range", "HEAD~1..HEAD").returncode, 1)
        self.assertEqual(self.kit(d, "--all", "--rev", "HEAD~1").returncode, 0)
        r = self.kit(d, "--all", "--rev", "HEAD", "--brief")
        self.assertEqual(r.returncode, 1)
        self.assertIn("b.txt:1: [ip/rfc1918-ip]", r.stdout)

    def test_all_rev_reads_that_revisions_config(self):
        """--all --rev R takes the allowlist from R's tree, not the working tree (another branch, or none)."""
        d = self.repo({"fx/a.txt": "x " + EM + " y\n"},
                      {"checks": {"test-idle-rule": False},
                       "allowlist": [{"paths": ["fx/"], "rules": ["em-dash"], "reason": "captured text"}]})
        sh(d, "git", "commit", "-qm", "one")
        rev = sh(d, "git", "rev-parse", "HEAD").stdout.strip()
        # The working tree moves to a commit with no configuration at all.
        sh(d, "git", "rm", "-q", ".repo-checks.json")
        sh(d, "git", "commit", "-qm", "two")
        self.assertFalse(os.path.exists(os.path.join(d, ".repo-checks.json")))
        r = self.kit(d, "--all")
        self.assertEqual(r.returncode, 1)
        self.assertIn("[em-dash/", r.stdout)
        r = self.kit(d, "--all", "--rev", rev)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("1 allowlisted", r.stdout)
        # And a working-tree configuration never covers a revision that has none.
        write(d, {".repo-checks.json": json.dumps({"allowlist": [
            {"paths": ["fx/"], "rules": ["em-dash"], "reason": "captured text"}]})})
        sh(d, "git", "add", "-A")
        sh(d, "git", "commit", "-qm", "three")
        sh(d, "git", "rm", "-q", ".repo-checks.json")
        sh(d, "git", "commit", "-qm", "four")
        write(d, {".repo-checks.json": json.dumps({"allowlist": [
            {"paths": ["fx/"], "rules": ["em-dash"], "reason": "captured text"}]})})
        r = self.kit(d, "--all", "--rev", "HEAD")
        self.assertEqual(r.returncode, 1)
        self.assertIn("[em-dash/", r.stdout)


class Hook(Base):
    def test_install_blocks_and_chains(self):
        d = self.repo({"a.txt": "clean\n"})
        shutil.copytree(HERE, os.path.join(d, "tools", "repo-checks"),
                        ignore=shutil.ignore_patterns("__pycache__"))
        sh(d, "git", "add", "-A")
        sh(d, "git", "commit", "-qm", "base")
        hooks = os.path.join(d, ".git", "hooks")
        os.makedirs(hooks, exist_ok=True)
        old = os.path.join(hooks, "pre-commit")
        with open(old, "w") as f:
            f.write("#!/bin/sh\necho OLDHOOK >&2\n")
        os.chmod(old, 0o755)
        r = sh(d, "sh", "tools/repo-checks/install-hook.sh")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("chained", r.stdout)
        self.assertIn("already installed", sh(d, "sh", "tools/repo-checks/install-hook.sh").stdout)
        write(d, {"a.txt": "ip " + ip(10, 4, 4, 4) + "\n"})
        sh(d, "git", "add", "-A")
        c = sh(d, "git", "commit", "-qm", "x")
        self.assertNotEqual(c.returncode, 0)
        self.assertIn("OLDHOOK", c.stderr)
        self.assertIn("rfc1918-ip", c.stdout + c.stderr)
        write(d, {"a.txt": "fine\n"})
        sh(d, "git", "add", "-A")
        self.assertEqual(sh(d, "git", "commit", "-qm", "ok").returncode, 0)

    def test_install_links_patterns_and_hook_skips_without_script(self):
        d = self.repo({"a.txt": "clean\n"})
        shutil.copytree(HERE, os.path.join(d, "tools", "repo-checks"),
                        ignore=shutil.ignore_patterns("__pycache__"))
        sh(d, "git", "add", "-A")
        sh(d, "git", "commit", "-qm", "base")
        pf = self.patterns("n :: zzhost\\d+\n")
        r = sh(d, "sh", "tools/repo-checks/install-hook.sh", "--patterns", pf)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue(os.path.islink(os.path.join(d, ".git", "info", "repo-checks-patterns.txt")))
        write(d, {"a.txt": "zzhost7\n"})
        sh(d, "git", "add", "-A")
        self.assertNotEqual(sh(d, "git", "commit", "-qm", "x").returncode, 0)
        # A branch without the script (an older checkout) commits with a note, unblocked.
        sh(d, "git", "rm", "-rq", "--cached", "tools")
        shutil.rmtree(os.path.join(d, "tools"))
        write(d, {"a.txt": "fine\n"})
        sh(d, "git", "add", "-A")
        c = sh(d, "git", "commit", "-qm", "old branch")
        self.assertEqual(c.returncode, 0, c.stderr)
        self.assertIn("skipped", c.stderr)


class EnvNeverRead(Base):
    """PR #31 review 7: env-style paths are classified from the path alone, before any blob read or file open."""

    def load_kit(self):
        import argparse
        import importlib.util
        spec = importlib.util.spec_from_file_location("repo_checks_under_test", KIT)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        self.reads, self.opens = [], []
        real_batch, real_open = mod.read_batch, open

        def batch(repo, specs):
            self.reads.extend(specs)
            return real_batch(repo, specs)

        def opener(path, *a, **k):
            self.opens.append(str(path))
            return real_open(path, *a, **k)
        mod.read_batch = batch
        mod.open = opener
        return mod, argparse.Namespace

    def test_env_paths_never_reach_the_blob_reader_or_open(self):
        p = chr(46) + "en" + "v"
        env_names = [p, p + ".local", "app/" + p + ".prod"]
        files = {n: "secret-ish " + ip(10, 9, 9, 9) + "\n" for n in env_names}
        files.update({p + ".example": "a=1\n", "ok.txt": "fine\n"})
        d = self.repo(files)
        sh(d, "git", "add", "-A", "-f")
        c = sh(d, "git", "commit", "-qm", "base")
        self.assertEqual(c.returncode, 0, c.stderr)
        write(d, {n: "changed\n" for n in env_names})
        write(d, {"ok.txt": "fine again\n"})
        sh(d, "git", "add", "-A", "-f")
        mod, NS = self.load_kit()
        modes = {"staged": NS(staged=True, range=None, rev=None), "rev": NS(staged=False, range=None, rev="HEAD"),
                 "range": NS(staged=False, range="HEAD~0..HEAD", rev=None), "all": NS(staged=False, range=None, rev=None)}
        for name, args in modes.items():
            self.reads.clear()
            self.opens.clear()
            entries, _ = mod.collect(args, d)
            got = {e[0]: e for e in entries}
            for n in env_names:
                self.assertFalse(any(r.endswith(":" + n) for r in self.reads), (name, n, self.reads))
                self.assertFalse(any(o.endswith(os.sep + n.replace("/", os.sep)) for o in self.opens), (name, n, self.opens))
                if n in got:
                    self.assertEqual((n, 0, None), got[n], name)
            if name in ("staged", "rev", "all"):
                for n in env_names:
                    self.assertIn(n, got, name)
        # The ordinary file is still read, so the hooks above did see reads.
        mod2, _ = self.load_kit()
        entries, _ = mod2.collect(modes["all"], d)
        self.assertTrue(any(o.endswith("ok.txt") for o in self.opens))
        self.assertEqual(b"fine again\n", {e[0]: e for e in entries}["ok.txt"][2])

    def test_env_paths_skipped_end_to_end_in_every_mode(self):
        p = chr(46) + "en" + "v"
        d = self.repo({p: "ip " + ip(10, 1, 1, 1) + "\n", "b.txt": "x\n"},
                      {"checks": {"test-idle-rule": False}})
        sh(d, "git", "add", "-A", "-f")
        sh(d, "git", "commit", "-qm", "base")
        for args in (["--staged"], ["--all"], ["--all", "--rev", "HEAD"]):
            r = self.kit(d, *args)
            self.assertEqual(r.returncode, 0, (args, r.stdout))


class ThisRepository(unittest.TestCase):
    def test_config_parses_and_every_entry_has_a_reason(self):
        with open(os.path.join(ROOT, ".repo-checks.json"), encoding="utf-8") as f:
            cfg = json.load(f)
        for a in cfg.get("allowlist", []):
            self.assertGreaterEqual(len(a["reason"].strip()), 12, a)
        for s in cfg.get("size_budgets", []) + cfg.get("exempt_spans", []):
            self.assertGreaterEqual(len(s["reason"].strip()), 12, s)

    def test_ci_job_is_read_only(self):
        """PR #31 review 8: the CI job that runs this script has a read token and keeps no checkout credentials."""
        with open(os.path.join(ROOT, ".github", "workflows", "build.yml"), encoding="utf-8") as f:
            text = f.read()
        start = text.index("\n  repo-checks:\n")
        nxt = text.find("\n  build:\n", start)
        job = text[start:nxt if nxt > 0 else len(text)]
        self.assertIn("\n    permissions:\n      contents: read\n", job)
        self.assertNotIn("contents: write", job)
        self.assertIn("persist-credentials: false", job)


class LoopKey(Base):
    """2.2.20: a Compose loop that can be tapped gives its rows a key, or is a named exception with its reason."""

    PATH = "app/src/main/java/x/Rows.kt"

    def found(self, body, cfg=None, *args):
        cfg = dict({"checks": {"test-idle-rule": False}}, **(cfg or {}))
        d = self.repo({self.PATH: "package x\n@Composable\nfun Rows() {\n" + body + "\n}\n"}, cfg)
        return self.kit(d, *(args or ("--all",)))

    def test_flags_each_kind_of_tappable_loop(self):
        for loop in ("rows.forEach { r -> TextButton(onClick = { pick(r) }) { Text(r) } }",
                     "rows.forEachIndexed { i, r ->\n  Row(Modifier.clickable { pick(r) }) { Text(r) }\n}",
                     "for (r in rows) {\n  Button(onClick = { pick(r) }) { Text(r) }\n}",
                     "items(rows) { r -> TextButton(onClick = { pick(r) }) { Text(r) } }",
                     "rows.forEach { r -> Card(r, onApprove = { pick(r) }) }",
                     "rows.forEach { r -> KeyButton(r) { pick(r) } }",
                     "rows.forEach { r -> RawKey(r, enabled = ready) { pick(r) } }",
                     "rows.forEach { r ->\n  ControlRow(r.title, null, false, true) {\n    pick(r)\n  }\n}"):
            r = self.found(loop)
            self.assertEqual(r.returncode, 1, loop)
            self.assertIn(self.PATH + ":4: [loop-key/", r.stdout, loop)

    def test_a_key_or_nothing_to_tap_is_fine(self):
        for loop in ("rows.forEach { r -> key(r.id) { TextButton(onClick = { pick(r) }) { Text(r) } } }",
                     "for (r in rows) key(r.id) {\n  Button(onClick = { pick(r) }) { Text(r) }\n}",
                     "items(rows, key = { it.id }) { r -> TextButton(onClick = { pick(r) }) { Text(r) } }",
                     "rows.forEach { r -> Text(r) }",
                     "rows.forEach { r -> Text(\"clickable { onClick = \") } // onClick = { }"):
            r = self.found(loop)
            self.assertEqual(r.returncode, 0, loop + r.stdout)

    def test_an_exception_needs_a_reason_and_must_still_match(self):
        loop = "arrows.forEach { r -> TextButton(onClick = { pick(r) }) { Text(r) } }"
        entry = {"file": "Rows.kt", "loop": "arrows.forEach", "reason": "a fixed list"}
        self.assertEqual(self.found(loop, {"loop_key_exceptions": [entry]}).returncode, 0)
        self.assertEqual(self.found(loop, {"loop_key_exceptions": [dict(entry, reason=" ")]}).returncode, 2)
        r = self.found(loop, {"loop_key_exceptions": [entry, dict(entry, loop="gone.forEach")]})
        self.assertEqual(r.returncode, 1)
        self.assertIn("[loop-key/stale-exception]", r.stdout)
        # A partial scan sees only some files, so it never calls an exception out of date.
        r = self.found(loop, {"loop_key_exceptions": [entry, dict(entry, loop="gone.forEach")]}, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_an_exception_put_off_to_this_version_fails_the_release(self):
        loop = "arrows.forEach { r -> TextButton(onClick = { pick(r) }) { Text(r) } }"
        entry = {"file": "Rows.kt", "loop": "arrows.forEach", "reason": "TODO 2.2.20: waits"}
        for version, code in (("2.2.19", 0), ("2.2.20", 1)):
            d = self.repo({self.PATH: "package x\n@Composable\nfun Rows() {\n" + loop + "\n}\n",
                           "app/build.gradle.kts": 'android { defaultConfig { versionName = "%s" } }\n' % version},
                          {"checks": {"test-idle-rule": False}, "loop_key_exceptions": [entry]})
            r = self.kit(d, "--all")
            self.assertEqual(r.returncode, code, r.stdout)
            self.assertEqual("[loop-key/overdue-exception]" in r.stdout, bool(code))


class TestIdleRuleDiscovery(unittest.TestCase):
    def test_ci_entry_point_discovers_idle_rule_tests(self):
        case = "TestIdleRule.test_reports_a_compose_class_whose_idle_rule_is_not_outermost"
        r = sh(ROOT, sys.executable, "-I", os.path.abspath(__file__), "-v", case)
        self.assertEqual(r.returncode, 0, r.stderr)


class TestIdleRule(Base):
    """The Compose test-order hazard caught without Gradle (ComposeRuleGuardTest's two checks)."""

    GOOD_ROBO = (
        "package x\n"
        "import org.junit.runner.RunWith\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "@RunWith(RobolectricTestRunner::class)\n"
        "class Good {\n"
        "  @get:Rule val idleMainLooper = IdleMainLooperRule()\n"
        "}\n"
    )
    BAD_ROBO = (
        "package x\n"
        "import org.junit.runner.RunWith\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "@RunWith(RobolectricTestRunner::class)\n"
        "class Bad {\n"
        "}\n"
    )
    BAD_COMPOSE = (
        "package x\n"
        "import androidx.compose.ui.test.junit4.createComposeRule\n"
        "class BadCompose {\n"
        "  @get:Rule val idleMainLooper = IdleMainLooperRule()\n"
        "  @get:Rule val compose = createComposeRule()\n"
        "}\n"
    )
    GOOD_COMPOSE = (
        "package x\n"
        "import androidx.compose.ui.test.junit4.createComposeRule\n"
        "class GoodCompose {\n"
        "  @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()\n"
        "  @get:Rule val compose = createComposeRule()\n"
        "}\n"
    )

    def test_reports_a_robolectric_class_without_the_idle_rule(self):
        d = self.repo({"app/src/test/java/x/Bad.kt": self.BAD_ROBO})
        r = self.kit(d, "--staged", "--generic-only")
        self.assertEqual(r.returncode, 1)
        self.assertIn("Bad.kt: [test-idle-rule/robolectric-without-idle-rule]", r.stdout)

    def test_reports_a_compose_class_whose_idle_rule_is_not_outermost(self):
        d = self.repo({"app/src/test/java/x/BadCompose.kt": self.BAD_COMPOSE})
        r = self.kit(d, "--staged", "--generic-only")
        self.assertEqual(r.returncode, 1)
        self.assertIn("BadCompose.kt: [test-idle-rule/compose-idle-rule-not-outermost]", r.stdout)

    def test_reports_a_compose_class_with_no_idle_rule(self):
        missing = self.BAD_COMPOSE.replace("  @get:Rule val idleMainLooper = IdleMainLooperRule()\n", "")
        d = self.repo({"app/src/test/java/x/Missing.kt": missing})
        r = self.kit(d, "--staged", "--generic-only")
        self.assertEqual(r.returncode, 1)
        self.assertIn("Missing.kt: [test-idle-rule/compose-idle-rule-not-outermost]", r.stdout)

    def test_requires_empty_parentheses_for_both_idle_rules(self):
        d = self.repo({
            "app/src/test/java/x/Arg.kt": self.GOOD_ROBO.replace("IdleMainLooperRule()", "IdleMainLooperRule(arg)"),
            "app/src/sharedTest/java/x/Helper.kt": self.GOOD_COMPOSE.replace("IdleMainLooperRule()", "idleMainLooperRule(arg)"),
        })
        r = self.kit(d, "--staged", "--generic-only")
        self.assertIn("Arg.kt: [test-idle-rule/robolectric-without-idle-rule]", r.stdout)
        self.assertIn("Helper.kt: [test-idle-rule/compose-idle-rule-not-outermost]", r.stdout)
        self.assertEqual(r.returncode, 1)

    def test_ignores_sources_outside_the_guard_roots(self):
        d = self.repo({
            "app/src/test/resources/Example.kt": self.BAD_ROBO,
            "app/src/sharedTest/kotlin/Example.kt": self.BAD_COMPOSE,
            "other/src/test/java/Example.kt": self.BAD_ROBO,
        })
        r = self.kit(d, "--staged", "--generic-only")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_passes_a_good_class_and_ignores_non_kotlin(self):
        d = self.repo({
            "app/src/test/java/x/Good.kt": self.GOOD_ROBO,
            "app/src/test/java/x/GoodCompose.kt": self.GOOD_COMPOSE,
            "app/src/main/java/x/A.md": "@RunWith(RobolectricTestRunner::class)\n",
        })
        r = self.kit(d, "--staged", "--generic-only")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_full_scan_requires_both_idle_rule_minimums(self):
        for robo, compose in ((0, 0), (39, 15), (40, 14), (40, 15)):
            with self.subTest(robo=robo, compose=compose):
                files = {"README.md": "Example"}
                for i in range(robo):
                    files[f"app/src/test/java/x/Good{i}.kt"] = self.GOOD_ROBO.replace("class Good", f"class Good{i}")
                for i in range(compose):
                    files[f"app/src/sharedTest/java/x/Compose{i}.kt"] = self.GOOD_COMPOSE.replace(
                        "class GoodCompose", f"class Compose{i}")
                d = self.repo(files)
                self.assertEqual(sh(d, "git", "commit", "-qm", "fixture").returncode, 0)
                for args in ([], ["--rev", "HEAD"]):
                    r = self.kit(d, "--all", "--generic-only", *args)
                    self.assertEqual(r.returncode, int(robo < 40 or compose < 15), r.stdout)
                    self.assertEqual("[test-idle-rule/too-few-robolectric]" in r.stdout, robo < 40, r.stdout)
                    self.assertEqual("[test-idle-rule/too-few-compose]" in r.stdout, compose < 15, r.stdout)

    def test_real_tree_passes_and_has_enough_classes(self):
        r = self.kit(ROOT, "--all", "--generic-only")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("[test-idle-rule/", r.stdout)



GOOD_MANIFEST_BODY = "print('ok')\n"


def manifest_toml(sha, **over):
    fields = {
        "id": '"herdrdroid.demo"',
        "name": '"Demo"',
        "version": '"1.0.0"',
        "runs": '"herdr"',
        "description": '"Does the demo thing."',
        "min_herdr_version": '"0.9.5"',
        "needs": '["python3"]',
        "shows": '"the demo place"',
        "answers": '"demo.py"',
        "home": '".local/share/herdrdroid/plugins/demo"',
    }
    fields.update(over)
    head = "\n".join("%s = %s" % kv for kv in fields.items())
    return (head + '\n\n[lifecycle]\ninstall = "link"\nupdate = "relink"\n'
            'remove = "unlink"\ncheck = "info"\n\n'
            '[[files]]\npath = "demo.py"\nsha256 = "%s"\n' % sha)


class PluginManifest(Base):
    def repo_with(self, toml_text, body=GOOD_MANIFEST_BODY, extra=None):
        import hashlib
        files = {"plugins/demo/plugin.toml": toml_text,
                 "plugins/demo/demo.py": body}
        files.update(extra or {})
        return self.repo(files)

    def test_good_manifest_passes(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        d = self.repo_with(manifest_toml(sha))
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("[plugin-manifest/", r.stdout)

    def test_missing_key_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha).replace('version = "1.0.0"\n', "")
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/missing-key]", r.stdout)

    def test_unknown_key_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha) + 'frobnicate = "yes"\n'
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/unknown-key]", r.stdout)

    def test_bad_version_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha, version='"1.0"')
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/bad-version]", r.stdout)

    def test_unknown_need_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha, needs='["python3", "telepathy"]')
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/unknown-need]", r.stdout)

    def test_bad_lifecycle_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha).replace('install = "link"', 'install = "curl | sh"')
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/bad-lifecycle]", r.stdout)

    def test_path_escape_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha).replace('path = "demo.py"', 'path = "../evil.py"')
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/bad-path]", r.stdout)

    def test_sha_mismatch_fails(self):
        bad = manifest_toml("0" * 64)
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/sha-mismatch]", r.stdout)

    def test_missing_file_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        d = self.repo({"plugins/demo/plugin.toml": manifest_toml(sha)})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/missing-file]", r.stdout)

    def bad_home(self, home):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha, home='"%s"' % home)
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, "%s: %s" % (home, r.stdout))
        self.assertIn("[plugin-manifest/bad-home]", r.stdout)

    def test_command_in_home_fails(self):
        self.bad_home(".local/share/herdrdroid/plugins/demo$(id)")

    def test_backtick_in_home_fails(self):
        self.bad_home(".local/share/herdrdroid/plugins/`id`")

    def test_quote_in_home_fails(self):
        self.bad_home('.local/share/herdrdroid/plugins/de"mo')

    def test_dotdot_in_home_fails(self):
        self.bad_home(".local/share/herdrdroid/plugins/../other")

    def test_absolute_home_fails(self):
        self.bad_home("/tmp/demo")

    def test_other_plugins_home_fails(self):
        self.bad_home(".local/share/herdrdroid/plugins/board")

    def test_empty_home_fails(self):
        self.bad_home("")

    def bad_leaves(self, leaf):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = (manifest_toml(sha) + '[[leaves]]\npath = "%s"\n' % leaf)
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, "%s: %s" % (leaf, r.stdout))
        self.assertIn("[plugin-manifest/bad-leaves]", r.stdout)

    def test_leaves_allow_home_and_state(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        ok = (manifest_toml(sha)
              + '[[leaves]]\npath = ".local/share/herdrdroid/plugins/demo"\n'
              + '[[leaves]]\npath = ".local/state/herdr/plugins/herdrdroid.demo/typing.json"\n'
              + '[[leaves]]\npath = ".local/state/herdr-demo"\n')
        d = self.repo_with(ok)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("[plugin-manifest/", r.stdout)

    def links(self, rows):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        return self.kit(self.repo_with(manifest_toml(sha) + rows), "--staged")

    def test_a_link_to_a_file_of_the_plugin_passes(self):
        r = self.links('[[links]]\nname = "user-demo"\nfile = "demo.py"\n')
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_bad_links_fail(self):
        for name, file in (("ls", "demo.py"), ("user-", "demo.py"), ("user-../ls", "demo.py"), ("user-a b", "demo.py"),
                           ("user-$(id)", "demo.py"), ("", "demo.py"), ("user-demo", "other.py"), ("user-demo", "/bin/sh")):
            r = self.links('[[links]]\nname = "%s"\nfile = "%s"\n' % (name, file))
            self.assertEqual(r.returncode, 1, "%s %s: %s" % (name, file, r.stdout))
            self.assertIn("[plugin-manifest/bad-link]", r.stdout)
        self.assertIn("[plugin-manifest/bad-link]", self.links('[[links]]\nname = "user-demo"\nfile = "demo.py"\n' * 2).stdout)
        self.assertIn("[plugin-manifest/unknown-key]", self.links('[[links]]\nname = "user-demo"\nfile = "demo.py"\nfolder = "/bin"\n').stdout)

    def test_absolute_leaves_fails(self):
        self.bad_leaves("/tmp/demo")

    def test_dotdot_leaves_fails(self):
        self.bad_leaves(".local/state/herdr/plugins/../other")

    def test_empty_leaves_fails(self):
        self.bad_leaves("")

    def test_dot_leaves_fails(self):
        self.bad_leaves(".")

    def test_parent_of_state_leaves_fails(self):
        self.bad_leaves(".local/state/herdr/plugins")

    def test_foreign_leaves_fails(self):
        self.bad_leaves(".local/state/other")

    def test_space_in_files_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha).replace('path = "demo.py"', 'path = "my file.py"',
                                         1)
        d = self.repo_with(bad, body=GOOD_MANIFEST_BODY,
                           extra={"plugins/demo/my file.py": GOOD_MANIFEST_BODY})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/bad-path]", r.stdout)

    def test_junk_in_needs_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        bad = manifest_toml(sha, needs='["python3" junk]')
        d = self.repo_with(bad)
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/bad-list]", r.stdout)

    def two_manifests(self, id_a, id_b, title_a="Demo", title_b="Demo"):
        """Two plugin folders whose manifests carry [id_a]/[id_b] and [title_a]/[title_b]."""
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        first = manifest_toml(sha, id='"%s"' % id_a, name='"%s"' % title_a)
        second = manifest_toml(sha, id='"%s"' % id_b, name='"%s"' % title_b)
        second = second.replace(".local/share/herdrdroid/plugins/demo",
                                ".local/share/herdrdroid/plugins/other", 1)
        second = second.replace(".local/state/herdr/plugins/herdrdroid.demo",
                                ".local/state/herdr/plugins/%s" % id_b, 1)
        return self.repo({"plugins/demo/plugin.toml": first, "plugins/demo/demo.py": GOOD_MANIFEST_BODY,
                          "plugins/other/plugin.toml": second, "plugins/other/demo.py": GOOD_MANIFEST_BODY})

    def test_two_distinct_ids_and_titles_pass(self):
        r = self.kit(self.two_manifests("herdrdroid.demo", "herdrdroid.other", title_b="Other"), "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("[plugin-manifest/duplicate", r.stdout)

    def test_same_id_twice_fails(self):
        r = self.kit(self.two_manifests("herdrdroid.demo", "herdrdroid.demo", title_b="Other"), "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/duplicate-id]", r.stdout)

    def test_same_title_twice_fails(self):
        r = self.kit(self.two_manifests("herdrdroid.demo", "herdrdroid.other"), "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/duplicate-title]", r.stdout)

    def test_a_plugins_folder_without_a_manifest_fails(self):
        d = self.repo({"plugins/broken/demo.py": GOOD_MANIFEST_BODY})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/missing-manifest]", r.stdout)

    def test_a_file_the_manifest_does_not_list_fails(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        d = self.repo({"plugins/demo/plugin.toml": manifest_toml(sha),
                       "plugins/demo/demo.py": GOOD_MANIFEST_BODY,
                       "plugins/demo/sneaky.py": GOOD_MANIFEST_BODY})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("[plugin-manifest/unlisted-file]", r.stdout)

    def test_the_manifest_readme_and_tests_are_excepted(self):
        import hashlib
        sha = hashlib.sha256(GOOD_MANIFEST_BODY.encode()).hexdigest()
        d = self.repo({"plugins/demo/plugin.toml": manifest_toml(sha),
                       "plugins/demo/demo.py": GOOD_MANIFEST_BODY,
                       "plugins/demo/README.md": "# demo\n",
                       "plugins/demo/tests/test_demo.py": "def test_demo():\n    pass\n"})
        r = self.kit(d, "--staged")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("[plugin-manifest/", r.stdout)


if __name__ == "__main__":
    unittest.main()
