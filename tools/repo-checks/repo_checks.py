#!/usr/bin/env python3
"""repo_checks: commit-time and CI checks for leaks and house style (Python 3.10+, stdlib only).

Modes (exactly one):
  --staged         staged (index) content only: the pre-commit hook
  --all [--rev R]  every tracked file (working tree, or the tree of revision R, read-only)
  --range A..B     files changed between A and B, content as of B: CI on a pull request

Exit 0 clean, 1 findings, 2 usage or config error.
Run as: python3 -I tools/repo-checks/repo_checks.py --staged

Configuration is .repo-checks.json at the repository root; see tools/repo-checks/README.md.
Private patterns (host names, names, addresses) are never committed: they come from a local file
named by --patterns-file, the REPO_CHECKS_PATTERNS environment variable, or
<git common dir>/info/repo-checks-patterns.txt. Without one, only the generic rules run.
"""
import argparse
import fnmatch
import hashlib
import json
import os
import posixpath
import re
import subprocess
import sys

EM_DASH = chr(0x2014)
CONFIG_NAME = ".repo-checks.json"
LOCAL_PATTERNS = "info/repo-checks-patterns.txt"
MAX_SCAN_BYTES = 2 * 1024 * 1024
RULES = ("private-pattern", "ip", "email", "home-path", "private-key", "token",
         "em-dash", "readme-path", "size-budget", "test-idle-rule", "loop-key",
         "plugin-manifest")
# Findings of these rules can only be allowlisted occurrence by occurrence (a "lines" fingerprint),
# never by a path glob alone, so a real key added later next to a fixture is still caught.
EXACT_ONLY = ("token", "private-key")

