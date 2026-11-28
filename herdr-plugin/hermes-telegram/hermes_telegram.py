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

Subcommands: ``tui`` (the pane), ``startup`` (herdr startup hook: reopen the pane unless the user
closed it with /quit), ``open`` (herdr action).
"""
from __future__ import annotations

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
  /back                 leave the session (plain detach; the chat is not reset)
  /pending              pending approvals and questions in this session
  /approve [N] once     approve prompt N (default: the oldest) this one time
  /approve [N] session  approve for the rest of this session (typed confirmation)
  /approve [N] always   add to Hermes's permanent allowlist (typed confirmation)
  /deny [N]             deny prompt N
  /answer [N] TEXT      answer question N; use #K to pick choice K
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


def clean(text) -> str:
    """Terminal-safe text: escape sequences dropped, control and bidi characters shown as spaces."""
    if text is None:
        return ""
    if not isinstance(text, str):
        text = str(text)
    return _CTRL.sub(" ", _ANSI.sub("", text).replace("\t", "    ").replace("\r", ""))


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
            self.alive = False
            with self._lock:
                waiting, self._waiting = self._waiting, {}
            for waiter in waiting.values():
                waiter.put({"error": {"code": -1, "message": "connection_lost", "data": {"reason": "connection_lost"}}})
            self.on_close(why)

    def _send(self, obj):
        self.ws.send(json.dumps(obj, separators=(",", ":")))

    def request(self, method: str, params: dict, timeout: float = REQUEST_TIMEOUT_S):
        if not self.alive:
            raise GatewayError("connection_lost", "Not connected to Hermes")
        rid = next(self._ids)
        waiter: queue.Queue = queue.Queue(1)
        with self._lock:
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
# The pane
# ---------------------------------------------------------------------------------------------
class App:
    def __init__(self, connect, out=print, ask=input, isatty=None, state_dir=None, sleep=time.sleep):
        """``connect(on_event, on_close)`` returns a Connection-like object (``request``, ``close``,
        ``alive``). ``ask(prompt)`` reads a confirmation line; ``isatty()`` tells whether stdin and
        stdout are a real terminal."""
        self._connect, self.out, self.ask, self.sleep = connect, out, ask, sleep
        self.isatty = isatty or (lambda: sys.stdin.isatty() and sys.stdout.isatty())
        self.state_dir = state_dir
        self.answers = AnswerLog(state_dir)
        self.conn = None
        self.bridge = None  # status dict from herdr-bridge, or None when it is absent
        self.listing: list = []
        self.session_id = None
        self.title = ""
        self.subscription_id = None
        self.generation = 0
        self.replay_epoch = None
        self.last_seq = 0
        self.prompts: dict = {}  # prompt_id -> payload, in arrival order
        self.unsent: dict = {}  # submission_id -> text (kept for a retry after a reconnect)
        self.streaming = False
        self.mine: set = set()  # admission ids of replies sent from this pane
        self.last_user_row = 0  # newest user transcript row shown
        self.lock = threading.RLock()
        self.closing = False

    # ---- connection -------------------------------------------------------------------------
    def connect(self):
        self.conn = self._connect(self.on_event, self.on_close)
        self.bridge = None
        try:
            status = self.conn.request(BRIDGE_STATUS, {})
            if isinstance(status, dict) and status.get("outside_answers"):
                self.bridge = status
        except GatewayError:
            self.bridge = None
        return self.conn

    def ensure(self):
        if self.conn is not None and self.conn.alive:
            return self.conn
        self.reconnect()
        return self.conn

    def reconnect(self, attempts=5):
        delay = 1.0
        for attempt in range(attempts):
            try:
                self.connect()
                break
            except (GatewayError, OSError, subprocess.SubprocessError) as exc:
                self.out(f"! reconnect failed ({clean(str(exc))[:160]})")
                if attempt == attempts - 1:
                    raise GatewayError("connection_lost", "Hermes's gateway is unreachable; try /reconnect")
                self.sleep(delay)
                delay = min(delay * 2, 30)
        self.out("connected" + ("" if self.bridge else " (read and reply only: herdr-bridge plugin not found)"))
        if self.session_id:
            self._reattach()

    def on_close(self, why):
        if not self.closing:
            self.out(f"! connection to Hermes lost ({clean(why)[:120]}); it reconnects on your next command")

    # ---- listing and attach -----------------------------------------------------------------
    def list_sessions(self):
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
            self.out("No messaging sessions.")
            return rows
        for i, r in enumerate(rows, 1):
            name = clean(r.get("title") or r.get("preview") or "Untitled")[:50]
            last = clean(r.get("last_reply") or r.get("preview") or "")[:60]
            busy = " running" if r.get("running") else ""
            self.out(f"{i:>2}. [{clean(r.get('source'))}] {when(r.get('last_active_at') or r.get('started_at'))}"
                     f"{busy}  {name}" + (f"  - {last}" if last and last != name else ""))
        return rows

    def open(self, index: int):
        if not self.listing:
            self.list_sessions()
        if not 1 <= index <= len(self.listing):
            self.out("No such session; /list first.")
            return
        row = self.listing[index - 1]
        if self.session_id:
            self.back()
        sid = row.get("session_id") or row.get("id")
        snap = self.ensure().request("session.resume", {"session_id": sid, "display_projection": True}, timeout=60)
        with self.lock:
            self.session_id = snap.get("session_id") or sid
            self.title = clean(row.get("title") or row.get("preview") or "Untitled")[:50]
            self._adopt(snap)
        self.out(f"--- attached: [{clean(row.get('source'))}] {self.title} ---")
        rows = snap.get("display_messages") or snap.get("messages") or []
        for m in rows[-40:]:
            self._print_message(m)
        self.last_user_row = max([int(m.get("row_id") or 0) for m in rows if isinstance(m, dict)
                                  and m.get("role") == "user"] + [0])
        if snap.get("running"):
            self.out("(a turn is running)")
        self.show_pending()

    def _adopt(self, snap):
        self.subscription_id = snap.get("subscription_id")
        self.generation = int(snap.get("execution_generation") or 0)
        self.replay_epoch = snap.get("replay_epoch")
        self.last_seq = int(snap.get("last_sequence") or 0)
        self.prompts = {p["prompt_id"]: p for p in snap.get("prompts") or [] if isinstance(p, dict) and p.get("prompt_id")}

    def _reattach(self):
        """After a reconnect: resubscribe (``session.resume`` without the transcript), then replay what
        was missed with ``session.events.since`` from the old cursor."""
        old_epoch, old_seq = self.replay_epoch, self.last_seq
        snap = self.conn.request("session.resume", {"session_id": self.session_id, "omit_messages": True}, timeout=60)
        since = None
        try:
            params = {"session_id": self.session_id, "last_sequence": old_seq}
            if old_epoch is not None:
                params["replay_epoch"] = old_epoch
            since = self.conn.request("session.events.since", params)
        except GatewayError:
            since = None
        with self.lock:
            prompts_before = set(self.prompts)
            self._adopt(snap)
        if since and not since.get("snapshot_required"):
            self.last_seq = old_seq
            for ev in since.get("events") or []:
                self.on_event(ev, replay=True)
            self.last_seq = max(self.last_seq, int(snap.get("last_sequence") or 0))
        else:
            self.out("(history moved on while disconnected; /back and /open again for the full transcript)")
        self.out(f"--- reattached: {self.title} ---")
        if set(self.prompts) - prompts_before:
            self.show_pending()
        self._retry_unsent()

    def back(self):
        if not self.session_id:
            self.out("Not attached.")
            return
        sid, sub = self.session_id, self.subscription_id
        with self.lock:
            self.session_id, self.subscription_id, self.prompts = None, None, {}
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
            if params.get("session_id") not in (None, self.session_id) or not self.session_id:
                return
            seq = params.get("seq")
            if isinstance(seq, int):
                if seq <= self.last_seq:
                    return  # already shown (a replay overlapping the live stream)
                self.last_seq = seq
            if params.get("replay_epoch"):
                self.replay_epoch = params["replay_epoch"]
            gen = params.get("execution_generation")
            if isinstance(gen, int):
                self.generation = gen
            kind = params.get("type")
            payload = params.get("payload") if isinstance(params.get("payload"), dict) else {}
            if kind in ("approval.request", "clarify.request"):
                if payload.get("prompt_id"):
                    self.prompts[payload["prompt_id"]] = payload
                    self._end_stream()
                    self._show_prompt(list(self.prompts).index(payload["prompt_id"]) + 1, payload)
            elif kind in ("approval.settled", "clarify.settled"):
                if self.prompts.pop(payload.get("prompt_id"), None) is not None:
                    self._end_stream()
                    self.out("(a pending prompt was settled)")
            elif kind == "message.start":
                self._end_stream()
                if params.get("admission_id") not in self.mine and not replay:
                    # A turn someone else started (a Telegram message): the event stream carries no
                    # user text, so read the newest user row off the transcript, off this thread.
                    threading.Thread(target=self._show_incoming_user, args=(self.session_id,),
                                     daemon=True).start()
            elif kind == "message.delta":
                text = clean(payload.get("text"))
                if text:
                    if not self.streaming:
                        self.out("hermes> ", end="")
                        self.streaming = True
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
            elif kind == "session.replay_gap":
                self._end_stream()
                self.out("(missed events; /back and /open again to refresh)")

    def _show_incoming_user(self, sid):
        conn = self.conn
        if conn is None or not conn.alive or not sid:
            return
        try:
            result = conn.request("session.transcript", {"session_id": sid, "order": "latest", "limit": 6}) or {}
        except GatewayError:
            return
        rows = [r for r in result.get("rows") or [] if isinstance(r, dict) and r.get("role") == "user"
                and r.get("display_kind") != "hidden"]
        rows.sort(key=lambda r: int(r.get("row_id") or 0))
        with self.lock:
            if sid != self.session_id:
                return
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
        if not isinstance(m, dict) or m.get("display_kind") == "hidden":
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
        return isinstance(command, str) and 0 < len(command) <= MAX_COMMAND_SHOWN

    def _show_prompt(self, n, p):
        if p.get("kind") == "approval":
            self.out(f"== approval #{n} ==")
            command = clean(p.get("command"))
            if self.command_whole(p):
                self.out("command (redacted by Hermes, shown in full):")
                for line in command.split("\n"):
                    self.out(f"  | {line}")
            else:
                self.out(f"command: (too long or empty to show in full; deny only)  {command[:400]}")
            if p.get("description"):
                self.out(f"reason: {clean(p.get('description'))}")
            choices = self.allowed_choices(p)
            self.out("choices: " + ", ".join(choices) + "   (/approve [N] CHOICE, /deny [N])")
        else:
            self.out(f"== question #{n} ==")
            self.out(clean(p.get("question")))
            for i, c in enumerate(p.get("choices") or [], 1):
                self.out(f"  #{i} {clean(c)}")
            self.out("(/answer [N] TEXT or #K, /skip [N])")
        ok, why = self.can_answer()
        if not ok:
            self.out(f"({why})")

    def allowed_choices(self, p) -> list:
        offered = [c for c in (p.get("choices") or []) if c in ("once", "session", "always", "deny")]
        if not self.command_whole(p):
            return ["deny"]
        return offered or ["deny"]

    def show_pending(self):
        if not self.prompts:
            self.out("No pending approvals or questions.")
            return
        for n, p in enumerate(list(self.prompts.values()), 1):
            self._show_prompt(n, p)

    def _pick(self, kind, index):
        items = [p for p in self.prompts.values()]
        if index is None:
            match = [p for p in items if p.get("kind") == kind]
            return match[0] if match else None
        if 1 <= index <= len(items) and items[index - 1].get("kind") == kind:
            return items[index - 1]
        return None

    def _respond(self, kind, payload, choice, params):
        """Mark with herdr-bridge, answer with the canonical verb, unmark if it did not land."""
        method = "approval.respond" if kind == "approval" else "clarify.respond"
        conn = self.ensure()
        mark = {"session_id": self.session_id, "kind": kind, "choice": choice, "surface": SURFACE}
        try:
            conn.request(BRIDGE_MARK, mark)
        except GatewayError as exc:
            self.out(f"! herdr-bridge refused the mark ({clean(exc.reason)}); nothing was answered")
            return "refused"
        gen = payload.get("execution_generation", self.generation)
        try:
            result = conn.request(method, {"session_id": self.session_id, "execution_generation": gen,
                                           "prompt_id": payload["prompt_id"], **params}) or {}
            status = result.get("status") or "resolved"
        except GatewayError as exc:
            status = exc.reason
        if status != "resolved":
            try:
                conn.request(BRIDGE_UNMARK, mark)
            except GatewayError:
                pass
        with self.lock:
            if status in ("resolved", "already_resolved", "stale_generation"):
                self.prompts.pop(payload["prompt_id"], None)
        self.answers.write(kind=kind, choice=choice, status=status)
        if status == "resolved":
            self.out(f"{kind} answered: {choice}")
        elif status in ("already_resolved", "stale_generation"):
            self.out(f"(already answered elsewhere; nothing was sent: {status})")
        else:
            self.out(f"! {kind} not answered: {clean(status)}")
        return status

    def approve(self, index, choice):
        ok, why = self.can_answer()
        if not ok:
            self.out(why)
            return "refused"
        p = self._pick("approval", index)
        if p is None:
            self.out("No such pending approval; /pending.")
            return "none"
        if choice not in self.allowed_choices(p):
            self.out(f"'{choice}' is not offered for this approval"
                     + ("" if self.command_whole(p) else " (the whole command is not shown: deny only)"))
            return "refused"
        if choice == "session":
            phrase, what = CONFIRM_SESSION, ("This approves this kind of command for the rest of this "
                                             "Telegram session, without asking again.")
        elif choice == "always":
            phrase, what = CONFIRM_ALWAYS, ("This adds this kind of command to Hermes's permanent allowlist: "
                                            "it will run without asking in every session, from now on.")
        else:
            phrase = None
        if phrase:
            self.out(what)
            typed = self.ask(f"Type '{phrase}' to confirm: ")
            if (typed or "").strip().lower() != phrase:
                self.out("Not confirmed; nothing was sent.")
                return "unconfirmed"
        return self._respond("approval", p, choice, {"choice": choice})

    def deny(self, index):
        ok, why = self.can_answer()
        if not ok:
            self.out(why)
            return "refused"
        p = self._pick("approval", index)
        if p is None:
            self.out("No such pending approval; /pending.")
            return "none"
        return self._respond("approval", p, "deny", {"choice": "deny"})

    def answer(self, index, text, skip=False):
        ok, why = self.can_answer()
        if not ok:
            self.out(why)
            return "refused"
        p = self._pick("clarify", index)
        if p is None:
            self.out("No such pending question; /pending.")
            return "none"
        if skip:
            return self._respond("clarify", p, "skip", {"answer": ""})
        text = (text or "").strip()
        m = re.fullmatch(r"#(\d+)", text)
        choices = p.get("choices") or []
        if m:
            k = int(m.group(1))
            if not 1 <= k <= len(choices):
                self.out("No such choice.")
                return "none"
            text = str(choices[k - 1])
        if not text:
            self.out("Empty answer; use /skip to skip.")
            return "none"
        return self._respond("clarify", p, "answer", {"answer": text})

    # ---- replies ----------------------------------------------------------------------------
    def reply(self, text):
        if not self.session_id:
            self.out("Not attached; /list then /open N.")
            return None
        submission = str(uuid.uuid4())
        self.unsent[submission] = text
        return self._submit(submission, text)

    def _submit(self, submission, text, conn=None):
        conn = conn or self.ensure()
        try:
            receipt = conn.request("prompt.submit", {"session_id": self.session_id, "text": text,
                                                     "submission_id": submission}, timeout=60) or {}
        except GatewayError as exc:
            if exc.reason == "admission_conflict":
                self.unsent.pop(submission, None)
                self.out("(already sent)")
                return "duplicate"
            if exc.reason in ("connection_lost", "timeout"):
                self.out("! not confirmed yet; it is retried with the same id after the reconnect")
                return "pending"
            self.unsent.pop(submission, None)
            self.out(f"! not sent: {clean(exc.reason)}")
            return exc.reason
        self.unsent.pop(submission, None)
        status = receipt.get("status")
        if receipt.get("admission_id"):
            self.mine.add(receipt["admission_id"])
            try:
                again = conn.request("prompt.receipt", {"session_id": self.session_id,
                                                        "admission_id": receipt["admission_id"]}) or {}
                status = again.get("status") or status
            except GatewayError:
                pass
        self.out(f"Sent ({clean(status or 'queued')})")
        return status

    def _retry_unsent(self):
        """Resend replies whose receipt was lost, on the new connection, with their original
        ``submission_id`` (the owner deduplicates on it)."""
        for submission, text in list(self.unsent.items()):
            if self.conn is None or not self.conn.alive:
                return
            self._submit(submission, text, conn=self.conn)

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
        if args and args[0].isdigit() and cmd in ("/approve", "/deny", "/answer", "/skip"):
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
                self.closing = True
                self.conn.close()
                self.closing = False
            self.reconnect()
        elif cmd in ("/quit", "/exit"):
            return False
        else:
            self.out("Unknown command; /help")
        return True

    def shutdown(self):
        self.closing = True
        if self.session_id:
            self.back()
        if self.conn is not None:
            self.conn.close()


def _state_dir():
    return os.environ.get("HERDR_PLUGIN_STATE_DIR") or os.path.join(
        os.path.expanduser("~"), ".local", "state", "herdr-hermes-telegram")


def _flag_path(name):
    return os.path.join(_state_dir(), name)


def run_tui(stdin=sys.stdin) -> int:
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
        app.list_sessions()
    except GatewayError as exc:
        out(f"! {clean(str(exc))}")
    try:
        while True:
            try:
                line = input("> " if not app.session_id else f"{app.title[:20]}> ")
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
    exe = shutil.which("herdr") or "herdr"
    return subprocess.run([exe, *args], capture_output=True, text=True, timeout=timeout, stdin=subprocess.DEVNULL)


def pane_is_open() -> bool:
    proc = _herdr("pane", "list")
    try:
        panes = json.loads(proc.stdout).get("result", {}).get("panes", [])
    except ValueError:
        return False
    return any(PANE_TITLE in (p.get(k) or "") for p in panes
               for k in ("terminal_title_stripped", "terminal_title", "title", "label"))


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
        return run_tui()
    if cmd == "startup":
        return run_startup()
    if cmd == "open":
        try:
            os.unlink(_flag_path("closed-by-user"))
        except OSError:
            pass
        return open_pane()
    sys.stderr.write("usage: hermes_telegram.py [tui|startup|open]\n")
    return 2


if __name__ == "__main__":
    sys.exit(main())
