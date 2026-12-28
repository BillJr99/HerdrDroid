"""Run as me (2.3.0): checks the user's one-time code and, in the same process, runs the commands the user was shown.

The app sends this file and then one line of JSON over standard input; docs/run-as-me.md is the contract. The code is
never in the environment or in a file, and on a command line only for a tool of the user's own that takes it no other way.
A command that was shown is started as such.
Later lines are "go" (start the next command) and "stop". Each reply is one JSON object on a line of its own.
"""
import codecs
import json
import os
import pwd
import select
import signal
import subprocess
import sys
import threading
import time

TOOL_SECONDS = 20
QUIET_SECONDS = 20
KILL_SECONDS = 3
OUT_MAX, TAIL = 1_000_000, 65_536
SHELLS = ("bash", "zsh", "sh", "dash", "ksh", "fish")
# The number of read() on the machines where Linux tells which call a program waits in.
READ = {"x86_64": "0", "aarch64": "63"}.get(os.uname().machine)


class No(Exception):
    """Nothing runs."""


class Phone(threading.Thread):
    """What the app says after the request. The end of the input is a lost link."""

    def __init__(self):
        super().__init__(daemon=True)
        self.stop, self.go = threading.Event(), threading.Semaphore(0)
        self.gone = False

    def run(self):
        for line in iter(sys.stdin.buffer.readline, b""):
            if line == b"stop\n":
                self.stop.set()
                self.go.release()
            elif line == b"go\n":
                self.go.release()
        self.gone = True
        self.go.release()


def say(**event):
    """Without the app at the other end the command still finishes."""
    data = json.dumps(event).encode() + b"\n"
    try:
        while data:
            data = data[os.write(1, data):]
    except OSError:
        pass


def request():
    line = sys.stdin.buffer.readline()
    try:
        ask = json.loads(line) if line.endswith(b"\n") else None
    except ValueError:
        ask = None
    if not isinstance(ask, dict) or ask.get("v") != 1:
        raise No({"no": "request"})
    steps = ask.get("steps")
    if not isinstance(steps, list) or not steps or not all(
            isinstance(s, dict) and all(isinstance(t, str) and "\0" not in t for t in (s.get("line"), s.get("script", ""))) for s in steps):
        raise No({"no": "request"})
    return ask, steps


def check_plain(tool, code):
    """A tool older than the plugin's: the code is its argument, and its answer one line. Asked once, as a wrong try counts."""
    r = subprocess.run([tool, "check", code], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=TOOL_SECONDS)
    said = r.stdout[:-1] if r.stdout.endswith(b"\n") else r.stdout
    if r.returncode == 0 and said == b"PASS":
        return
    known = {b"FAIL": 7, b"FAIL (no key)": 3, b"FAIL (locked out for up to 10 minutes)": 9} if r.returncode == 1 else {}
    raise No({"no": "code", "exit": known.get(said, 2)})


def check(tool, code, plain=False):
    """Asks the user's own code tool. Only its plain yes counts."""
    if not (isinstance(code, str) and len(code) == 6 and all(c in "0123456789" for c in code)):
        raise No({"no": "code", "exit": 7})
    if not (isinstance(tool, str) and tool.startswith("/")):
        raise No({"no": "tool"})
    try:
        if plain:
            return check_plain(tool, code)
        r = subprocess.run([tool, "check"], input=code.encode() + b"\n", stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=TOOL_SECONDS)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        raise No({"no": "tool"}) from None
    try:
        reply = json.loads(r.stdout)
    except ValueError:
        reply = None
    if r.returncode != 0 or not isinstance(reply, dict) or reply.get("v") != 1 or reply.get("ok") is not True:
        raise No({"no": "code", "exit": r.returncode or 2})


def waits(pipe):
    """Whether a program waits for something typed. Known on Linux only."""
    me = os.geteuid()
    try:
        for pid in filter(str.isdigit, os.listdir("/proc")):
            try:
                # Another user's processes are none of this tool's business: skip them
                # before touching their file descriptors.
                if os.stat("/proc/%s" % pid).st_uid != me:
                    continue
                at = os.stat("/proc/%s/fd/0" % pid)
                if (at.st_dev, at.st_ino) == (pipe.st_dev, pipe.st_ino):
                    with open("/proc/%s/syscall" % pid, encoding="ascii") as f:
                        if f.read().split()[:2] == [READ, "0x0"]:
                            return True
            except OSError:
                continue
    except OSError:
        pass
    return False