GENERIC = [
    ("ip", "rfc1918-ip", re.compile(
        r"(?<![\d.])(?:10(?:\.\d{1,3}){3}|192\.168(?:\.\d{1,3}){2}"
        r"|172\.(?:1[6-9]|2\d|3[01])(?:\.\d{1,3}){2})(?![\d])")),
    ("home-path", "home-path", re.compile(r"(?:/home|/Users)/([A-Za-z0-9_][A-Za-z0-9_.-]*)")),
    ("private-key", "private-key-header", re.compile(
        r"-----BEGIN (?:[A-Z]+ )*PRIVATE KEY(?: BLOCK)?-----")),
    ("token", "token-ghp", re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}")),
    ("token", "token-github-pat", re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}")),
    ("token", "token-sk", re.compile(r"\bsk-[A-Za-z0-9_-]{20,}")),
    ("token", "token-akia", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
]
EMAIL_RE = re.compile(r"([A-Za-z0-9._%+-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.([A-Za-z]{2,}))")
FILE_TLDS = {"png", "jpg", "jpeg", "gif", "svg", "webp", "ico", "bmp", "avif", "mp4", "webm",
             "js", "ts", "css", "json", "md", "txt", "so", "a", "py", "kt", "java"}
# RFC 2606 and RFC 6761 reserve these names: they never reach a real mailbox.
RESERVED_TLDS = {"test", "invalid", "example", "localhost"}
SAFE_EMAIL_DOMAINS = {"example.com", "example.org", "example.net"}
# Kotlin labels such as this@Outer.member look like addresses.
KOTLIN_LABELS = {"this", "return", "break", "continue", "super"}
PLACEHOLDER_USERS = {"user", "username", "you", "your-user", "yourname", "runner", "name", "me",
                     "foo", "bar", "example", "USER", "<user>", "ubuntu", "root"}
PATH_EXTS = (".md", ".py", ".sh", ".json", ".toml", ".yml", ".yaml", ".kt", ".kts", ".ts",
             ".js", ".txt", ".gradle", ".xml", ".java", ".c", ".h", ".rs", ".go", ".html",
             ".css", ".cfg", ".ini")


class Finding:
    def __init__(self, path, line, rule, name, note="", fingerprint=""):
        self.path, self.line, self.rule, self.name = path, line, rule, name
        self.note, self.fingerprint = note, fingerprint


def mask(value):
    """Never echo a secret-looking value in full."""
    value = value.strip()
    if len(value) <= 4:
        return "*" * len(value)
    return value[:2] + "*" * min(len(value) - 2, 8) + " (len %d)" % len(value)


def fingerprint(path, rule, line_text):
    """Identifies one occurrence: the file, the rule and the stripped line, not the line number."""
    h = hashlib.sha256()
    h.update(("%s\0%s\0%s" % (path, rule, line_text.strip())).encode("utf-8", "surrogateescape"))
    return h.hexdigest()[:16]


def git(repo, *args, check=True, input_bytes=None):
    p = subprocess.run(["git", "-C", repo] + list(args), input=input_bytes,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and p.returncode != 0:
        raise RuntimeError("git %s failed: %s" % (" ".join(args), p.stderr.decode(errors="replace").strip()))
    return p.stdout


def nul_list(data):
    return [x.decode("utf-8", "surrogateescape") for x in data.split(b"\0") if x]


def read_batch(repo, specs):
    """specs: list of 'REV:path'. Returns a list of bytes, or None for a missing path or a non-blob."""
    if not specs:
        return []
    inp = ("\n".join(specs) + "\n").encode("utf-8", "surrogateescape")
    out = git(repo, "cat-file", "--batch", input_bytes=inp)
    res, pos = [], 0
    for _ in specs:
        nl = out.index(b"\n", pos)
        head = out[pos:nl].split(b" ")
        pos = nl + 1
        if len(head) == 3 and head[1] == b"blob":
            size = int(head[2])
            res.append(out[pos:pos + size])
            pos += size + 1
        else:
            res.append(None)
    return res


def tree_sizes(repo, rev):
    """{path: size} for the blobs of rev (ls-tree -l)."""
    out = git(repo, "ls-tree", "-r", "-l", "-z", rev)
    sizes = {}
    for rec in nul_list(out):
        meta, path = rec.split("\t", 1)
        parts = meta.split()
        if len(parts) == 4 and parts[1] == "blob" and parts[3].isdigit():
            sizes[path] = int(parts[3])
    return sizes


def index_sizes(repo, paths):
    """{path: size} for staged blobs, by object id."""
    if not paths:
        return {}
    out = git(repo, "ls-files", "-s", "-z", "--", *paths)
    ids = {}
    for rec in nul_list(out):
        meta, path = rec.split("\t", 1)
        ids[path] = meta.split()[1]
    if not ids:
        return {}
    order = list(ids)
    inp = ("\n".join(ids[p] for p in order) + "\n").encode()
    lines = git(repo, "cat-file", "--batch-check", input_bytes=inp).decode().splitlines()
    sizes = {}
    for p, line in zip(order, lines):
        parts = line.split()
        if len(parts) == 3 and parts[1] == "blob":
            sizes[p] = int(parts[2])
    return sizes


def load_config(repo, rev=None):
    """The configuration of the tree being checked: with [rev], that revision's own .repo-checks.json (never the
    working tree's, which may belong to another branch or be absent); otherwise the working tree's."""
    if rev:
        data = read_batch(repo, ["%s:%s" % (rev, CONFIG_NAME)])[0]
        if data is None:
            return {}
        cfg = json.loads(data.decode("utf-8"))
    else:
        p = os.path.join(repo, CONFIG_NAME)
        if not os.path.isfile(p):
            return {}
        with open(p, encoding="utf-8") as f:
            cfg = json.load(f)
    for i, a in enumerate(cfg.get("allowlist", []), 1):
        if not str(a.get("reason", "")).strip():
            raise ValueError("allowlist entry %d has no reason" % i)
        if not a.get("paths"):
            raise ValueError("allowlist entry %d has no paths" % i)
        rules = a.get("rules")
        if not rules:
            raise ValueError("allowlist entry %d has no rules (name them; '*' is not allowed)" % i)
        for r in rules:
            if r == "*":
                raise ValueError("allowlist entry %d: rule '*' is not allowed, name the rules" % i)
        if not a.get("lines"):
            for r in rules:
                if r in EXACT_ONLY:
                    raise ValueError("allowlist entry %d: rule %s needs 'lines' fingerprints" % (i, r))
    for i, e in enumerate(cfg.get("loop_key_exceptions", []), 1):
        if not all(str(e.get(k, "")).strip() for k in ("file", "loop", "reason")):
            raise ValueError("loop_key_exceptions entry %d needs file, loop and a reason" % i)
    for i, s in enumerate(cfg.get("size_budgets", []), 1):
        if not str(s.get("reason", "")).strip() or not s.get("paths") or "kb" not in s:
            raise ValueError("size_budgets entry %d needs paths, kb and a reason" % i)
    for i, s in enumerate(cfg.get("exempt_spans", []), 1):
        if not str(s.get("reason", "")).strip() or not s.get("regex"):
            raise ValueError("exempt_spans entry %d needs regex and a reason" % i)
        try:
            re.compile(s["regex"])
        except re.error as e:
            raise ValueError("exempt_spans entry %d: bad regex: %s" % (i, e))
    return cfg


def load_private(path):
    """List of (name, compiled), or None when the file is missing."""
    path = os.path.expanduser(path)
    if not os.path.isfile(path):
        return None
    out = []
    with open(path, encoding="utf-8") as f:
        for n, raw in enumerate(f, 1):
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            name = "p%d" % n
            if " :: " in line:
                name, line = [x.strip() for x in line.split(" :: ", 1)]
            try:
                out.append((name, re.compile(line)))
            except re.error as e:
                raise ValueError("bad regex in patterns file line %d: %s" % (n, e))
    return out


def glob_match(path, globs):
    if isinstance(globs, str):
        globs = [globs]
    for g in globs:
        if g.endswith("/") and path.startswith(g):
            return True
        if fnmatch.fnmatchcase(path, g):
            return True
    return False


def allowlist_match(cfg, f):
    """Index of the first allowlist entry that covers f, or None."""
    for i, a in enumerate(cfg.get("allowlist", [])):
        rules = a.get("rules", [])
        if f.rule not in rules and f.name not in rules:
            continue
        if not glob_match(f.path, a["paths"]):
            continue
        lines = a.get("lines")
        if lines and f.fingerprint not in lines:
            continue
        if not lines and f.rule in EXACT_ONLY:
            continue
        return i
    return None


def is_env_file(path):
    base = posixpath.basename(path)
    pre = chr(46) + "en" + "v"
    return base.startswith(pre) and base != pre + ".example"


def email_ok(m, cfg):
    local, domain, tld = m.group(1), m.group(2).lower(), m.group(3).lower()
    low = m.group(0).lower()
    if tld in FILE_TLDS or tld in RESERVED_TLDS or "noreply" in low or domain in SAFE_EMAIL_DOMAINS:
        return True
    if local in KOTLIN_LABELS:
        return True
    if any(domain.endswith("." + d) for d in SAFE_EMAIL_DOMAINS):
        return True
    for pat in cfg.get("email_allow", []):
        if fnmatch.fnmatchcase(low, pat.lower()):
            return True
    return False


def blank_spans(line, spans):
    for rx in spans:
        line = rx.sub(lambda m: " " * len(m.group(0)), line)
    return line


PLUGIN_RE = re.compile(r"^plugins/[^/]+/plugin\.toml$")
PLUGIN_TOP_KEYS = ("id", "name", "version", "runs", "description", "min_herdr_version",
                   "needs", "better", "shows", "answers", "home")
PLUGIN_TOP_REQUIRED = ("id", "name", "version", "runs", "description", "needs", "shows", "home")
PLUGIN_RUNS = ("herdr", "hermes")
PLUGIN_NEEDS = ("python3", "python3.12", "usr-python3", "ps", "git", "hermes", "queue")
PLUGIN_SCOPES = ("per-server", "all")
PLUGIN_LIFECYCLE = {
    "herdr": {"install": "link", "update": "relink", "remove": "unlink", "check": "info"},
    "hermes": {"install": "validate-enable", "update": "revalidate-enable",
               "remove": "disable", "check": "list"},
}
PLUGIN_ID_RE = re.compile(r"^[a-z0-9-]+(?:\.[a-z0-9-]+)*$")
PLUGIN_VERSION_RE = re.compile(r"^\d+\.\d+\.\d+$")
PLUGIN_SHA_RE = re.compile(r"^[0-9a-f]{64}$")
PLUGIN_KEY_RE = re.compile(r"^[a-z0-9-]+$")
PLUGIN_FILE_RE = re.compile(r"^[A-Za-z0-9._-]+$")
PLUGIN_LEAF_RE = re.compile(r"^[A-Za-z0-9._/-]+$")
# A command in ~/.local/bin: always with this prefix, so that it can never stand in for another program.
PLUGIN_LINK_RE = re.compile(r"^user(-[a-z0-9]+)+$")
PLUGIN_FOLDER_RE = re.compile(r"^plugins/([^/]+)(?:/(.*))?$")
PLUGIN_IGNORED_FILES = ("plugin.toml", "README.md")
PLUGIN_IGNORED_DIRS = ("tests",)


def check_plugin_tree(tracked, read_text, out):
    """Across every plugins/<key>/ folder: one manifest each, no two ids or titles
    alike, and no file on disk that its manifest does not list (plugin.toml, README.md
    and a tests/ folder excepted). read_text(relpath) is text or None; a manifest that
    cannot be read is left to check_plugin_manifest, which reports it."""
    specs = {}
    for path in sorted(tracked):
        m = PLUGIN_FOLDER_RE.match(path)
        if not m:
            continue
        key, rest = m.group(1), m.group(2)
        if rest is None or rest == "":
            continue
        specs.setdefault(key, {"manifest": "plugins/%s/plugin.toml" % key, "files": set()})
        specs[key]["files"].add(rest)

    seen_id, seen_title = {}, {}
    for key, info in sorted(specs.items()):
        manifest = info["manifest"]
        if manifest not in tracked:
            out.append(Finding(manifest, 0, "plugin-manifest", "missing-manifest", key,
                               fingerprint(manifest, "plugin-manifest", "missing-manifest %s" % key)))
            continue
        text = read_text(manifest)
        if text is None:
            continue
        tables, errors = parse_plugin_toml(text)
        if errors:
            continue  # the manifest is malformed; its own check names the line
        top = tables[""]
        ident = top.get("id")
        if ident and ident in seen_id:
            out.append(Finding(manifest, 0, "plugin-manifest", "duplicate-id", ident,
                               fingerprint(manifest, "plugin-manifest", "duplicate-id %s" % ident)))
        elif ident:
            seen_id[ident] = key
        title = top.get("name")
        if title and title in seen_title:
            out.append(Finding(manifest, 0, "plugin-manifest", "duplicate-title", title,
                               fingerprint(manifest, "plugin-manifest", "duplicate-title %s" % title)))
        elif title:
            seen_title[title] = key
        listed = set(entry.get("path", "") for entry in tables["files"])
        for rest in sorted(info["files"]):
            if rest in listed or rest in PLUGIN_IGNORED_FILES:
                continue
            parts = rest.split("/")
            if parts[0] in PLUGIN_IGNORED_DIRS:
                continue
            out.append(Finding("plugins/%s/%s" % (key, rest), 0, "plugin-manifest", "unlisted-file", rest,
                               fingerprint("plugins/%s/%s" % (key, rest), "plugin-manifest",
                                           "unlisted-file %s" % rest)))


def parse_plugin_toml(text):
    """The fixed plugin.toml subset: top-level scalars, [lifecycle], [[files]],
    [[settings]], [[links]], [[leaves]]. Returns (tables, errors); tables maps section names
    to dicts (or lists of dicts for [[...]])."""
    tables = {"": {}, "lifecycle": {}, "files": [], "settings": [], "links": [], "leaves": []}
    cur = ""
    errors = []
    for ln, raw in enumerate(text.split("\n"), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        m = re.match(r"^\[\[([A-Za-z]+)\]\]$", line)
        if m:
            cur = m.group(1)
            if cur not in ("files", "settings", "links", "leaves"):
                errors.append((ln, "unknown-section", cur))
                cur = ""
            else:
                tables[cur].append({})
            continue
        m = re.match(r"^\[([A-Za-z]+)\]$", line)
        if m:
            cur = m.group(1)
            if cur != "lifecycle":
                errors.append((ln, "unknown-section", cur))
                cur = ""
            continue
        m = re.match(r'^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"(.*)"$', line)
        if m and cur in ("", "lifecycle", "files", "settings", "links", "leaves"):
            key = m.group(1)
            val = m.group(2)
            target = tables[cur] if isinstance(tables[cur], dict) else tables[cur][-1]
            if key in target:
                errors.append((ln, "duplicate-key", key))
            target[key] = val
            continue
        m = re.match(r"^([A-Za-z_]+)\s*=\s*\[(.*)\]$", line)
        if m and cur == "" and m.group(1) in ("needs",):
            inner = m.group(2).strip()
            items = re.findall(r'"([^"]*)"', inner)
            if inner and not re.match(r'^"[^"]*"(\s*,\s*"[^"]*")*$', inner):
                errors.append((ln, "bad-list", m.group(1)))
            tables[""][m.group(1)] = items
            continue
        errors.append((ln, "bad-line", raw.strip()[:60]))
    return tables, errors


def check_plugin_manifest(path, text, sibling_bytes, out):
    """One plugins/*/plugin.toml: fixed shape, known values, files that exist with
    matching checksums. sibling_bytes(relpath) is bytes or None. A finding's rule is
    always plugin-manifest; the name says which check failed."""

    def add(ln, name, note):
        out.append(Finding(path, ln, "plugin-manifest", name, note,
                           fingerprint(path, "plugin-manifest", "%s %s" % (name, note))))

    if not PLUGIN_RE.match(path):
        return
    key = path.split("/")[1]
    if not PLUGIN_KEY_RE.match(key):
        add(0, "bad-key", key)
    tables, errors = parse_plugin_toml(text)
    for ln, name, note in errors:
        add(ln, name, note)
    top = tables[""]
    for k in PLUGIN_TOP_REQUIRED:
        if k not in top:
            add(0, "missing-key", k)
    for k in top:
        if k not in PLUGIN_TOP_KEYS:
            add(0, "unknown-key", k)
    runs = top.get("runs", "")
    if "runs" in top and runs not in PLUGIN_RUNS:
        add(0, "bad-runs", runs)
    want_home = (".hermes/plugins/" if runs == "hermes"
                   else ".local/share/herdrdroid/plugins/") + key
    if "home" in top and top["home"] != want_home:
        add(0, "bad-home", top["home"] or "(empty)")
    if "version" in top and not PLUGIN_VERSION_RE.match(top["version"]):
        add(0, "bad-version", top["version"])
    if "id" in top and not PLUGIN_ID_RE.match(top["id"]):
        add(0, "bad-id", top["id"])
    for need in top.get("needs", []):
        if need not in PLUGIN_NEEDS:
            add(0, "unknown-need", need)
    if "better" in top and top["better"] not in PLUGIN_NEEDS:
        add(0, "unknown-need", top["better"])
    if "min_herdr_version" in top and not PLUGIN_VERSION_RE.match(top["min_herdr_version"]):
        add(0, "bad-version", "min_herdr_version=" + top["min_herdr_version"])
    life = tables["lifecycle"]
    if not life:
        add(0, "missing-key", "lifecycle")
    want = PLUGIN_LIFECYCLE.get(runs, {})
    for k in life:
        if k not in ("install", "update", "remove", "check"):
            add(0, "unknown-key", "lifecycle." + k)
        elif want and life[k] != want.get(k):
            add(0, "bad-lifecycle", "%s must be %s" % (k, want.get(k)))
    seen_paths = set()
    for entry in tables["files"]:
        for ek in entry:
            if ek not in ("path", "sha256"):
                add(0, "unknown-key", "files." + ek)
        p = entry.get("path", "")
        if not p or p == "." or not PLUGIN_FILE_RE.match(p) or ".." in p.split("/"):
            add(0, "bad-path", p or "(empty)")
            continue
        if p in seen_paths:
            add(0, "duplicate-path", p)
        seen_paths.add(p)
        sha = entry.get("sha256", "")
        if not PLUGIN_SHA_RE.match(sha):
            add(0, "bad-sha", p)
            continue
        data = sibling_bytes(p)
        if data is None:
            add(0, "missing-file", p)
        elif hashlib.sha256(data).hexdigest() != sha:
            add(0, "sha-mismatch", p)
    if "answers" in top and top["answers"] not in seen_paths:
        add(0, "bad-answers", top["answers"])
    for entry in tables["settings"]:
        for ek in entry:
            if ek not in ("key", "label", "text", "scope"):
                add(0, "unknown-key", "settings." + ek)
        if "key" not in entry or "label" not in entry:
            add(0, "missing-key", "settings.key/label")
        if entry.get("scope", "per-server") not in PLUGIN_SCOPES:
            add(0, "bad-scope", entry.get("scope", ""))
    link_names = set()
    for entry in tables["links"]:
        for ek in entry:
            if ek not in ("name", "file"):
                add(0, "unknown-key", "links." + ek)
        name = entry.get("name", "")
        if runs != "herdr" or not PLUGIN_LINK_RE.match(name) or name in link_names or entry.get("file") not in seen_paths:
            add(0, "bad-link", name or "(empty)")
        link_names.add(name)
    for entry in tables["leaves"]:
        for ek in entry:
            if ek not in ("path",):
                add(0, "unknown-key", "leaves." + ek)
        p = entry.get("path", "")
        state_below = ".local/state/herdr/plugins/%s/" % top.get("id", "")
        state_single = ".local/state/herdr-%s" % key
        if (not p or p == "." or not PLUGIN_LEAF_RE.match(p) or ".." in p.split("/")
                or not (p == top.get("home", "") or p == state_single
                        or (state_below != ".local/state/herdr/plugins//"
                            and p.startswith(state_below)))):
            add(0, "bad-leaves", p or "(empty)")


def scan_text(path, text, cfg, private, enabled, out):
    gen = enabled("generic")
    priv = enabled("private-pattern") and private
    emd = enabled("em-dash")
    home_ok = PLACEHOLDER_USERS | set(cfg.get("home_users_allow", []))
    ip_ok = set(cfg.get("ip_allow", []))
    spans = [re.compile(s["regex"]) for s in cfg.get("exempt_spans", [])]

    def add(ln, line, rule, name, note):
        out.append(Finding(path, ln, rule, name, note, fingerprint(path, rule, line)))

    for ln, line in enumerate(text.split("\n"), 1):
        if emd and EM_DASH in line:
            add(ln, line, "em-dash", "em-dash", "U+2014 present")
        if gen:
            for rule, name, rx in GENERIC:
                for m in rx.finditer(line):
                    if rule == "home-path" and m.group(1) in home_ok:
                        continue
                    if rule == "ip" and m.group(0) in ip_ok:
                        continue
                    add(ln, line, rule, name, mask(m.group(0)))
            for m in EMAIL_RE.finditer(line):
                if not email_ok(m, cfg):
                    add(ln, line, "email", "email", mask(m.group(0)))
        if priv:
            scanned = blank_spans(line, spans) if spans else line
            for name, rx in private:
                m = rx.search(scanned)
                if m:
                    add(ln, line, "private-pattern", name, mask(m.group(0)))


MD_LINK = re.compile(r"\[[^\]]*\]\(\s*<?([^)\s>]+)")
BACKTICK = re.compile(r"`([^`\n]+)`")


def doc_file(path):
    base = posixpath.basename(path)
    if re.match(r"README.*\.md$", base, re.I):
        return True
    return path.startswith("docs/") and path.endswith(".md")


def check_doc_paths(path, text, exists, out):
    d = posixpath.dirname(path)
    in_fence = False

    def add(ln, line, name, note):
        out.append(Finding(path, ln, "readme-path", name, note, fingerprint(path, "readme-path", line)))

    for ln, line in enumerate(text.split("\n"), 1):
        if line.lstrip().startswith(("```", "~~~")):
            in_fence = not in_fence
            continue
        if in_fence:
            continue
        for m in MD_LINK.finditer(line):
            tgt = m.group(1)
            if re.match(r"^[A-Za-z][A-Za-z0-9+.-]*:", tgt) or tgt.startswith(("#", "/")):
                continue
            tgt = re.split(r"[#?]", tgt)[0]
            if not tgt:
                continue
            p = posixpath.normpath(posixpath.join(d, tgt))
            if p.startswith("..") or not exists(p):
                add(ln, line, "link", "missing: " + tgt)
        for m in BACKTICK.finditer(line):
            tok = m.group(1)
            if re.search(r"[\s*?<>{}$()=|;,~\[\]\\]|\.\.\.|://", tok) or tok.startswith(("/", "-", "@")):
                continue
            if not (("/" in tok and tok.lower().endswith(PATH_EXTS + ("/",))) or
                    (tok.lower().endswith(PATH_EXTS) and "/" in tok) or
                    (tok.lower().endswith(PATH_EXTS) and re.match(r"^[\w.-]+$", tok) and tok[0].isupper())):
                continue
            t = tok.rstrip("/")
            cands = [posixpath.normpath(t), posixpath.normpath(posixpath.join(d, t))]
            if not any(not c.startswith("..") and exists(c) for c in cands):
                add(ln, line, "backtick", "missing: " + tok)


ROBOLECTRIC_CLASS = re.compile(r"""@RunWith\(\s*(?:AndroidJUnit4|RobolectricTestRunner)::class\s*\)""")
COMPOSE_RULE = re.compile(r"""\bcreate(?:Android)?ComposeRule\s*[(<]""")
IDLE_RULE = re.compile(r"(?:IdleMainLooperRule|idleMainLooperRule)\(\)")
OUTERMOST_IDLE_RULE = re.compile(
    r"""@get:Rule\(order = OUTERMOST_RULE\)\s*val \w+ = (?:IdleMainLooperRule|idleMainLooperRule)\(\)""")


def check_test_idle_rule(path, text, out, counts):
    """Same two checks as ComposeRuleGuardTest, without Gradle.

    Every Robolectric class shares one Compose main-thread dispatcher with the rest of the JVM, so a
    class that forgets IdleMainLooperRule can leave Compose unable to go idle for later tests; a Compose
    class must declare its idle rule OUTERMOST_RULE, so it resets the frame time before the Compose rule
    opens its activity and drains the looper after it closes. Catching it here takes seconds instead of
    failing (and cascading through) a 25 minute unit-test run."""
    # The same roots ComposeRuleGuardTest reads (it runs from the app module); androidTest classes
    # are not part of the shared-JVM test order it protects.
    if not path.endswith(".kt") or not path.startswith(("app/src/test/java/", "app/src/sharedTest/java/")):
        return
    def add(ln, name, note):
        out.append(Finding(path, ln, "test-idle-rule", name, note,
                           fingerprint(path, "test-idle-rule", note)))
    robolectric = ROBOLECTRIC_CLASS.search(text) is not None
    compose = COMPOSE_RULE.search(text) is not None
    counts["robolectric"] += robolectric
    counts["compose"] += compose
    if robolectric and not IDLE_RULE.search(text):
        add(0, "robolectric-without-idle-rule",
            "Robolectric class without IdleMainLooperRule (can leave Compose unable to idle for later tests)")
    if compose and not OUTERMOST_IDLE_RULE.search(text):
        add(0, "compose-idle-rule-not-outermost",
            "Compose class without `@get:Rule(order = OUTERMOST_RULE) val ... = IdleMainLooperRule()`")


# 2.2.20: a Compose loop whose body can be tapped must give each turn its own key. Without one, the slot of a row
# that goes is reused for the next row, and a press held meanwhile acts on that next row.
LOOP_HEAD = re.compile(r"\.forEach(?:Indexed)?\s*\{|\bfor\s*\(|\bitems(?:Indexed)?\s*\(")
# The last four are the app's own buttons, which take their tap as a trailing lambda with no name to look for.
LOOP_TAP = re.compile(r"\bon[A-Z]\w*\s*=(?!=)|\b(?:clickable|combinedClickable|selectable|toggleable|"
                      r"ComposerChip|ControlRow|KeyButton|RawKey)\b")
LOOP_KEYED = re.compile(r"\bkey\s*\(|\bkey\s*=(?!=)")
KOTLIN_NOISE = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])\'|//[^\n]*|/\*[\s\S]*?\*/')


