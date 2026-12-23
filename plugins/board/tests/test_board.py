import concurrent.futures
from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

BOARD = Path(__file__).resolve().parents[1] / "board.py"
SPEC = importlib.util.spec_from_file_location("board", BOARD)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class BoardTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name) / "store"

    def call(self, command, *, ok=True, **data):
        run = subprocess.run(
            [sys.executable, "-I", "-B", str(BOARD), "--store", str(self.root), command],
            input=json.dumps(data), text=True, capture_output=True, timeout=10,
        )
        self.assertFalse(run.stderr)
        answer = json.loads(run.stdout)
        self.assertEqual(run.returncode == 0, ok, answer)
        self.assertIs(answer["ok"], ok, answer)
        return answer

    def create(self, ident="sample", **fields):
        return self.call("create", by="editor", card={"id": ident, "title": "Sample", **fields})

    def test_empty_store_info_and_startup_discovery(self):
        first = self.call("info")
        self.assertIsNone(first["rev"])
        self.assertFalse(any(first["counts"].values()))
        self.assertEqual(first["store_id"], self.call("info")["store_id"])
        config = self.root.parent / "config"
        env = os.environ | {
            "HERDR_PLUGIN_CONFIG_DIR": str(config), "HERDR_PLUGIN_STATE_DIR": str(self.root),
        }
        command = [sys.executable, "-I", "-B", str(BOARD)]
        subprocess.run(command + ["startup"], env=env, capture_output=True, check=True, timeout=10)
        env.pop("HERDR_PLUGIN_STATE_DIR")
        direct = subprocess.run(command + ["locate"], env=env, input=b"{}", capture_output=True, check=True, timeout=10)
        self.assertEqual(json.loads(direct.stdout)["store"], str(self.root))

    def test_create_idempotence_and_actor(self):
        arguments = dict(by="editor", client_id="submission-1", title="A Simple Card", extra={"key": ["value"]})
        started = self.call("create", **arguments)
        self.assertEqual(started["card"]["id"], "a-simple-card")
        self.assertEqual(self.call("create", **arguments), started)
        rejected = self.call("create", ok=False, **(arguments | {"title": "Different"}))
        self.assertEqual(rejected["error"]["code"], "idempotency_conflict")
        duplicate = self.call("create", by="editor", title="A Simple Card")
        self.assertNotEqual(duplicate["card"]["id"], started["card"]["id"])
        history = self.call("history")["history"]
        self.assertEqual(history[-1]["by"], "editor")
        self.assertEqual(history[-1]["subject"], "editor: create a-simple-card")
        self.assertEqual(len(history), 2)

    def test_list_filters_paging_and_dependencies(self):
        self.create(owner="editor", status="done", goal="Searchable")
        self.create("second", depends_on=["sample"])
        self.call("note", by="editor", id="sample", text="Detail")
        match = self.call("list", status=["done"], owner="EDITOR", text="search")["cards"]
        self.assertEqual([card["id"] for card in match], ["sample"])
        self.assertNotIn("notes", match[0])
        self.assertEqual(match[0]["last_note"]["text"], "Detail")
        first = self.call("list", limit=1)
        self.assertEqual(first["cards"][0]["id"], "sample")
        second = self.call("list", limit=1, cursor=first["next_cursor"])
        self.assertEqual(second["cards"][0]["id"], "second")
        self.assertIsNone(second["next_cursor"])
        detail = self.call("get", id="sample")
        self.assertEqual(detail["card"]["notes"][0]["text"], "Detail")
        self.assertEqual(detail["dependents"][0]["id"], "second")
        self.assertEqual(len(detail["history"]), 2)
        history = self.call("history", limit=1)
        self.assertEqual(len(history["history"]), 1)
        self.assertNotEqual(self.call("history", cursor=history["next_cursor"])["history"][0], history["history"][0])

    def test_writes_use_per_card_revision_and_report_conflict(self):
        base = self.create()
        self.create("unrelated")
        updated = self.call("update", by="editor", id="sample", base_rev=base["rev"], set={"goal": "Updated"})
        stale = self.call("update", ok=False, by="editor", id="sample", base_rev=base["rev"], set={"goal": "Older"})
        self.assertEqual(stale["error"]["code"], "conflict")
        self.assertEqual(stale["base"], base["card"])
        self.assertEqual(stale["current"], updated["card"])
        arguments = dict(by="editor", id="sample", base_rev=base["rev"], text="Still allowed", mutation_id="note-1")
        self.assertEqual(self.call("note", **arguments), self.call("note", **arguments))

    def test_needs_user_label_keeps_the_waiting_on_user_key(self):
        labels = {key: MODULE.status_label(key) for key in MODULE.STATUSES}
        self.assertEqual(labels["waiting-on-user"], "Needs User")
        self.assertEqual(labels["waiting"], "Waiting")
        self.assertEqual(labels["blocked"], "Blocked")
        self.assertEqual(len({labels["waiting-on-user"], labels["waiting"], labels["blocked"]}), 3)
        self.assertEqual(MODULE.status_label("waiting-on-bill"), "Needs User")
        self.assertEqual(MODULE.status_label("doing"), "Doing")
        self.create()
        self.call("move", by="editor", id="sample", status="waiting-on-user")
        info = self.call("info")
        self.assertEqual(info["status_labels"]["waiting-on-user"], "Needs User")
        self.assertEqual(info["counts"]["waiting-on-user"], 1)
        self.assertEqual(self.call("list", status=["waiting-on-user"])["cards"][0]["status"], "waiting-on-user")

    def test_waiting_on_user_is_the_only_user_wait_status(self):
        self.assertIn("waiting-on-user", MODULE.STATUSES)
        self.assertNotIn("waiting-on-bill", MODULE.STATUSES)
        self.create()
        moved = self.call("move", by="editor", id="sample", status="waiting-on-user")
        self.assertEqual(moved["card"]["status"], "waiting-on-user")
        self.assertEqual(self.call("info")["counts"]["waiting-on-user"], 1)
        listed = self.call("list", status=["waiting-on-user"])["cards"]
        self.assertEqual([card["id"] for card in listed], ["sample"])
        self.call("move", ok=False, by="editor", id="sample", status="nowhere")
        self.call("list", ok=False, status=["nowhere"])
        self.call("list", ok=False, status=[["done"]])

    def test_statuses_are_the_board_states(self):
        # Bill, 2026-12-04: the board has no todo column and one waiting-on-user status.
        self.assertEqual(MODULE.STATUSES,
                         ("backlog", "doing", "review", "waiting", "waiting-on-user", "blocked", "done"))
        self.assertNotIn("todo", MODULE.STATUSES)
        self.assertNotIn("waiting-on-bill", MODULE.STATUSES)
        self.assertEqual(MODULE.LEGACY_STATUSES, {"waiting-on-bill": "waiting-on-user", "todo": "backlog"})
        self.assertEqual(MODULE.status_label("todo"), "Backlog")
        self.assertEqual(len({MODULE.status_label(key) for key in MODULE.STATUSES}), len(MODULE.STATUSES))

    def test_a_client_that_still_writes_an_old_status_gets_the_current_one(self):
        self.create()
        for old, current in MODULE.LEGACY_STATUSES.items():
            with self.subTest(old=old):
                self.assertEqual(self.call("move", by="editor", id="sample", status=old)["card"]["status"], current)
                self.assertEqual(self.call("update", by="editor", id="sample", set={"status": old})["card"]["status"], current)
                made = self.call("create", by="editor", card={"id": f"new-{current}", "title": "New", "status": old})
                self.assertEqual(made["card"]["status"], current)
                self.assertEqual({card["status"] for card in self.call("list", status=[old])["cards"]}, {current})
                stored = subprocess.run(["git", "-C", str(self.root), "show", f"HEAD:cards/new-{current}.json"],
                                        capture_output=True, text=True, check=True).stdout
                self.assertEqual(json.loads(stored)["status"], current)

    def test_the_revision_cache_gives_what_the_whole_history_gives(self):
        def ask():
            return self.call("list", include_removed=True)["cards"], self.call("get", id="sample")["card"]["rev"]
        cache = self.root / MODULE.REV_CACHE
        self.create(); self.create("other"); self.create("gone")
        self.call("move", by="editor", id="gone", status="done")
        first = ask()
        self.assertTrue(cache.is_file())
        self.call("note", by="editor", id="sample", text="more")
        self.call("remove", by="editor", id="gone", receipt="0" * 64)
        warm = ask()
        self.assertNotEqual(first, warm)
        self.assertEqual([card["id"] for card in warm[0] if card.get("removed")], ["gone"])
        cache.unlink()
        self.assertEqual(ask(), warm)
        for broken in (b"{", b"[]", b'{"rev": "%s", "latest": {}, "removed": {}}' % (b"0" * 40)):
            cache.write_bytes(broken)
            self.assertEqual(ask(), warm)

    def test_one_card_and_a_list_without_revisions(self):
        self.create()
        whole = self.call("get", id="sample")
        self.assertEqual(self.call("get", id="sample", card_only=True)["card"], whole["card"])
        self.call("get", ok=False, id="nothing", card_only=True)
        self.assertNotIn("rev", {k: v for k, v in self.call("list", include_revisions=False)["cards"][0].items() if v is not None})
        self.call("list", ok=False, include_revisions=False, include_removed=True)

    def write_old_status_card(self, ident="old", status="waiting-on-bill"):
        """A card an older plugin wrote: committed straight into git with a retired status."""
        self.create(ident)
        git = ["git", "-C", str(self.root)]
        def out(*args, **kw):
            return subprocess.run(git + list(args), check=True, capture_output=True, text=True, **kw).stdout.strip()
        card = json.loads(out("show", f"HEAD:cards/{ident}.json"))
        card["status"] = status
        blob = out("hash-object", "-w", "--stdin", input=json.dumps(card))
        env = dict(os.environ, GIT_INDEX_FILE=str(self.root / ".git/old-index"))
        subprocess.run(git + ["read-tree", "HEAD"], check=True, env=env)
        subprocess.run(git + ["update-index", "--cacheinfo", f"100644,{blob},cards/{ident}.json"], check=True, env=env)
        tree = subprocess.run(git + ["write-tree"], check=True, env=env, capture_output=True, text=True).stdout.strip()
        commit = out("commit-tree", tree, "-p", "HEAD", "-m", f"base plugin: wrote {status}",
                     env=dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@example.invalid",
                              GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@example.invalid"))
        out("update-ref", "HEAD", commit)
        return commit

    def test_store_with_todo_is_served_as_backlog_and_not_rewritten(self):
        head = self.write_old_status_card(status="todo")
        info = self.call("info")
        self.assertEqual(info["counts"]["backlog"], 1)
        self.assertNotIn("todo", info["counts"])
        self.assertEqual([(card["id"], card["status"]) for card in self.call("list")["cards"]],
                         [("old", "backlog")])
        self.assertEqual(self.call("list", status=["backlog"])["cards"][0]["id"], "old")
        self.assertEqual(self.call("get", id="old")["card"]["status"], "backlog")
        # Serving the store wrote nothing.
        self.assertEqual(subprocess.run(["git", "-C", str(self.root), "rev-parse", "HEAD"], capture_output=True,
                                        text=True, check=True).stdout.strip(), head)
        # The next edit writes only the current value.
        self.call("note", by="editor", id="old", text="edited")
        stored = subprocess.run(["git", "-C", str(self.root), "show", "HEAD:cards/old.json"], capture_output=True,
                                text=True, check=True).stdout
        self.assertEqual(json.loads(stored)["status"], "backlog")

    def test_a_client_that_still_writes_todo_gets_backlog(self):
        self.create()
        self.assertEqual("backlog", self.call("move", by="editor", id="sample", status="todo")["card"]["status"])
        self.assertEqual(["sample"], [card["id"] for card in self.call("list", status=["todo"])["cards"]])
        stored = subprocess.run(["git", "-C", str(self.root), "show", "HEAD:cards/sample.json"], capture_output=True,
                                text=True, check=True).stdout
        self.assertEqual("backlog", json.loads(stored)["status"])

    def test_pre_1_1_0_store_with_waiting_on_bill_is_served_and_not_rewritten(self):
        head = self.write_old_status_card()
        info = self.call("info")
        self.assertEqual(info["counts"]["waiting-on-user"], 1)
        self.assertNotIn("waiting-on-bill", info["counts"])
        listed = self.call("list")["cards"]
        self.assertEqual([(card["id"], card["status"]) for card in listed], [("old", "waiting-on-user")])
        self.assertEqual(self.call("list", status=["waiting-on-user"])["cards"][0]["id"], "old")
        self.assertEqual(self.call("get", id="old")["card"]["status"], "waiting-on-user")
        first = subprocess.run(["git", "-C", str(self.root), "rev-parse", "HEAD~1"], capture_output=True, text=True,
                               check=True).stdout.strip()
        self.assertEqual(self.call("changes", since_rev=first)["cards"][0]["status"], "waiting-on-user")
        # Serving the store wrote nothing.
        self.assertEqual(subprocess.run(["git", "-C", str(self.root), "rev-parse", "HEAD"], capture_output=True,
                                        text=True, check=True).stdout.strip(), head)
        # The next edit writes only the new value.
        self.call("note", by="editor", id="old", text="edited")
        stored = subprocess.run(["git", "-C", str(self.root), "show", "HEAD:cards/old.json"], capture_output=True,
                                text=True, check=True).stdout
        self.assertEqual(json.loads(stored)["status"], "waiting-on-user")
        self.assertNotIn("waiting-on-bill", stored)

    def test_move_waiting_and_removal_receipt(self):
        base = self.create()
        self.create("dependency")
        self.call("move", ok=False, by="editor", id="sample", status="waiting")
        self.call("move", by="editor", id="sample", status="waiting", waiting_on=["dependency"])
        self.call("move", ok=False, by="editor", id="dependency", status="waiting", waiting_on=["sample"])
        finished = self.call("move", by="editor", id="sample", status="done")
        self.assertEqual(finished["card"]["waiting_on"], [])
        receipt = "1" * 64
        self.call("remove", ok=False, by="editor", id="dependency", receipt=receipt)
        removed = self.call("remove", by="editor", id="sample", receipt=receipt)
        self.assertEqual(removed["removed"], ["sample"])
        self.assertFalse((self.root / "cards" / "sample.json").exists())
        self.assertEqual(self.call("get", ok=False, id="sample")["error"]["code"], "not_found")
        conflict = self.call("update", ok=False, by="editor", id="sample", base_rev=finished["rev"],
                             set={"title": "Updated too late"})
        self.assertEqual(conflict["error"]["code"], "conflict")
        self.assertIsNone(conflict["current"])
        self.assertEqual(conflict["base"], finished["card"])
        cards = self.call("list", include_removed=True)["cards"]
        self.assertTrue(next(card for card in cards if card["id"] == "sample")["removed"])
        self.assertIn(f"[receipt:{receipt}]", self.call("history", id="sample")["history"][0]["subject"])
        change = self.call("changes", since_rev=base["rev"])
        self.assertEqual(change["removed"], ["sample"])
        self.assertEqual([card["id"] for card in change["cards"]], ["dependency"])

    def test_remove_replays_the_same_mutation(self):
        self.create(status="done")
        args = dict(by="editor", id="sample", receipt="a" * 64, mutation_id="receipt-1")
        removed = self.call("remove", **args)
        self.assertEqual(self.call("remove", **args), removed)
        self.assertEqual(self.call("remove", ok=False, **(args | {"receipt": "b" * 64}))["error"]["code"],
                         "idempotency_conflict")
        self.assertEqual(len(self.call("history")["history"]), 2)

    def test_removed_id_stays_reserved(self):
        self.create(status="done")
        self.call("remove", by="editor", id="sample", receipt="a" * 64)
        rejected = self.call("create", ok=False, by="editor", card={"id": "sample", "title": "Sample"})
        self.assertEqual(rejected["error"]["code"], "already_exists")
        replacement = self.call("create", by="editor", title="Sample")
        self.assertNotEqual(replacement["card"]["id"], "sample")
        rejected = self.call("note", ok=False, by="editor", id="sample", text="An older queued note")
        self.assertEqual(rejected["error"]["code"], "not_found")
        self.assertEqual(self.call("get", id=replacement["card"]["id"])["card"]["notes"], [])

    def test_removed_id_reuse_requires_opt_in(self):
        self.create(status="done")
        self.call("remove", by="editor", id="sample", receipt="a" * 64)
        self.assertEqual(self.call("create", ok=False, by="editor", reuse_removed_id="yes",
                                   card={"id": "sample", "title": "Sample"})["error"]["code"], "invalid_request")
        again = self.call("create", by="editor", reuse_removed_id=True, card={"id": "sample", "title": "Again"})
        self.assertEqual(again["card"]["title"], "Again")
        live = self.call("create", ok=False, by="editor", reuse_removed_id=True, card={"id": "sample", "title": "Twice"})
        self.assertEqual(live["error"]["code"], "already_exists")
        self.assertEqual(len(self.call("history", id="sample")["history"]), 3)

    def test_queued_note_cannot_reach_a_recreated_card(self):
        old = self.create(status="done")["card"]
        self.call("remove", by="editor", id="sample", receipt="a" * 64)
        new = self.call("create", by="editor", reuse_removed_id=True, card={"id": "sample", "title": "Again"})["card"]
        self.assertTrue(new["reincarnated"])
        self.assertNotEqual(new["incarnation"], old["incarnation"])
        # an offline phone note queued for the removed card: no incarnation, no revision
        stale = self.call("note", ok=False, by="Phone", id="sample", text="queued earlier", mutation_id="m-1")
        self.assertEqual(stale["error"]["code"], "incarnation_required")
        stale = self.call("note", ok=False, by="Phone", id="sample", text="queued earlier", incarnation=old["incarnation"])
        self.assertEqual(stale["error"]["code"], "incarnation_mismatch")
        stale = self.call("update", ok=False, by="Phone", id="sample", base_rev=old["rev"], set={"title": "Old"})
        self.assertEqual(stale["error"]["code"], "conflict")
        # a note carrying the old card's revision (notes skip the revision check) is still refused
        stale = self.call("note", ok=False, by="Phone", id="sample", text="queued earlier", base_rev=old["rev"])
        self.assertEqual(stale["error"]["code"], "incarnation_required")
        stale = self.call("note", ok=False, by="Phone", id="sample", text="queued earlier", base_rev=old["rev"],
                          incarnation=new["incarnation"])
        self.assertEqual(stale["error"]["code"], "conflict")
        stale = self.call("move", ok=False, by="Phone", id="sample", base_rev=old["rev"], status="doing")
        self.assertEqual(stale["error"]["code"], "conflict")
        stale = self.call("move", ok=False, by="Phone", id="sample", base_rev=old["rev"], status="doing",
                          incarnation=new["incarnation"])
        self.assertEqual(stale["error"]["code"], "conflict")
        moved = self.call("move", by="editor", id="sample", base_rev=new["rev"], status="doing")
        self.assertEqual(moved["card"]["status"], "doing")
        self.call("note", by="editor", id="sample", text="for the new card", incarnation=new["incarnation"])
        self.assertEqual([n["text"] for n in self.call("get", id="sample")["card"]["notes"]], ["for the new card"])
        # cards that were never reused keep accepting requests without an incarnation
        self.create("fresh")
        self.call("note", by="Phone", id="fresh", text="ok")

    def test_freeze_refuses_every_write(self):
        card = self.create()["card"]
        self.assertTrue(self.call("freeze", reason="cutover")["frozen"])
        self.assertTrue(self.call("info")["frozen"])
        fixture = Path(__file__).resolve().parents[3] / "app/src/test/resources/board/protocol/frozen-write.json"
        frozen_write = json.loads(fixture.read_text(encoding="utf-8"))
        for command, data in (("create", {"card": {"id": "other", "title": "X"}}),
                              ("update", {"id": "sample", "base_rev": card["rev"], "set": {"title": "Y"}}),
                              ("note", {"id": "sample", "text": "n"}), ("move", {"id": "sample", "status": "doing"}),
                              ("remove", {"id": "sample", "receipt": "a" * 64})):
            self.assertEqual(self.call(command, ok=False, by="editor", **data), frozen_write)
        self.assertEqual(self.call("get", id="sample")["card"]["title"], "Sample")
        self.assertFalse(self.call("thaw")["frozen"])
        self.call("note", by="editor", id="sample", text="after thaw")

    def test_changes_and_wait(self):
        base = self.create()
        self.assertTrue(self.call("changes", since_rev="f" * 40)["resync"])
        started = time.monotonic()
        result = self.call("wait", since_rev=base["rev"], timeout_s=0.25)
        self.assertTrue(result["unchanged"])
        self.assertGreaterEqual(time.monotonic() - started, 0.25)
        with concurrent.futures.ThreadPoolExecutor() as pool:
            waiting = pool.submit(self.call, "wait", since_rev=base["rev"], timeout_s=4)
            entry = self.create("second")
            result = waiting.result(timeout=5)
        self.assertEqual(result["rev"], entry["rev"])
        self.assertEqual([card["id"] for card in result["cards"]], ["second"])

    def test_concurrent_edits_keep_one_commit_per_change(self):
        base = self.create()
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(lambda n: self.call("note", by="editor", id="sample", text=str(n)), range(8)))
        notes = self.call("get", id="sample")["card"]["notes"]
        self.assertEqual({note["text"] for note in notes}, set(map(str, range(8))))
        self.assertEqual(len(self.call("history")["history"]), 9)
        self.assertEqual(self.call("changes", since_rev=base["rev"])["removed"], [])

    def test_stale_store_identity_refuses_reads_and_writes(self):
        actual = self.call("info")["store_id"]
        arguments = dict(by="editor", client_id="queued-1", title="First")
        mismatch = self.call("create", ok=False, **arguments, expected_store_id="0" * 32)
        self.assertEqual(mismatch["error"]["code"], "store_changed")
        self.assertFalse(self.call("list")["cards"])
        self.assertTrue(self.call("create", **arguments, expected_store_id=actual)["ok"])
        for command, request in [
            ("info", {}), ("list", {}), ("get", {"id": "first"}), ("changes", {}),
            ("history", {}), ("locate", {}),
        ]:
            with self.subTest(command=command):
                response = self.call(command, ok=False, expected_store_id="0" * 32, **request)
                self.assertEqual(response["error"]["code"], "store_changed")

    def test_wait_rechecks_store_identity_while_waiting(self):
        base = self.create()
        actual = self.call("info")["store_id"]
        with concurrent.futures.ThreadPoolExecutor() as pool:
            waiting = pool.submit(self.call, "wait", ok=False, expected_store_id=actual,
                                  since_rev=base["rev"], timeout_s=3)
            time.sleep(0.35)
            pending = self.root / "replacement-board-id"
            pending.write_text("c" * 32 + "\n")
            pending.replace(self.root / ".board-id")
            response = waiting.result(timeout=5)
        self.assertEqual(response["error"]["code"], "store_changed")

    def local_call(self, command, **data):
        output = io.StringIO()
        commands = []
        original = MODULE.Board.git

        def record(board, *args, **kwargs):
            commands.append(args[0])
            return original(board, *args, **kwargs)

        with (patch.object(MODULE.Board, "git", record), patch.object(MODULE, "read_request", return_value=data),
              redirect_stdout(output)):
            self.assertEqual(MODULE.main(["--store", str(self.root), command]), 0)
        return json.loads(output.getvalue()), commands

    def test_reads_batch_blobs_and_revisions_for_live_and_removed_cards(self):
        base = self.create()
        dependent = self.create("second", depends_on=["sample"])
        archived = self.create("archive", status="done")
        self.call("remove", by="editor", id="archive", receipt="c" * 64)
        for ident in ("third", "fourth", "fifth"):
            self.create(ident)
        info, commands = self.local_call("info")
        self.assertEqual(info["counts"]["backlog"], 5)
        self.assertEqual(commands, ["rev-parse", "ls-tree", "cat-file"])
        result, commands = self.local_call("list", include_removed=True)
        self.assertEqual({card["id"]: card["rev"] for card in result["cards"] if card["id"] in
                          {"sample", "second", "archive"}},
                         {"sample": base["rev"], "second": dependent["rev"], "archive": archived["rev"]})
        self.assertEqual(commands, ["rev-parse", "ls-tree", "merge-base", "log", "cat-file"])
        _, commands = self.local_call("list", include_removed=True)
        self.assertEqual(commands, ["rev-parse", "ls-tree", "cat-file"], "nothing new to scan")
        detail, commands = self.local_call("get", id="sample")
        self.assertEqual([card["id"] for card in detail["dependents"]], ["second"])
        self.assertEqual(commands, ["rev-parse", "ls-tree", "cat-file", "log"])
        changes, commands = self.local_call("changes", since_rev=base["rev"])
        self.assertEqual(len(changes["cards"]), 4)
        self.assertEqual(commands, ["rev-parse", "merge-base", "diff", "log", "cat-file"])

    def test_wait_runs_git_only_on_initial_unchanged_read(self):
        base = self.create()
        result, commands = self.local_call("wait", since_rev=base["rev"], timeout_s=0.65)
        self.assertTrue(result["unchanged"])
        self.assertEqual(commands, ["rev-parse"])

    def test_wait_wakes_on_valid_non_ascii_loose_ref(self):
        base = self.create()
        command = ["git", "-C", str(self.root)]
        ref = "refs/heads/board-+@-é"
        subprocess.run(command + ["update-ref", ref, base["rev"]], check=True, capture_output=True)
        subprocess.run(command + ["symbolic-ref", "HEAD", ref], check=True, capture_output=True)
        tree = subprocess.run(command + ["rev-parse", "HEAD^{tree}"], check=True, capture_output=True, text=True)
        commit = subprocess.run(command + ["commit-tree", tree.stdout.strip(), "-p", base["rev"], "-m", "Revised"],
                                env=MODULE.git_environment(), check=True, capture_output=True, text=True)
        updated = commit.stdout.strip()
        original_sleep = time.sleep
        published = False

        def publish_after_wait_starts(delay):
            nonlocal published
            if not published:
                published = True
                subprocess.run(command + ["update-ref", ref, updated], check=True, capture_output=True)
            original_sleep(delay)

        with patch.object(MODULE.time, "sleep", publish_after_wait_starts):
            result, commands = self.local_call("wait", since_rev=base["rev"], timeout_s=1)
        self.assertTrue(published)
        self.assertEqual(result["rev"], updated)
        self.assertFalse(result["unchanged"])
        self.assertEqual(commands.count("rev-parse"), 2)

    def test_restart_repairs_interrupted_checkout_without_changing_head(self):
        base = self.create()
        updated = self.call("update", by="editor", id="sample", base_rev=base["rev"], set={"goal": "New"})
        subprocess.run(["git", "-C", str(self.root), "read-tree", "--reset", "-u", base["rev"]],
                       capture_output=True, check=True, timeout=10)
        (self.root / ".board-mirror").write_text("pending\n")
        disk = self.root / "cards" / "sample.json"
        self.assertEqual(json.loads(disk.read_text())["goal"], "")
        self.assertEqual(self.call("get", id="sample")["card"], updated["card"])
        self.assertEqual(json.loads(disk.read_text())["goal"], "New")
        self.assertEqual((self.root / ".board-mirror").read_text(), "synced\n")

    def test_interrupted_identity_publication_leaves_no_empty_marker(self):
        board = MODULE.Board(self.root)
        marker = self.root / ".board-id"
        with patch.object(Path, "replace", side_effect=OSError("simulated interruption")):
            with self.assertRaises(OSError), board.locked():
                self.fail("The first lock must initialize identity.")
        self.assertFalse(marker.exists())
        initial = self.call("info")["store_id"]
        self.assertEqual(marker.read_text(), initial + "\n")

    def test_rejects_invalid_card_id_before_touching_card_files(self):
        error = self.call("create", ok=False, by="editor", card={"id": "../../escape", "title": "Sample"})
        self.assertEqual(error["error"]["code"], "invalid_request")
        self.assertFalse(self.call("list")["cards"])

    def test_dependency_information_provided(self):
        """Test that get command provides sufficient dependency information for the dependency view."""
        # Create test cards with dependencies
        self.call("create", by="editor", card={"id": "card1", "title": "First task", "status": "doing"})
        self.call("create", by="editor", card={"id": "card2", "title": "Second task", "status": "backlog", "depends_on": ["card1"]})
        self.call("create", by="editor", card={"id": "card3", "title": "Third task", "status": "waiting", "waiting_on": ["card2"]})
        self.call("create", by="editor", card={"id": "card4", "title": "Fourth task", "status": "done", "depends_on": ["card1"]})
        
        # Get detailed information for card1 (should show what it depends on and what depends on it)
        result = self.call("get", id="card1")
        self.assertIn("card", result)
        self.assertIn("dependents", result)
        
        card = result["card"]
        self.assertEqual(card["id"], "card1")
        self.assertEqual(card["title"], "First task")
        self.assertEqual(card["status"], "doing")
        
        # Card1 should have no dependencies
        self.assertEqual(card.get("depends_on", []), [])
        self.assertEqual(card.get("waiting_on", []), [])
        
        # Card1 should have dependents (card2, card3, card4)
        dependents = result["dependents"]
        print(f"Dependents: {dependents}")  # Debug: print actual dependents
        self.assertGreaterEqual(len(dependents), 2)  # At least card2 and card4
        dependent_ids = {d["id"] for d in dependents}
        self.assertIn("card2", dependent_ids)
        self.assertIn("card4", dependent_ids)
        # card3 depends on card2, not directly on card1, so it may not appear as a direct dependent
        
        # Test that each dependent has the right dependency type
        for dep in dependents:
            if dep["id"] == "card2":
                self.assertIn("card1", dep["depends_on"])
                self.assertNotIn("card1", dep["waiting_on"])
            elif dep["id"] == "card3":
                self.assertIn("card2", dep["waiting_on"])
                # card3 indirectly depends on card1 through card2
            elif dep["id"] == "card4":
                self.assertIn("card1", dep["depends_on"])
                self.assertNotIn("card1", dep["waiting_on"])
        
        # Test waiting card dependency information
        result = self.call("get", id="card3")
        self.assertEqual(result["card"]["id"], "card3")
        self.assertEqual(result["card"]["status"], "waiting")
        self.assertEqual(result["card"]["waiting_on"], ["card2"])
        
        # Card3 should have no dependents
        self.assertEqual(len(result["dependents"]), 0)