def signal_group(child, sig):
    try:
        os.killpg(child.pid, sig)
    except OSError:
        pass


def login_shell():
    """The user's own, from the password database."""
    try:
        shell = pwd.getpwuid(os.getuid()).pw_shell
    except KeyError:
        return "bash"
    return shell if os.path.basename(shell) in SHELLS else "bash"


def run(step, shell, phone):
    """One command in a login shell of its own. Its input stays open and empty, so that a question is never answered for the user."""
    if "script" in step:
        args = ["bash", "-l", "-c", step["line"], "-", step["script"]]
    else:
        args = [shell, "-l", "-c", step["line"]]
    typed, hold = os.pipe()
    pipe = os.fstat(typed)
    try:
        child = subprocess.Popen(args, stdin=typed, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True)
    except OSError as e:
        say(out="%s: %s" % (args[0], e.strerror))
        say(exit=127)
        return False
    os.close(typed)
    out = child.stdout.fileno()
    text = codecs.getincrementaldecoder("utf-8")("replace")
    sent, tail, cut = 0, b"", False
    last = time.monotonic()
    told, stopped, ended, look = None, None, None, 0.0
    while True:
        ready = select.select([out], [], [], 0.25)[0]
        now = time.monotonic()
        if ready:
            data = os.read(out, 65_536)
            if not data:
                break
            last = now
            if told:
                told = None
                say(waits=False)
            if sent < OUT_MAX:
                sent += len(data)
                say(out=text.decode(data))
            else:
                cut = cut or len(tail) + len(data) > TAIL
                tail = (tail + data)[-TAIL:]
        elif stopped is None and child.poll() is None:
            asks = False
            if told != "waits" and now >= look:
                asks = waits(pipe)
                look = now + (0 if now - last < 3 else 2)  # Every process is looked at, so less often in a long silence.
            if asks:
                told = "waits"
                say(waits=True)
            elif told is None and now - last > QUIET_SECONDS:
                told = "quiet"
                say(quiet=QUIET_SECONDS)
        if phone.stop.is_set() and stopped is None:
            stopped = now
            signal_group(child, signal.SIGTERM)
        if stopped is not None and now - stopped > KILL_SECONDS:
            signal_group(child, signal.SIGKILL)
        if child.poll() is not None:
            # A program that was left in the background may keep the output open for good.
            ended = ended or now
            if stopped is None and (not ready or now - ended > 1) or stopped is not None and now - stopped > KILL_SECONDS + 1:
                break
    code = child.wait()
    if stopped is not None:
        signal_group(child, signal.SIGKILL)
    os.close(hold)
    child.stdout.close()
    if cut:
        say(cut=True)
    rest = text.decode(tail, True)
    if rest:
        say(out=rest)
    end = {"exit": 128 - code if code < 0 else code}
    if stopped is not None:
        end["stopped"] = True
    say(**end)
    return code == 0 and stopped is None


def main():
    # On a line of its own, whatever the login printed before.
    os.write(1, b"\n")
    shell = login_shell()
    try:
        ask, steps = request()
        folder = ask.get("folder")
        try:
            if not folder.startswith("/"):
                raise OSError
            os.chdir(folder)
        except (OSError, AttributeError, ValueError):
            raise No({"no": "folder"}) from None
        check(ask.get("tool"), ask.pop("code", None), ask.get("plain") is True)
    except No as no:
        return say(**no.args[0])
    say(ok=True)
    phone = Phone()
    phone.start()
    for i, step in enumerate(steps):
        if i:
            phone.go.acquire()
            if phone.gone or phone.stop.is_set():
                return None
        if not run(step, shell, phone):
            return None
    return None


try:
    main()
finally:
    # The thread may still wait for input, and an ordinary end would wait for its lock.
    os._exit(0)