def close_of(code, at):
    """The index after the bracket that closes the one at [at]."""
    pairs = {"{": "}", "(": ")"}
    shut, depth = pairs[code[at]], 0
    for i in range(at, len(code)):
        depth += (code[i] == code[at]) - (code[i] == shut)
        if not depth:
            return i + 1
    return len(code)


def tappable_loops_without_key(text):
    """[(line, the loop's own line)] for each loop that draws something tappable and gives it no key."""
    # Strings and comments go, at the same length, so brackets and words in them do not count.
    code = KOTLIN_NOISE.sub(lambda m: re.sub(r"[^\n]", " ", m.group()), text)
    lines, found = text.split("\n"), []
    for m in LOOP_HEAD.finditer(code):
        start = end = m.end() - 1
        if code[start] == "(":
            end = close_of(code, start)
        # The body: a trailing lambda or block on the same line, else the one statement after the loop's head.
        body = re.compile(r"[ \t]*(?:key\s*\([^\n]*)?\{").match(code, end)
        end = close_of(code, body.end() - 1) if body else max(end, code.find("\n", end))
        if LOOP_TAP.search(code, start, end) and not LOOP_KEYED.search(code, start, end):
            line = code.count("\n", 0, m.start())
            found.append((line + 1, lines[line].strip()))
    return found


