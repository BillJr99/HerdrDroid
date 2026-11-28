"""Read-only legacy history conversion into an empty Board store."""

import argparse
from datetime import datetime
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import uuid
from zoneinfo import ZoneInfo


CARD_PATH = re.compile(r"cards/([a-z0-9][a-z0-9.-]{0,79})\.md")
HEADER = re.compile(r"([a-zA-Z_][a-zA-Z0-9_-]*):\s*(.*)")
SECTION = re.compile(r"^## (Goal|State|Next step|Resume notes|Log)\s*$", re.MULTILINE)
NOTE = re.compile(r"^- (\d{4}-\d\d-\d\d \d\d:\d\d) ([^:\n]+):(?: (.*))?$")
TEXT_FIELDS = ("title", "status", "owner", "requested")
LIST_FIELDS = ("depends_on", "waiting_on", "links")
SECTION_FIELDS = {"Goal": "goal", "State": "state", "Next step": "next", "Resume notes": "resume_notes"}
IMPORT_REF = "refs/board-import/replay"
STATUSES = {"backlog", "todo", "doing", "blocked", "waiting-on-bill", "waiting", "review", "done"}


class ImportFailure(Exception):
    """A conversion that could not finish without risking data integrity."""


def git_command(root, *args, bare=False):
    location = ["--git-dir", str(root)] if bare else ["-C", str(root)]
    return ["git", *location, "-c", "core.hooksPath=/dev/null", *args]


def git_environment():
    return {key: value for key, value in os.environ.items() if not key.startswith("GIT_")} | {
        "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull,
    }


def git(root, *args, bare=False, data=None):
    result = subprocess.run(git_command(root, *args, bare=bare), input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, check=False, env=git_environment())
    if result.returncode:
        raise ImportFailure("Git could not read or write the requested repository.")
    return result.stdout


def timestamp(value, fallback, timezone):
    if value is None or value == "":
        return fallback
    try:
        dt = datetime.fromisoformat(value)
    except (ValueError, TypeError):
        raise ImportFailure("A legacy card contains an invalid timestamp.") from None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone) if timezone else dt.astimezone()
    return dt.isoformat(timespec="seconds")


def parse_card(card_id, text, fallback, timezone, *, created_fallback=None):
    lines = text.splitlines()
    if not lines or lines[0] != "---":
        raise ImportFailure("A legacy card lacks its front matter.")
    try:
        end = lines.index("---", 1)
    except ValueError:
        raise ImportFailure("A legacy card has incomplete front matter.") from None
    header = {}
    for line in lines[1:end]:
        match = HEADER.fullmatch(line)
        if not match:
            raise ImportFailure("A legacy card contains malformed front matter.")
        key, value = match.groups()
        if key in header:
            raise ImportFailure("A legacy card contains duplicate front matter.")
        if value.startswith(('"', "[", "{")):
            try:
                value = json.loads(value)
            except ValueError:
                pass  # Historical front matter also permits bare strings.
        header[key] = value
    if header.pop("id", card_id) != card_id:
        raise ImportFailure("A legacy card ID does not match its filename.")

    card = {"id": card_id}
    card.update({field: header.pop(field, "backlog" if field == "status" else "") for field in TEXT_FIELDS})
    card.update({field: header.pop(field, []) for field in LIST_FIELDS})
    if any(not isinstance(card[field], str) for field in TEXT_FIELDS):
        raise ImportFailure("A legacy card contains a non-text field.")
    if card["status"] not in STATUSES:
        raise ImportFailure("A legacy card contains an unknown status.")
    for field in LIST_FIELDS:
        if not isinstance(card[field], list) or any(not isinstance(item, str) for item in card[field]):
            raise ImportFailure("A legacy card contains an invalid list field.")
    card["created"] = timestamp(header.pop("created", None), created_fallback or fallback, timezone)
    card["updated"] = timestamp(header.pop("updated", None), fallback, timezone)
    card["extra"] = header
    card["notes"] = []
    card.update({field: "" for field in SECTION_FIELDS.values()})

    body = "\n".join(lines[end + 1:])
    sections = []
    for match in SECTION.finditer(body):
        sections.append(match)
        if match[1] == "Log":
            break
    for i, section in enumerate(sections):
        name = section[1]
        content = body[section.end():sections[i + 1].start() if i + 1 < len(sections) else len(body)].strip("\n")
        if name != "Log":
            card[SECTION_FIELDS[name]] = "" if content == "(none yet)" else content
            continue
        if content.strip() == "(none yet)":
            continue
        for row in content.splitlines():
            note = NOTE.fullmatch(row)
            if note:
                at, by, message = note.groups()
                card["notes"].append({"at": timestamp(at, fallback, timezone), "by": by, "text": message or ""})
            elif card["notes"]:
                card["notes"][-1]["text"] += "\n" + row
            elif row:
                raise ImportFailure("A legacy card contains an unrecognized log entry.")
        for note in card["notes"]:
            note["text"] = note["text"].rstrip("\n")
    return card


