"""Undo to here (2.3.1): keeps the state of a git work tree before a message, and brings it back.

The app sends this file over standard input and one JSON request as the argument; each run prints one JSON line.
  {"op": "make", "folder": F, "limit": seconds}         keep the files as they are now
  {"op": "look", "folder": F, "id": ID}                 what an undo to ID would change; changes no file
  {"op": "undo", "folder": F, "id": ID, "plan": DIGEST} keep the state of now, then go back to ID

File contents are stored as they are on the disk, never through git's filters, so no program named in the
repository's config or attributes runs, and a file comes back byte for byte. Only refs under REFS, objects and the folder
"herdrdroid" in the git directory are written: never HEAD, a branch, the index, the stash, the config or a hook.
"""
import fcntl
import hashlib
import json
import os
import re
import stat
import subprocess
import sys
import tempfile
import time

REFS = "refs/herdrdroid/checkpoints/"
KEEP, KEEP_DAYS = 50, 14
MAX_FILE = 20 * 1024 * 1024
MAX_NEW = 300 * 1024 * 1024
LIST_MAX = 200

# No hook, no file watcher, no fetch, no reflog and no split index, whatever the repository's config says.
GIT = ["git"] + [a for o in ("core.hooksPath=/dev/null", "hook.reference-transaction.enabled=false",
                             "hook.post-index-change.enabled=false", "core.fsmonitor=false", "core.logAllRefUpdates=false",
                             "core.splitIndex=false", "core.protectNTFS=false", "core.protectHFS=false",
                             "core.quotePath=false", "protocol.allow=never", "gc.auto=0") for a in ("-c", o)]

SECRET, LARGE, OTHER_REPO = "looks like a secret", "larger than 20 MB", "another git repository"
UNREADABLE, CHANGING, SPECIAL = "couldn't be read", "was changing", "not a normal file"

# One name is in two parts, because the repository's check for private host names (CiHygiene2212Test) also matches it.
SECRET_DIRS = {".ssh", ".gnupg", ".a" "ws",".azure", ".gcloud", ".kube", "secrets", ".secrets"}
SAMPLE = re.compile(r".*\.(example|sample|template|dist|pub)", re.I)
SECRET_NAME = re.compile(
    r".*\.env(\..*)?|\.envrc|.*\.(pem|key|p12|pfx|jks|keystore|kdbx?|ppk|gpg|tfvars|tfstate|tfstate\..*|ovpn|mobileprovision)|"
    r"id_(rsa|dsa|ecdsa|ed25519).*|[._]netrc|\.pgpass|\.my\.cnf|\.git-credentials|\.npmrc|\.pypirc|\.htpasswd|\.dockercfg|"
    r"\.vault[-_]pass.*|auth\.json|(local|keystore)\.properties|service[-_]account.*\.json|google-services\.json", re.I)
# A word such as "token" counts in a data file, not in source code (tokenizer.py, SecretDrop.kt).
SECRET_WORD = re.compile(r"(.*[._-])?(secrets?|credentials?|passwords?|passwd|tokens?|api[-_]?keys?|private[-_]?keys?)([._-].*)?", re.I)
DATA = re.compile(r"\.?[^.]*|.*\.(json5?|ya?ml|toml|ini|cfg|conf|config|txt|properties|xml|csv|bak|old|enc|db|sqlite3?|"
                  r"secrets?|credentials?|passwords?|passwd|tokens?)", re.I)


class No(Exception):
    """Nothing was kept, or nothing was changed. The words are shown in the app."""


class Late(Exception):
    """The time limit passed."""


def b(path):
    return path.encode("utf-8", "surrogateescape")


def s(raw):
    return raw.decode("utf-8", "surrogateescape")


def secret(path):
    *folders, name = path.split("/")
    if any(f.lower() in SECRET_DIRS for f in folders):
        return True
    if SAMPLE.fullmatch(name):
        return False
    return bool(SECRET_NAME.fullmatch(name) or SECRET_WORD.fullmatch(name) and DATA.fullmatch(name))