def check_loop_key(path, text, cfg, out, used):
    if not (path.startswith("app/src/main/java/") and path.endswith(".kt") and "@Composable" in text):
        return
    for ln, loop in tappable_loops_without_key(text):
        known = next((i for i, e in enumerate(cfg.get("loop_key_exceptions", []))
                      if path.endswith("/" + e["file"]) and e["loop"] in loop), None)
        if known is None:
            note = "each turn needs key(id) { ... }, or a named exception with its reason: " + loop[:100]
            out.append(Finding(path, ln, "loop-key", "tappable-loop-without-key", note,
                               fingerprint(path, "loop-key", loop)))
        else:
            used.add(known)


def collect(args, repo):
    """(entries, tracked) where entries = [(path, size, bytes or None)].

    Blobs over MAX_SCAN_BYTES are not read; their size still counts for the size budget. Env-style paths
    (is_env_file) are classified first, from the path alone: never sized, never sent to the blob reader and
    never opened; they come back as (path, 0, None) for run() to count as skipped."""
    if args.staged:
        paths = nul_list(git(repo, "diff", "--cached", "--name-only", "--diff-filter=ACMR", "-z"))
        sizes = index_sizes(repo, [p for p in paths if not is_env_file(p)])
        small = [p for p in paths if not is_env_file(p) and sizes.get(p, 0) <= MAX_SCAN_BYTES]
        data = dict(zip(small, read_batch(repo, [":" + p for p in small])))
        tracked = set(nul_list(git(repo, "ls-files", "-z")))
        return [(p, sizes.get(p, 0), data.get(p)) for p in paths], tracked
    if args.range:
        m = re.match(r"^(.*?)(\.\.\.?)(.*)$", args.range)
        if not m:
            raise ValueError("--range needs A..B")
        b = m.group(3) or "HEAD"
        paths = nul_list(git(repo, "diff", "--name-only", "--diff-filter=ACMR", "-z", args.range))
        sizes = tree_sizes(repo, b)
        small = [p for p in paths if not is_env_file(p) and sizes.get(p, 0) <= MAX_SCAN_BYTES]
        data = dict(zip(small, read_batch(repo, ["%s:%s" % (b, p) for p in small])))
        tracked = set(nul_list(git(repo, "ls-tree", "-r", "--name-only", "-z", b)))
        return [(p, sizes.get(p, 0), data.get(p)) for p in paths], tracked
    if args.rev:
        sizes = tree_sizes(repo, args.rev)
        paths = sorted(sizes)
        small = [p for p in paths if not is_env_file(p) and sizes[p] <= MAX_SCAN_BYTES]
        data = dict(zip(small, read_batch(repo, ["%s:%s" % (args.rev, p) for p in small])))
        return [(p, 0 if is_env_file(p) else sizes[p], data.get(p)) for p in paths], set(paths)
    paths = nul_list(git(repo, "ls-files", "-z"))
    entries = []
    for p in paths:
        if is_env_file(p):
            entries.append((p, 0, None))
            continue
        fp = os.path.join(repo, p)
        try:
            if os.path.islink(fp) or not os.path.isfile(fp):
                entries.append((p, 0, None))
                continue
            size = os.path.getsize(fp)
            if size > MAX_SCAN_BYTES:
                entries.append((p, size, None))
                continue
            with open(fp, "rb") as f:
                entries.append((p, size, f.read()))
        except OSError:
            entries.append((p, 0, None))
    return entries, set(paths)


