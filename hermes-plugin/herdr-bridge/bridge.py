"""Pure logic of the herdr-bridge Hermes plugin (no Hermes imports, so it is testable alone).

An outside client (the herdr "Hermes Telegram" pane, HerdrDroid) answers a pending approval or
clarify question with the gateway's own ``approval.respond`` / ``clarify.respond`` verbs. Just
before that answer it calls this plugin's ``mark`` RPC, naming the session, the kind of prompt,
the choice and its own surface. When Hermes then fires ``post_approval_response`` (or
``on_human_input_resolved`` for a clarify question) for that session with the same choice, the
plugin consumes the mark and posts one short note into the originating chat.

The hook payload carries no actor (``tools/approval_gateway_wait.py`` builds it from the command,
the pattern keys, the session key and the surface only), so the mark is the only way a plugin can
tell an outside answer from a Telegram tap. A Telegram tap leaves no mark, so it never gets a note.

Attribution is best effort. The hook names neither the prompt nor who answered it, so a mark is
matched on session, kind and choice (any choice for a clarify question). A Telegram answer with the
same choice landing first, or a second prompt of the same kind in the same session, can consume a
mark meant for another prompt. The answer itself is never affected: only which chat note appears.
Clients pass a unique ``token`` with each mark so they can remove exactly that mark when their
answer did not land.

Notes never contain the command, its description, secrets or any id: only the fixed phrases below.
"""
from __future__ import annotations

import re
import threading
import time
from dataclasses import dataclass
from typing import Callable, Optional

PLUGIN_ID = "herdr-bridge"
INTERFACE_VERSION = 2  # 2: mark tokens (status says mark_tokens; mark echoes the token)
MARK_TTL_S = 15.0  # the loopback mark-to-respond window; a leaked mark expires fast
MAX_MARKS = 256

APPROVAL_CHOICES = ("once", "session", "always", "deny")
CLARIFY_CHOICES = ("answer", "skip")

# Only these labels ever reach a chat; anything else reads as "another app".
SURFACE_LABELS = {"herdr": "herdr", "herdrdroid": "HerdrDroid"}

_APPROVAL_NOTES = {
    "once": "Approved once from {surface}",
    "session": "Approved for this session from {surface}",
    "always": "Always approved from {surface}",
    "deny": "Denied from {surface}",
}
_CLARIFY_NOTES = {"answer": "Answered from {surface}", "skip": "Skipped from {surface}"}


def surface_label(raw) -> str:
    return SURFACE_LABELS.get(str(raw or "").strip().lower(), "another app")


def note_text(kind: str, choice: str, surface: str) -> Optional[str]:
    """The chat note for an outside answer, or None for a combination that gets no note."""
    table = _APPROVAL_NOTES if kind == "approval" else _CLARIFY_NOTES if kind == "clarify" else {}
    template = table.get(choice)
    return template.format(surface=surface_label(surface)) if template else None


@dataclass
class Mark:
    session_id: str
    kind: str
    choice: str
    surface: str
    created: float
    token: str = ""


class MarkStore:
    """Short-lived marks left by outside clients just before they answer. Thread-safe: the RPC runs
    on a gateway worker, the hooks on the agent thread."""

    def __init__(self, clock: Callable[[], float] = time.monotonic, ttl: float = MARK_TTL_S):
        self._clock, self._ttl = clock, ttl
        self._marks: list[Mark] = []
        self._lock = threading.Lock()

    def _prune(self) -> None:
        now = self._clock()
        self._marks = [m for m in self._marks if now - m.created <= self._ttl][-MAX_MARKS:]

    def add(self, session_id: str, kind: str, choice: str, surface: str, token: str = "") -> Mark:
        """Add a mark; with ``token``, atomically replace every earlier mark of that session with the
        same token (a retried mark), in the same lock acquisition as the append."""
        mark = Mark(session_id, kind, choice, surface, self._clock(), token)
        with self._lock:
            self._prune()
            if token:
                self._marks = [m for m in self._marks if not (m.token == token and m.session_id == session_id)]
            self._marks.append(mark)
        return mark

    def remove(self, session_id: str, kind: str, choice: str) -> bool:
        """Drop the newest matching mark (the client's answer was refused: already resolved, stale)."""
        with self._lock:
            for i in range(len(self._marks) - 1, -1, -1):
                m = self._marks[i]
                if (m.session_id, m.kind, m.choice) == (session_id, kind, choice):
                    del self._marks[i]
                    return True
        return False

    def remove_token(self, session_id: str, token: str) -> bool:
        """Drop every mark ``session_id`` made with ``token`` (its answer did not land, or the mark
        call's own outcome was unknown). Another session's mark with the same token is untouched."""
        if not token or not session_id:
            return False
        with self._lock:
            before = len(self._marks)
            self._marks = [m for m in self._marks if not (m.token == token and m.session_id == session_id)]
            return len(self._marks) != before

    def take(self, session_ids, kind: str, choice: Optional[str]) -> Optional[Mark]:
        """Consume the oldest fresh mark for any of ``session_ids`` with this kind and choice
        (``choice=None``: any choice of that kind)."""
        ids = {s for s in session_ids if s}
        if not ids:
            return None
        with self._lock:
            self._prune()
            for i, m in enumerate(self._marks):
                if m.session_id in ids and m.kind == kind and choice in (None, m.choice):
                    return self._marks.pop(i)
        return None

    def __len__(self) -> int:
        with self._lock:
            self._prune()
            return len(self._marks)


