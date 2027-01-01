#!/usr/bin/env python3
"""Hermes Telegram: a herdr pane for Hermes's messaging (Telegram) sessions.

Line-mode TUI on the Python standard library. It reaches Hermes the supported way for a same-user
client: ``hermes gateway attach --json`` prints the loopback WebSocket address and a 30-second,
single-use ticket (carried as a WebSocket subprotocol), and the session protocol does the rest:

- ``session.list`` (filtered here to messaging sources), ``session.resume`` to attach as a viewer,
  live ``event`` frames, ``session.events.since`` to catch up after a reconnect;
- ``prompt.submit`` with a UUID ``submission_id`` (kept for retries) and ``prompt.receipt``;
- ``approval.respond`` / ``clarify.respond`` for the exact ``prompt_id`` and
  ``execution_generation``;
- ``session.detach`` with only ``session_id`` and ``subscription_id``. Never an ``end_reason``:
  on the last viewer that runs the session close (gateway/session_viewer_close.py), which for a
  messaging session fences its async delegations and, for ``tui_close``/``new_session``, can reset
  the chat's route.

Approving and answering need the Hermes plugin ``herdr-bridge`` on that gateway (checked with its
``plugin.herdr-bridge.status`` RPC) and a real terminal on stdin and stdout. Without either the pane
reads and replies only.

Subcommands: ``tui [--no-attach]`` (the pane), ``startup`` (herdr startup hook: reopen the pane
unless the user closed it with /quit), ``open`` (herdr action), ``initialize`` (the same, unless the pane
is open already; the app runs it after an install), ``close`` (closes the plugin's own pane; the app runs it
before a removal) and ``info``, which only says that the program starts. ``close`` and ``info`` answer in JSON.

The pane remembers the chat it was attached to (its id only, in ``last-chat.json`` in the plugin's
state directory) and reattaches to it on the next start; with none, or when it is gone or will not
attach, it attaches to the newest Telegram chat, else the newest messaging session, and shows the
list only when nothing attaches. It forgets the chat on /back. ``--no-attach`` or ``HERMES_TELEGRAM_NO_ATTACH=1`` lists instead, and the
reattach only resumes as a viewer: it never sends a message, approval or answer.
"""
from __future__ import annotations

import hashlib
import json
import os
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from wsclient import ConnectionClosed, WebSocket  # noqa: E402

PLUGIN_ID = "herdrdroid.hermes-telegram"
PANE_ENTRYPOINT = "telegram"
PANE_TITLE = "Hermes Telegram"
BRIDGE_STATUS = "plugin.herdr-bridge.status"
BRIDGE_MARK = "plugin.herdr-bridge.mark"
BRIDGE_UNMARK = "plugin.herdr-bridge.unmark"
GATEWAY_PROTOCOL = "hermes-gateway-v1"
SURFACE = "herdr"
# Sources that are not messaging platforms (local clients, automation).
LOCAL_SOURCES = frozenset({"cli", "tui", "desktop", "acp", "api_server", "cron", "kanban", "webapp",
                           "web", "dashboard", "mcp", "subagent", "delegation", "batch", "voice", ""})
# The pane never shortens a command; one this long is not shown whole, so it may only be denied.
MAX_COMMAND_SHOWN = 6000
REQUEST_TIMEOUT_S = 30.0

CONFIRM_SESSION = "approve for session"
CONFIRM_ALWAYS = "always approve"

HELP = """Commands
  /list                 messaging sessions, newest first
  /open N               attach to session N from the list (read, reply, answer)
  /back                 leave the session (plain detach; the chat is not reset, and the
                        pane does not reopen it on the next start)
  /pending              pending approvals and questions in this session
  /approve [N] once     approve prompt N (default: the oldest) this one time
  /approve [N] session  approve for the rest of this session (typed confirmation)
  /approve [N] always   add to Hermes's permanent allowlist (typed confirmation)
  /deny [N]             deny prompt N
  /answer [@N] TEXT     answer question N (default: the oldest); #K picks choice K,
                        #1,#3 several on a multi-select question; /answer 42 answers "42"
  /skip [N]             skip question N
  /reconnect            reconnect to the gateway now
  /help                 this list
  /quit                 detach and close the pane (startup will not reopen it)
Any other line is sent as your reply in the attached session."""


# ---------------------------------------------------------------------------------------------
# Small helpers
# ---------------------------------------------------------------------------------------------
_CTRL = re.compile(r"[\x00-\x08\x0b-\x1f\x7f\x80-\x9f​-‏‪-‮⁦-⁩]")
_ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[@-_]")


def _terminal_text(text) -> str:
    """Terminal-safe text: escape sequences dropped, control and bidi characters shown as spaces."""
    if text is None:
        return ""
    if not isinstance(text, str):
        text = str(text)
    return _CTRL.sub(" ", _ANSI.sub("", text).replace("\t", "    ").replace("\r", ""))


# A terminal wrap can put any substring in column zero. Reserve the pane's
# header anywhere in outside text, even when the # arrives in the next delta.
_HEADER_NUMBER = re.compile(r"(?<=== approval )#|(?<=== question )#")


def clean(text, tail="") -> str:
    value = _terminal_text(text).replace("\n", "\n    ")
    return _HEADER_NUMBER.sub("No. ", tail + value)[len(tail):]


def message_text(row) -> str:
    if not isinstance(row, dict):
        return ""
    for key in ("text", "content"):
        value = row.get(key)
        if isinstance(value, str) and value.strip():
            return value
        if isinstance(value, list):
            parts = [p.get("text", "") if isinstance(p, dict) and p.get("type") == "text" else
                     "[image]" if isinstance(p, dict) else "" for p in value]
            joined = " ".join(p for p in parts if p)
            if joined:
                return joined
    return ""


def is_messaging(row) -> bool:
    return str(row.get("source") or "").lower() not in LOCAL_SOURCES


def when(ts) -> str:
    try:
        return datetime.fromtimestamp(float(ts), tz=timezone.utc).astimezone().strftime("%m-%d %H:%M")
    except (TypeError, ValueError, OSError):
        return "--"


def detach_params(session_id: str, subscription_id: str) -> dict:
    """The only detach this tool sends. No end_reason, ever (see the module docstring)."""
    return {"session_id": session_id, "subscription_id": subscription_id}


class GatewayError(Exception):
    def __init__(self, reason: str, message: str = "", code=None):
        super().__init__(message or reason)
        self.reason, self.code = reason, code


def gateway_error(err: dict) -> GatewayError:
    data = err.get("data") if isinstance(err.get("data"), dict) else {}
    reason = str(data.get("reason") or err.get("message") or "error")
    return GatewayError(reason, str(err.get("message") or reason), err.get("code"))


# ---------------------------------------------------------------------------------------------
# Gateway connection (JSON-RPC over the WebSocket)
# ---------------------------------------------------------------------------------------------
def run_attach(hermes_bin=None, timeout=90) -> dict:
    """``hermes gateway attach --json``: the address and a ticket for this process only. The ticket
    is never printed or stored."""
    exe = hermes_bin or os.environ.get("HERMES_BIN") or shutil.which("hermes") or "hermes"
    proc = subprocess.run([exe, "gateway", "attach", "--json"], capture_output=True, text=True,
                          timeout=timeout, stdin=subprocess.DEVNULL)
    try:
        info = json.loads(proc.stdout.strip().splitlines()[-1]) if proc.stdout.strip() else {}
    except (ValueError, IndexError):
        info = {}
    if info.get("state") != "ready" or not info.get("url") or not info.get("protocols"):
        detail = clean(info.get("message") or info.get("detail") or info.get("reason_code") or info.get("state")
                       or "no answer")
        raise GatewayError("not_ready", f"Hermes's gateway is not ready ({detail[:200]})")
    return info


