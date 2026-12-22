"""Synthetic process trees and transcripts, with no access to live agent sessions."""
import io
import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from test_kiro_reader import load


def proc(pid, ppid, depth, name, age=10):
    return dict(pid=pid, ppid=ppid, depth=depth, name=name, cmd=name, age=age)


class BackgroundWork(unittest.TestCase):
    def test_runtime_chain_is_not_work_and_only_agent_work_is_exported(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            shell = proc(1, 0, 0, "bash")
            launcher = proc(2, 1, 1, "python3")
            unrelated = proc(8, 1, 1, "sleep")
            for agent, parent, runtime in (
                ("opencode", proc(3, 2, 2, "opencode"),
                 [dict(proc(4, 3, 3, "opencode"), sid=4, tty=0)]),
                ("kiro", proc(3, 2, 2, "kiro-cli"),
                 [proc(5, 3, 3, "bun"), dict(proc(4, 5, 4, "kiro-cli"), sid=4, tty=0)]),
            ):
                idle = [shell, launcher, parent, *runtime, unrelated]
                working = idle + [proc(6, 4, 5, "sh"), proc(7, 6, 6, "sleep")]
                self.assertEqual([], reader.active_shells(idle, agent))
                self.assertEqual([6, 7], [p["pid"] for p in reader.active_shells(working, agent)])
                with patch.object(reader, "pane_procs", return_value=(working, set())):
                    result = reader.pane_work("p", agent, "")
                    self.assertEqual([6, 7], [p["pid"] for p in result["active_procs"]])
                    self.assertNotIn("procs", result)
                with (
                    patch.object(reader, "proc_table", return_value={}),
                    patch.object(reader, "pane_procs", side_effect=[(working, set()), (idle, set())]),
                ):
                    self.assertEqual({"p": 1}, reader.work_counts([("p", agent, "", "")])["busy"])
                    self.assertEqual({"p": 0}, reader.work_counts([("p", agent, "", "")])["busy"])
                explicit_agent = proc(9, 3, 3, parent['name'])
                self.assertEqual([9], [p['pid'] for p in reader.active_shells(idle + [explicit_agent], agent)])
            self.assertEqual([], reader.active_shells([shell, unrelated], ""))
            self.assertEqual([], reader.active_shells([shell, dict(launcher, cmd='bash -c opencode')], "opencode"))

    def test_jobs_count_once_per_top_level_job_and_pipeline(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            one = [proc(6, 4, 5, "sh"), proc(7, 6, 6, "sleep")]
            self.assertEqual(1, reader.count_jobs(one))
            pipe = [dict(proc(6, 4, 5, "cat"), pgid=6), dict(proc(7, 4, 5, "grep"), pgid=6),
                    dict(proc(8, 4, 5, "wc"), pgid=6)]
            self.assertEqual(1, reader.count_jobs(pipe))
            two = [proc(6, 4, 5, "sh"), proc(7, 6, 6, "sleep"), proc(9, 4, 5, "sh"), proc(10, 9, 6, "sleep")]
            self.assertEqual(2, reader.count_jobs(two))
            inherited = [dict(proc(6, 4, 5, "sh"), pgid=4), dict(proc(9, 4, 5, "sh"), pgid=4)]
            self.assertEqual(2, reader.count_jobs(inherited))
            self.assertEqual(0, reader.count_jobs([]))

    def test_leaderless_pipeline_counts_once_but_codex_inherited_launches_stay_separate(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            # pid -> (ppid, start ticks, cpu ticks, sid, tty, pgid), after dead rows are dropped.
            table = {2: (0, 1, 0, 2, 0, 2), 4: (2, 1, 0, 2, 0, 2)}
            names = {2: b"bash", 4: b"codex", 6: b"cat", 7: b"grep", 8: b"wc", 9: b"sh", 10: b"sh"}

            def proc_file(path, mode="r"):
                if path == "/proc/uptime":
                    return io.StringIO("100 100")
                _, _, pid, name = path.split("/")
                return io.BytesIO(names[int(pid)] + b"\0") if name == "cmdline" else io.StringIO("0 0")

            with (patch.object(reader, "proc_table", return_value=table),
                  patch.object(reader, "pane_of", return_value="p"),
                  patch.object(reader, "open", side_effect=proc_file, create=True)):
                for pids, expected in [((6, 7, 8), 1), ((7, 8), 1), ((7, 8, 9), 2), ((9, 10), 2)]:
                    with self.subTest(pids=pids):
                        for pid in names.keys() - {2, 4}:
                            table.pop(pid, None)
                        table.update({pid: (4, 2, 0, 2, 0, 6 if pid < 9 else 2) for pid in pids})
                        rows = reader.pane_work("p", "codex", "")["active_procs"]
                        self.assertEqual(list(pids), [p["pid"] for p in rows])
                        self.assertEqual([2] * len(pids), [p["parent_pgid"] for p in rows])
                        counts = reader.work_counts([("p", "codex", "", "")])
                        self.assertEqual({"p": expected}, counts["shells"])

    def test_recent_agent_child_counts_but_helpers_and_old_orphans_do_not(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            procs = [proc(1, 0, 0, "bash"), proc(2, 1, 1, "codex"),
                     proc(3, 2, 2, "sh", 9), proc(4, 3, 3, "sleep", 9),
                     proc(5, 2, 2, "mcp-server", 8), proc(6, 5, 3, "sleep", 8),
                     proc(7, 99, 0, "sh", 30), proc(8, 7, 1, "sleep", 30)]
            self.assertEqual([3, 4], [p["pid"] for p in reader.active_shells(procs, "codex")])
            self.assertEqual([], reader.active_shells(procs[:2] + procs[4:], "codex"))
            code_mode = dict(proc(9, 2, 2, "codex-code-mode-host", 8),
                             cmd="/home/user/.codex/packages/standalone/bin/codex-code-mode-host --listen grpc+stdio://")
            self.assertEqual([], reader.active_shells(procs[:2] + [code_mode], "codex"))

    def test_kiro_v3_bundled_runtime_is_ignored_while_real_shells_count(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            shell = proc(1, 0, 0, "bash")
            launcher = proc(2, 1, 1, "python3")
            kiro = dict(proc(3, 2, 2, "kiro-cli"), cmd="kiro-cli chat --agent work --resume")
            bun = dict(proc(4, 3, 3, "bun"), cmd="/home/user/.local/share/kiro-cli/bun --no-env-file")
            node = dict(proc(5, 4, 4, "node"), sid=5, tty=0, cmd="/home/user/.local/share/kiro-cli/node --experimental-wasm-modules")
            idle = [shell, launcher, kiro, bun, node]
            self.assertEqual([], reader.active_shells(idle, "kiro"))
            working = idle + [dict(proc(6, 5, 5, "bash"), cmd="bash -c pytest -q")]
            self.assertEqual([6], [p["pid"] for p in reader.active_shells(working, "kiro")])

    def test_versioned_kiro_runtime_is_idle_but_real_children_count(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            base = "/home/user/.local/share/kiro-cli/runtime/3.10.2-915c798b7412724c/"
            rows = [proc(1, 0, 0, "kiro-cli"),
                    dict(proc(2, 1, 1, "bun"), cmd=base + "bun --no-env-file"),
                    dict(proc(3, 2, 2, "node"), cmd=base + "node --experimental-wasm-modules")]
            self.assertEqual([], reader.active_shells(rows, "kiro"))
            rows += [proc(4, 3, 3, "bash"), proc(5, 4, 4, "pytest"),
                     dict(proc(6, 1, 1, "bun"), cmd="bun test " + base + "bun"),
                     dict(proc(7, 2, 2, "node"), cmd="node " + base + "node")]
            jobs = reader.active_shells(rows, "kiro")
            self.assertEqual([4, 5, 6, 7], [p["pid"] for p in jobs])
            self.assertEqual(3, reader.count_jobs(jobs))

    def test_subagent_zero_requires_a_readable_metadata_directory(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            log = Path(home, "fixture.jsonl")
            log.touch()
            subagents = log.with_suffix("") / "subagents"
            with (
                patch.object(reader, "pane_procs", return_value=([], set())),
                patch.object(reader, "claude_work_log", return_value=str(log)),
                patch.object(reader, "claude_tasks", return_value=[]),
            ):
                self.assertNotIn("subagents_verified", reader.pane_work("p", "claude", home))
                subagents.mkdir(parents=True)
                result = reader.pane_work("p", "claude", home)
                self.assertTrue(result["subagents_verified"])
                self.assertEqual([], result["subagents"])
                with patch.object(reader.os, "listdir", side_effect=PermissionError()):
                    self.assertNotIn("subagents_verified", reader.pane_work("p", "claude", home))

    def test_same_directory_activity_needs_one_verified_parent_and_clears_on_completion(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            project = Path(home, ".claude", "projects", "-work-demo")
            subdir = project / "first" / "subagents"
            subdir.mkdir(parents=True)
            first, second = project / "first.jsonl", project / "second.jsonl"
            first.touch()
            sublog = subdir / "agent-worker.jsonl"
            sublog.write_text(json.dumps({"message": {"role": "assistant", "stop_reason": "tool_use"}}))
            second.touch()
            output = Path(home, "task.output")
            output.touch()
            procs = {"p1": [proc(1, 0, 0, "claude")], "p2": [proc(2, 0, 0, "claude")]}
            descriptors = {1: {str(first), str(output)}, 2: {str(second)}}

            def task_files(cwd, log, opened, titles):
                self.assertFalse(titles)
                return [{"running": str(output) in opened}] if log == str(first) else []

            panes = [("p1", "claude", "/work/demo", ""), ("p2", "claude", "/work/demo", "second")]
            with (
                patch.object(reader, "proc_table", return_value={1: (), 2: ()}),
                patch.object(reader, "pane_of", side_effect={1: "p1", 2: "p2"}.get),
                patch.object(reader, "pane_procs", side_effect=lambda p, _, ids: (procs[p], ids)),
                patch.object(reader, "open_files_of", side_effect=lambda pids: set().union(*(descriptors[p] for p in pids))),
                patch.object(reader, "claude_tasks", side_effect=task_files),
            ):
                self.assertEqual({"p1": 2, "p2": 0}, reader.work_counts(panes)["busy"])
                descriptors[1].add(str(second))
                self.assertEqual({"p1": 0, "p2": 0}, reader.work_counts(panes)["busy"])
                self.assertIsNone(reader.claude_work_log("/work/demo", "../first", 1))
                self.assertEqual(str(first), reader.claude_work_log("/work/demo", "first", 1))
                self.assertIsNone(reader.claude_work_log("/work/demo", "cleared", 1))
                descriptors[1] = {str(first)}
                sublog.with_suffix(".meta.json").write_text('{"finished": true}')
                self.assertEqual({"p1": 0, "p2": 0}, reader.work_counts(panes)["busy"])
                self.assertFalse(reader.subagent_active(sublog.as_posix(), sublog.stat(), time.time()))


if __name__ == "__main__":
    unittest.main()
