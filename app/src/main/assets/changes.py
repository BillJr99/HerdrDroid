"""What changed in an agent's folder (2.3.1), read with Git and without changing anything.

The app sends this file over standard input. The arguments are a mode and one JSON object:
  list {"cwd"}                               every changed file: staged, not staged and untracked
  diff {"cwd", "repo", "id", "from", "part"} the lines of one of them
  proof {"cwd", "since", "until"}            the commits made between two times (in ms; until 0 is now), whether they were
                                             pushed, and how many files are not committed now
The reply is one JSON object. A file's "id" is its path in base64, since a name can hold any byte; "path" is for reading.

Nothing the folder's own Git settings name is ever run: no hook, pager, filter, file watcher, diff or text program, and no
download. Git takes no lock and does not refresh its index. A file whose name says it holds a secret is listed, and its
content is not read.
"""
import base64
import json
import os
import re
import signal
import stat
import subprocess
import sys
import threading
import time

FILES_MAX = 1000
STATUS_BYTES = 2_000_000
DIFF_BYTES = 600_000
DIFF_LINES = 3000
LINE_CHARS = 1000
COUNT_BYTES = 1_000_000
COUNT_TOTAL = 20_000_000
SUBMODULES = 20
SECONDS = 25

WORDS = r"(credentials?|secrets?|tokens?|passwords?|passwd|api[-_]?keys?|service[-_]?account|auth|private[-_]?key)"
SECRET_NAME = re.compile(
    r"(?i)^(\.env(\..+)?|.+\.env|[._]netrc|\.pgpass|\.my\.cnf|\.npmrc|\.pypirc|\.htpasswd|\.git-credentials|\.dockercfg|\.vault[-_]?pass.*"
    r"|id_(rsa|dsa|ecdsa|ed25519)[^.]*|.+\.(pem|key|p8|p12|pfx|jks|keystore|ppk|kdbx|gpg|asc|tfvars|tfstate)"
    r"|(.*[-_.])?" + WORDS + r"([-_.].*)?\.(json|ya?ml|toml|ini|txt|cfg|conf|properties|csv|xml)"
    r"|" + WORDS + r"|shadow)$")
SECRET_FOLDER = re.compile(r"(?i)(^|/)\.(ssh|a[w]s|gnupg|kube|docker|secrets?)/")
EXAMPLE_NAME = re.compile(r"(?i)^(\.env[-_.](example|sample|template|dist)|.*[-_.](example|sample|template)(\.\w+)?)$")
# Not seen on a screen, or able to turn a line round so that it reads as another one.
UNSEEN = "[\x00-\x08\x0b-\x1f\x7f-\x9f\u200b\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff\U000e0000-\U000e007f]"


class Trouble(Exception):
    """A reason for the user to read."""


def written(m):
    return {"\n": "\\n", "\t": "\\t", "\r": "\\r"}.get(m.group(), "\\u%04x" % ord(m.group()))


def shown(raw, name=False):
    """Bytes as text to read, with what can't be seen written out."""
    text = raw.decode("utf-8", "backslashreplace" if name else "replace")
    return re.sub("[\t\n]|" + UNSEEN if name else UNSEEN, written, text)


def is_secret(raw):
    path = raw.decode("utf-8", "replace")
    name = path.rstrip("/").rsplit("/", 1)[-1]
    return bool(SECRET_FOLDER.search(path) or SECRET_NAME.match(name) and not EXAMPLE_NAME.match(name))


def pack(raw):
    return base64.b64encode(raw).decode()


def unpack(text):
    raw = base64.b64decode(text)
    if not raw or b"\0" in raw or raw.startswith(b"/") or b".." in raw.split(b"/"):
        raise Trouble("That is not a file of this folder.")
    return raw