class Connection:
    """One gateway socket: a reader thread, numbered requests, events to ``on_event``."""

    def __init__(self, ws, on_event, on_close):
        self.ws, self.on_event, self.on_close = ws, on_event, on_close
        self._ids = iter(range(1, 1 << 62))
        self._waiting: dict = {}
        self._lock = threading.Lock()
        self._deliberate_close = False  # set by close(): this drop is ours, not a lost connection
        self.alive = True
        self.ready = threading.Event()
        threading.Thread(target=self._reader, name="gateway-reader", daemon=True).start()

    @classmethod
    def open(cls, on_event, on_close, attach=run_attach):
        info = attach()
        ws = WebSocket.connect(info["url"], info["protocols"])
        if ws.subprotocol != GATEWAY_PROTOCOL:
            ws.close()
            raise GatewayError("protocol_mismatch", "Gateway protocol mismatch; update Hermes or this plugin")
        conn = cls(ws, on_event, on_close)
        if not conn.ready.wait(20):
            conn.close()
            raise GatewayError("not_ready", "Hermes's gateway did not say it was ready")
        return conn

    def _reader(self):
        why = "closed"
        try:
            while True:
                frame = json.loads(self.ws.recv())
                if not isinstance(frame, dict):
                    continue
                method = frame.get("method")
                if method is None and "id" in frame:
                    with self._lock:
                        waiter = self._waiting.pop(str(frame["id"]), None)
                    if waiter is not None:
                        waiter.put(frame)
                    continue
                if method == "event":
                    params = frame.get("params") or {}
                    if params.get("type") == "gateway.ready":
                        self.ready.set()
                        continue
                    self.on_event(params)
                elif "id" in frame:
                    # A server->client request (sudo, secret, a batch clarify ...): this pane does
                    # not take those; decline at once so nothing waits on it.
                    self._send({"jsonrpc": "2.0", "id": frame["id"],
                                "error": {"code": -32601, "message": "the herdr pane does not answer this"}})
        except (ConnectionClosed, OSError, ValueError) as exc:
            why = str(exc) or why
        finally:
            with self._lock:
                self.alive = False
                waiting, self._waiting = self._waiting, {}
                deliberate = self._deliberate_close
            for waiter in waiting.values():
                waiter.put({"error": {"code": -1, "message": "connection_lost", "data": {"reason": "connection_lost"}}})
            if not deliberate:  # a close we asked for is not a lost connection to retry
                self.on_close(why)

    def _send(self, obj):
        self.ws.send(json.dumps(obj, separators=(",", ":")))

    def request(self, method: str, params: dict, timeout: float = REQUEST_TIMEOUT_S):
        rid = next(self._ids)
        waiter: queue.Queue = queue.Queue(1)
        with self._lock:
            # Checked and registered under the reader's lock: a reader that has already drained the
            # waiters has also cleared ``alive``, so no waiter is ever left on a dead socket.
            if not self.alive:
                raise GatewayError("connection_lost", "Not connected to Hermes")
            self._waiting[str(rid)] = waiter
        try:
            self._send({"jsonrpc": "2.0", "id": rid, "method": method, "params": params})
            reply = waiter.get(timeout=timeout)
        except queue.Empty:
            raise GatewayError("timeout", f"{method} timed out") from None
        except (ConnectionClosed, OSError) as exc:
            raise GatewayError("connection_lost", str(exc)) from exc
        finally:
            with self._lock:
                self._waiting.pop(str(rid), None)
        if "error" in reply:
            raise gateway_error(reply["error"] or {})
        return reply.get("result")

    def close(self):
        with self._lock:
            self._deliberate_close = True
            self.alive = False
        self.ws.close()


