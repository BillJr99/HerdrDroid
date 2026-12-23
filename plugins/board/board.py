#!/usr/bin/env python3
"""Git-versioned Board storage and JSON command interface."""

import argparse
import contextlib
import datetime
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

PLUGIN_ID = "herdrdroid.board"
SETUP_NONCE_FILE = ".board-setup-nonce"
VERSION = "1.2.0"
AUTHOR_NAME = "William Mongan"
AUTHOR_EMAIL = "1581249+BillJr99@users.noreply.github.com"
STATUSES = ("backlog", "doing", "review", "waiting", "waiting-on-user", "blocked", "done")
# Stores written by older plugins hold these statuses, and older clients still send them. Each is taken as the
# current one and never written; a card is normalized when it is next edited, so serving an old store rewrites nothing.
LEGACY_STATUSES = {"waiting-on-bill": "waiting-on-user", "todo": "backlog"}
# What a person sees for each status key. The keys above stay the stored and API values.
STATUS_LABELS = {"waiting": "Waiting", "waiting-on-user": "Needs User", "blocked": "Blocked"}


def status_label(key):
    key = LEGACY_STATUSES.get(key, key)
    return STATUS_LABELS.get(key) or key.replace("-", " ").replace("_", " ").capitalize()


CARD_ID = re.compile(r"[a-z0-9][a-z0-9.-]{0,79}")
REVISION = re.compile(r"[0-9a-f]{40}|[0-9a-f]{64}")
OPAQUE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
REV_CACHE = ".rev-cache.json"
CARD_FILE = re.compile(r"cards/([a-z0-9][a-z0-9.-]{0,79})\.json")
STRING_FIELDS = ("title", "owner", "requested", "next", "goal", "state", "resume_notes")
LIST_FIELDS = ("links", "depends_on", "waiting_on")
EDITABLE = set(STRING_FIELDS + LIST_FIELDS + ("status", "notes", "extra"))
MAX_REQUEST = 1_048_576
MAX_TEXT = 32_768


class Failure(Exception):
    def __init__(self, code, message, **details):
        self.response = {"ok": False, "error": {"code": code, "message": message}, **details}
        super().__init__(message)


def require(condition, message):
    if not condition:
        raise Failure("invalid_request", message)


def card_id(value):
    require(isinstance(value, str) and CARD_ID.fullmatch(value), "Invalid card ID.")
    return value


def string(value, maximum=MAX_TEXT):
    require(isinstance(value, str) and len(value) <= maximum and "\x00" not in value, "Invalid text field.")
    return value


def now():
    return datetime.datetime.now().astimezone().isoformat(timespec="microseconds")


def checked_rev(value):
    require(isinstance(value, str) and REVISION.fullmatch(value), "Invalid revision.")
    return value


def actor(data):
    value = string(data.get("by"), 80).strip()
    require(bool(value) and "\n" not in value and "\r" not in value, "A single-line actor is required.")
    return value


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + "\n").encode()


def git_environment():
    # Ignore inherited repository selectors, which would break isolation between stores.
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    return env | {
        "GIT_AUTHOR_NAME": AUTHOR_NAME, "GIT_AUTHOR_EMAIL": AUTHOR_EMAIL,
        "GIT_COMMITTER_NAME": AUTHOR_NAME, "GIT_COMMITTER_EMAIL": AUTHOR_EMAIL,
        "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull,
    }


def default_card(ident, stamp):
    return {
        **dict.fromkeys(STRING_FIELDS, ""),
        **{key: [] for key in LIST_FIELDS},
        "id": ident, "status": "backlog", "created": stamp, "updated": stamp,
        "notes": [], "extra": {}, "incarnation": uuid.uuid4().hex,
    }


def validate_notes(value):
    require(isinstance(value, list) and len(value) <= 10_000, "Invalid notes.")
    for note in value:
        require(isinstance(note, dict) and set(note) == {"at", "by", "text"}, "Invalid note.")
        try:
            parsed = datetime.datetime.fromisoformat(string(note["at"], 80))
        except ValueError:
            raise Failure("invalid_request", "Invalid note timestamp.") from None
        require(parsed.tzinfo is not None, "A note timestamp requires a timezone.")
        string(note["by"], 80)
        string(note["text"])


