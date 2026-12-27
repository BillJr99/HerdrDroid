"""Measure a quiet worker with the test fixture, including its child CPU time."""
import runpy
from pathlib import Path
import os
import time

Advice = runpy.run_path(str(Path(__file__).with_name("test_advice.py")))["Advice"]
case = Advice()
case.setUp()
try:
    case.panes[1]["agent_status"] = "idle"
    case.publish()
    reply = case.a.execute("start", {})
    pid = reply["pid"]
    proc = Path("/proc") / str(pid)

    def sample():
        fields = (proc / "stat").read_text().split()
        return sum(map(int, fields[13:17])) / os.sysconf("SC_CLK_TCK")

    time.sleep(2)
    start = time.monotonic()
    before = sample()
    first = case.a.info()["last_round"]
    time.sleep(30)
    cpu = 100 * (sample() - before) / (time.monotonic() - start)
    kb = int((proc / "status").read_text().split("VmHWM:")[1].split()[0])
    print(f"Idle CPU including children {cpu:.3f}%, worker peak RSS {kb} KiB")
    assert case.a.info()["last_round"] > first
    assert not case.a.info()["last_error"] and not case.log("reads")
    assert cpu < 0.5 and kb < 30000
finally:
    case.a.execute("stop", {})
    case.doCleanups()
