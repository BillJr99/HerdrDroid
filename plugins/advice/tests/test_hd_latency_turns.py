"""hd-waiting-speed-1231: the advice worker wakes on a herdr status event, not on the next fixed round.

The worker is real; the herdr event socket is a local UNIX socket this test serves. No real pane and
no real state folder is read.
"""
import importlib.util
import os
from pathlib import Path
import socket
import tempfile
import threading
import time
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


def load(tmp):
    src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
    path = Path(tmp) / "advice.py"
    path.write_text(src)
    (Path(tmp) / "private_panes.py").write_text((SOURCE.parent / "private_panes.py").read_text())
    spec = importlib.util.spec_from_file_location("advice_under_test", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class TurnsTest(unittest.TestCase):
    def test_rest_wakes_on_an_event(self):
        with tempfile.TemporaryDirectory() as tmp:
            mod = load(tmp)
            path = os.path.join(tmp, "herdr.sock")
            mod.HERDR_SOCK = path
            with socket.socket(socket.AF_UNIX) as srv:
                srv.bind(path)
                srv.listen(1)
                turns = mod.Turns()
                received = []

                def serve():
                    conn, _ = srv.accept()
                    received.append(conn.recv(65536))
                    conn.sendall(b'{"ok": true}\n')
                    time.sleep(0.1)
                    conn.sendall(b'{"event": 1}\n')
                    time.sleep(0.2)
                    conn.close()

                thread = threading.Thread(target=serve)
                thread.start()
                begun = time.monotonic()
                turns.rest({"p1": {"tab": "lead"}}, 5)
                took = time.monotonic() - begun
                thread.join()
            self.assertLess(took, 2.0, "rest slept the whole 5 s instead of waking on the event")
            self.assertTrue(received[0].startswith(b'{"id": "herdrdroid-advice-turns"'))

    def test_rest_sleeps_when_there_is_no_event_socket(self):
        with tempfile.TemporaryDirectory() as tmp:
            mod = load(tmp)
            mod.HERDR_SOCK = os.path.join(tmp, "absent.sock")
            turns = mod.Turns()
            begun = time.monotonic()
            turns.rest({"p1": {"tab": "lead"}}, 0.2)
            self.assertGreaterEqual(time.monotonic() - begun, 0.15)