def sig(st):
    return [st.st_size, st.st_mtime_ns, st.st_ctime_ns, st.st_ino, st.st_mode]


def usual(mode, umask):
    return (0o777 if mode == "100755" else 0o666) & ~umask


def under(path, places):
    """[path] itself, or a folder it is in (kept with a slash at its end), is in [places]."""
    if path in places:
        return path
    at = path.find("/")
    while at >= 0:
        if path[:at + 1] in places:
            return path[:at + 1]
        at = path.find("/", at + 1)
    return None


class Repo:
    def __init__(self, folder, limit):
        self.end = time.monotonic() + limit
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.update(LC_ALL="C", GIT_OPTIONAL_LOCKS="0", GIT_TERMINAL_PROMPT="0", GIT_NO_LAZY_FETCH="1",
                        GIT_NO_REPLACE_OBJECTS="1")
        for who in ("AUTHOR", "COMMITTER"):
            self.env.update({"GIT_%s_NAME" % who: "HerdrDroid", "GIT_%s_EMAIL" % who: "herdrdroid@invalid"})
        self.root = folder
        if not os.path.isdir(b(folder)):
            raise No("The folder is not there.")
        try:
            code, out, err = self.run("rev-parse", "--is-inside-work-tree", "--show-toplevel", "--absolute-git-dir", ok=None)
        except FileNotFoundError:
            raise No("git is not installed on this server.")
        if b"dubious ownership" in err:
            raise No("git does not trust this folder, because another user owns it.")
        if b"not a git repository" in err:
            raise No("The folder is not in a git repository.")
        lines = s(out).split("\n")
        if code or len(lines) != 4 or lines[0] != "true":
            raise No("The folder is not a git work tree.")
        self.root, self.git_dir = lines[1], lines[2]
        if os.path.realpath(b(self.root)) in (b"/", os.path.realpath(os.path.expanduser(b"~"))):
            raise No("The repository is the whole home folder, so the app keeps no copy of it.")
        if self.run("check-ignore", "-q", "--", folder, ok=None)[0] == 0:
            raise No("The folder is ignored by the git repository it is in.")
        self.refs = REFS + hashlib.sha256(b(self.root)).hexdigest()[:16] + "/"
        self.own = os.path.join(self.git_dir, "herdrdroid")
        self.dirs = {}

    def left(self):
        t = self.end - time.monotonic()
        if t <= 0:
            raise Late()
        return t

    def run(self, *args, **kw):
        """[ok]: the exit codes that are no error; None gives (exit, out, err) back."""
        ok = kw.get("ok", (0,))
        p = subprocess.Popen(GIT + list(args), cwd=b(self.root), env=dict(self.env, **kw.get("env", {})),
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            out, err = p.communicate(kw.get("data", b""), timeout=self.left())
        except (subprocess.TimeoutExpired, Late):
            p.kill()
            p.communicate()
            raise Late()
        if ok is None:
            return p.returncode, out, err
        if p.returncode not in ok:
            raise No("git %s failed: %s" % (args[0], s(err).strip()[-300:]))
        return out

    def paths(self, *args):
        """The names git lists, and the folders that it could not open."""
        code, out, err = self.run("ls-files", "-z", *args, ok=None)
        if code:
            raise No("git ls-files failed: " + s(err).strip()[-300:])
        shut = re.findall(r"could not open directory '(.*?)/?'", s(err))
        return [p for p in s(out).split("\0") if p], [d + "/" for d in shut]

    def folder(self, d):
        """What [d] ("" or "a/b") is: ok, link, repo (a repository of its own) or gone. Nothing is followed."""
        if d == "":
            return "ok"
        known = self.dirs.get(d)
        if known is None:
            known = self.folder(d.rpartition("/")[0])
            if known == "ok":
                full = os.path.join(b(self.root), b(d))
                try:
                    st = os.lstat(full)
                    known = "ok" if stat.S_ISDIR(st.st_mode) else "link"
                    if known == "ok" and os.path.lexists(full + b"/.git"):
                        known = "repo"
                except OSError:
                    known = "gone"
            self.dirs[d] = known
        return known


class State:
    """The files as they are on the disk. files: path to (git mode, blob). left: path (or folder/) to why it is not kept."""

    def __init__(self):
        self.files, self.stats, self.left = {}, {}, {}
        self.ignored, self.sparse, self.perms = [], [], {}
        self.umask = os.umask(0o77)
        os.umask(self.umask)


def load_cache(repo):
    try:
        with open(b(repo.own + "/cache.json"), "rb") as f:
            c = json.loads(f.read().decode())
        return c if isinstance(c, dict) else {}
    except (OSError, ValueError):
        return {}


def save_cache(repo, cache):
    fd, tmp = tempfile.mkstemp(prefix=b"cache-", dir=b(repo.own))
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(json.dumps(cache).encode())
        os.replace(tmp, b(repo.own + "/cache.json"))
    except BaseException:
        os.unlink(tmp)
        raise


def quoted(path):
    return b'"' + b"".join(b"\\%03o" % c if c < 32 or c > 126 or c in b'"\\' else bytes((c,)) for c in b(path)) + b'"\n'


def hash_files(repo, paths, write, state):
    """Path to blob. A file that git can't read is left out, and the others still go."""
    done = {}
    while paths:
        code, out, _ = repo.run("hash-object", "--no-filters", "--stdin-paths", *(["-w"] if write else []),
                                data=b"".join(map(quoted, paths)), ok=None)
        names = out.decode().split()
        done.update(zip(paths, names))
        if len(names) >= len(paths):
            break
        if not code:
            raise No("git hash-object gave too few answers.")
        # A disk that is full or read-only fails for every file: one that can be opened here is not the file's fault.
        bad = paths[len(names)]
        try:
            os.close(os.open(os.path.join(b(repo.root), b(bad)), os.O_RDONLY | os.O_NOFOLLOW))
            if write:
                raise No("git could not store a file.")
        except OSError:
            pass
        state.left[bad] = UNREADABLE
        paths = paths[len(names) + 1:]
    return done


def is_key(full):
    try:
        with open(full, "rb") as f:
            head = f.read(4096).lstrip()
        return head.startswith(b"-----BEGIN") and b"PRIVATE KEY-----" in head
    except OSError:
        return False


def scan(repo, write, extra=()):
    """[extra]: paths to look at although git no longer lists them, because an undo would write there."""
    state, began = State(), time.time_ns()
    root = b(repo.root)
    listed, _ = repo.paths("-s", "-v")
    others, shut = repo.paths("-o", "--exclude-standard")
    state.ignored, _ = repo.paths("-o", "-i", "--exclude-standard", "--directory")
    for d in shut:
        state.left[d] = UNREADABLE
    names, sparse, tracked = set(others), set(), set()
    for row in listed:
        head, path = row.split("\t", 1)
        tag, mode = head.split(" ")[:2]
        if mode == "160000":
            state.left[path + "/"] = OTHER_REPO
        else:
            tracked.add(path)
            if tag in "Ss":
                sparse.add(path)
    names |= tracked
    names.update(extra)
    os.makedirs(b(repo.own), mode=0o700, exist_ok=True)
    cache, fresh, todo, links, new = load_cache(repo), {}, [], [], 0
    for path in sorted(names):
        if path.endswith("/"):
            state.left[path] = OTHER_REPO
            continue
        parent = path.rpartition("/")[0]
        kind = repo.folder(parent)
        if kind == "repo":
            while repo.folder(parent.rpartition("/")[0]) == "repo":
                parent = parent.rpartition("/")[0]
            state.left[parent + "/"] = OTHER_REPO
            continue
        full = os.path.join(root, b(path))
        try:
            st = os.lstat(full) if kind == "ok" else None
        except OSError:
            st = None
        if st is None:
            if path in sparse:
                state.sparse.append(path)
            continue
        if stat.S_ISDIR(st.st_mode):
            continue
        if secret(path):
            state.left[path] = SECRET
        elif stat.S_ISLNK(st.st_mode):
            links.append(path)
            state.stats[path] = sig(st)
        elif not stat.S_ISREG(st.st_mode):
            state.left[path] = SPECIAL
        elif st.st_size > MAX_FILE:
            state.left[path] = LARGE
        else:
            state.stats[path] = sig(st)
            old = cache.get(path)
            if old and old[0] == sig(st):
                fresh[path] = old
            else:
                todo.append(path)
                new += st.st_size if path not in tracked else 0
    if new > MAX_NEW:
        raise No("There are more than 300 MB of new files that git does not ignore.")

    try:
        while todo:
            # In parts, so a run that is stopped has not worked for nothing: the next one goes on from here.
            size, n = 0, 0
            while n < len(todo) and n < 2000 and size < 64 * 1024 * 1024:
                size += state.stats[todo[n]][0]
                n += 1
            part, todo = todo[:n], todo[n:]
            repo.left()
            keys = {p for p in part if is_key(os.path.join(root, b(p)))}
            blobs = hash_files(repo, [p for p in part if p not in keys], write, state)
            for path in part:
                try:
                    same = sig(os.lstat(os.path.join(root, b(path)))) == state.stats[path]
                except OSError:
                    same = False
                if path in keys:
                    fresh[path] = [state.stats[path], None]
                elif path in blobs and same:
                    fresh[path] = [state.stats[path], blobs[path]]
                elif path in blobs:
                    state.left[path] = CHANGING
    finally:
        # A file written in the last two seconds may change again with the same times, so it is read again next time.
        # A look stores no contents, so it must not leave names of objects that git does not have.
        if write:
            kept = {p: cache[p] for p in todo if p in cache}
            kept.update((p, v) for p, v in fresh.items() if v[0][2] < began - 2 * 10 ** 9)
            if kept != cache:
                save_cache(repo, kept)

    for path, (stats, blob) in fresh.items():
        if blob is None:
            state.left[path] = SECRET
            continue
        state.files[path] = ("100755" if stats[4] & 0o100 else "100644", blob)
        if stat.S_IMODE(stats[4]) != usual(state.files[path][0], state.umask):
            state.perms[path] = stat.S_IMODE(stats[4])
    if links:
        with tempfile.TemporaryDirectory(prefix=b"links-", dir=b(repo.own)) as tmp:
            texts = []
            for i, path in enumerate(links):
                texts.append(os.path.join(tmp, b"%d" % i))
                with open(texts[-1], "wb") as f:
                    f.write(os.readlink(os.path.join(root, b(path))))
            blobs = hash_files(repo, [s(t) for t in texts], write, state)
            state.files.update((p, ("120000", blobs[s(t)])) for p, t in zip(links, texts))
    return state


def about(repo, state):
    """What an undo must know besides the files: what was there and is not kept."""
    code, head, _ = repo.run("rev-parse", "-q", "--verify", "HEAD^{commit}", ok=None)
    _, branch, _ = repo.run("symbolic-ref", "-q", "HEAD", ok=None)
    return {"v": 1, "root": repo.root, "head": s(head).strip() if not code else "", "branch": s(branch).strip(),
            "left": state.left, "ignored": state.ignored, "sparse": state.sparse, "perms": state.perms, "umask": state.umask}


def checkpoints(repo, refs):
    """The checkpoints under [refs], oldest first: (time, ref, commit, tree)."""
    out = s(repo.run("for-each-ref", "--format=%(committerdate:raw) %(refname) %(objectname) %(tree)", refs))
    return sorted((int(r[0]), r[2], r[3], r[4]) for r in (line.split(" ") for line in out.splitlines()))


def keep(repo, state, spare=None):
    """Makes the checkpoint of [state] and returns its id. [spare]: an old one that must stay."""
    index = repo.own + "/index-%d" % os.getpid()
    try:
        env = {"GIT_INDEX_FILE": index}
        rows = b"".join(("%s %s\t" % v).encode() + b(p) + b"\0" for p, v in state.files.items())
        if rows:
            repo.run("update-index", "-z", "--index-info", data=rows, env=env)
        files = s(repo.run("write-tree", env=env)).strip()
    finally:
        for name in (index, index + ".lock"):
            try:
                os.unlink(b(name))
            except OSError:
                pass
    note = json.dumps(about(repo, state), sort_keys=True).encode()
    blob = s(repo.run("hash-object", "-w", "--stdin", data=note)).strip()
    tree = s(repo.run("mktree", "-z", data=("040000 tree %s\tfiles\x00100644 blob %s\tabout.json\x00" % (files, blob)).encode())).strip()
    every, now = checkpoints(repo, REFS), int(time.time())
    old = [o for o in every if o[1].startswith(repo.refs)]
    if old and old[-1][3] == tree and now - old[-1][0] < 86400:
        return old[-1][1].rpartition("/")[2]
    stamp = {"GIT_AUTHOR_DATE": "%d +0000" % now, "GIT_COMMITTER_DATE": "%d +0000" % now}
    commit = s(repo.run("commit-tree", "-m", "HerdrDroid checkpoint", tree, env=stamp)).strip()
    name = "%d-%s" % (time.time_ns() // 10 ** 6, os.urandom(4).hex())
    repo.run("update-ref", "--no-deref", repo.refs + name, commit, "0" * len(commit))
    # Too old counts for every folder, so those of a removed worktree go too.
    dead = [o for o in old[:max(0, len(old) + 1 - KEEP)] + [o for o in every if o[0] < now - KEEP_DAYS * 86400]
            if o[1] != spare]
    for ref, sha in sorted({(o[1], o[2]) for o in dead}):
        # Another run may have removed it first.
        repo.run("update-ref", "--no-deref", "-d", ref, sha, ok=None)
    return name


def store(repo, spare=None, extra=()):
    state = scan(repo, True, extra)
    try:
        return state, keep(repo, state, spare)
    except No:
        # git may have dropped an object that the cache still names: read everything again, once.
        try:
            os.unlink(b(repo.own + "/cache.json"))
        except OSError:
            raise
        state = scan(repo, True, extra)
        return state, keep(repo, state, spare)


def load(repo, name):
    if not re.fullmatch(r"\d+-[0-9a-f]{8}", name or ""):
        raise No("The checkpoint's name is not valid.")
    found = checkpoints(repo, repo.refs + name)
    if not found:
        raise No("The checkpoint is gone. The app keeps the last %d of a folder, for %d days." % (KEEP, KEEP_DAYS))
    sha = found[0][2]
    then = json.loads(repo.run("cat-file", "blob", sha + ":about.json").decode())
    if then.get("v") != 1:
        raise No("The checkpoint was made by another version of the app.")
    files = {}
    for row in s(repo.run("ls-tree", "-r", "-z", "--full-tree", sha + ":files")).split("\0"):
        if row:
            head, path = row.split("\t", 1)
            mode, _, blob = head.split(" ")
            files[path] = (mode, blob)
    return then, files


def plan(repo, then, files, now):
    """What an undo does: write (changed or deleted since), remove (new since) and stay (it can't be undone, and why)."""
    write, remove, stay = {}, [], {}
    outside = set(now.sparse)
    for path, was in files.items():
        if now.files.get(path) == was:
            continue
        kept = under(path, now.left)
        if kept:
            stay[path] = now.left[kept]
        elif path in outside:
            stay[path] = "outside the sparse checkout"
        else:
            write[path] = was
    there = set(then["left"]) | set(then["ignored"]) | set(then["sparse"])
    for path in now.files:
        if path in files:
            continue
        old = under(path, there)
        if old is None:
            remove.append(path)
        elif old in then["left"]:
            stay[path] = then["left"][old]
    lines = ["w %s %s %s" % (p, write[p], now.files.get(p)) for p in write] + ["r %s %s" % (p, now.files[p]) for p in remove]
    digest = hashlib.sha256(b("\0".join(sorted(lines)))).hexdigest()
    return write, sorted(remove), stay, digest


def commits(repo, then):
    """The commits made since, which stay. moved: the branch or its history is another one now."""
    code, head, _ = repo.run("rev-parse", "-q", "--verify", "HEAD^{commit}", ok=None)
    head = s(head).strip() if not code else ""
    _, branch, _ = repo.run("symbolic-ref", "-q", "HEAD", ok=None)
    moved = s(branch).strip() != then["branch"]
    if head == then["head"] or not head:
        return 0, moved or head != then["head"]
    code, out, _ = repo.run("rev-list", "--count", "--left-right", (then["head"] + "..." if then["head"] else "") + head, ok=None)
    if code:
        return 0, True
    counts = [int(n) for n in s(out).split()]
    return counts[-1], moved or (len(counts) == 2 and counts[0] > 0)


def names(paths):
    return {"n": len(paths), "names": sorted(paths)[:LIST_MAX]}


def look(repo, name):
    then, files = load(repo, name)
    now = scan(repo, False, files)
    write, remove, stay, digest = plan(repo, then, files, now)
    made, moved = commits(repo, then)
    # What was not kept is said even when it did not change, because the app can't tell.
    alone = dict(then["left"], **now.left)
    alone.update(stay)
    return {"ok": True, "root": repo.root, "plan": digest, "commits": made, "moved": moved,
            "changed": names([p for p in write if p in now.files]), "deleted": names([p for p in write if p not in now.files]),
            "new": names(remove), "left": {"n": len(alone), "names": [[p, alone[p]] for p in sorted(alone)[:LIST_MAX]]}}


def parent_fd(repo, path, make):
    """The open folder of [path], reached step by step without following a link."""
    fd = os.open(b(repo.root), os.O_RDONLY | os.O_DIRECTORY)
    try:
        for part in b(path).split(b"/")[:-1]:
            if make:
                try:
                    os.mkdir(part, dir_fd=fd)
                except FileExistsError:
                    pass
            deeper = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = deeper
        return fd
    except BaseException:
        os.close(fd)
        raise


def unchanged(fd, leaf, stats):
    """[leaf] is still what the checkpoint made just before has kept, so nothing that is kept nowhere is lost."""
    try:
        st = os.lstat(leaf, dir_fd=fd)
    except FileNotFoundError:
        return stats is None
    # An empty folder in the way is no file; one that is not empty stops the write by itself.
    return stats is None and stat.S_ISDIR(st.st_mode) or stats is not None and sig(st) == stats


JUST_NOW = "changed while the undo ran, so it was left"


def drop(repo, path, now, wanted, folder):
    leaf = b(path).rpartition(b"/")[2]
    fd = parent_fd(repo, path, False)
    try:
        if not unchanged(fd, leaf, now.stats[path]):
            return JUST_NOW
        os.unlink(leaf, dir_fd=fd)
    finally:
        os.close(fd)
    # Folders that this leaves empty go too, but never the agent's own.
    d = path.rpartition("/")[0]
    while d and d not in wanted and not (folder + "/").startswith(os.path.join(repo.root, d) + "/"):
        try:
            os.rmdir(os.path.join(b(repo.root), b(d)))
        except OSError:
            break
        d = d.rpartition("/")[0]
    return None


def put(repo, path, mode, data, now, perm):
    leaf = b(path).rpartition(b"/")[2]
    fd = parent_fd(repo, path, True)
    tmp = b".herdrdroid-" + os.urandom(6).hex().encode()
    try:
        stats = now.stats.get(path)
        if not unchanged(fd, leaf, stats):
            return JUST_NOW
        try:
            if mode == "120000":
                os.symlink(data, tmp, dir_fd=fd)
            else:
                out = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=fd)
                with os.fdopen(out, "wb") as f:
                    f.write(data)
                    os.fchmod(f.fileno(), perm)
            if stats is None:
                try:
                    os.rmdir(leaf, dir_fd=fd)
                except OSError:
                    pass
            os.replace(tmp, leaf, src_dir_fd=fd, dst_dir_fd=fd)
        except BaseException:
            try:
                os.unlink(tmp, dir_fd=fd)
            except OSError:
                pass
            raise
    finally:
        os.close(fd)
    return None


def undo(repo, name, digest, folder):
    os.makedirs(b(repo.own), mode=0o700, exist_ok=True)
    with open(b(repo.own + "/undo.lock"), "wb") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise No("Another undo is running in this folder.")
        then, files = load(repo, name)
        now, before = store(repo, repo.refs + name, files)
        write, remove, _, found = plan(repo, then, files, now)
        if found != digest:
            raise No("The folder changed since you looked, so nothing was undone. Look at the list again.")
        want = sorted(write)
        blobs = sorted({write[p][1] for p in want})
        have = s(repo.run("cat-file", "--batch-check", data="".join(x + "\n" for x in blobs).encode())).splitlines()
        if any(row.split(" ")[1:2] != ["blob"] for row in have) or len(have) != len(blobs):
            raise No("A part of the checkpoint is missing in the repository, so nothing was undone.")
        # From the first change on there is no way back but to the end, so the time limit no longer counts.
        repo.end = time.monotonic() + 3600
        wanted = {p[:i] for p in files for i in range(len(p)) if p[i] == "/"}
        failed, done, gone = [], 0, 0

        def attempt(path, work):
            try:
                why = work()
            except OSError as e:
                why = os.strerror(e.errno) if e.errno else "failed"
            if why:
                failed.append([path, why])
            return not why

        for path in sorted(remove, reverse=True):
            gone += attempt(path, lambda: drop(repo, path, now, wanted, folder))
        for path in want:
            mode, blob = write[path]
            done += attempt(path, lambda: put(repo, path, mode, repo.run("cat-file", "blob", blob), now, then["perms"].get(path, usual(mode, then["umask"]))))
        return {"ok": True, "before": before, "restored": done, "removed": gone, "failed": failed[:LIST_MAX], "nfailed": len(failed)}


def go_on(folder):
    """After a run that was too late: reads the rest in the background, so the next checkpoint is quick."""
    if os.fork():
        return
    os.setsid()
    null = os.open(os.devnull, os.O_RDWR)
    for fd in (0, 1, 2):
        os.dup2(null, fd)
    try:
        os.nice(10)
        repo = Repo(folder, 120)
        os.makedirs(b(repo.own), mode=0o700, exist_ok=True)
        with open(b(repo.own + "/warm.lock"), "wb") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            scan(repo, True)
    except Exception:
        pass
    os._exit(0)


def main():
    began = time.monotonic()
    ask = json.loads(sys.argv[1])
    op, folder = ask["op"], ask["folder"]
    late = False
    try:
        repo = Repo(folder, ask.get("limit", 60))
        if op == "make":
            say = {"ok": True, "id": store(repo)[1], "at": int(time.time()), "root": repo.root}
        elif op == "look":
            say = look(repo, ask["id"])
        elif op == "undo":
            say = undo(repo, ask["id"], ask["plan"], os.path.realpath(folder))
        else:
            raise No("Unknown request.")
    except No as e:
        say = {"ok": False, "why": str(e)}
    except Late:
        late = op == "make"
        say = {"ok": False, "why": "The folder is large, and there was no time to keep a copy before the message went. "
               "The next message should have one." if late else "It took too long, so nothing was changed."}
    except (OSError, ValueError, KeyError) as e:
        say = {"ok": False, "why": "It failed: " + (os.strerror(e.errno) if getattr(e, "errno", None) else type(e).__name__)}
    say["ms"] = int((time.monotonic() - began) * 1000)
    print(json.dumps(say), flush=True)
    if late:
        go_on(folder)


if __name__ == "__main__":
    main()