# ---------------------------------------------------------------------------------------------
# Answer log (state dir): every outside answer, without commands, answers or chat identifiers
# ---------------------------------------------------------------------------------------------
class AnswerLog:
    def __init__(self, state_dir):
        self.path = os.path.join(state_dir, "answers.log") if state_dir else None
        if self.path:
            os.makedirs(state_dir, mode=0o700, exist_ok=True)

    def write(self, **fields):
        if not self.path:
            return
        fields = {"at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "surface": SURFACE, **fields}
        fd = os.open(self.path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
        with os.fdopen(fd, "a", encoding="utf-8") as fh:
            fh.write(json.dumps(fields, sort_keys=True) + "\n")


# ---------------------------------------------------------------------------------------------
# Last chat (state dir): which chat the pane was open on, so a restart reattaches to it
# ---------------------------------------------------------------------------------------------
class LastChat:
    """The chat the pane was last attached to, remembered across restarts.

    Only the session id is kept, never message text, a title, a token or a ticket; the name in the
    reattach line comes from the live session list. The write is atomic (a temp file in the same
    directory, then ``os.replace``), so a crash never leaves a half-written file to be read next
    time, and a state directory that cannot be written only costs the convenience.
    """

    def __init__(self, state_dir):
        self.path = os.path.join(state_dir, "last-chat.json") if state_dir else None

    def load(self):
        """The remembered session id, or None when there is none, it is unreadable or it is corrupt."""
        if not self.path:
            return None
        try:
            with open(self.path, encoding="utf-8") as fh:
                data = json.load(fh)
        except (OSError, ValueError):
            return None
        sid = data.get("session_id") if isinstance(data, dict) else None
        if isinstance(sid, str) and sid:
            return sid
        return None

    def save(self, session_id):
        if not self.path or not isinstance(session_id, str) or not session_id:
            return False
        directory = os.path.dirname(self.path)
        tmp = f"{self.path}.{os.getpid()}.tmp"
        try:
            os.makedirs(directory, mode=0o700, exist_ok=True)
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write(json.dumps({"session_id": session_id}, sort_keys=True) + "\n")
                fh.flush()
                os.fsync(fh.fileno())
            os.replace(tmp, self.path)
        except OSError:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            return False
        return True

    def clear(self):
        if not self.path:
            return False
        try:
            os.unlink(self.path)
        except FileNotFoundError:
            return False
        except OSError:
            return False
        return True


# ---------------------------------------------------------------------------------------------
# The pane
# ---------------------------------------------------------------------------------------------
@dataclass(frozen=True)
class Target:
    """One prompt as the user saw it: the identity every answer to it is bound to.

    Captured when the prompt is displayed and never recomputed. An answer is sent only while the
    same connection, attachment, session, prompt id and execution generation are all still current.
    """
    number: int
    kind: str
    session_id: str
    prompt_id: str
    generation: int
    attach_epoch: int
    conn_id: int
    choices: tuple
    whole: bool
    multi: bool = False
    digest: str = ""


# Hermes builds every projected clarify choice with ``_redact_approval_command``
# (gateway/run.py:564 -> agent/redact.py:941 ``redact_approval_display(force=True)``), which is
# ``redact_sensitive_text`` followed by ``sanitize_command_for_display``
# (agent/redact_approval_display.py:50-59). Everything those two can write into a label:
#   - secret masks: ``***`` (also the phone mask ``****``), ``«redacted:…»`` / ``«redacted-secret»``,
#     ``[REDACTED PRIVATE KEY]``, ``[redacted: nesting limit]``, and ``mask_secret``'s
#     ``head...tail`` (agent/redact.py:931-951, 1041-1056, 1274, 1479-1482);
#   - hidden code points as ``unicode_escape`` text (``\x..``, ``\u....``, ``\U........``), and runs of
#     four or more as ``⟨\u200b ×N⟩``;
#   - padding and blank lines as ``⟨+N whitespace chars⟩`` / ``⟨+N blank lines⟩``.
# A label containing any of those markers, a backslash escape, or the ``⟨`` / ``⟩`` brackets cannot be
# proved verbatim, so it is never sent by number.
_ALTERED = re.compile(r"\*{3}|«|»|\[REDACTED|\[redacted|\.\.\.|…|⟨|⟩|\\[xuUN]")


def choice_sendable(label) -> bool:
    """A clarify choice may be sent by number only when the pane can prove it shows the native label
    verbatim: no Hermes display substitution (see above) and no change by this pane's own cleanup."""
    return (isinstance(label, str) and bool(label.strip()) and clean(label) == label and "\n" not in label
            and not _ALTERED.search(label))


def prompt_digest(p) -> str:
    """What the user was shown for a prompt; an answer is bound to it."""
    shown = {k: p.get(k) for k in ("kind", "command", "description", "choices", "question", "multi_select", "edit")}
    return hashlib.sha256(json.dumps(shown, sort_keys=True, default=str).encode("utf-8")).hexdigest()


_RECEIPT_STATUSES = frozenset({"queued", "started", "unknown", "terminal"})


def _valid_receipt(r, sid) -> bool:
    if not isinstance(r, dict):
        return False
    admission, ref = r.get("admission_id"), r.get("ref")
    if not isinstance(admission, str) or not admission or r.get("status") not in _RECEIPT_STATUSES:
        return False
    if ref is not None and (not isinstance(ref, dict) or ref.get("session_id") != sid):
        return False
    return True


def _positive_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and value > 0


_CONTROL_EVENTS = frozenset({"approval.request", "approval.settled", "clarify.request", "clarify.settled"})


class App:
    def __init__(self, connect, out=print, ask=input, isatty=None, state_dir=None, sleep=time.sleep,
                 wait=None):
        """``connect(on_event, on_close)`` returns a Connection-like object (``request``, ``close``,
        ``alive``). ``ask(prompt)`` reads a confirmation line; ``isatty()`` tells whether stdin and
        stdout are a real terminal. ``wait(seconds)`` sleeps between background reconnect attempts
        and returns True when the app is closing (the default waits on its own stop event)."""
        self._connect, self.out, self.ask, self.sleep = connect, out, ask, sleep
        self.isatty = isatty or (lambda: sys.stdin.isatty() and sys.stdout.isatty())
        self.state_dir = state_dir
        self.answers = AnswerLog(state_dir)
        self.last_chat = LastChat(state_dir)
        self.conn = None
        self.bridge = None  # status dict from herdr-bridge, or None when it is absent
        self.listing: list = []
        self.session_id = None
        self.title = ""
        self.subscription_id = None
        self.replay_epoch = None
        self.last_seq = 0
        self.prompts: dict = {}  # prompt_id -> payload, in arrival order
        # Attachment identity: bumped on every snapshot adoption, detach and invalidation, so a
        # Target from before can never be answered after.
        self.attach_epoch = 0
        self.shown: dict = {}  # display number -> Target (this attachment epoch only)
        self.number_of: dict = {}  # prompt_id -> display number (this attachment epoch only)
        self.next_number = 1
        self.epoch_first_number = 1
        self.needs_resync = False
        self.resync = None  # the running replay-gap worker's state: {conn, sid, again}
        self.recovery_gen = 0
        self.draining = False
        # While a snapshot is being fetched, live events of that session wait here (same socket),
        # then those past the snapshot's watermark are applied in order.
        self.recovering = False
        self.pending_sid = None
        self.buffer: list = []
        self.unsent: dict = {}  # submission_id -> (session_id, text): a reply whose receipt was lost
        self.pending_unmarks: dict = {}  # token -> session_id: unmarks that could not be delivered
        self.streaming = False
        self.mine: set = set()  # admission ids of replies sent from this pane
        self.last_user_row = 0  # newest user transcript row shown
        self.lock = threading.RLock()
        self.closing = False
        # Background reconnect after the gateway closes the socket: one connect attempt at a time,
        # bounded backoff, and a stop event so shutdown is prompt.
        self.reconnect_backoff = (2, 5, 10, 30, 60)
        self.reconnect_wait = wait or self._reconnect_stop_wait
        self.reconnecting = False  # a background retry worker is running
        self.reconnect_thread = None
        self._reconnect_lock = threading.Lock()  # one connect attempt at a time, fore- or background
        self._reconnect_stop = threading.Event()

    def _reconnect_stop_wait(self, seconds):
        return self._reconnect_stop.wait(seconds)

    # ---- connection -------------------------------------------------------------------------
    def _bridge_status(self, conn):
        try:
            status = conn.request(BRIDGE_STATUS, {})
        except GatewayError:
            return None
        # Contract shared with HerdrDroid: interface 2 or later, outside answers, and mark tokens
        # (mark echoes the client's token). An older bridge leaves the pane read and reply only.
        if (isinstance(status, dict) and status.get("outside_answers") is True and status.get("mark_tokens") is True
                and _positive_int(status.get("interface")) and status["interface"] >= 2):
            return status
        return None

    def connect(self, flush_unmarks=True):
        old = self.conn
        if old is not None and getattr(old, "alive", False):
            old.close()  # never leak a still-open socket when replacing it
        conn = self._connect(self.on_event, self.on_close)
        with self.lock:
            if self.closing:
                shutting = True
            else:
                shutting = False
                self.conn = conn
                self.bridge = None
        if shutting:
            # Shutdown began while this connect was in flight: never publish it.
            conn.close()
            raise GatewayError("connection_lost", "the pane is shutting down")
        self.bridge = self._bridge_status(conn)
        if flush_unmarks:
            self._flush_unmarks(conn)
        return conn

    def ensure(self):
        """The live connection, reconnecting (and reattaching) when it dropped. Never used on the
        approve or answer path: a replaced socket there refuses instead."""
        conn = self.conn
        if conn is not None and conn.alive:
            # A healthy foreground socket is an eligible action: deliver queued unmarks here.
            if self.pending_unmarks:
                self._flush_unmarks(conn)
            return conn
        self.reconnect()
        conn = self.conn
        if conn is not None and conn.alive and self.pending_unmarks:
            self._flush_unmarks(conn)
        return conn

    def _connect_guarded(self, flush_unmarks=True):
        """One connect attempt, with the connect lock held. Never replaces a socket that came up in
        the meantime, so a background retry and an ``ensure()`` cannot race each other into two.
        Returns ``(conn, created)``: ``created`` is False for a socket someone else already made
        live, so only its creator may announce it and reattach to it."""
        with self._reconnect_lock:
            conn = self.conn
            if conn is not None and getattr(conn, "alive", False):
                return conn, False
            self.connect(flush_unmarks=flush_unmarks)
            return self.conn, True

    def reconnect(self, attempts=5):
        """Synchronous reconnect with a few quick retries; used at startup and by the commands
        that call ``ensure()``. Never used on the approve or answer path."""
        delay = 1.0
        made = False
        for attempt in range(attempts):
            try:
                _, made = self._connect_guarded()
                break
            except (GatewayError, OSError, subprocess.SubprocessError) as exc:
                self.out(f"! reconnect failed ({clean(str(exc))[:160]})")
                if attempt == attempts - 1:
                    raise GatewayError("connection_lost", "Hermes's gateway is unreachable; try /reconnect")
                self.sleep(delay)
                delay = min(delay * 2, 30)
        if made:
            # A socket a background worker made live is that worker's to announce and resubscribe.
            self.out("connected" + ("" if self.bridge else " (read and reply only: herdr-bridge plugin not found)"))
            if self.session_id:
                self._reattach()
        if self.conn is not None and self.conn.alive and self.pending_unmarks:
            self._flush_unmarks(self.conn)

    def start_background_reconnect(self):
        """Retry a dropped connection in the background so the pane comes back without a command.
        The input loop keeps running while it retries, with bounded backoff (2, 5, 10, 30, then
        every 60 seconds). Nothing is sent by a reconnect: no message, approval, answer or
        mark/unmark, and the approve and answer paths still refuse a socket that was replaced."""
        with self.lock:
            if self.closing or self.reconnecting:
                return
            self.reconnecting = True
            self._reconnect_stop.clear()
            # Created and started under the lock, so shutdown never joins an unstarted thread and
            # two drops can never leave two workers.
            thread = threading.Thread(target=self._background_reconnect, name="hermes-telegram-reconnect",
                                      daemon=True)
            self.reconnect_thread = thread
            thread.start()

    def _background_reconnect(self, failures=0):
        try:
            while not self._reconnect_stop.is_set() and not self.closing:
                wait = self.reconnect_backoff[min(failures, len(self.reconnect_backoff) - 1)]
                conn = self.conn
                if conn is not None and getattr(conn, "alive", False):
                    return  # a command's ensure() got there first
                try:
                    conn, made = self._connect_guarded(flush_unmarks=False)
                except Exception:  # any failed attempt goes back into the same bounded backoff
                    failures += 1
                    self.reconnect_wait(wait)
                    continue
                if self._reconnect_stop.is_set() or self.closing:
                    return
                if not made:
                    if conn is not None and getattr(conn, "alive", False):
                        return  # a foreground reconnect published it and owns the resubscribe
                    failures += 1
                    self.reconnect_wait(wait)
                    continue
                self.out("reconnected to Hermes's gateway")
                if self.session_id:
                    # Never resend from the background: kept replies are shown for a hand resend.
                    self._reattach(retry_unsent=False)
                live = self.conn
                if live is None or not live.alive:
                    # The replacement dropped during the resume request: keep trying, with backoff.
                    failures += 1
                    self.reconnect_wait(wait)
                    continue
                return
        finally:
            self._retire_reconnect_worker(failures)

    def _retire_reconnect_worker(self, failures=0):
        """Leave the ownership flag and the socket's liveness decided in one critical section.

        A close that lands between the worker's last liveness read and this point still finds
        ``reconnecting`` set, so it discards itself (``start_background_reconnect``): the decision
        is taken again here, and a socket that is already gone starts a fresh attempt instead of
        the pane sitting offline until a command reconnects. The death right after a successful
        connect still counts as a failure, so the capped backoff keeps escalating."""
        with self.lock:
            self.reconnecting = False
            if self.closing or self._reconnect_stop.is_set():
                return
            conn = self.conn
            if conn is not None and getattr(conn, "alive", False):
                return
            self.reconnecting = True
            thread = threading.Thread(target=self._background_reconnect, args=(failures + 1,),
                                      name="hermes-telegram-reconnect", daemon=True)
            self.reconnect_thread = thread
            thread.start()

    def stop_background_reconnect(self, timeout=5):
        self._reconnect_stop.set()
        thread = self.reconnect_thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=timeout)

    def on_close(self, why):
        if not self.closing:
            self.out(f"! connection to Hermes lost ({clean(why)[:120]}); reconnecting in the background")
            self.start_background_reconnect()

    # ---- listing and attach -----------------------------------------------------------------
    def list_sessions(self, verbose=True):
        """Fetch the messaging sessions; ``verbose`` prints the numbered list (a startup lookup
        needs the rows without printing them)."""
        conn = self.ensure()
        # The default (live) scope lists only sessions the gateway has mounted since it started; a
        # chat with no message since a gateway restart is only in the stored scope. Merge both.
        rows, seen = [], set()
        for scope in ("live", "stored"):
            try:
                result = conn.request("session.list", {"picker": True, "limit": 200, "scope": scope}) or {}
            except GatewayError:
                continue
            for r in result.get("sessions", []):
                sid = isinstance(r, dict) and (r.get("session_id") or r.get("id"))
                if sid and sid not in seen and is_messaging(r):
                    seen.add(sid)
                    rows.append(r)
        rows.sort(key=lambda r: float(r.get("last_active_at") or r.get("started_at") or 0), reverse=True)
        self.listing = rows
        if not rows:
            if verbose:
                self.out("No messaging sessions.")
            return rows
        if verbose:
            for i, r in enumerate(rows, 1):
                name = clean(r.get("title") or r.get("preview") or "Untitled")[:50]
                last = clean(r.get("last_reply") or r.get("preview") or "")[:60]
                busy = " running" if r.get("running") else ""
                self.out(f"{i:>2}. [{clean(r.get('source'))}] {when(r.get('last_active_at') or r.get('started_at'))}"
                         f"{busy}  {name}" + (f"  - {last}" if last and last != name else ""))
        return rows

    # The most attaches one start tries before it shows the list instead.
    STARTUP_ATTACH_LIMIT = 5

    @staticmethod
    def startup_candidates(rows, remembered=None, limit=None):
        """The startup attach order over ``rows`` (newest first): the remembered chat, then every
        Telegram chat newest first, then every other messaging session newest first, at most
        ``limit`` of them (``STARTUP_ATTACH_LIMIT``). Each entry is ``(index, why)`` with a 1-based
        index into ``rows``; a session appears at most once."""
        limit = App.STARTUP_ATTACH_LIMIT if limit is None else limit
        picks, seen = [], set()

        def add(i, why):
            if i not in seen:
                seen.add(i)
                picks.append((i, why))

        for i, row in enumerate(rows, 1):
            if remembered and (row.get("session_id") or row.get("id")) == remembered:
                add(i, "the chat the pane was on last")
                break
        telegram = [i for i, row in enumerate(rows, 1) if str(row.get("source") or "").lower() == "telegram"]
        for n, i in enumerate(telegram):
            add(i, "newest Telegram chat" if n == 0 else "an older Telegram chat")
        others = [i for i in range(1, len(rows) + 1) if i not in set(telegram)]
        for n, i in enumerate(others):
            add(i, "newest messaging session" if n == 0 else "an older messaging session")
        return picks[:limit]

    def attach_last(self, enabled=True):
        """Startup: attach to a chat so the pane never sits on the picker when one exists.

        The order is the chat the pane was on last, then every Telegram chat newest first, then
        every other messaging session newest first (at most ``STARTUP_ATTACH_LIMIT`` tries); an
        attach that fails falls through to the next candidate, and only when none attaches (or
        there are no sessions) is the numbered list shown. One line
        says which chat was picked and why, plus ``/list to switch``.

        ``enabled`` is False for ``--no-attach`` or ``HERMES_TELEGRAM_NO_ATTACH``: then the pane
        lists without attaching. Attaching here only resumes as a viewer and shows the transcript:
        it sends no message, approval, answer, mark or unmark, and a reply whose receipt was lost
        stays kept, exactly as before.
        """
        if not enabled:
            self.list_sessions()
            return self.listing
        sid = self.last_chat.load()
        try:
            rows = self.list_sessions(verbose=False)
        except GatewayError as exc:
            self.out(f"! {clean(exc.reason)}")
            return self.listing
        if sid and rows and not any((r.get("session_id") or r.get("id")) == sid for r in rows):
            # An empty list means the gateway listed nothing, not that the chat is gone.
            self.out("(the chat the pane was on last is gone; picking another)")
        for index, why in self.startup_candidates(rows, sid):
            row = rows[index - 1]
            want = row.get("session_id") or row.get("id")
            name = clean(row.get("title") or row.get("preview") or "Untitled")[:50]
            self.listing = rows
            try:
                self.open(index)
            except GatewayError as exc:
                # The chat went away between the listing and the resume (or its snapshot would
                # not load): try the next candidate, then the picker, never a bare /list hint.
                self.out(f"! could not attach to {name} ({clean(exc.reason)}); trying the next")
                continue
            if self.session_id == want:
                verb = "reattached" if why == "the chat the pane was on last" else "attached"
                self.out(f"{verb} to {name} ({why}); /list to switch")
                return rows
            # open() returned without attaching (a superseded snapshot, a gateway that answered
            # with another conversation, or a snapshot without a subscription): it has already
            # said why, so try the next candidate instead of leaving a detached pane.
        self.list_sessions()
        return self.listing

    def _begin_recovery(self, sid):
        """Start fetching a snapshot for ``sid``; returns the recovery generation that pins it. Any
        later recovery, detach or open bumps the generation, which voids this one."""
        with self.lock:
            self.recovery_gen += 1
            self.recovering, self.pending_sid, self.buffer = True, sid, []
            self._new_epoch()
            return self.recovery_gen

    def _abort_recovery(self, gen=None):
        with self.lock:
            if gen is None or gen == self.recovery_gen:
                self.recovering, self.pending_sid, self.buffer = False, None, []

    def _pinned(self, conn, sid, gen) -> bool:
        """Lock held or not: is the recovery ``gen`` for ``sid`` on ``conn`` still the current one?"""
        with self.lock:
            return (self.recovery_gen == gen and self.conn is conn and conn is not None and conn.alive
                    and self.pending_sid == sid and self.recovering)

    def _discard_snapshot(self, conn, snap):
        """A snapshot whose recovery was voided: hand back its subscription with a plain detach, unless
        it is the subscription the pane holds now (resume reuses a viewer's own subscription)."""
        if not isinstance(snap, dict):
            return
        got, sub = snap.get("session_id"), snap.get("subscription_id")
        with self.lock:
            held = got == self.session_id and sub == self.subscription_id
        if isinstance(got, str) and got and isinstance(sub, str) and sub and not held and conn is not None:
            try:
                conn.request("session.detach", detach_params(got, sub))
            except GatewayError:
                pass

    def _checked_snapshot(self, conn, sid, snap):
        """The snapshot only when it is for exactly ``sid`` with a subscription; otherwise hand back
        what it attached (plain detach) and return None."""
        got = snap.get("session_id") if isinstance(snap, dict) else None
        sub = snap.get("subscription_id") if isinstance(snap, dict) else None
        if got == sid and isinstance(sub, str) and sub:
            return snap
        self._discard_snapshot(conn, snap)
        return None

    def open(self, index: int):
        if not self.listing:
            self.list_sessions()
        if not 1 <= index <= len(self.listing):
            self.out("No such session; /list first.")
            return
        row = self.listing[index - 1]
        if self.session_id:
            self.back(forget=False)  # keep the old chat remembered until the new attach succeeds
        sid = row.get("session_id") or row.get("id")
        conn = self.ensure()
        gen = self._begin_recovery(sid)
        try:
            snap = conn.request("session.resume", {"session_id": sid, "display_projection": True}, timeout=60)
        except GatewayError:
            self._abort_recovery(gen)
            raise
        if not self._pinned(conn, sid, gen):
            self._discard_snapshot(conn, snap)
            self.out("(the attach was superseded while it was in flight; nothing was opened)")
            return
        snap = self._checked_snapshot(conn, sid, snap)
        if snap is None:
            self._abort_recovery(gen)
            self.out("! Hermes attached a different conversation than the one chosen; it was detached "
                     "and nothing was opened. /list again.")
            return
        with self.lock:
            if not self._pinned(conn, sid, gen):
                self._discard_snapshot(conn, snap)
                return
            self.session_id = sid
            self.title = clean(row.get("title") or row.get("preview") or "Untitled")[:50]
            self._adopt(snap)
            self.last_chat.save(sid)  # restart reattaches here; state dir holds the id only
            self.out(f"--- attached: [{clean(row.get('source'))}] {self.title} ---")
            rows = snap.get("display_messages")
            if not isinstance(rows, list):
                # Never fall back to raw ``messages``: the projection is what filters model-only rows.
                self.out("(this Hermes sends no display transcript; showing live events only)")
                rows = []
            for m in rows[-40:]:
                self._print_message(m)
            self.last_user_row = max([int(m.get("row_id") or 0) for m in rows if isinstance(m, dict)
                                      and m.get("role") == "user"] + [0])
            if snap.get("running"):
                self.out("(a turn is running)")
            self._finish_recovery()
        self.show_pending()

    def _new_epoch(self):
        """New attachment epoch: forget the number -> prompt map, but keep numbering monotonic for the
        whole pane session, so a number still visible from before can never name a new prompt."""
        self.attach_epoch += 1
        self.shown, self.number_of = {}, {}
        self.epoch_first_number = self.next_number

    def _adopt(self, snap):
        """Adopt a checked snapshot (lock held)."""
        self.subscription_id = snap.get("subscription_id")
        self.replay_epoch = snap.get("replay_epoch")
        self.last_seq = int(snap.get("last_sequence") or 0)
        self.prompts = {p["prompt_id"]: p for p in snap.get("prompts") or []
                        if isinstance(p, dict) and isinstance(p.get("prompt_id"), str) and p.get("prompt_id")}
        self.needs_resync = False
        self._new_epoch()

    def _finish_recovery(self):
        """Apply the buffered live events past the snapshot watermark (lock held)."""
        buffered, self.buffer = self.buffer, []
        self.recovering, self.pending_sid = False, None
        self.draining = True
        try:
            for ev in sorted(buffered, key=lambda e: e.get("seq") if isinstance(e.get("seq"), int) else 0):
                self._apply_event(ev)
        finally:
            self.draining = False

    def _drop_unsent(self, sid, why):
        lost = [k for k, (s, _t) in self.unsent.items() if s == sid]
        for k in lost:
            self.unsent.pop(k, None)
        if lost:
            self.out(f"! {len(lost)} reply(ies) to that chat were not confirmed and will not be resent "
                     f"({why}); check the chat before sending again")

    def _clear_attachment(self):
        with self.lock:
            self.recovery_gen += 1  # voids any recovery still in flight
            self.recovering, self.pending_sid, self.buffer = False, None, []
            self.session_id, self.subscription_id, self.prompts = None, None, {}
            self.needs_resync = False
            self._new_epoch()

    def _reattach(self, conn=None, holder=None, retry_unsent=True):
        """Resubscribe after a reconnect (or to resync): ``session.resume`` without the transcript,
        checked for the exact session; missed transcript events are shown from
        ``session.events.since``; prompt state comes only from the snapshot."""
        conn = conn or self.conn
        with self.lock:
            sid = self.session_id
            old_epoch, old_seq = self.replay_epoch, self.last_seq
        if not sid:
            return False
        gen = self._begin_recovery(sid)
        if holder is not None:
            holder["gen"] = gen  # the caller can later act on exactly this recovery
        superseded = "(a refresh was superseded while it was in flight; its result was discarded)"
        try:
            snap = conn.request("session.resume", {"session_id": sid, "omit_messages": True}, timeout=60)
        except GatewayError as exc:
            with self.lock:  # one transition, only for this exact recovery
                if not self._pinned(conn, sid, gen):
                    return False
                self.recovering, self.pending_sid, self.buffer = False, None, []
                self.needs_resync = True
            self.out(f"! could not reattach ({clean(exc.reason)}); prompt actions are paused, /pending retries")
            return False
        if not self._pinned(conn, sid, gen):
            self._discard_snapshot(conn, snap)
            self.out(superseded)
            return False
        snap = self._checked_snapshot(conn, sid, snap)  # detach I/O outside the lock
        if snap is None:
            with self.lock:
                # Clear only the attachment this recovery was for; a newer Back/Open keeps its own.
                if not self._pinned(conn, sid, gen) or self.session_id != sid:
                    return False
                self._drop_unsent(sid, "the session could not be reattached")
                self._clear_attachment()
            self.out("! Hermes reattached a different conversation; it was detached. /list and /open again.")
            return False
        since = None
        try:
            params = {"session_id": sid, "last_sequence": old_seq}
            if old_epoch is not None:
                params["replay_epoch"] = old_epoch
            since = conn.request("session.events.since", params)
        except GatewayError:
            since = None
        with self.lock:
            if not self._pinned(conn, sid, gen) or self.session_id != sid:
                # Back, another Open, a reconnect or a newer refresh happened while this was in flight.
                stale = True
            else:
                stale = False
                self._adopt(snap)
                watermark = self.last_seq
                self._replay_and_finish(since, old_epoch, old_seq, watermark, sid)
        if stale:
            self._discard_snapshot(conn, snap)
            self.out(superseded)
            return False
        if self.prompts:
            # Display only: a refresh must not start here, or a gap this recovery answered could
            # come back through show_pending() as a second, resend-enabled one.
            self._print_pending()
        if retry_unsent:
            self._retry_unsent()
        else:
            self._note_unsent_kept(sid)
        return True

    def _note_unsent_kept(self, sid):
        """A background reconnect never resends: show each kept reply so Bill can send it by hand."""
        kept = [(submission, text) for submission, (s, text) in list(self.unsent.items()) if s == sid]
        if not kept:
            return
        self.out(f"! {len(kept)} reply(ies) to that chat were not resent (a reconnect never resends); "
                 "check the chat before sending again")
        for _submission, text in kept:
            self.out(f"  not sent, resend by hand: {clean(text)[:200]}")

    def _replay_and_finish(self, since, old_epoch, old_seq, watermark, sid):
        """Lock held: show what the old cursor missed, then drain the buffered live events."""
        # Replay the old cursor only inside one epoch: the old cursor's, the snapshot's and the
        # replay answer's must agree, else those sequence numbers mean nothing here.
        same_epoch = (isinstance(since, dict) and old_epoch is not None and old_epoch == self.replay_epoch
                      and since.get("replay_epoch", self.replay_epoch) == self.replay_epoch)
        if isinstance(since, dict) and not since.get("snapshot_required") and same_epoch:
            for ev in since.get("events") or []:
                seq = ev.get("seq") if isinstance(ev, dict) else None
                if isinstance(seq, int) and old_seq < seq <= watermark and ev.get("session_id") in (None, sid):
                    self._display_only(ev)
        else:
            self.out("(history moved on while disconnected; /back and /open again for the full transcript)")
        self.out(f"--- reattached: {self.title} ---")
        self._finish_recovery()

    def back(self, forget=True):
        """Detach. ``forget`` also drops the remembered chat: leaving with /back means "do not come
        back here"; the detach on exit keeps it so the next start reattaches.

        The forget comes first, before the "not attached" guard: a pane started with --no-attach, or
        one whose last attach failed, still holds a remembered chat, and /back there must drop it or
        the next ordinary start would reopen the chat the user just left.
        """
        if forget:
            self.last_chat.clear()
        if not self.session_id:
            self.out("Not attached.")
            return
        sid, sub = self.session_id, self.subscription_id
        self._drop_unsent(sid, "you left the session")
        self._clear_attachment()
        if sub and self.conn is not None and self.conn.alive:
            try:
                self.conn.request("session.detach", detach_params(sid, sub))
            except GatewayError as exc:
                self.out(f"! detach: {clean(exc.reason)}")
        self.out("--- detached ---")

    # ---- events -----------------------------------------------------------------------------
    def on_event(self, params, replay=False):
        if not isinstance(params, dict):
            return
        with self.lock:
            sid = params.get("session_id")
            if self.recovering:
                if self.pending_sid and sid in (None, self.pending_sid):
                    self.buffer.append(params)
                return
            if not self.session_id or sid not in (None, self.session_id):
                return
            self._apply_event(params)

    def _invalidate(self, why):
        """Lock held: the event stream is not continuous any more; no prompt action until a resync."""
        if not self.needs_resync:
            self._end_stream()
            self.out(f"({why}; prompt actions are paused: /pending refreshes them)")
        self.needs_resync = True
        self._new_epoch()

    def _apply_event(self, params):
        """Lock held."""
        if params.get("type") == "session.replay_gap":
            self._replay_gap(params)
            return
        epoch = params.get("replay_epoch")
        if epoch and self.replay_epoch and epoch != self.replay_epoch:
            self._invalidate("the event stream restarted")
            return
        seq = params.get("seq")
        kind = params.get("type")
        if kind in _CONTROL_EVENTS and (not isinstance(seq, int) or isinstance(seq, bool)
                                         or params.get("session_id") != self.session_id):
            return  # prompt state only moves on sequenced frames of exactly this session
        if isinstance(seq, int):
            if seq <= self.last_seq:
                return  # already shown (a replay overlapping the live stream)
            self.last_seq = seq
        payload = params.get("payload") if isinstance(params.get("payload"), dict) else {}
        if kind in ("approval.request", "clarify.request"):
            pid = payload.get("prompt_id")
            if isinstance(pid, str) and pid and payload.get("kind") == kind.split(".")[0]:
                payload = dict(payload)
                outer = params.get("execution_generation")
                if "execution_generation" not in payload and _positive_int(outer):
                    payload["execution_generation"] = outer  # the event's own stamp, never the app's latest
                self.prompts[pid] = payload
                self._end_stream()
                if not self.needs_resync:
                    self._show_prompt(payload)
        elif kind in ("approval.settled", "clarify.settled"):
            if self.prompts.pop(payload.get("prompt_id"), None) is not None:
                self._end_stream()
                number = self.number_of.get(payload.get("prompt_id"))
                if number is not None:
                    self.out(f"(prompt #{number} settled)")
        elif kind == "message.start":
            self._end_stream()
            if params.get("admission_id") not in self.mine:
                # A turn someone else started (a Telegram message): the event stream carries no
                # user text, so read the newest user row off the transcript, off this thread.
                fence = (self.conn, self.session_id, self.subscription_id, self.attach_epoch)
                threading.Thread(target=self._show_incoming_user, args=(fence,), daemon=True).start()
        else:
            self._display_only(params)

    def _replay_gap(self, params):
        """Lock held. Hermes's ``session.replay_gap`` (gateway/session_events.py:93-100): this socket's
        event subscription overflowed and ENDED. It has no top-level ``seq``; its payload carries the
        session's ``replay_epoch`` and ``latest_seq``. Nothing more arrives until a resubscribe, so
        prompt actions pause and a resync starts at once."""
        if params.get("session_id") != self.session_id:
            return
        payload = params.get("payload") if isinstance(params.get("payload"), dict) else {}
        epoch, latest = payload.get("replay_epoch"), payload.get("latest_seq")
        if (self.draining and epoch == self.replay_epoch and isinstance(latest, int)
                and latest <= self.last_seq):
            return  # a gap of the old subscription, already covered by the snapshot just adopted
        self._invalidate("missed events (the event subscription overflowed); refreshing")
        conn, sid = self.conn, self.session_id
        if conn is None or not conn.alive:
            return
        state = self.resync
        if state is not None and state["conn"] is conn and state["sid"] == sid:
            state["again"] = True  # a worker for this attachment is running: it refreshes once more
            return
        # No worker for this attachment (none at all, or an older session's worker still retiring):
        # this attachment gets its own; the older one notices it is no longer current and exits.
        self._start_resync(conn, sid, retries=1)

    def _start_resync(self, conn, sid, retries):
        """Lock held: start this attachment's replay-gap worker. ``retries``: how many fresh
        resubscribes it may schedule if it dies of an unexpected error."""
        state = {"conn": conn, "sid": sid, "again": False}
        self.resync = state

        def loop():
            while True:
                with self.lock:
                    if self.resync is not state:
                        return
                    state["again"] = False
                    if not (self.conn is conn and self.session_id == sid):
                        self.resync = None
                        return
                # A resync is automatic, so it never resends a kept reply, even when the gap it
                # answers arrived during an earlier refresh (see _note_unsent_kept).
                self._reattach(conn, holder=state, retry_unsent=False)
                with self.lock:
                    if self.resync is not state:
                        return
                    if not state["again"]:
                        # Checked and cleared in one acquisition: a gap after this starts a new worker.
                        self.resync = None
                        return

        def resync():
            try:
                loop()
            except Exception as exc:  # an unexpected decode or replay failure must never strand the slot
                notes = []
                # State first, under one lock, with no output that could raise mid-cleanup.
                with self.lock:
                    if self.resync is not state:
                        return  # a newer worker owns the slot now
                    self.resync = None
                    if (self.recovering and self.pending_sid == sid and self.conn is conn
                            and self.recovery_gen == state.get("gen")):
                        # only this worker's own recovery; a newer one for the same session stays
                        self.recovering, self.pending_sid, self.buffer = False, None, []
                    if self.conn is conn and self.session_id == sid:
                        if not self.needs_resync:
                            notes.append("(the refresh failed; prompt actions are paused: /pending refreshes them)")
                        self.needs_resync = True
                        self._new_epoch()
                        if retries > 0 and conn.alive:
                            notes.append("(retrying the refresh once)")
                            self._start_resync(conn, sid, retries - 1)
                        else:
                            notes.append("(the refresh failed again; /pending retries it)")
                # Then the error record and the notes, each guarded (a broken terminal must not matter).
                self._log_error("replay-gap refresh", exc)
                for note in notes:
                    try:
                        self.out(note)
                    except Exception:
                        pass
        threading.Thread(target=resync, name="replay-gap-resync", daemon=True).start()

    def _display_only(self, params):
        """Lock held: transcript output only; never touches prompt state or the cursor."""
        kind = params.get("type")
        payload = params.get("payload") if isinstance(params.get("payload"), dict) else {}
        if kind == "message.delta":
            text = clean(payload.get("text"), self.stream_tail if self.streaming else "")
            if text:
                if not self.streaming:
                    self.out("hermes> ", end="")
                    self.streaming = True
                    self.stream_tail = ""
                self.stream_tail = (self.stream_tail + text)[-len("== approval "):]
                self.out(text, end="")
        elif kind == "message.complete":
            if self.streaming:
                self._end_stream()
            elif not payload.get("already_streamed"):
                text = clean(payload.get("text"))
                if text:
                    self.out(f"hermes> {text}")
        elif kind == "tool.start":
            self._end_stream()
            self.out(f"  [tool] {clean(payload.get('name'))[:60]}")

    @property
    def resync_running(self) -> bool:
        return self.resync is not None

    def _log_error(self, where, exc):
        """One line per unexpected error in ``errors.log`` in the state dir (mode 0600), else stderr:
        the place, the exception type and the code locations only, never the message text (it may
        carry ids or chat content)."""
        try:
            import traceback
            frames = [f"{os.path.basename(f.filename)}:{f.lineno}:{f.name}"
                      for f in traceback.extract_tb(exc.__traceback__)][-8:]
            line = json.dumps({"at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "where": where,
                               "type": type(exc).__name__, "frames": frames}, sort_keys=True)
            if self.state_dir:
                fd = os.open(os.path.join(self.state_dir, "errors.log"), os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
                with os.fdopen(fd, "a", encoding="utf-8") as fh:
                    fh.write(line + "\n")
            else:
                sys.stderr.write(line + "\n")
        except Exception:
            pass

    def _fence(self):
        return (self.conn, self.session_id, self.subscription_id, self.attach_epoch)

    def _show_incoming_user(self, fence):
        conn, sid = fence[0], fence[1]
        if conn is None or not conn.alive or not sid:
            return
        try:
            result = conn.request("session.transcript", {"session_id": sid, "order": "latest", "limit": 6}) or {}
        except GatewayError:
            return
        if not isinstance(result, dict) or result.get("session_id") != sid:
            return  # the read must name exactly the session it was asked for
        rows = [r for r in result.get("rows") or [] if isinstance(r, dict) and r.get("role") == "user"
                and r.get("display_kind") not in ("hidden", "model_only")]
        rows.sort(key=lambda r: int(r.get("row_id") or 0))
        with self.lock:
            cur = self._fence()
            if cur[0] is not fence[0] or cur[1:] != fence[1:]:
                return  # a late read from another socket, subscription or attachment epoch
            for r in rows:
                rid = int(r.get("row_id") or 0)
                if rid > self.last_user_row:
                    self.last_user_row = rid
                    text = clean(message_text(r))
                    if text:
                        self._end_stream()
                        self.out(f"user> {text}")

    def _end_stream(self):
        if self.streaming:
            self.out("")
            self.streaming = False

    def _print_message(self, m):
        if not isinstance(m, dict) or m.get("display_kind") in ("hidden", "model_only"):
            return
        role = m.get("role")
        if role not in ("user", "assistant"):
            return
        text = clean(message_text(m))
        if text:
            self.out(f"{'user' if role == 'user' else 'hermes'}> {text}")

    # ---- prompts ----------------------------------------------------------------------------
    def can_answer(self):
        """(ok, why) for approving or answering from this pane."""
        if not self.isatty():
            return False, "approve and answer need a real terminal on stdin and stdout; refused"
        if not self.bridge:
            return False, ("the herdr-bridge Hermes plugin is not installed and enabled on this gateway; "
                           "this pane is read and reply only")
        return True, ""

    @staticmethod
    def command_whole(payload) -> bool:
        command = payload.get("command")
        return isinstance(command, str) and 0 < len(command) <= MAX_COMMAND_SHOWN and not _HEADER_NUMBER.search(_terminal_text(command))

    def _target_for(self, p):
        """Lock held: the Target for payload ``p`` in this attachment epoch (numbered once)."""
        pid = p["prompt_id"]
        digest = prompt_digest(p)
        number = self.number_of.get(pid)
        if number is not None:
            old = self.shown[number]
            if old.generation == p.get("execution_generation") and old.digest == digest:
                return old
            # Same prompt id, new body or generation: the old number is retired, never re-pointed.
            self.shown.pop(number, None)
        number = self.next_number
        self.next_number += 1
        gen = p.get("execution_generation")
        choices = tuple(c for c in (p.get("choices") or []) if isinstance(c, str))
        t = Target(number, "approval" if p.get("kind") == "approval" else "clarify", self.session_id, pid,
                   gen if _positive_int(gen) else 0, self.attach_epoch, id(self.conn), choices,
                   self.command_whole(p), bool(p.get("multi_select")), digest)
        self.shown[number], self.number_of[pid] = t, number
        return t

    def _show_prompt(self, p):
        with self.lock:
            t = self._target_for(p)
        n = t.number
        if t.kind == "approval":
            self.out(f"== approval #{n} ==")
            if t.whole:
                command = _terminal_text(p.get("command"))
                self.out("command (redacted by Hermes, shown in full):")
                for line in command.split("\n"):
                    self.out(f"  | {line}")
                # End-of-command marker (plain ASCII): a row that starts with neither "  | " nor "reason:", so a
                # reader (the HerdrDroid card) knows where the command stops and a hard-wrapped command row is told
                # apart from a reason row, however wide the pane is.
                self.out(f"-- end of command #{n} --")
            else:
                command = clean(p.get("command"))
                self.out(f"command: (cannot show verbatim; deny only)  {command[:400]}")
            if p.get("description"):
                self.out(f"reason: {clean(p.get('description'))}")
            self.out("choices: " + ", ".join(self.allowed_choices(t)) + f"   (/approve {n} CHOICE, /deny {n})")
        else:
            self.out(f"== question #{n} ==")
            self.out(clean(p.get("question")))
            for i, c in enumerate(t.choices, 1):
                note = "" if choice_sendable(c) else "   (altered for display: type your answer, or use Telegram)"
                self.out(f"  #{i} {clean(c)}{note}")
            if t.multi:
                self.out("(several choices allowed: #1,#3 picks more than one)")
            self.out(f"(/answer @{n} TEXT or #K, /skip @{n})")
        if not t.generation:
            self.out("(this prompt carries no execution generation; it can only be answered in Telegram)")
        ok, why = self.can_answer()
        if not ok:
            self.out(f"({why})")

    @staticmethod
    def allowed_choices(t) -> list:
        offered = [c for c in t.choices if c in ("once", "session", "always", "deny")]
        if not t.whole:
            return ["deny"]
        return offered or ["deny"]

    def show_pending(self):
        if self.needs_resync and self.session_id and self.conn is not None and self.conn.alive:
            self._reattach(self.conn)
            return
        self._print_pending()

    def _print_pending(self):
        """Display the known prompts only, without refreshing: a reattach calls this, and a
        refresh from inside a refresh could resend a reply the outer one kept."""
        with self.lock:
            prompts = list(self.prompts.values())
        if not prompts:
            self.out("No pending approvals or questions.")
            return
        for p in prompts:
            self._show_prompt(p)

    def _pick(self, kind, number):
        """The Target the user named: by its displayed number, or the oldest displayed pending one of
        that kind. Never re-indexed: a settled prompt's number is not given to another prompt."""
        with self.lock:
            if self.needs_resync:
                self.out("Prompt actions are paused until /pending refreshes them.")
                return None
            if number is None:
                live = [t for _n, t in sorted(self.shown.items()) if t.kind == kind and t.prompt_id in self.prompts]
                if not live:
                    self.out(f"No pending {'approval' if kind == 'approval' else 'question'}; /pending.")
                    return None
                return live[0]
            t = self.shown.get(number)
            if t is None and number < self.epoch_first_number:
                self.out(f"#{number} is from before a reconnect or refresh, or its prompt changed; nothing was sent. "
                         "/pending shows the current numbers.")
                return None
            if t is None and number < self.next_number:
                self.out(f"#{number} was replaced by a changed prompt; nothing was sent. /pending.")
                return None
            if t is None or t.kind != kind:
                self.out(f"No {'approval' if kind == 'approval' else 'question'} #{number} in this view; /pending.")
                return None
            if t.prompt_id not in self.prompts:
                self.out(f"#{number} was already settled; nothing was sent. /pending shows what is left.")
                return None
            return t

    def _valid(self, t, conn) -> bool:
        with self.lock:
            p = self.prompts.get(t.prompt_id)
            return (not self.needs_resync and not self.recovering and conn is not None and conn.alive
                    and self.conn is conn and id(conn) == t.conn_id and t.attach_epoch == self.attach_epoch
                    and self.session_id == t.session_id and p is not None
                    and p.get("execution_generation") == t.generation and _positive_int(t.generation)
                    and prompt_digest(p) == t.digest and self.shown.get(t.number) is t)

    def _unmark(self, conn, token, session_id):
        """Remove our mark; if the socket is gone, keep it queued and retry on the next connection
        (the plugin also expires marks after a short TTL)."""
        try:
            conn.request(BRIDGE_UNMARK, {"session_id": session_id, "token": token})
            self.pending_unmarks.pop(token, None)
        except GatewayError as exc:
            if exc.reason in ("connection_lost", "timeout"):
                self.pending_unmarks[token] = session_id
            else:
                self.pending_unmarks.pop(token, None)

    def _flush_unmarks(self, conn):
        for token, sid in list(self.pending_unmarks.items()):
            if not conn.alive:
                return
            self._unmark(conn, token, sid)

    def _respond(self, t, choice, params):
        """Answer exactly ``t``: re-prove the attachment and the plugin, mark, recheck, answer."""
        kind = t.kind
        method = "approval.respond" if kind == "approval" else "clarify.respond"
        conn = self.conn
        changed = "the prompt or the connection changed since it was shown; nothing was sent. /pending"
        if not self._valid(t, conn):
            self.out(changed)
            return "changed"
        if self._bridge_status(conn) is None:
            self.bridge = None
            self.out("the herdr-bridge plugin no longer answers on this gateway; nothing was sent")
            return "refused"
        token = uuid.uuid4().hex
        mark = {"session_id": t.session_id, "kind": kind, "choice": choice, "surface": SURFACE, "token": token,
                "prompt_id": t.prompt_id, "execution_generation": t.generation}
        try:
            marked = conn.request(BRIDGE_MARK, mark)
        except GatewayError as exc:
            self._unmark(conn, token, t.session_id)
            self.out(f"! herdr-bridge did not take the mark ({clean(exc.reason)}); nothing was answered")
            return "refused"
        if not (isinstance(marked, dict) and marked.get("marked") is True and marked.get("token") == token):
            self._unmark(conn, token, t.session_id)
            self.out("! herdr-bridge did not confirm the mark; nothing was answered")
            return "refused"
        if not self._valid(t, conn):
            self._unmark(conn, token, t.session_id)
            self.out(changed)
            return "changed"
        try:
            result = conn.request(method, {"session_id": t.session_id, "execution_generation": t.generation,
                                           "prompt_id": t.prompt_id, **params})
            if (isinstance(result, dict) and result.get("prompt_id") == t.prompt_id
                    and result.get("status") in ("resolved", "already_resolved")):
                status = result["status"]
            else:
                status = "unconfirmed"
        except GatewayError as exc:
            status = exc.reason
        if status != "resolved":
            self._unmark(conn, token, t.session_id)
        with self.lock:
            p = self.prompts.get(t.prompt_id)
            if status in ("resolved", "already_resolved", "stale_generation") and p is not None \
                    and p.get("execution_generation") == t.generation:
                self.prompts.pop(t.prompt_id, None)
        self.answers.write(kind=kind, choice=choice, status=status)
        if status == "resolved":
            self.out(f"{kind} #{t.number} skipped" if choice == "skip" else f"{kind} #{t.number} answered: {choice}")
        elif status in ("already_resolved", "stale_generation"):
            self.out(f"(prompt #{t.number} already answered elsewhere; nothing was sent: {status})")
        elif status == "unconfirmed":
            self.out(f"! Hermes did not confirm this {kind} answer; check the chat. It is not retried.")
        else:
            self.out(f"! {kind} not answered: {clean(status)}")
        return status

    def _gate(self):
        ok, why = self.can_answer()
        if not ok:
            self.out(why)
        return ok

    def approve(self, number, choice):
        if not self._gate():
            return "refused"
        t = self._pick("approval", number)
        if t is None:
            return "none"
        if choice not in self.allowed_choices(t):
            self.out(f"'{choice}' is not offered for approval #{t.number}"
                     + ("" if t.whole else " (the whole command is not shown: deny only)"))
            return "refused"
        if not t.generation:
            self.out(f"approval #{t.number} carries no execution generation; answer it in Telegram")
            return "refused"
        phrase = None
        if choice == "session":
            phrase, what = CONFIRM_SESSION, (f"This approves approval #{t.number}'s kind of command for the rest "
                                             "of this Telegram session, without asking again.")
        elif choice == "always":
            phrase, what = CONFIRM_ALWAYS, (f"This adds approval #{t.number}'s kind of command to Hermes's permanent "
                                            "allowlist: it will run without asking in every session, from now on.")
        if phrase:
            self.out(what)
            try:
                typed = self.ask(f"Type '{phrase}' to confirm: ")
            except (EOFError, KeyboardInterrupt):
                typed = None
            if (typed or "").strip().lower() != phrase:
                self.out("Not confirmed; nothing was sent.")
                return "unconfirmed"
        return self._respond(t, choice, {"choice": choice})

    def deny(self, number):
        if not self._gate():
            return "refused"
        t = self._pick("approval", number)
        if t is None:
            return "none"
        if not t.generation:
            self.out(f"approval #{t.number} carries no execution generation; answer it in Telegram")
            return "refused"
        return self._respond(t, "deny", {"choice": "deny"})

    def answer(self, number, text, skip=False):
        if not self._gate():
            return "refused"
        t = self._pick("clarify", number)
        if t is None:
            return "none"
        if not t.generation:
            self.out(f"question #{t.number} carries no execution generation; answer it in Telegram")
            return "refused"
        if skip:
            return self._respond(t, "skip", {"answer": ""})
        text = (text or "").strip()
        m = re.fullmatch(r"#\d+(?:\s*,\s*#\d+)*", text)
        if m:
            picks = [int(x) for x in re.findall(r"#(\d+)", text)]
            if len(picks) > 1 and not t.multi:
                self.out("This question takes one choice.")
                return "none"
            labels = []
            for k in dict.fromkeys(picks):
                if not 1 <= k <= len(t.choices):
                    self.out(f"No choice #{k}.")
                    return "none"
                label = t.choices[k - 1]
                if not choice_sendable(label):
                    self.out(f"Choice #{k} was altered for display (redacted or hidden characters), so it cannot be "
                             "sent by number. Type your answer, or answer in Telegram.")
                    return "refused"
                labels.append(label)
            # Hermes decodes a multi-select answer as a JSON array string of labels; any other string
            # is ONE typed answer (tools/clarify_tool.py ``_clean_answer``). A single-select answer is
            # the label itself.
            text = json.dumps(labels, ensure_ascii=False) if t.multi else labels[0]
        elif t.multi:
            # Typed text on a multi-select question: Hermes's decoder (tools/clarify_tool.py:36-47,
            # ``_clean_answer``) json-parses the answer and treats any list as selections, so typed
            # text that looks like an array would turn into several selections. Wrapping it as a
            # one-item JSON array makes it decode to exactly [text], whatever it contains.
            text = json.dumps([text], ensure_ascii=False) if text else ""
        if not text:
            self.out("Empty answer; use /skip to skip.")
            return "none"
        return self._respond(t, "answer", {"answer": text})

    # ---- replies ----------------------------------------------------------------------------
    def reply(self, text):
        if not self.session_id:
            self.out("Not attached; /list then /open N.")
            return None
        submission = str(uuid.uuid4())
        self.unsent[submission] = (self.session_id, text)
        return self._submit(submission)

    def _submit(self, submission, conn=None):
        entry = self.unsent.get(submission)
        if entry is None:
            return None
        sid, text = entry
        conn = conn or self.ensure()
        if self.session_id != sid:
            self.unsent.pop(submission, None)
            self.out("! that reply belonged to another session; it was not sent here")
            return "wrong_session"
        try:
            receipt = conn.request("prompt.submit", {"session_id": sid, "text": text,
                                                     "submission_id": submission}, timeout=60) or {}
        except GatewayError as exc:
            if exc.reason == "admission_conflict":
                # An exact retry of an admitted reply returns its receipt (persistence/sqlite/authority/
                # _admission_store.py:80-89); this refusal means the id was admitted with OTHER text,
                # so ours was not confirmed. Do not retry it, and do not call it sent.
                self.unsent.pop(submission, None)
                self.out("! Hermes refused this reply (its id was already used for different text); "
                         "it was not confirmed. Check the chat before sending again.")
                return "conflict"
            if exc.reason in ("connection_lost", "timeout"):
                self.out("! not confirmed yet; it is retried with the same id when this session is reattached")
                return "pending"
            self.unsent.pop(submission, None)
            self.out(f"! not sent: {clean(exc.reason)}")
            return exc.reason
        # The admission receipt names no submission id, so it is proved by its own fields: an
        # admission id, a known status and, when present, our exact session; then ``prompt.receipt``
        # must return that same admission. Anything less keeps the reply as unconfirmed.
        if not _valid_receipt(receipt, sid):
            self.out("! Hermes returned no valid receipt; the reply is kept as unconfirmed and retried "
                     "with the same id when this session is reattached")
            return "unconfirmed"
        admission = receipt["admission_id"]
        self.mine.add(admission)
        try:
            again = conn.request("prompt.receipt", {"session_id": sid, "admission_id": admission})
        except GatewayError:
            again = None
        if not _valid_receipt(again, sid) or again["admission_id"] != admission:
            self.out("! the admission was not confirmed by prompt.receipt; kept as unconfirmed")
            return "unconfirmed"
        self.unsent.pop(submission, None)
        status = again["status"]
        self.out(f"Sent ({clean(status)})")
        return status

    def _retry_unsent(self):
        """Resend, on the new connection and with their original ``submission_id`` (the owner
        deduplicates on it), only the replies written for the session now attached."""
        for submission, (sid, _text) in list(self.unsent.items()):
            if self.conn is None or not self.conn.alive:
                return
            if sid != self.session_id:
                self.unsent.pop(submission, None)
                continue
            self._submit(submission, conn=self.conn)

    # ---- command loop -----------------------------------------------------------------------
    def handle(self, line: str):
        line = line.rstrip("\n")
        if not line.strip():
            return True
        if not line.startswith("/"):
            self.reply(line)
            return True
        parts = line.split()
        cmd, args = parts[0].lower(), parts[1:]
        idx = None
        if args and re.fullmatch(r"@\d+", args[0]) and cmd in ("/approve", "/deny", "/answer", "/skip"):
            idx = int(args.pop(0)[1:])
        elif args and args[0].isdigit() and cmd in ("/approve", "/deny", "/skip"):
            # A bare number selects the prompt only where no free text follows; /answer 42 is an answer.
            idx = int(args.pop(0))
        if cmd in ("/help", "/?"):
            self.out(HELP)
        elif cmd in ("/list", "/ls"):
            self.list_sessions()
        elif cmd == "/open" and args and args[0].isdigit():
            self.open(int(args[0]))
        elif cmd == "/back":
            self.back()
        elif cmd == "/pending":
            self.show_pending()
        elif cmd == "/approve":
            if not args:
                self.out("Usage: /approve [N] once|session|always")
            else:
                self.approve(idx, args[0].lower())
        elif cmd == "/deny":
            self.deny(idx)
        elif cmd == "/answer":
            self.answer(idx, line.split(None, 2 if idx is not None else 1)[-1] if args else "")
        elif cmd == "/skip":
            self.answer(idx, "", skip=True)
        elif cmd == "/reconnect":
            if self.conn is not None:
                self.conn.close()  # a deliberate close: no background retry is started for it
            self.reconnect()
        elif cmd in ("/quit", "/exit"):
            return False
        else:
            self.out("Unknown command; /help")
        return True

    def shutdown(self):
        with self.lock:
            self.closing = True
        self.stop_background_reconnect()
        if self.session_id:
            self.back(forget=False)
        conn = self.conn
        if conn is not None:
            conn.close()


def _state_dir():
    return os.environ.get("HERDR_PLUGIN_STATE_DIR") or os.path.join(
        os.path.expanduser("~"), ".local", "state", "herdr-hermes-telegram")


def _flag_path(name):
    return os.path.join(_state_dir(), name)


def attach_enabled(no_attach=False, environ=None) -> bool:
    """--no-attach or HERMES_TELEGRAM_NO_ATTACH=1 skips the startup reattach (the pane lists instead)."""
    if no_attach:
        return False
    env = os.environ if environ is None else environ
    value = str(env.get("HERMES_TELEGRAM_NO_ATTACH", "")).strip().lower()
    return value not in ("1", "true", "yes", "on")


def run_tui(stdin=sys.stdin, no_attach=False) -> int:
    os.makedirs(_state_dir(), mode=0o700, exist_ok=True)
    try:
        os.unlink(_flag_path("closed-by-user"))
    except OSError:
        pass
    write_lock = threading.Lock()

    def out(text="", end="\n"):
        with write_lock:
            sys.stdout.write(text + end)
            sys.stdout.flush()

    if sys.stdout.isatty():
        sys.stdout.write(f"\x1b]0;{PANE_TITLE}\x07")
    app = App(lambda on_event, on_close: Connection.open(on_event, on_close), out=out,
              ask=lambda prompt: input(prompt), state_dir=_state_dir())
    out(f"{PANE_TITLE}. /help for commands.")
    if not app.isatty():
        out("(stdin is not a terminal: read and reply only)")
    try:
        app.reconnect()
        app.attach_last(enabled=attach_enabled(no_attach))
    except GatewayError as exc:
        out(f"! {clean(str(exc))}")
    try:
        while True:
            try:
                title = app.title[:20].replace("\n", " ") if app.session_id else ""
                line = input("> " if title.strip() in ("user", "hermes") else f"{title}> ")
            except EOFError:
                break
            try:
                if not app.handle(line):
                    with open(_flag_path("closed-by-user"), "w", encoding="utf-8") as fh:
                        fh.write("1\n")
                    break
            except GatewayError as exc:
                out(f"! {clean(str(exc))}")
    except KeyboardInterrupt:
        pass
    finally:
        app.shutdown()
    return 0


def _herdr(*args, timeout=20):
    exe = os.environ.get("HERDR_BIN_PATH") or shutil.which("herdr") or "herdr"
    return subprocess.run([exe, *args], capture_output=True, text=True, timeout=timeout, stdin=subprocess.DEVNULL)


def open_panes() -> list:
    proc = _herdr("pane", "list")
    try:
        panes = json.loads(proc.stdout).get("result", {}).get("panes", [])
    except ValueError:
        return []
    return [p for p in panes if any(PANE_TITLE in (p.get(k) or "")
            for k in ("terminal_title_stripped", "terminal_title", "title", "label"))]


def pane_is_open() -> bool:
    return bool(open_panes())


def close_panes() -> int:
    """herdr closes only a pane that a plugin owns this way, so a tab of the user's with the same title stays."""
    return sum(_herdr("plugin", "pane", "close", p["pane_id"]).returncode == 0 for p in open_panes() if p.get("pane_id"))


def open_pane() -> int:
    proc = _herdr("plugin", "pane", "open", "--plugin", PLUGIN_ID, "--entrypoint", PANE_ENTRYPOINT,
                  "--placement", "tab")
    return proc.returncode


def run_startup() -> int:
    """herdr startup hook: reopen the pane once, unless the user closed it with /quit."""
    if os.path.exists(_flag_path("closed-by-user")):
        return 0
    if pane_is_open():
        return 0
    return open_pane()


def main(argv=None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    cmd = argv[0] if argv else "tui"
    if cmd == "tui":
        rest = argv[1:]
        no_attach = "--no-attach" in rest
        unknown = [a for a in rest if a != "--no-attach"]
        if unknown:
            sys.stderr.write("usage: hermes_telegram.py tui [--no-attach]\n")
            return 2
        return run_tui(no_attach=no_attach)
    if cmd == "startup":
        return run_startup()
    if cmd in ("open", "initialize"):
        try:
            os.unlink(_flag_path("closed-by-user"))
        except OSError:
            pass
        return 0 if cmd == "initialize" and pane_is_open() else open_pane()
    if cmd == "info":
        print(json.dumps({"ok": True, "plugin_id": PLUGIN_ID}))
        return 0
    if cmd == "close":
        print(json.dumps({"ok": True, "closed": close_panes()}))
        return 0
    sys.stderr.write("usage: hermes_telegram.py [tui [--no-attach]|startup|open|initialize|close|info]\n")
    return 2


if __name__ == "__main__":
    sys.exit(main())