class RpcError(ValueError):
    """A refused RPC call; the gateway returns it to the caller as ``plugin_rpc_failed``."""


class Bridge:
    """What ``register(ctx)`` wires: two RPC handlers and two hook callbacks.

    ``post`` posts text into the conversation bound to the calling hook (``ctx.post_message``) and
    returns True on success. ``log`` gets one line per outside answer (no command, no ids)."""

    def __init__(self, post: Callable[[str], bool], log: Callable[[str], None] = lambda _l: None,
                 store: Optional[MarkStore] = None):
        self.post, self.log = post, log
        self.store = store if store is not None else MarkStore()

    # ---- RPC: plugin.herdr-bridge.status / mark / unmark -------------------------------------
    def rpc_status(self, params, *, session_id=None, **_kw) -> dict:
        """The presence gate: an outside client offers approve/answer only after this answers."""
        return {"plugin": PLUGIN_ID, "interface": INTERFACE_VERSION, "outside_answers": True,
                "mark_tokens": True, "chat_note": True, "card_settle": False,
                "approval_choices": list(APPROVAL_CHOICES)}

    def _mark_args(self, params, session_id):
        if not session_id or not isinstance(session_id, str):
            raise RpcError("session_id is required")
        kind = str((params or {}).get("kind") or "")
        choice = str((params or {}).get("choice") or "")
        if kind == "approval" and choice not in APPROVAL_CHOICES:
            raise RpcError("unknown approval choice")
        if kind == "clarify" and choice not in CLARIFY_CHOICES:
            raise RpcError("unknown clarify choice")
        if kind not in ("approval", "clarify"):
            raise RpcError("kind must be approval or clarify")
        return kind, choice, str((params or {}).get("surface") or "")

    @staticmethod
    def _token(params) -> str:
        token = (params or {}).get("token")
        if token is None:
            return ""
        if not isinstance(token, str) or not re.fullmatch(r"[0-9A-Za-z_-]{8,64}", token):
            raise RpcError("token must be 8-64 characters of [0-9A-Za-z_-]")
        return token

    def rpc_mark(self, params, *, session_id=None, **_kw) -> dict:
        kind, choice, surface = self._mark_args(params, session_id)
        token = self._token(params)
        self.store.add(session_id, kind, choice, surface, token)  # replaces a retried copy atomically
        return {"marked": True, "ttl_s": MARK_TTL_S, "token": token or None}

    def rpc_unmark(self, params, *, session_id=None, **_kw) -> dict:
        token = self._token(params)
        if token:
            if not session_id or not isinstance(session_id, str):
                raise RpcError("session_id is required")
            return {"removed": self.store.remove_token(session_id, token)}
        kind, choice, _surface = self._mark_args(params, session_id)
        return {"removed": self.store.remove(session_id, kind, choice)}

    # ---- hooks -------------------------------------------------------------------------------
    def _note(self, mark: Mark, kind: str, choice: str) -> bool:
        text = note_text(kind, choice, mark.surface)
        if not text:
            return False
        ok = False
        try:
            ok = bool(self.post(text))
        except Exception:  # a failed note must never disturb the approval flow
            ok = False
        self.log(f"outside {kind} {choice} from {surface_label(mark.surface)}: note {'posted' if ok else 'not posted'}")
        return ok

    def on_post_approval_response(self, **kw) -> None:
        if kw.get("surface") not in ("gateway", None) or kw.get("coalesced"):
            return  # CLI, smart approvals, MCP prompts and coalesced followers are not chat cards
        choice = str(kw.get("choice") or "")
        if choice not in APPROVAL_CHOICES:
            return  # timeout, cancelled, notify_failed: nobody answered from outside
        mark = self.store.take((kw.get("session_id"), kw.get("session_key")), "approval", choice)
        if mark is not None:
            self._note(mark, "approval", choice)

    def on_human_input_resolved(self, **kw) -> None:
        if kw.get("kind") != "clarify":
            return
        # The clarify tool reports one outcome for the whole wait (tools/clarify_tool.py:144-147):
        # submitted, cancelled, timed_out or undelivered. Only "submitted" is an answer, and it does
        # not say answered or skipped, so the mark (what the outside client sent) says which.
        if str(kw.get("outcome") or "") != "submitted":
            return
        mark = self.store.take((kw.get("session_id"), kw.get("session_key")), "clarify", None)
        if mark is not None:
            self._note(mark, "clarify", mark.choice)
