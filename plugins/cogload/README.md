# Coordinator plugin

HerdrDroid runs `cogload.py` over the server's existing SSH connection and can install or update
the plugin directly from its **Coordinator** screen (**Install coordinator plugin** / **Update plugin**).
The plugin does not type into a pane and does not call a model.

To link manually from the repository root on each server:

`herdr plugin link ./plugins/cogload`

HerdrDroid copies the files to `~/.local/share/herdrdroid/plugins/cogload`. To take the plugin out by
hand, run `herdr plugin unlink herdrdroid.cogload`.

Then check for the enabled `herdrdroid.cogload` entry in `herdr plugin list --json`.

Each command reads one JSON object on stdin and writes one JSON object on stdout (`ok` true,
or `ok` false with `error.code` and `error.message`). `gate` is the exception: it prints
`hold` or `clear` and exits 0 only while a hold is active, so a nudge or a kickoff can skip
or wait without parsing JSON.

Commands:

- `info` reports interface version 1.
- `health` asks the server's pane-health tool for `--json` and keeps tab, model, reasoning,
  context, quota, skills, queued count, quota hold and stale. Anything else is dropped.
- `queue` asks the send tool for `--queue-status --json`. If that tool still prints its text
  report, the text is read instead. Message bodies are never returned. `cancel` takes `{"id"}`
  and `merge` takes `{"tab"}`.
- `needs` and `since` ask the board tool for `needs-user --json` and `since --json`.
  `{"mark": true}` on `since` marks the last look first.
- `decisions` returns the last records of the decisions log (time, quote, rule, section, card).
  A missing log is an empty list.
- `quiet` with `{"typing": true|false, "forced": true|false}` writes the typing hold.
  Forced stays on for 15 minutes after it is first turned on. Later writes do not move that start.
  A typing pulse lasts 20 seconds and is not kept alive by the forced switch.

The tools are `user-pane-health`, `user-pane-send.py` and `user-kanban.py`. The plugin looks in
`~/bin` and then on the PATH. When a tool with that name is not there, it takes one with another
prefix, such as `my-kanban.py`. To name a tool yourself, set `COGLOAD_HEALTH`, `COGLOAD_SEND` or
`COGLOAD_KANBAN` to its path in the environment of the herdr server.

Names are a short token. `copilot` is refused. Fields that look like a secret are blanked.
