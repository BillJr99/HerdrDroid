"""herdr-bridge: outside answers for messaging-session prompts (herdr pane, HerdrDroid).

Registers, on the gateway that loads it:

- RPC ``plugin.herdr-bridge.status``: the presence gate. Outside clients offer approve and answer
  only when this call succeeds; otherwise they stay read and reply only.
- RPC ``plugin.herdr-bridge.mark`` / ``unmark``: an outside client says "the next answer of this
  kind in this session comes from me" just before ``approval.respond`` / ``clarify.respond``.
- hook ``post_approval_response`` and ``on_human_input_resolved``: consume a matching mark and post
  one short note in the originating chat ("Approved once from herdr").

The plugin answers nothing itself and widens no permission: the gateway's own verbs, their
generation fence and their subscriber check still decide every answer.
"""
from __future__ import annotations

import logging

try:  # loaded as a package by Hermes
    from .bridge import Bridge
except ImportError:  # loaded by path (tests, the validator's probe)
    from bridge import Bridge  # type: ignore[no-redef]

logger = logging.getLogger("hermes.plugins.herdr-bridge")


def register(ctx) -> None:
    def post(text: str) -> bool:
        handle = ctx.post_message(text)
        return bool(getattr(handle, "ok", False))

    bridge = Bridge(post=post, log=logger.info)
    ctx.register_rpc("status", bridge.rpc_status)
    ctx.register_rpc("mark", bridge.rpc_mark)
    ctx.register_rpc("unmark", bridge.rpc_unmark)
    ctx.register_hook("post_approval_response", bridge.on_post_approval_response)
    ctx.register_hook("on_human_input_resolved", bridge.on_human_input_resolved)