class Repo:
    """One Git folder. [until]: when all of this read has to be done."""

    def __init__(self, folder, until):
        self.root, self.until, self.off = os.fsencode(folder), until, []
        out, _ = self.git("rev-parse", "--show-toplevel")
        # One line break ends the answer; any other is part of the name.
        self.root = out[:-1] if out.endswith(b"\n") else out
        if not self.root:
            raise Trouble("This Git folder has no files of its own, so there are no changes to show.")
        names = set()
        out, _ = self.git("config", "-z", "--get-regexp", r"^filter\.", fine=(0, 1))
        for entry in out.split(b"\0"):
            key = entry.split(b"\n", 1)[0]
            if key.count(b".") >= 2:
                names.add(key[len(b"filter."):key.rindex(b".")])
        if any(b"=" in n for n in names):
            raise Trouble("This folder's Git settings name a program that the app can't turn off, so it does not read the folder.")
        for n in sorted(names):
            for key, value in ((b"clean", b""), (b"smudge", b""), (b"process", b""), (b"required", b"false")):
                self.off += [b"-c", b"filter." + n + b"." + key + b"=" + value]

    def git(self, *args, most=STATUS_BYTES, fine=(0,), given=None):
        """(output, whether it was cut)."""
        env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        env.update(LC_ALL="C", GIT_OPTIONAL_LOCKS="0", GIT_TERMINAL_PROMPT="0", GIT_LITERAL_PATHSPECS="1",
                   GIT_NO_LAZY_FETCH="1", GIT_ALLOW_PROTOCOL="none")
        command = ["git", "--no-pager", "-C", self.root]
        for setting in ("core.fsmonitor=false", "core.hooksPath=/dev/null", "hook.post-index-change.enabled=false",
                        "core.untrackedCache=false", "core.bigFileThreshold=20m",
                        "diff.autoRefreshIndex=false", "diff.suppressBlankEmpty=false", "log.showSignature=false",
                        "diff.orderFile=/dev/null"):
            command += ["-c", setting]
        try:
            p = subprocess.Popen(command + self.off + list(args), env=env, start_new_session=True,
                                 stdin=subprocess.PIPE if given is not None else subprocess.DEVNULL,
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        except FileNotFoundError:
            raise Trouble("Git is not on this server.")
        late, said = [], []

        def stop():
            try:
                os.killpg(p.pid, signal.SIGKILL)
            except OSError:
                pass

        def give_up():
            late.append(True)
            stop()

        def feed():
            try:
                p.stdin.write(given)
                p.stdin.close()
            except OSError:
                pass

        def listen():
            said.append(p.stderr.read(4000))
            while p.stderr.read(65536):
                pass

        clock = threading.Timer(max(0.1, self.until - time.time()), give_up)
        clock.start()
        helpers = [threading.Thread(target=t) for t in ([listen] if given is None else [listen, feed])]
        for t in helpers:
            t.start()
        out = p.stdout.read(most + 1)
        cut = len(out) > most
        if cut:
            stop()
        p.wait()
        clock.cancel()
        for t in helpers:
            t.join()
        p.stdout.close()
        p.stderr.close()
        if late:
            raise Trouble("Git took too long to answer in this folder.")
        if not cut and p.returncode not in fine:
            raise Trouble(self.why(b"".join(said).decode("utf-8", "replace")))
        return out[:most], cut

    @staticmethod
    def why(said):
        if "not a git repository" in said:
            return "This folder is not a Git repository, so there is no list of changes."
        if "dubious ownership" in said:
            return "Another user owns this folder, so Git does not read it."
        if "must be run in a work tree" in said:
            return "This Git folder has no files of its own, so there are no changes to show."
        line = next((s for s in said.splitlines() if s.strip()), "it gave no reason")
        return "Git could not read this folder: " + re.sub(UNSEEN, "", line)[:300]

    def counts(self, *args):
        """{path: (added, removed)}, with (None, None) for a binary file."""
        out, _ = self.git("diff", "--numstat", "-z", *DIFF, *args)
        found, parts, i = {}, out.split(b"\0")[:-1], 0
        while i < len(parts):
            bits = parts[i].split(b"\t", 2)
            i += 1
            if len(bits) < 3:
                continue
            path = bits[2]
            if not path:
                # A rename: the old name and the new one follow.
                if i + 1 >= len(parts):
                    break
                path = parts[i + 1]
                i += 2
            found[path] = tuple(None if b == b"-" else int(b) for b in bits[:2])
        return found


DIFF = ("--no-ext-diff", "--no-textconv", "--no-color", "--find-renames", "--submodule=short", "--ignore-submodules=dirty")


def open_plain(repo, raw):
    """An ordinary file inside the folder, never through a link. (handle, size)"""
    path = os.path.join(repo.root, raw)
    top, folder = os.path.realpath(repo.root), os.path.realpath(os.path.dirname(path))
    if folder != top and not folder.startswith(top.rstrip(b"/") + b"/"):
        raise Trouble("That file is outside the folder.")
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    about = os.fstat(fd)
    if not stat.S_ISREG(about.st_mode):
        os.close(fd)
        raise Trouble("That is not an ordinary file.")
    return os.fdopen(fd, "rb"), about.st_size


def is_binary(data):
    return b"\0" in data[:8000]


def untracked(repo, raw, secret, left):
    """What a new file is, and its lines when it is small enough to count. [left]: the bytes this read may still take."""
    if raw.endswith(b"/"):
        return {"kind": "repo"}, left
    try:
        about = os.lstat(os.path.join(repo.root, raw))
        if stat.S_ISLNK(about.st_mode):
            return {"kind": "link", "add": 1, "del": 0}, left
        if secret or about.st_size > min(COUNT_BYTES, left):
            return {}, left
        f, _ = open_plain(repo, raw)
        with f:
            data = f.read(COUNT_BYTES)
    except (OSError, Trouble):
        return {}, left
    if is_binary(data):
        return {"kind": "binary"}, left - len(data)
    return {"add": data.count(b"\n") + (1 if data and not data.endswith(b"\n") else 0), "del": 0}, left - len(data)


def read_repo(repo, prefix, files, room):
    """Adds the changes of one repository to [files]. True when there were more than [room]."""
    out, cut = repo.git("status", "--porcelain=v2", "-z", "--untracked-files=all", "--ignore-submodules=dirty", "--find-renames")
    parts, entries, i = out.split(b"\0")[:-1], [], 0
    while i < len(parts):
        line = parts[i]
        i += 1
        kind = line[:1]
        if kind == b"?":
            entries.append(("untracked", "?", line[2:], None, b""))
        elif kind == b"u":
            bits = line.split(b" ", 10)
            entries.append(("conflict", "U", bits[10], None, bits[2]))
        elif kind in (b"1", b"2"):
            bits = line.split(b" ", 9 if kind == b"2" else 8)
            old = None
            if kind == b"2":
                if i >= len(parts):
                    break
                old = parts[i]
                i += 1
            for part, code in (("staged", chr(line[2])), ("changed", chr(line[3]))):
                if code != ".":
                    entries.append((part, code, bits[-1], old if code in "RC" else None, bits[2]))
    order = {"conflict": 0, "staged": 1, "changed": 2, "untracked": 3}
    entries.sort(key=lambda e: (order[e[0]], e[2]))
    more = cut or len(entries) > room
    entries = entries[:max(0, room)]
    numbers = {}
    if any(e[0] == "staged" for e in entries):
        numbers["staged"] = repo.counts("--cached")
    if any(e[0] == "changed" for e in entries):
        numbers["changed"] = repo.counts()
    # With its filter turned off, such a file can look changed when it is not (Git LFS, for one).
    filtered, tracked = set(), sorted({e[2] for e in entries if e[0] == "changed"})
    if tracked and repo.off:
        out, _ = repo.git("check-attr", "-z", "--stdin", "filter", given=b"\0".join(tracked) + b"\0")
        bits = out.split(b"\0")
        filtered = {bits[n] for n in range(0, len(bits) - 2, 3) if bits[n + 2] not in (b"unspecified", b"unset", b"set", b"")}
    left = COUNT_TOTAL
    for part, code, raw, old, sub in entries:
        o = {"part": part, "code": code, "id": pack(raw), "path": shown(prefix + raw, True)}
        if prefix:
            o["repo"] = pack(prefix.rstrip(b"/"))
        if old is not None:
            o["from"], o["was"] = pack(old), shown(prefix + old, True)
        if is_secret(prefix + raw) or old is not None and is_secret(prefix + old):
            o["secret"] = True
        if part == "untracked":
            extra, left = untracked(repo, raw, "secret" in o, left)
            o.update(extra)
        elif sub[:1] == b"S":
            o["kind"] = "submodule"
        elif part != "conflict":
            add, gone = numbers[part].get(raw, (0, 0))
            if add is None:
                o["kind"] = "binary"
            else:
                o["add"], o["del"] = add, gone
        if part == "changed" and raw in filtered:
            o["filter"] = True
        files.append(o)
    return more


def submodules(repo):
    """The folders of the repositories inside this one that are really there."""
    if not os.path.isfile(os.path.join(repo.root, b".gitmodules")):
        return []
    out, _ = repo.git("config", "-z", "-f", ".gitmodules", "--get-regexp", r"^submodule\..*\.path$", fine=(0, 1))
    top, found = os.path.realpath(repo.root), []
    for entry in out.split(b"\0"):
        raw = entry.split(b"\n", 1)[-1].rstrip(b"/")
        if b"\n" not in entry or not raw or raw.startswith(b"/") or b".." in raw.split(b"/"):
            continue
        path = os.path.join(top, raw)
        if os.path.realpath(path) == path and os.path.exists(os.path.join(path, b".git")):
            found.append(raw)
    return found


def open_folder(cwd, until):
    folder = os.path.expanduser(cwd or "~")
    if not os.path.isdir(folder):
        raise Trouble("This folder is not there any more.")
    return Repo(folder, until)


def changes(ask, until):
    repo = open_folder(ask["cwd"], until)
    head, _ = repo.git("symbolic-ref", "-q", "--short", "HEAD", fine=(0, 1))
    commit, _ = repo.git("rev-parse", "-q", "--verify", "--short", "HEAD", fine=(0, 1))
    files, notes = [], []
    more = read_repo(repo, b"", files, FILES_MAX)
    waiting, seen = [(repo, b"", s) for s in submodules(repo)], 0
    while waiting:
        parent, before, raw = waiting.pop(0)
        seen += 1
        if seen > SUBMODULES:
            notes.append("There are more submodules than the app reads. Changes inside the others are not shown.")
            break
        folder, name = os.path.join(parent.root, raw), before + raw + b"/"
        try:
            inner = Repo(folder, until)
            if os.path.realpath(inner.root) != os.path.realpath(folder):
                continue
            more = read_repo(inner, name, files, FILES_MAX - len(files)) or more
            waiting += [(inner, name, s) for s in submodules(inner)]
        except Trouble as e:
            notes.append("Submodule %s: %s" % (shown(name, True), e))
    return {"ok": True, "root": shown(repo.root, True), "branch": shown(head.strip(), True), "commit": commit.decode().strip(),
            "files": files, "more": more, "notes": notes}


HUNK = re.compile(rb"^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@")


def line_of(sign, old, new, raw):
    text = shown(raw[:-1] if raw.endswith(b"\r") else raw)
    return [sign, old, new, text if len(text) <= LINE_CHARS else text[:LINE_CHARS] + " […]"]


def one_diff(ask, until):
    repo, prefix = open_folder(ask["cwd"], until), b""
    if ask.get("repo"):
        prefix = unpack(ask["repo"]) + b"/"
        inside = os.path.join(os.path.realpath(repo.root), prefix[:-1])
        if os.path.realpath(inside) != inside:
            raise Trouble("That file is outside the folder.")
        repo = Repo(inside, until)
    raw = unpack(ask["id"])
    old = unpack(ask["from"]) if ask.get("from") else None
    if is_secret(prefix + raw) or old is not None and is_secret(prefix + old):
        return {"ok": True, "secret": True, "lines": []}
    if ask["part"] == "untracked":
        return new_file(repo, raw)
    args = ["diff", "--unified=3", *DIFF]
    args += {"staged": ["--cached"], "conflict": ["--ours"]}.get(ask["part"], [])
    out, cut = repo.git(*args, "--", *([old] if old is not None else []), raw, most=DIFF_BYTES)
    lines, facts, o, n, inside = [], {}, 0, 0, False
    rows = out.split(b"\n")[:-1]
    for row in rows:
        m = HUNK.match(row)
        if m:
            inside, o, n = True, int(m.group(1)), int(m.group(2))
        elif row.startswith(b"diff --git "):
            inside = False
        if not inside:
            if row.startswith(b"Binary files "):
                facts["binary"] = True
            for key, start in (("mode_old", b"old mode "), ("mode_new", b"new mode ")):
                if row.startswith(start):
                    facts[key] = row[len(start):].decode("ascii", "replace")
            continue
        if len(lines) >= DIFF_LINES:
            cut = True
            break
        sign = row[:1]
        if m:
            lines.append(line_of("@", 0, 0, row))
        elif sign == b"+":
            lines.append(line_of("+", 0, n, row[1:]))
            n += 1
        elif sign == b"-":
            lines.append(line_of("-", o, 0, row[1:]))
            o += 1
        elif sign == b"\\":
            lines.append(line_of("\\", 0, 0, row[2:]))
        else:
            lines.append(line_of(" ", o, n, row[1:]))
            o, n = o + 1, n + 1
    return dict(facts, ok=True, lines=lines, cut=cut)


def new_file(repo, raw):
    path = os.path.join(repo.root, raw)
    try:
        if os.path.islink(path):
            return {"ok": True, "lines": [line_of("+", 0, 1, b"Link to " + os.readlink(path))]}
        if raw.endswith(b"/") or os.path.isdir(path):
            raise Trouble("This is another Git repository inside the folder. Its files are not listed here.")
        f, _ = open_plain(repo, raw)
        with f:
            data = f.read(DIFF_BYTES + 1)
    except FileNotFoundError:
        raise Trouble("This file is not there any more.")
    except PermissionError:
        raise Trouble("Your login on the server may not read this file.")
    if is_binary(data):
        return {"ok": True, "binary": True, "lines": []}
    rows = data[:DIFF_BYTES].split(b"\n")
    if rows[-1] == b"":
        rows.pop()
    cut = len(data) > DIFF_BYTES or len(rows) > DIFF_LINES
    return {"ok": True, "cut": cut, "lines": [line_of("+", 0, i + 1, r) for i, r in enumerate(rows[:DIFF_LINES])]}


COMMITS = 20
REFLOG = 500
# What HEAD's own log says when a commit was made, and not when a branch was switched, reset or moved forward.
MADE = re.compile(rb"^(commit\b|cherry-pick\b|revert\b|am\b|.*: Merge made by )")
REWROTE = re.compile(rb"^rebase\b.*\((pick|reword|edit|squash|fixup|continue)\)")


def proof(ask, until):
    repo = open_folder(ask["cwd"], until)
    reply = {"ok": True, "root": shown(repo.root, True)}
    if not ask.get("until"):
        out, cut = repo.git("status", "--porcelain=v2", "-z", "--untracked-files=all", "--ignore-submodules=dirty", "--find-renames")
        count, old = 0, False
        for entry in out.split(b"\0")[:-1]:
            # A renamed file's old name follows it.
            count, old = count + (0 if old else 1), not old and entry.startswith(b"2 ")
        reply["files"], reply["files_more"] = count, cut
    if ask.get("since"):
        reply.update(commits_made(repo, ask["since"] // 1000, (ask.get("until") or 0) // 1000))
    return reply


def commits_made(repo, since, end):
    head, _ = repo.git("rev-parse", "-q", "--verify", "HEAD", fine=(0, 1))
    if not head.strip():
        return {"commits": []}
    out, cut = repo.git("log", "-g", "-z", "-n", str(REFLOG), "--date=unix", "--format=%H%n%gd%n%at%n%gs%n%s", "HEAD")
    if not out.strip(b"\0\n"):
        return {"why": "Git keeps no log of the commits in this folder."}
    rows, found, oldest = out.split(b"\0"), {}, None
    for row in rows:
        bits = row.strip(b"\n").split(b"\n", 4)
        m = re.search(rb"@\{(\d+)\}$", bits[1]) if len(bits) == 5 else None
        if not m:
            continue
        at = oldest = int(m.group(1))
        if at < since or end and at > end or bits[0] in found:
            continue
        # A rebase writes old commits again: only the ones first written since then count.
        if MADE.match(bits[3]) or REWROTE.match(bits[3]) and int(bits[2]) >= since:
            found[bits[0]] = bits[4]
    remote, _ = repo.git("remote")
    fetched, _ = repo.git("config", "--get-regexp", r"^remote\..*\.fetch$", fine=(0, 1))
    commits, left = [], 0
    for commit, subject in found.items():
        name = commit.decode()
        refs, _ = repo.git("for-each-ref", "--contains", name, "--format=%(refname)", "refs/heads", "refs/tags", "refs/remotes")
        if not refs and repo.git("rev-list", "-n", "1", name, "--not", "HEAD")[0]:
            continue  # amended or thrown away since
        if len(commits) == COMMITS:
            left = 1
            break
        commits.append({"id": name[:9], "subject": shown(subject, True)[:200],
                        "pushed": any(r.startswith(b"refs/remotes/") for r in refs.split(b"\n"))})
    more = cut or left or len(rows) >= REFLOG and oldest is not None and oldest >= since
    return {"commits": commits, "more": bool(more), "remote": "none" if not remote.strip() else "known" if fetched.strip() else "unknown"}


MODES = {"list": changes, "diff": one_diff, "proof": proof}


def main(argv):
    try:
        reply = MODES[argv[1]](json.loads(argv[2]), time.time() + SECONDS)
    except Trouble as e:
        reply = {"ok": False, "why": str(e)}
    except Exception as e:
        reply = {"ok": False, "why": "The changes could not be read (%s)." % type(e).__name__}
    print(json.dumps(reply))


if __name__ == "__main__":
    main(sys.argv)
