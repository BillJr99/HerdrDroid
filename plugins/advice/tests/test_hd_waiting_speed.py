"""hd-waiting-speed-1231: the worker wakes on herdr's event socket and says when no coordinator can take a notice.

The worker is real. The herdr, the queue list and the sender are fakes in a temporary home, and the
state folder is temporary. No real pane and no real state folder is read.

Point 3: a server that publishes herdr's event socket wakes the worker inside the pause, so a notice
goes out on the event and not on the next round. A server with no socket keeps the old wait.

Point 4: when no eligible coordinator can take a notice for a minute, the status card says so with the
reason and the elapsed seconds, and the worker asks the next eligible coordinator once.
"""
import os
import socket
import threading
import time
import unittest

from test_hd_recommend_worker import NAMES, WorkerRig, put


class EventWake(WorkerRig):
    def test_an_event_wakes_the_worker_before_the_pause_ends(self):
        path = self.root / "herdr.sock"
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(server.close)
        server.bind(str(path))
        server.listen(1)
        seen = []

        def serve():
            conn, _ = server.accept()
            seen.append(conn.recv(6000))
            conn.sendall(b'{"result":{}}\n')
            time.sleep(0.2)
            conn.sendall(b'{"event":{"type":"pane.agent_status_changed"}}\n')
            conn.close()

        thread = threading.Thread(target=serve, daemon=True)
        thread.start()
        os.environ["HERDR_SOCKET_PATH"] = str(path)
        self.addCleanup(lambda: os.environ.pop("HERDR_SOCKET_PATH", None))
        sock = self.a.subscribe(self.panes)
        self.assertIsNotNone(sock, "the event socket was not opened")
        self.w.events = sock
        self.w.event_panes = set(self.panes)
        # A pause of four seconds: only the event can bring the wait under one.
        self.w.rechecks = {"q": [time.time() + 5]}
        self.w.wait_for = None
        began = time.monotonic()
        self.w.wait()
        elapsed = time.monotonic() - began
        self.assertLess(elapsed, 1.0, "the event did not wake the worker")
        thread.join(2)
        self.assertTrue(seen, "the worker never subscribed")
        self.assertIn(b"events.subscribe", seen[0])
        self.assertIn(b"pane.agent_status_changed", seen[0])
        for name in NAMES:
            self.assertIn(name.encode(), seen[0], "the subscription does not watch every pane")

    def test_a_server_with_no_event_socket_falls_back(self):
        os.environ["HERDR_SOCKET_PATH"] = str(self.root / "missing.sock")
        self.addCleanup(lambda: os.environ.pop("HERDR_SOCKET_PATH", None))
        self.assertIsNone(self.a.subscribe(self.panes))

    def test_without_the_socket_the_worker_still_sleeps_its_pause(self):
        # The old timed wait, not a busy spin: an older herdr without events must not turn into a poll.
        os.environ["HERDR_SOCKET_PATH"] = str(self.root / "missing.sock")
        self.addCleanup(lambda: os.environ.pop("HERDR_SOCKET_PATH", None))
        self.w.wait_for = None
        self.w.events = None
        self.w.event_panes = None
        self.w.rechecks = {"q": [time.time() + 0.3]}
        began = time.monotonic()
        self.w.wait()
        elapsed = time.monotonic() - began
        self.assertGreaterEqual(elapsed, 0.2, "the worker did not wait its pause without the socket")
        self.assertLess(elapsed, 2.0, "the worker waited longer than its pause")

    def test_a_round_watches_the_panes(self):
        os.environ["HERDR_SOCKET_PATH"] = str(self.root / "missing.sock")
        self.addCleanup(lambda: os.environ.pop("HERDR_SOCKET_PATH", None))
        self.round(0)
        self.assertEqual(set(self.panes), self.w.event_panes)
        self.assertIsNone(self.w.events)


class BusyCoordinator(WorkerRig):
    def stalled(self):
        return self.a.info()["stalled"]

    def test_a_menu_coordinator_says_so_after_a_minute_and_is_not_asked_again(self):
        self.fresh()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        self.publish()
        for t in range(0, 61):
            self.round(t)
        self.assertEqual("", self.log("notices"), "nobody else was eligible, so nothing was sent")
        rows = self.stalled()
        self.assertEqual(1, len(rows), "the stall is not on the status card")
        row = next(iter(rows.values()))
        self.assertEqual("menu", row["reason"])
        self.assertEqual("lead", row["pane"])
        self.assertGreaterEqual(row["since"], 1000)
        self.assertLessEqual(row["since"], 1061)
        self.round(61)
        self.assertTrue(next(iter(self.stalled().values())).get("asked"), "the stall was not escalated once")

    def test_a_busy_coordinator_in_idle_mode_says_so_with_the_time(self):
        self.fresh()
        self.a.execute("config", dict(mode="idle", agents=["lead", "q"]))
        self.panes["lead"]["agent_status"] = "working"
        self.publish()
        for t in range(0, 62):
            self.round(t)
        self.assertEqual("", self.log("notices"))
        row = next(iter(self.stalled().values()))
        self.assertEqual("busy", row["reason"])
        self.assertGreaterEqual(row["since"], 1000)

    def test_the_next_eligible_coordinator_is_asked_once_after_a_minute(self):
        self.fresh()
        self.a.execute("config", dict(mode="idle", agents=NAMES))
        self.panes["lead"]["agent_status"] = "working"
        self.panes["appr"]["agent_status"] = "working"
        self.publish()
        for t in range(0, 60):
            self.round(t)
        self.assertEqual("", self.log("notices"), "no coordinator was eligible yet")
        row = next(iter(self.stalled().values()))
        self.assertEqual("busy", row["reason"])
        # The next eligible appears at the minute. It is asked once, not every round.
        self.panes["appr"]["agent_status"] = "idle"
        self.publish()
        self.round(60)
        self.assertEqual(["appr"], self.log("targets").split(), "the next coordinator was not asked")
        for t in range(61, 70):
            self.round(t)
        self.assertEqual(["appr"], self.log("targets").split(), "the next coordinator was asked twice")

    def test_an_answer_clears_the_stall(self):
        self.fresh()
        self.a.execute("config", dict(mode="always", agents=["lead", "q"]))
        self.panes["lead"]["agent_status"] = "blocked"
        self.screen("lead", "△ Permission required\n# Sample\n$ ls\n Allow once  Always allow  Reject\n")
        self.publish()
        for t in range(0, 61):
            self.round(t)
        self.assertEqual(1, len(self.stalled()))
        item = self.w.questions["q"]
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer=item["options"][0], reason="It is clear.", by="lead"))
        self.round(61)
        self.assertEqual({}, self.stalled(), "a valid answer did not clear the stall")


if __name__ == "__main__":
    unittest.main()