def source_tree(repo, rev):
    files = {}
    for row in git(repo, "ls-tree", "-rz", rev, "--", "cards/", bare=True).split(b"\0"):
        if not row:
            continue
        info, name = row.split(b"\t", 1)
        match = CARD_PATH.fullmatch(name.decode("utf-8"))
        if not match:
            continue
        mode, kind, oid = info.split()
        if mode not in {b"100644", b"100755"} or kind != b"blob":
            raise ImportFailure("A legacy card is not a regular file.")
        files[match[1]] = oid
    return files



def changed_cards(repo, commits):
    """Read every linear-commit delta in one Git process."""
    if not commits:
        return {}
    raw = git(repo, "diff-tree", "--stdin", "--raw", "-r", "--no-abbrev", "--no-renames", "-z",
              "--root", "--", "cards/", bare=True, data=b"\n".join(commits) + b"\n")
    deltas = {}
    revision = None
    records = iter(raw.split(b"\0"))
    for record in records:
        if not record:
            continue
        if not record.startswith(b":"):
            revision = record
            deltas[revision] = {}
            continue
        path = next(records).decode("utf-8")
        match = CARD_PATH.fullmatch(path)
        if not match:
            continue
        _, mode, _, blob, status = record.split()
        if status != b"D" and mode not in {b"100644", b"100755"}:
            raise ImportFailure("A legacy card is not a regular file.")
        deltas[revision][match[1]] = None if status == b"D" else blob
    return deltas


def ordered_history(source, revision):
    log = git(source, "log", "--topo-order", "--reverse",
              "--format=%H%x00%P%x00%an%x00%ae%x00%at%x00%aI%x00%cn%x00%ce%x00%ct%x00%cI%x00%s",
              revision, bare=True)
    return [row.split(b"\0", 10) for row in log.split(b"\n") if row]


def zone_suffix(iso):
    if iso.endswith(b"Z"):
        return b"+0000"
    return iso[-6:].replace(b":", b"")


def read_blob(process, oid):
    process.stdin.write(oid + b"\n")
    process.stdin.flush()
    header = process.stdout.readline().split()
    if len(header) != 3 or header[:2] != [oid, b"blob"]:
        raise ImportFailure("A legacy card blob is unavailable.")
    data = process.stdout.read(int(header[2]))
    if process.stdout.read(1) != b"\n":
        raise ImportFailure("A legacy card blob is truncated.")
    return data.decode("utf-8")


