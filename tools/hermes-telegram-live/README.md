# Hermes Telegram live check

`live_check.py` runs the herdr "Hermes Telegram" pane and the herdr-bridge Hermes plugin against a
real `hermes gateway run`. It runs only inside a throwaway container, with a fresh Hermes home and
no real credentials. The gateway's real Telegram adapter is pointed at Hermes's own Bot API
stand-in (`tests/fakes/platforms`), and the model is Hermes's fake LLM
(`tests/fakes/fake_llm_provider.py`). The check prints one `PASS`/`FAIL` line per check and a
`SUMMARY` line.

Build context: a tarball `hermes-agent.tgz` of the Hermes checkout's tracked files (code only),
next to this `Dockerfile`. At run time, mount a folder at `/work` that holds `live_check.py`,
`pane/` (`hermes_telegram.py`, `wsclient.py`) and `herdr-bridge/` (`plugin.yaml`, `__init__.py`,
`bridge.py`).

```sh
docker build -t hermes-telegram-live:1 .
docker run --rm --network none -v "$PWD/work:/work:ro" hermes-telegram-live:1 python /work/live_check.py
docker rmi hermes-telegram-live:1
```

It covers:

- the presence gate, with the plugin loaded and with it disabled;
- `session.list` (live and stored scopes) and `session.resume` of the Telegram session;
- a reply with a receipt;
- approvals answered once, session, always and deny;
- clarify questions answered and skipped;
- a Telegram tap first (`stale_generation`);
- the chat notes;
- plain detach, with no stored close and no route reset;
- for contrast, detaches with `end_reason`;
- Hermes's own choice projection run over altered clarify labels;
- a multi-select answer decoded by Hermes as separate selections;
- a forced replay gap. While a flag file exists, the check lowers Hermes's per-viewer fanout backlog
  limit to 2, in the container's copy only (`patch_fanout_for_forced_gap`). It then stalls the
  pane's reader during a long streamed reply, so Hermes itself sends its native
  `session.replay_gap`. The pane must resubscribe and keep receiving events. While that refresh's
  `session.resume` reply is held in flight, the check switches the pane to a second Telegram chat.
  The late snapshot must be discarded and its subscription detached;
- JSON-looking free text on a multi-select question must reach the agent as one typed answer.
