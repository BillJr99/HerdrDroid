#!/usr/bin/env python3
"""Git-versioned Board storage and JSON command interface."""

import argparse
import contextlib
import datetime
import fcntl
import hashlib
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
VERSION = "1.0.0"
AUTHOR_NAME = "William Mongan"
AUTHOR_EMAIL = "1581249+BillJr99@users.noreply.github.com"
STATUSES = ("backlog", "todo", "doing", "review", "waiting", "waiting-on-bill", "blocked", "done")
CARD_ID = re.compile(r"[a-z0-9][a-z0-9.-]{0,79}")
REVISION = re.compile(r"[0-9a-f]{40}|[0-9a-f]{64}")
OPAQUE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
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
    return datetime.datetime.now().astimezone().isoformat(timespec="seconds")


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
        "notes": [], "extra": {},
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
            require(value in STATUSES, "Unknown card status.")
        elif key == "extra":
            require(isinstance(value, dict), "Extra fields must be an object.")
        elif key == "notes":
            validate_notes(value)
    card.update(fields)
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

    def git(self, *args, data=None, optional=False, env=None):
        result = subprocess.run(
            ["git", "-C", str(self.root), "-c", "core.hooksPath=/dev/null", *args],
            input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False,
            env=git_environment() | (env or {}), timeout=15,
        )
        if result.returncode:
            if optional:
                return None
            raise Failure("store_error", "The board repository could not complete the operation.")
        return result.stdout

    @contextlib.contextmanager
    def locked(self):
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        with open(self.root / ".board.lock", "a+b", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW, 0o600)) as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            if not (self.root / ".git").exists():
                self.git("init", "--quiet")
            current = self.git("rev-parse", "--verify", "HEAD", optional=True)
            self.rev = current.decode().strip() if current else None
            yield

    def store_id(self):
        path = self.root / ".board-id"
        if not path.exists():
            with open(path, "x", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW, 0o600)) as stream:
                stream.write(uuid.uuid4().hex + "\n")
        with open(path, opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
            ident = stream.read(34).strip()
        if not re.fullmatch(r"[0-9a-f]{32}", ident):
            raise Failure("store_error", "Invalid board store identity.")
        return ident

    @staticmethod
    def path(ident):
        return f"cards/{ident}.json"

    def blob(self, path, rev=None):
        revision = self.rev if rev is None else rev
        if not revision:
            return None
        raw = self.git("show", f"{revision}:{path}", optional=True)
        return json.loads(raw) if raw is not None else None

    def card(self, ident, rev=None):
        path = self.path(ident)
        revision = self.rev if rev is None else rev
        data = self.blob(path, revision)
        if data is None:
            return None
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

    def live_card(self, ident):
        current = self.card(ident)
        if current is None:
            raise Failure("not_found", "The card does not exist.")
        return current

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
            self.git("update-ref", "HEAD", commit, self.rev or "0" * len(commit))
            self.rev = commit
        # Keep the checkout readable. HEAD is committed even if the mirror needs repair.
        self.git("restore", "--source=HEAD", "--staged", "--worktree", "--", *changes, optional=True)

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
        by = actor(data)
        receipt_path, fingerprint, receipt = self.replay(kind, data)
        if receipt is not None:
            return {"card": receipt["card"] | {"rev": self.path_revision(receipt_path)}}
        if kind == "create":
            fields = data.get("card")
            if fields is None:
                fields = {key: val for key, val in data.items() if key in EDITABLE or key == "id"}
            require(isinstance(fields, dict), "A card object is required.")
            requested_id = fields.get("id")
            if requested_id is not None:
                ident = card_id(requested_id)
                if self.rev and self.path_revision(self.path(ident)):
                    raise Failure("already_exists", "This card ID is already in use or reserved by history.")
            else:
                title = string(fields.get("title"))
                base = re.sub(r"[^a-z0-9]+", "-", title.casefold()).strip("-")[:68] or "card"
                ident = base
                while self.rev and self.path_revision(self.path(ident)):
                    ident = f"{base}-{uuid.uuid4().hex[:8]}"
            card = apply_fields(default_card(ident, now()), {key: val for key, val in fields.items() if key != "id"})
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
                self.commit({self.path(ident): None}, f"{by}: reported done {ident} [receipt:{token}]")
                return {"removed": [ident]}
        self.waiting_dependencies(card)
        changes = {self.path(ident): card}
        if receipt_path:
            changes[receipt_path] = {"fingerprint": fingerprint, "card": card}
        self.commit(changes, f"{by}: {kind} {ident}")
        return {"card": card | {"rev": self.rev}}

    def path_revision(self, path):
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
                    cards.append(self.live_card(match[1]))
        return {"cards": cards, "removed": removed, "resync": False, "unchanged": False}

    def list_cards(self, data):
        statuses = data.get("status", list(STATUSES))
        owner = data.get("owner")
        query = string(data.get("text", "")).casefold()
        include_removed = data.get("include_removed", False)
        require(isinstance(statuses, list) and all(value in STATUSES for value in statuses), "Invalid status filter.")
        require(isinstance(include_removed, bool), "include_removed must be a boolean.")
        if owner is not None:
            owner = string(owner).casefold()
        cap, offset = pagination(data, self.rev)
        cards = [self.live_card(ident) for ident in self.card_ids()]
        if include_removed and self.rev:
            known_ids = {card["id"] for card in cards}
            # Only latest removal per ID; re-created cards are already in the live set.
            deleted = self.git("log", "--diff-filter=D", "--no-renames", "--name-only",
                               "--format=%H", self.rev, "--", "cards/").decode().splitlines()
            commit = None
            for line in deleted:
                if REVISION.fullmatch(line):
                    commit = line
                elif (match := CARD_FILE.fullmatch(line)) and match[1] not in known_ids:
                    previous = self.card(match[1], commit + "^")
                    if previous:
                        cards.append(previous | {"removed": True})
                        known_ids.add(match[1])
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
            for ident in self.card_ids():
                counts[self.blob(self.path(ident))["status"]] += 1
            return {"version": VERSION, "interface_version": 1, "store_id": self.store_id(), "counts": counts}
        if command == "list":
            return self.list_cards(data)
        if command == "get":
            ident = card_id(data.get("id"))
            history_limit = limit(data.get("history_limit", 30), 100)
            dependents = []
            for candidate in self.card_ids():
                raw = self.blob(self.path(candidate))
                if ident in raw.get("depends_on", []) or ident in raw.get("waiting_on", []):
                    dependents.append(summary(self.live_card(candidate)))
            return {"card": self.live_card(ident), "dependents": dependents,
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
    if marker.is_file():
        path = Path(json.loads(marker.read_bytes())["store"])
        if path.is_absolute():
            return path
        raise Failure("unavailable", "The Board store path is invalid.")
    raise Failure("unavailable", "The Board plugin has not finished startup.")


def record_store_location(root):
    directory = config_dir()
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".board-state-", dir=directory) as temporary:
        pending = Path(temporary) / "state.json"
        pending.write_bytes(json_bytes({"store": str(root)}))
        pending.replace(directory / "board-state.json")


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
                                            "create", "update", "note", "move", "remove", "history", "import-kanban"))
    parser.add_argument("--from", dest="source")
    parser.add_argument("--git-dir")
    parser.add_argument("--source-timezone")
    args = parser.parse_args(argv)
    try:
        root = store_path(args.store)
        if args.command == "import-kanban":
            require(bool(args.source and args.git_dir), "A source checkout and Git directory are required.")
            helper = Path(__file__).resolve().with_name("board_import.py")
            command = [sys.executable, "-I", "-B", str(helper), "--store", str(root), "--from", args.source,
                       "--git-dir", args.git_dir]
            if args.source_timezone:
                command.extend(["--source-timezone", args.source_timezone])
            result = subprocess.run(
                command,
                check=False,
            )
            return result.returncode
        data = {} if args.command == "startup" else read_request()
        board = Board(root)
        wait_seconds = data.get("timeout_s", 25) if args.command == "wait" else 0
        require(type(wait_seconds) in {int, float} and 0 <= wait_seconds <= 25, "Wait must be between 0 and 25 seconds.")
        deadline = time.monotonic() + wait_seconds
        while True:
            with board.locked():
                board.verify_store(data.get("expected_store_id"))
                if args.command == "locate":
                    payload = {"plugin_root": str(Path(__file__).resolve().parent), "store": str(root)}
                else:
                    payload = board.execute("info" if args.command == "startup" else args.command, data)
                if args.command == "startup" and not args.store:
                    record_store_location(root)
                result = {"ok": True, "rev": board.rev, **payload}
            remaining = deadline - time.monotonic()
            if args.command != "wait" or not result["unchanged"] or remaining <= 0:
                break
            time.sleep(min(0.2, remaining))
    except Failure as exc:
        print(json.dumps(exc.response))
        return 3 if exc.response["error"]["code"] == "conflict" else 2
    except (ValueError, TypeError, KeyError, OSError, RecursionError, subprocess.SubprocessError):
        print(json.dumps({"ok": False, "error": {"code": "invalid_or_unavailable", "message": "The board request could not be completed."}}))
        return 2
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