def apply_fields(card, fields):
    require(isinstance(fields, dict) and fields.keys() <= EDITABLE, "Unknown card field.")
    for key, value in fields.items():
        if key in STRING_FIELDS:
            string(value)
        elif key in LIST_FIELDS:
            require(isinstance(value, list) and len(value) <= 1000, "Invalid list field.")
            for entry in value:
                string(entry, 4096) if key == "links" else card_id(entry)
            require(len(value) == len(set(value)), "List entries must be unique.")
        elif key == "status":
            require(isinstance(value, str) and LEGACY_STATUSES.get(value, value) in STATUSES, "Unknown card status.")
        elif key == "extra":
            require(isinstance(value, dict), "Extra fields must be an object.")
        elif key == "notes":
            validate_notes(value)
    card.update(fields)
    card["status"] = LEGACY_STATUSES.get(card["status"], card["status"])
    require(bool(card["title"].strip()), "A title is required.")
    if card["status"] != "waiting":
        if fields.get("waiting_on"):
            raise Failure("invalid_request", "Only waiting cards may have waiting dependencies.")
        card["waiting_on"] = []
    else:
        require(bool(card["waiting_on"]), "Waiting cards require waiting dependencies.")
    return card


class Board:
    def __init__(self, root):
        self.root = root
        self.rev = None
        self.read_only = False

    def git(self, *args, data=None, optional=False, env=None, timeout=15):
        result = subprocess.run(
            ["git", "-C", str(self.root), "-c", "core.hooksPath=/dev/null", *args],
            input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False,
            env=git_environment() | (env or {}), timeout=timeout,
        )
        if result.returncode:
            if optional:
                return None
            raise Failure("store_error", "The board repository could not complete the operation.")
        return result.stdout

    @contextlib.contextmanager
    def locked(self, *, write=False, setup_nonce=None):
        if setup_nonce is not None and not owns_setup(self.root, setup_nonce):
            if self.root.is_symlink() or any(self.root.iterdir()):
                raise Failure("setup_refused", "Board state already exists. Review it on the server.")
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        with open(self.root / ".board.lock", "a+b", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW, 0o600)) as lock:
            fcntl.flock(lock, fcntl.LOCK_EX if write else fcntl.LOCK_SH)
            if setup_nonce is not None and not owns_setup(self.root, setup_nonce):
                if any(path.name != ".board.lock" for path in self.root.iterdir()):
                    raise Failure("setup_refused", "Board state already exists. Review it on the server.")
                atomic_write(self.root / SETUP_NONCE_FILE, (setup_nonce + "\n").encode("ascii"))
            if self.needs_repair():
                if not write:
                    fcntl.flock(lock, fcntl.LOCK_EX)
                if not (self.root / ".git").is_dir():
                    self.git("init", "--quiet")
                identity = self.root / ".board-id"
                if not identity.exists():
                    atomic_write(identity, (uuid.uuid4().hex + "\n").encode())
                if self.mirror_pending():
                    self.repair_checkout()
            current = self.git("rev-parse", "--verify", "HEAD", optional=True)
            self.rev = current.decode().strip() if current else None
            yield

    @contextlib.contextmanager
    def adopted(self):
        """Read an adopted store without writing it: the lock file is opened only if it exists (a store that
        lacks one is locked through its folder instead), and an unfinished checkout is left for the first
        write, which repairs it as usual."""
        if self.root.is_symlink() or not (self.root / ".git").is_dir() or not (self.root / ".board-id").is_file():
            raise Failure("store_error", "The adopted Board store could not be verified.")
        self.read_only = True
        try:
            descriptor = os.open(self.root / ".board.lock", os.O_RDONLY | os.O_NOFOLLOW)
        except FileNotFoundError:
            descriptor = os.open(self.root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(descriptor, fcntl.LOCK_SH)
            current = self.git("rev-parse", "--verify", "HEAD", optional=True)
            self.rev = current.decode().strip() if current else None
            yield
        finally:
            os.close(descriptor)

    def mirror_pending(self):
        marker = self.root / ".board-mirror"
        return marker.exists() and marker.read_bytes() == b"pending\n"

    def needs_repair(self):
        return not (self.root / ".git").is_dir() or not (self.root / ".board-id").exists() or self.mirror_pending()

    def repair_checkout(self):
        if self.git("rev-parse", "--verify", "HEAD", optional=True):
            self.git("read-tree", "--reset", "-u", "HEAD")
        atomic_write(self.root / ".board-mirror", b"synced\n")

    def store_id(self):
        with open(self.root / ".board-id", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
            ident = stream.read(34).strip()
        if not re.fullmatch(r"[0-9a-f]{32}", ident):
            raise Failure("store_error", "Invalid board store identity.")
        return ident

    def store_stamp(self):
        base = self.root / ".git"
        head = base / "HEAD"
        paths = [self.root, self.root / ".board-id", head, base / "packed-refs", base / "reftable/tables.list"]
        try:
            raw = head.read_bytes().removesuffix(b"\n")
            if raw.startswith(b"ref: "):
                parts = os.fsdecode(raw[5:]).split("/")
                if (len(parts) >= 2 and parts[0] == "refs"
                        and all(part not in {"", ".", ".."} for part in parts)
                        and not any(byte < 32 or byte == 92 for byte in raw[5:])):
                    ref = base.joinpath(*parts)
                    if ref.resolve().is_relative_to(base.resolve()):
                        paths.append(ref)
        except (FileNotFoundError, RuntimeError):
            pass
        stamps = []
        for path in paths:
            try:
                stat = path.stat()
                stamps.append((stat.st_dev, stat.st_ino, stat.st_mtime_ns, stat.st_size))
            except FileNotFoundError:
                stamps.append(None)
        return tuple(stamps)

    @staticmethod
    def path(ident):
        return f"cards/{ident}.json"

    def blob(self, path, rev=None):
        return self.blobs([(rev or self.rev, path)])[0]

    def blobs(self, locations):
        if not locations or not any(revision for revision, _ in locations):
            return [None] * len(locations)
        requests = [f"{revision}:{path}".encode() for revision, path in locations if revision]
        stream = io.BytesIO(self.git("cat-file", "--batch", data=b"\n".join(requests) + b"\n"))
        result = []
        for revision, _ in locations:
            if revision is None:
                result.append(None)
                continue
            fields = stream.readline().split()
            if len(fields) == 2 and fields[1] == b"missing":
                result.append(None)
                continue
            if len(fields) != 3 or fields[1] != b"blob":
                raise Failure("store_error", "Could not read a Board card from Git.")
            size = int(fields[2])
            content = stream.read(size)
            if len(content) != size or stream.read(1) != b"\n":
                raise Failure("store_error", "Could not read a complete Board card.")
            card = json.loads(content)
            if isinstance(card, dict) and card.get("status") in LEGACY_STATUSES:
                card["status"] = LEGACY_STATUSES[card["status"]]
            result.append(card)
        return result

    def card(self, ident, rev=None):
        path = self.path(ident)
        revision = self.rev if rev is None else rev
        data = self.blob(path, revision)
        if data is None:
            return None
        if revision == self.rev:
            return data | {"rev": self.path_revision(path)}
        changed = self.git("log", "-1", "--format=%H", revision, "--", path)
        return data | {"rev": changed.decode().strip()}

    def card_ids(self):
        if not self.rev:
            return []
        names = self.git("ls-tree", "-r", "-z", "--name-only", self.rev, "--", "cards/")
        return [
            match[1] for name in names.decode().split("\x00")
            if (match := CARD_FILE.fullmatch(name))
        ]

    def revision_index(self):
        """Per card: newest commit touching it, and its newest deletion as [commit, path, next older touch].

        Kept in REV_CACHE, so that only the commits after the cached head are scanned. An adopted store is only read,
        and gets no such file."""
        cache = self.root / REV_CACHE
        latest, deleted, base = {}, {}, None
        try:
            saved = json.loads(cache.read_bytes())
            if (isinstance(saved["latest"], dict) and isinstance(saved["removed"], dict)
                    and REVISION.fullmatch(saved["rev"])):
                if saved["rev"] == self.rev or self.git(
                        "merge-base", "--is-ancestor", saved["rev"], self.rev, optional=True) is not None:
                    latest, deleted, base = saved["latest"], saved["removed"], saved["rev"]
        except (OSError, ValueError, KeyError, TypeError):
            pass
        if base != self.rev:
            scope = f"{base}..{self.rev}" if base else self.rev
            raw = self.git("log", "--format=%H", "--name-status", "--no-renames", scope, "--", "cards/",
                           timeout=15 if base else 300)  # a cold full scan may exceed 15 s once
            fresh, gone, commit = {}, {}, None
            for row in raw.decode().splitlines():
                if REVISION.fullmatch(row):
                    commit = row
                    continue
                status, _, path = row.partition("\t")
                match = CARD_FILE.fullmatch(path)
                if not match or not commit:
                    continue
                ident = match[1]
                if ident in gone and len(gone[ident]) == 2:
                    gone[ident].append(commit)
                if status == "D" and ident not in gone:
                    gone[ident] = [commit, path]
                fresh.setdefault(ident, commit)
            for ident, entry in gone.items():
                if len(entry) == 2:
                    entry.append(latest.get(ident))
            latest = latest | fresh
            deleted = gone | {key: value for key, value in deleted.items() if key not in gone}
            if not self.read_only:
                with contextlib.suppress(OSError):
                    atomic_write(cache, json.dumps({"rev": self.rev, "latest": latest, "removed": deleted}).encode())
        return latest, deleted

    def card_snapshots(self, ids=None, *, include_removed=False, with_revs=True, since=None):
        ids = self.card_ids() if ids is None else ids
        if not self.rev:
            return []
        locations = {ident: (self.rev, self.path(ident)) for ident in ids}
        revisions = {}
        removed = set()
        if with_revs and (ids or include_removed) and since:
            raw = self.git("log", "--format=%H", "--name-status", "--no-renames", f"{since}..{self.rev}", "--", "cards/")
            active = set(ids)
            commit = None
            for row in raw.decode().splitlines():
                if REVISION.fullmatch(row):
                    commit = row
                    continue
                status, _, path = row.partition("\t")
                match = CARD_FILE.fullmatch(path)
                if not match or not commit:
                    continue
                ident = match[1]
                if ident in active or ident in removed:
                    revisions.setdefault(ident, commit)
                elif include_removed and status == "D":
                    removed.add(ident)
                    locations[ident] = (commit + "^", path)
        elif with_revs and (ids or include_removed):
            latest, deleted = self.revision_index()
            for ident in ids:
                if ident in latest:
                    revisions[ident] = latest[ident]
            if include_removed:
                active = set(ids)
                for ident, (commit, path, before) in deleted.items():
                    if ident not in active:
                        removed.add(ident)
                        locations[ident] = (commit + "^", path)
                        if before:
                            revisions[ident] = before
        cards = []
        for ident, data in zip(locations, self.blobs(list(locations.values())), strict=True):
            if data is None:
                continue
            if with_revs:
                data["rev"] = revisions.get(ident)
            if ident in removed:
                data["removed"] = True
            cards.append(data)
        return cards

    def known(self, revision):
        return self.rev is not None and self.git("merge-base", "--is-ancestor", revision, self.rev, optional=True) is not None

    def history(self, ident, cap, skip):
        revision = self.rev
        if not revision:
            return []
        filters = ["--", self.path(ident)] if ident else []
        raw = self.git(
            "log", "-z", "--format=%H%x00%aI%x00%an%x00%s", f"--max-count={cap}", f"--skip={skip}",
            revision, *filters,
        )
        fields = raw.decode().split("\x00")[:-1]
        return [
            {"rev": commit, "at": at, "by": subject.partition(": ")[0] if ": " in subject else name, "subject": subject}
            for commit, at, name, subject in zip(*[iter(fields)] * 4, strict=True)
        ]

    def commit(self, changes, subject):
        # Build the whole transaction in a private index. Readers use HEAD as the authority.
        with tempfile.TemporaryDirectory(prefix=".transaction-", dir=self.root) as directory:
            env = {"GIT_INDEX_FILE": str(Path(directory) / "index")}
            self.git("read-tree", self.rev or "--empty", env=env)
            for path, content in changes.items():
                if content is None:
                    self.git("update-index", "--force-remove", "--", path, env=env)
                else:
                    digest = self.git("hash-object", "-w", "--stdin", data=json_bytes(content)).decode().strip()
                    self.git("update-index", "--add", "--cacheinfo", f"100644,{digest},{path}", env=env)
            tree = self.git("write-tree", env=env).decode().strip()
            parents = ["-p", self.rev] if self.rev else []
            commit = self.git("commit-tree", tree, *parents, "-m", subject).decode().strip()
            atomic_write(self.root / ".board-mirror", b"pending\n")
            self.git("update-ref", "HEAD", commit, self.rev or "0" * len(commit))
            self.rev = commit
        # HEAD is authoritative. The next command repairs an interrupted checkout.
        try:
            self.repair_checkout()
        except (Failure, OSError, subprocess.SubprocessError):
            pass

    def waiting_dependencies(self, card):
        if card["status"] != "waiting":
            return
        target = card["id"]
        seen = set()
        pending = list(card["waiting_on"])
        while pending:
            child = pending.pop()
            require(child != target, "Waiting dependencies would form a cycle.")
            if child in seen:
                continue
            seen.add(child)
            other = self.blob(self.path(child))
            if other and other.get("status") == "waiting":
                pending.extend(other.get("waiting_on", []))

    @staticmethod
    def receipt_path(kind, key):
        require(isinstance(key, str) and OPAQUE_ID.fullmatch(key), "Invalid idempotency key.")
        digest = hashlib.sha256((kind + "\x00" + key).encode()).hexdigest()
        return f".receipts/{digest}.json"

    def replay(self, kind, data):
        key_name = "client_id" if kind == "create" else "mutation_id"
        key = data.get(key_name)
        if key is None:
            return None, None, None
        path = self.receipt_path(kind, key)
        fingerprint = hashlib.sha256(json_bytes(data)).hexdigest()
        receipt = self.blob(path)
        if receipt is None:
            return path, fingerprint, None
        if receipt["fingerprint"] != fingerprint:
            raise Failure("idempotency_conflict", "This idempotency key already belongs to a different request.")
        return path, fingerprint, receipt

    def verify_store(self, expected):
        if expected is not None and expected != self.store_id():
            raise Failure("store_changed", "The server's Board store no longer matches this request.")

    def write(self, kind, data):
        if self.frozen():
            raise Failure("frozen", "The board is frozen for maintenance. Retry later.")
        by = actor(data)
        receipt_path, fingerprint, receipt = self.replay(kind, data)
        if receipt is not None:
            if "removed" in receipt:
                return {"removed": receipt["removed"]}
            return {"card": receipt["card"] | {"rev": self.path_revision(receipt_path)}}
        if kind == "create":
            fields = data.get("card")
            if fields is None:
                fields = {key: val for key, val in data.items() if key in EDITABLE or key == "id"}
            require(isinstance(fields, dict), "A card object is required.")
            requested_id = fields.get("id")
            reuse = data.get("reuse_removed_id", False)
            require(isinstance(reuse, bool), "reuse_removed_id must be a boolean.")
            if requested_id is not None:
                ident = card_id(requested_id)
                # A removed card's ID stays reserved unless the caller opts in to reusing it.
                live = self.rev and self.blob(self.path(ident)) is not None
                if live or (not reuse and self.rev and self.path_revision(self.path(ident))):
                    raise Failure("already_exists", "This card ID is already in use or reserved by history.")
            else:
                title = string(fields.get("title"))
                base = re.sub(r"[^a-z0-9]+", "-", title.casefold()).strip("-")[:68] or "card"
                ident = base
                while self.rev and self.path_revision(self.path(ident)):
                    ident = f"{base}-{uuid.uuid4().hex[:8]}"
            card = apply_fields(default_card(ident, now()), {key: val for key, val in fields.items() if key != "id"})
            if requested_id is not None and self.rev and self.path_revision(self.path(ident)):
                # A reused ID gets a fresh incarnation; requests queued for the removed card cannot reach it.
                card["reincarnated"] = True
        else:
            ident = card_id(data.get("id"))
            card = self.card(ident)
            if data.get("base_rev") is not None and kind != "note":
                revision = checked_rev(data["base_rev"])
                base = self.card(ident, revision) if self.known(revision) else None
                if base is None or card is None or card["rev"] != base["rev"]:
                    raise Failure("conflict", "The card changed after the supplied revision.",
                                  rev=self.rev, current=card, base=base)
            if card is None:
                raise Failure("not_found", "The card does not exist.")
            card.pop("rev")
            self.check_incarnation(ident, card, data, kind)
            card["updated"] = now()
            if kind == "note":
                value = string(data.get("text"))
                require(bool(value.strip()), "A note cannot be empty.")
                card["notes"].append({"at": card["updated"], "by": by, "text": value})
            elif kind == "update":
                apply_fields(card, data.get("set"))
            elif kind == "move":
                fields = {"status": data.get("status")}
                if "waiting_on" in data:
                    fields["waiting_on"] = data["waiting_on"]
                apply_fields(card, fields)
            elif kind == "remove":
                token = data.get("receipt")
                require(isinstance(token, str) and re.fullmatch(r"[0-9a-f]{64}", token), "Invalid removal receipt.")
                require(card["status"] == "done", "Only a done card can be reported.")
                result = {"removed": [ident]}
                changes = {self.path(ident): None}
                if receipt_path:
                    changes[receipt_path] = {"fingerprint": fingerprint, **result}
                self.commit(changes, f"{by}: reported done {ident} [receipt:{token}]")
                return result
        self.waiting_dependencies(card)
        changes = {self.path(ident): card}
        if receipt_path:
            changes[receipt_path] = {"fingerprint": fingerprint, "card": card}
        self.commit(changes, f"{by}: {kind} {ident}")
        return {"card": card | {"rev": self.rev}}

    def check_incarnation(self, ident, card, data, kind):
        """Refuse a request meant for an earlier card with the same ID (removed, then created again).

        On a reused ID a note must name the current incarnation (notes skip the revision check), every other
        mutation must name it or carry a base_rev, and any base_rev must belong to the current incarnation."""
        current = card.get("incarnation", "legacy")
        supplied = data.get("incarnation")
        if supplied is not None:
            require(isinstance(supplied, str) and OPAQUE_ID.fullmatch(supplied), "Invalid incarnation.")
            if supplied != current:
                raise Failure("incarnation_mismatch", "The card was removed and created again since this request was made.",
                              current=card | {"incarnation": current})
        if not card.get("reincarnated"):
            return
        if supplied is None and (kind == "note" or data.get("base_rev") is None):
            raise Failure("incarnation_required", "This card ID was reused; send the card's incarnation.")
        if data.get("base_rev") is not None:
            revision = checked_rev(data["base_rev"])
            base = self.card(ident, revision) if self.known(revision) else None
            if base is None or base.get("incarnation", "legacy") != current:
                raise Failure("conflict", "The supplied revision belongs to an earlier card with this ID.",
                              rev=self.rev, current=card | {"incarnation": current}, base=base)

    def frozen(self):
        return (self.root / ".board-freeze").exists()

    def path_revision(self, path):
        match = CARD_FILE.fullmatch(path)
        if match and self.rev:
            return self.revision_index()[0].get(match[1], "")
        raw = self.git("log", "-1", "--format=%H", self.rev, "--", path)
        return raw.decode().strip()

    def changes(self, since):
        if since == self.rev:
            return {"cards": [], "removed": [], "resync": False, "unchanged": True}
        if since is not None and not self.known(checked_rev(since)):
            return {"cards": [], "removed": [], "resync": True, "unchanged": False}
        if since is None:
            return {"cards": [], "removed": [], "resync": True, "unchanged": False}
        result = self.git("diff", "--name-status", "--no-renames", "-z", since, self.rev, "--", "cards/")
        entries = iter(result.decode().split("\x00")[:-1])
        cards, removed = [], []
        for status, path in zip(entries, entries, strict=True):
            match = CARD_FILE.fullmatch(path)
            if match:
                if status == "D":
                    removed.append(match[1])
                else:
                    cards.append(match[1])
        return {"cards": self.card_snapshots(cards, since=since), "removed": removed, "resync": False, "unchanged": False}

    def list_cards(self, data):
        statuses = data.get("status", list(STATUSES))
        owner = data.get("owner")
        query = string(data.get("text", "")).casefold()
        include_removed = data.get("include_removed", False)
        include_revisions = data.get("include_revisions", True)
        require(isinstance(statuses, list) and all(isinstance(value, str) for value in statuses), "Invalid status filter.")
        statuses = [LEGACY_STATUSES.get(value, value) for value in statuses]
        require(all(value in STATUSES for value in statuses), "Invalid status filter.")
        require(isinstance(include_removed, bool), "include_removed must be a boolean.")
        require(isinstance(include_revisions, bool), "include_revisions must be a boolean.")
        require(include_revisions or not include_removed, "Removed cards require revisions.")
        if owner is not None:
            owner = string(owner).casefold()
        cap, offset = pagination(data, self.rev)
        cards = self.card_snapshots(include_removed=include_removed, with_revs=include_revisions)
        matched = sorted((
            summary(card) for card in cards
            if card["status"] in statuses and (owner is None or card.get("owner", "").casefold() == owner)
            and (not query or any(query in text.casefold() for text in (
                card["id"], card.get("title", ""), card.get("goal", ""), card.get("state", ""), card.get("next", ""),
            )))
        ), key=lambda card: card["id"])
        return {"cards": matched[offset:offset + cap],
                "next_cursor": cursor(self.rev, offset + cap) if offset + cap < len(matched) else None}

    def execute(self, command, data):
        if command == "info":
            counts = dict.fromkeys(STATUSES, 0)
            for card in self.card_snapshots(with_revs=False):
                counts[card["status"]] += 1
            return {"version": VERSION, "interface_version": 1, "store_id": self.store_id(), "counts": counts,
                    "status_labels": {key: status_label(key) for key in STATUSES}, "frozen": self.frozen()}
        if command in {"freeze", "thaw"}:
            # Held under the write lock, so a freeze waits for in-flight writes and every later write sees it.
            marker = self.root / ".board-freeze"
            if command == "freeze":
                reason = string(data.get("reason", "maintenance"), 200)
                atomic_write(marker, json_bytes({"reason": reason, "at": now()}))
            elif marker.exists():
                marker.unlink()
            return {"frozen": self.frozen()}
        if command == "list":
            return self.list_cards(data)
        if command == "get":
            ident = card_id(data.get("id"))
            card_only = data.get("card_only", False)
            require(isinstance(card_only, bool), "card_only must be a boolean.")
            if card_only:
                current = self.card(ident)
                if current is None:
                    raise Failure("not_found", "The card does not exist.")
                return {"card": current}
            history_limit = limit(data.get("history_limit", 30), 100)
            cards = self.card_snapshots()
            current = next((card for card in cards if card["id"] == ident), None)
            if current is None:
                raise Failure("not_found", "The card does not exist.")
            dependents = [summary(card) for card in cards
                          if ident in card.get("depends_on", []) or ident in card.get("waiting_on", [])]
            dependencies = [summary(card) for card in cards
                          if card["id"] in card.get("depends_on", []) or card["id"] in card.get("waiting_on", [])]
            return {"card": current, "dependents": dependents,
                    "dependencies": dependencies,
                    "history": self.history(ident, history_limit, 0)}
        if command == "history":
            ident = card_id(data["id"]) if data.get("id") is not None else None
            cap, offset = pagination(data, self.rev)
            entries = self.history(ident, cap + 1, offset)
            return {"history": entries[:cap],
                    "next_cursor": cursor(self.rev, offset + cap) if len(entries) > cap else None}
        if command in {"changes", "wait"}:
            return self.changes(data.get("since_rev"))
        return self.write(command, data)


def summary(card):
    notes = card.get("notes", [])
    return {key: value for key, value in card.items() if key != "notes"} | {
        "last_note": notes[-1] if notes else None, "note_count": len(notes),
    }


def limit(value, maximum):
    require(type(value) is int and 1 <= value <= maximum, f"Limit must be between 1 and {maximum}.")
    return value


def cursor(rev, offset):
    return f"{rev or 'empty'}:{offset}"


def pagination(data, rev):
    cap = limit(data.get("limit", 100), 250)
    value = data.get("cursor")
    if value is None:
        return cap, 0
    require(isinstance(value, str) and len(value) <= 80, "Invalid cursor.")
    revision, sep, offset = value.partition(":")
    require(sep and offset.isascii() and offset.isdecimal(), "Invalid cursor.")
    if revision != (rev or "empty"):
        raise Failure("stale_cursor", "The board changed. Restart the list.")
    return cap, int(offset)


def config_dir():
    if directory := os.getenv("HERDR_PLUGIN_CONFIG_DIR"):
        path = Path(directory)
        if path.is_absolute():
            return path
    herdr = os.getenv("HERDR_BIN_PATH") or shutil.which("herdr") or str(Path.home() / ".local/bin/herdr")
    result = subprocess.run(
        [herdr, "plugin", "config-dir", PLUGIN_ID], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        check=False, text=True, timeout=5,
    )
    path = Path(result.stdout.strip())
    if result.returncode or not path.is_absolute():
        raise Failure("unavailable", "The Board plugin directory could not be located.")
    return path


ADOPT_MARKER_FILE = ".board-setup-adopt"
READ_COMMANDS = frozenset({"startup", "locate", "info", "list", "get", "changes", "wait", "history"})


def read_setup_nonce(directory):
    path = directory / SETUP_NONCE_FILE
    try:
        with open(path, encoding="ascii", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
            nonce = stream.read(34)
    except FileNotFoundError:
        return None
    if not re.fullmatch(r"[0-9a-f]{32}\n", nonce):
        raise Failure("setup_refused", "The Board setup marker is invalid.")
    return nonce.rstrip("\n")


def owns_setup(root, nonce):
    return not root.is_symlink() and read_setup_nonce(root) == nonce


def setup_runtime_root(nonce):
    config = Path(os.environ.get("HERDR_PLUGIN_CONFIG_DIR", ""))
    state = Path(os.environ.get("HERDR_PLUGIN_STATE_DIR", ""))
    if (not config.is_absolute() or not state.is_absolute()
            or not config.is_dir() or not state.is_dir()
            or config.is_symlink() or state.is_symlink()):
        raise Failure("setup_refused", "Herdr did not provide the expected Board storage locations.")
    entries = {path.name for path in config.iterdir()}
    archive = config / "herdrdroid-setup-archive"
    if archive.name in entries:
        layout = archive / "layout"
        if (archive.is_symlink() or not archive.is_dir() or layout.is_symlink()
                or not layout.is_file() or layout.read_bytes() != b"1\n"):
            raise Failure("setup_refused", "The Board setup archive could not be verified.")
        entries.remove(archive.name)
    if entries:
        marker = config / "board-state.json"
        if (entries != {marker.name} or not owns_setup(state, nonce)
                or marker.is_symlink() or not marker.is_file()
                or json.loads(marker.read_bytes()) != {"store": str(state)}):
            raise Failure("setup_refused", "Board configuration already exists. Review it on the server.")
    return state


def store_path(explicit):
    if explicit:
        return Path(explicit)
    if state := os.getenv("HERDR_PLUGIN_STATE_DIR"):
        path = Path(state)
        if path.is_absolute():
            return path
        raise Failure("unavailable", "The Board store path is invalid.")
    directory = config_dir()
    marker = directory / "board-state.json"
    if marker.is_file() and not marker.is_symlink():
        path = Path(json.loads(marker.read_bytes())["store"])
        if path.is_absolute():
            return path
        raise Failure("unavailable", "The Board store path is invalid.")
    raise Failure("unavailable", "The Board plugin has not finished startup.")


def atomic_write(path, content):
    with tempfile.TemporaryDirectory(prefix=".board-write-", dir=path.parent) as temporary:
        pending = Path(temporary) / "value"
        with open(pending, "xb", opener=lambda p, f: os.open(p, f, 0o600)) as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        pending.replace(path)
        descriptor = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(descriptor)
        finally:
            os.close(descriptor)


def record_store_location(root):
    directory = config_dir()
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    atomic_write(directory / "board-state.json", json_bytes({"store": str(root)}))


def reject_nonfinite(_):
    raise Failure("invalid_request", "Non-finite JSON numbers are unsupported.")


def read_request():
    raw = sys.stdin.buffer.read(MAX_REQUEST + 1)
    require(len(raw) <= MAX_REQUEST, "The request is too large.")
    value = json.loads(raw, parse_constant=reject_nonfinite) if raw.strip() else {}
    require(isinstance(value, dict), "A JSON request object is required.")
    return value


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--store")
    parser.add_argument("command", choices=("startup", "locate", "info", "list", "get", "changes", "wait",
                                            "create", "update", "note", "move", "remove", "history", "freeze", "thaw"))
    args = parser.parse_args(argv)
    try:
        setup_nonce = read_setup_nonce(Path(__file__).resolve().parent)
        adopt_marker = (Path(__file__).resolve().parent / ADOPT_MARKER_FILE).is_file()
        if setup_nonce is not None and args.store:
            raise Failure("setup_refused", "This Board installation uses its Herdr-assigned store.")
        if setup_nonce is not None and args.command == "startup":
            root = setup_runtime_root(setup_nonce)
        else:
            root = store_path(args.store)
            if setup_nonce is not None and (
                not owns_setup(root, setup_nonce)
                or not (root / ".git").is_dir()
                or not (root / ".board-id").is_file()
            ):
                raise Failure("setup_refused", "The Board installation has not verified its store.")
        data = {} if args.command == "startup" else read_request()
        board = Board(root)
        wait_seconds = data.get("timeout_s", 25) if args.command == "wait" else 0
        require(type(wait_seconds) in {int, float} and 0 <= wait_seconds <= 25, "Wait must be between 0 and 25 seconds.")
        deadline = time.monotonic() + wait_seconds
        stamp = None
        while True:
            sampled = board.store_stamp() if args.command == "wait" else None
            if sampled is not None and sampled == stamp:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                time.sleep(min(0.2, remaining))
                continue
            write = args.command in {"startup", "create", "update", "note", "move", "remove", "freeze", "thaw"}
            # An installation that adopted an existing store never writes it on startup or a read:
            # only a command that changes a card repairs, locks for writing or creates files there.
            safe = adopt_marker and args.command in READ_COMMANDS
            scope = board.adopted() if safe else board.locked(
                write=write, setup_nonce=setup_nonce if args.command == "startup" else None)
            with scope:
                board.verify_store(data.get("expected_store_id"))
                if args.command == "locate":
                    payload = {"plugin_root": str(Path(__file__).resolve().parent), "store": str(root)}
                else:
                    payload = board.execute("info" if args.command == "startup" else args.command, data)
                if args.command == "startup" and not args.store:
                    record_store_location(root)
                result = {"ok": True, "rev": board.rev, **payload}
                if sampled is not None:
                    # If an external maintenance process changed a ref during the read,
                    # resample once more instead of waiting on an already outdated answer.
                    stamp = sampled if sampled == board.store_stamp() else None
            remaining = deadline - time.monotonic()
            if args.command != "wait" or not result["unchanged"] or remaining <= 0:
                break
            time.sleep(min(0.2, remaining))
    except Failure as exc:
        print(json.dumps(exc.response))
        return 3 if exc.response["error"]["code"] == "conflict" else 2
    except (ValueError, TypeError, KeyError, OSError, RecursionError, subprocess.SubprocessError) as exc:
        print(f"board: {args.command} failed: {type(exc).__name__}", file=sys.stderr)
        print(json.dumps({"ok": False, "error": {"code": "invalid_or_unavailable", "message": "The board request could not be completed."}}))
        return 2
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