def sibling_reader(args, repo, base_path):
    """Bytes of a sibling of base_path, or None. Revisions read the tree; working-tree
    modes (including --staged, whose siblings sit on disk next to the change) read disk."""
    if args.rev:
        rev = args.rev
    elif args.range:
        m = re.match(r"^(.*?)(\.\.\.?)(.*)$", args.range)
        rev = (m.group(3) if m else "") or "HEAD"
    else:
        rev = None

    def get(rel):
        sib = posixpath.join(posixpath.dirname(base_path), rel)
        if rev:
            try:
                return bytes(read_batch(repo, [rev + ":" + sib])[0])
            except RuntimeError:
                return None
        try:
            with open(os.path.join(repo, sib), "rb") as h:
                return h.read()
        except OSError:
            return None

    return get


def size_budget_for(cfg, path):
    """(budget in KB or 0 for none)."""
    for s in cfg.get("size_budgets", []):
        if glob_match(path, s["paths"]):
            return int(s["kb"])
    return int(cfg.get("size_budget_kb", 500))


def patterns_path(args, repo):
    if args.patterns_file:
        return args.patterns_file
    env = os.environ.get("REPO_CHECKS_PATTERNS")
    if env:
        return env
    common = git(repo, "rev-parse", "--git-common-dir").decode().strip()
    if not os.path.isabs(common):
        common = os.path.join(repo, common)
    return os.path.join(common, LOCAL_PATTERNS)