def cards_json(card):
    return (json.dumps(card, sort_keys=True, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def fast_data(data):
    return b"data " + str(len(data)).encode() + b"\n" + data + b"\n"


def import_history(source, store, timezone=None):
    source = source.resolve()
    store = store.resolve()
    require_separate(source, store)
    rev = git(source, "rev-parse", "--verify", "HEAD^{commit}", bare=True).decode().strip()
    log = ordered_history(source, rev)
    store.mkdir(parents=True, exist_ok=True)
    fd = os.open(store / ".board.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "rb+") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if any(item.name not in (".git", ".board-id", ".board.lock", "cards") for item in store.iterdir()):
            raise ImportFailure("The destination must be an empty Board store.")
        cards_dir = store / "cards"
        if cards_dir.is_symlink() or cards_dir.exists() and any(cards_dir.iterdir()):
            raise ImportFailure("The destination must be an empty Board store.")
        git_dir = store / ".git"
        if git_dir.is_symlink() or git_dir.exists() and not git_dir.is_dir():
            raise ImportFailure("The destination must own its Git directory.")
        if not git_dir.exists():
            git(store, "init", "--quiet")
        if git(store, "for-each-ref").strip() or git(store, "ls-files", "-z"):
            raise ImportFailure("The destination already contains history or staged files.")
        head = git(store, "symbolic-ref", "HEAD").decode().strip()
        if not head.startswith("refs/heads/"):
            raise ImportFailure("The new store has no branch for its imported history.")
        return replay(source, store, head, rev, log, timezone)


def require_separate(source, store):
    if source.is_relative_to(store) or store.is_relative_to(source):
        raise ImportFailure("The legacy repository and new store must be separate.")


def rotate_store_id(store):
    with tempfile.NamedTemporaryFile(mode="w", encoding="ascii", dir=store, delete=False) as stream:
        stream.write(uuid.uuid4().hex + "\n")
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(stream.name, store / ".board-id")


def replay(source, store, head, rev, log, timezone):
    old_files = {}
    parsed = {}
    fallback = {}
    created = {}
    previous = b""
    linear = []
    for oid, parents, *_ in log:
        if parents == previous:
            linear.append(oid)
        previous = oid
    deltas = changed_cards(source, linear)
    previous = b""
    env = git_environment()
    with subprocess.Popen(git_command(source, "cat-file", "--batch", bare=True), env=env,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as reader:
        with subprocess.Popen(git_command(store, "fast-import", "--quiet"), env=env,
                              stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as writer:
            try:
                for oid, parents, an, ae, at, ai, cn, ce, ct, ci, subject in log:
                    if parents == previous:
                        tree = dict(old_files)
                        for card_id, blob in deltas.get(oid, {}).items():
                            if blob is None:
                                tree.pop(card_id, None)
                            else:
                                tree[card_id] = blob
                    else:
                        # A non-linear history still replays every original snapshot in
                        # topological order. Only the unusual steps need full tree reads.
                        tree = source_tree(source, oid.decode("ascii"))
                    previous = oid
                    stream = writer.stdin
                    stream.write(b"commit " + IMPORT_REF.encode() + b"\n")
                    stream.write(b"author " + an + b" <" + ae + b"> " + at + b" " + zone_suffix(ai) + b"\n")
                    stream.write(b"committer " + cn + b" <" + ce + b"> " + ct + b" " + zone_suffix(ci) + b"\n")
                    stream.write(fast_data(subject + b"\n"))
                    for card_id in sorted(old_files.keys() - tree.keys()):
                        stream.write(f"D cards/{card_id}.json\n".encode())
                        parsed.pop(card_id)
                        fallback.pop(card_id)
                        created.pop(card_id)
                    for card_id, blob in sorted(tree.items()):
                        if blob == old_files.get(card_id):
                            continue
                        fallback[card_id] = datetime.fromisoformat(ai.decode()).isoformat(timespec="seconds")
                        created.setdefault(card_id, fallback[card_id])
                        card = parse_card(card_id, read_blob(reader, blob), fallback[card_id], timezone,
                                          created_fallback=created[card_id])
                        parsed[card_id] = card
                        stream.write(f"M 100644 inline cards/{card_id}.json\n".encode())
                        stream.write(fast_data(cards_json(card)))
                    stream.write(b"\n")
                    old_files = tree
                stream.write(b"done\n")
                stream.close()
                if writer.wait():
                    raise ImportFailure("Git could not replay the legacy history.")
                if git(source, "rev-parse", "--verify", "HEAD^{commit}", bare=True).decode().strip() != rev:
                    raise ImportFailure("The source snapshot changed during import.")
                fresh = {card_id: parse_card(card_id, read_blob(reader, blob), fallback[card_id], timezone,
                                             created_fallback=created[card_id])
                         for card_id, blob in source_tree(source, rev).items()}
                imported = git(store, "rev-parse", IMPORT_REF).decode().strip()
                if fresh != parsed or not parity(store, imported, fresh, len(log)):
                    raise ImportFailure("Imported history failed source HEAD parity verification.")
                git(store, "read-tree", "-u", "-m", imported)
                rotate_store_id(store)
                # Keep the replay ref as an audit pointer to the verified import.
                git(store, "update-ref", "--stdin", data=f"create {head} {imported}\n".encode())
            finally:
                # EOF releases both pipe-backed Git helpers on success or failure.
                writer.stdin.close()
                reader.stdin.close()
    return {"ok": True, "rev": imported, "source_rev": rev, "commits": len(log), "cards": len(fresh)}


def parity(store, revision, cards, count):
    names = git(store, "ls-tree", "-rz", "--name-only", revision, "--", "cards/").split(b"\0")
    expected = {f"cards/{card_id}.json".encode() for card_id in cards}
    if set(filter(None, names)) != expected:
        return False
    if int(git(store, "rev-list", "--count", revision)) != count:
        return False
    return all(json.loads(git(store, "show", f"{revision}:cards/{card_id}.json")) == card
               for card_id, card in cards.items())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--store", required=True, type=Path)
    parser.add_argument("--from", required=True, type=Path, dest="source")
    parser.add_argument("--git-dir", required=True, type=Path)
    parser.add_argument("--source-timezone")
    args = parser.parse_args()
    try:
        source = args.source.resolve()
        require_separate(source, args.store.resolve())
        if (source / "HEAD").is_file() and (source / "objects").is_dir():
            actual = source
        elif (source / ".git").exists():
            actual = Path(os.fsdecode(git(source, "rev-parse", "--absolute-git-dir").strip()))
        else:
            raise ImportFailure("The source must be a legacy board checkout or Git clone.")
        if actual.resolve() != args.git_dir.resolve():
            raise ImportFailure("The source and supplied legacy Git directory do not match.")
        timezone = ZoneInfo(args.source_timezone) if args.source_timezone else None
        result = import_history(actual, args.store, timezone)
    except ImportFailure as error:
        print(json.dumps({"ok": False, "error": {"code": "import_failed", "message": str(error)}}))
        return 1
    except (OSError, ValueError, KeyError, OverflowError):
        print(json.dumps({"ok": False, "error": {"code": "import_failed", "message": "The legacy import could not finish."}}))
        return 1
    print(json.dumps(result))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