def run(args):
    repo = git(os.path.abspath(args.repo), "rev-parse", "--show-toplevel").decode().strip()
    cfg = load_config(repo, args.rev if args.all else None)
    checks = cfg.get("checks", {})

    def enabled(name):
        return bool(checks.get(name, True))

    private = None
    notes = []
    if enabled("private-pattern") and not args.generic_only:
        pf = patterns_path(args, repo)
        private = load_private(pf)
        if private is None:
            notes.append("no private patterns file (%s): generic rules only" % pf)
    entries, tracked = collect(args, repo)
    dirs = set()
    for p in tracked:
        d = posixpath.dirname(p)
        while d:
            dirs.add(d)
            d = posixpath.dirname(d)

    def exists(p):
        return p in tracked or p in dirs

    idle_counts = {"robolectric": 0, "compose": 0}
    skipped_env = 0
    loops_used = set()
    version = ""
    findings = []
    for path, size, data in entries:
        if is_env_file(path):
            skipped_env += 1
            continue
        if enabled("size-budget"):
            budget = size_budget_for(cfg, path)
            if budget and size > budget * 1024:
                findings.append(Finding(path, 0, "size-budget", "size",
                                        "%d KB over %d KB budget" % (size // 1024, budget)))
        if data is None or b"\0" in data[:8000]:
            continue
        text = data.decode("utf-8", "replace")
        if path == "app/build.gradle.kts":
            version = (re.search(r'versionName\s*=\s*"([^"]+)"', text) or ["", ""])[1]
        scan_text(path, text, cfg, private, enabled, findings)
        if enabled("readme-path") and doc_file(path):
            check_doc_paths(path, text, exists, findings)
        if enabled("test-idle-rule"):
            check_test_idle_rule(path, text, findings, idle_counts)
        if enabled("loop-key"):
            check_loop_key(path, text, cfg, findings, loops_used)
        if enabled("plugin-manifest") and PLUGIN_RE.match(path):
            check_plugin_manifest(path, text, sibling_reader(args, repo, path), findings)

    if enabled("plugin-manifest"):
        def manifest_text(rel):
            if args.rev or args.range:
                rev = args.rev or ((re.match(r"^(.*?)(\.\.\.?)(.*)$", args.range)
                                    or [None, None, "HEAD"])[3])
                try:
                    return read_batch(repo, [rev + ":" + rel])[0].decode("utf-8", "replace")
                except (RuntimeError, IndexError):
                    return None
            try:
                with open(os.path.join(repo, rel), encoding="utf-8") as h:
                    return h.read()
            except OSError:
                return None
        check_plugin_tree(tracked, manifest_text, findings)

    # Only full scans see both complete source trees, including when scanning a revision.
    if args.all and enabled("test-idle-rule"):
        for kind, minimum in (("robolectric", 40), ("compose", 15)):
            if idle_counts[kind] < minimum:
                note = f"Found {idle_counts[kind]} {kind} test classes, expected at least {minimum}"
                findings.append(Finding("app/src", 0, "test-idle-rule", "too-few-" + kind, note,
                                        fingerprint("app/src", "test-idle-rule", note)))

    # An exception that matches no loop any more is out of date: it must go, so the list stays true.
    if args.all and enabled("loop-key"):
        for i, e in enumerate(cfg.get("loop_key_exceptions", [])):
            if i not in loops_used:
                findings.append(Finding(CONFIG_NAME, 0, "loop-key", "stale-exception",
                                        "matches no loop, remove it: %s: %s" % (e["file"], e["loop"]), None))
            # A loop put off to this very version: the version can't go out with it.
            if version and re.search(r"\bTODO %s\b" % re.escape(version), e["reason"]):
                findings.append(Finding(CONFIG_NAME, 0, "loop-key", "overdue-exception",
                                        "due in %s: %s: %s" % (version, e["file"], e["loop"]), None))

    kept, used = [], set()
    for f in findings:
        i = allowlist_match(cfg, f)
        if i is None:
            kept.append(f)
        else:
            used.add((i, f.fingerprint))
    suppressed = len(findings) - len(kept)
    kept.sort(key=lambda f: (f.path, f.line, f.rule, f.name))

    if args.suggest:
        print(json.dumps(suggest(kept), indent=2))
        return 1 if kept else 0

    counts = {}
    for f in kept:
        counts[f.rule] = counts.get(f.rule, 0) + 1
        loc = "%s:%d" % (f.path, f.line) if f.line else f.path
        tail = "" if args.brief else "  %s  fp=%s" % (f.note, f.fingerprint) if f.fingerprint else "  " + f.note
        print("%s: [%s/%s]%s" % (loc, f.rule, f.name, tail))
    print("repo-checks: %d finding(s), %d allowlisted, %d file(s) checked, %d env-style file(s) skipped (never read)"
          % (len(kept), suppressed, len(entries), skipped_env))
    for r in RULES:
        if counts.get(r):
            print("  %s: %d" % (r, counts[r]))
    if args.all and not args.generic_only and private is not None:
        # Fingerprints that matched nothing in a full scan are stale: report them so they get removed.
        for i, a in enumerate(cfg.get("allowlist", [])):
            for fp in a.get("lines", []):
                if (i, fp) not in used:
                    notes.append("allowlist entry %d: fingerprint %s matched nothing (stale)" % (i + 1, fp))
    for n in notes:
        print("note: " + n, file=sys.stderr)
    return 1 if kept else 0


def suggest(findings):
    """Draft allowlist entries (one per path and rule) for findings; each still needs a reason."""
    groups = {}
    for f in findings:
        key = (f.path, f.rule)
        groups.setdefault(key, set()).add(f.fingerprint)
    return [{"paths": [p], "rules": [r], "lines": sorted(fps), "reason": ""}
            for (p, r), fps in sorted(groups.items())]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument("--staged", action="store_true")
    g.add_argument("--all", action="store_true")
    g.add_argument("--range", metavar="A..B")
    ap.add_argument("--rev", help="with --all: read this revision's tree instead of the working tree")
    ap.add_argument("--repo", default=".", help="repository path (default: current directory)")
    ap.add_argument("--patterns-file", help="private patterns file (never inside the repository)")
    ap.add_argument("--generic-only", action="store_true", help="skip the private patterns file")
    ap.add_argument("--brief", action="store_true", help="file:line and rule only")
    ap.add_argument("--suggest", action="store_true",
                    help="print draft allowlist entries (JSON) for the findings instead of the report")
    args = ap.parse_args(argv)
    if args.rev and not args.all:
        ap.error("--rev needs --all")
    try:
        return run(args)
    except (ValueError, RuntimeError, json.JSONDecodeError) as e:
        print("repo-checks: error: %s" % e, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
