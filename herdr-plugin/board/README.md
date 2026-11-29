# Board plugin

The Board plugin gives each Herdr server a Git-backed board. HerdrDroid uses the
server's existing SSH connection for reads and edits. The plugin does not make
model calls or require a network service of its own.

## Installation

Link the plugin directory with `herdr plugin link --enabled ./herdr-plugin/board`
and check for the enabled `herdrdroid.board` entry in `herdr plugin list --json`.
For a running Herdr server, invoke the initialization action once to make the
store available immediately.

```sh
herdr plugin action invoke initialize --plugin herdrdroid.board
```

The startup hook also initializes the store and records its location. Run
`board.py info` to verify the store before connecting the app. The store belongs
to the account that runs Herdr. Back it up before changing or removing the
plugin.

For development, use a fresh directory and pass `--store` before the command
name. This bypasses the installed plugin and its store.

```sh
printf '%s\n' '{"title":"Review draft","by":"editor","client_id":"example-1"}' |
  python3 -I -B board.py --store ./test-board create
printf '%s\n' '{"status":["backlog","doing","done"]}' |
  python3 -I -B board.py --store ./test-board list
```

## Interface

Send one JSON object on stdin. The command writes one JSON object to stdout and
returns nonzero on error. Success includes `ok: true` and the store `rev` (null
before its first commit). Errors include `ok: false` and an `error` object with
`code` and `message`.

- `info` returns the interface version, plugin version, persistent store identity
  and status counts. `locate` returns the plugin root and store directory.
- `list` returns card summaries. Filter by `status`, `owner` and `text`, and set
  `include_removed` to include removed cards. Pass back `next_cursor` as `cursor`
  to continue a list or history. Restart pagination after a stale-cursor error.
- `get` takes a card `id` and returns its fields, notes, dependents and history.
  `history` takes an optional `id` to limit the history to one card.
- `changes` and `wait` take `since_rev`. Reload the full list on `resync`.
  `wait` waits at most 25 seconds. It releases the store lock between checks.
- `create` takes card fields and `by`. Supply a stable `client_id` when delivery
  can be retried. `update` takes an `id`, `by`, `base_rev` and `set`.
  Conflicts return `current` and `base`; a missing base is null.
- `note` appends `text` to `id` with actor `by`. Notes do not conflict with
  other edits. `note` and `update` accept a stable `mutation_id` for retries with
  the same request. Refresh the card after replay to see later edits.
- `move` changes `status` for `id` with actor `by`. A waiting card requires
  `waiting_on` dependencies. `remove` requires a done card, its `id`, actor `by`
  and a hexadecimal digest `receipt`. Removed cards remain in Git history.
- `freeze` pauses writes during maintenance. `info` reports whether the store is
  frozen, and reads still work. A write refused with `error.code: "frozen"` applies
  no change. Keep the edit queued and retry it after `thaw` with the same
  idempotency key.

The store lock serializes writes. Each mutation commits the card and any retry
receipt together. Git HEAD is authoritative. If a write is interrupted before
refreshing the checkout, the next command rebuilds the tracked checkout from
HEAD. Idempotency receipts remain in Git for the life of the store so an
offline retry stays safe even after a long delay. Pass the `store_id` from `info` as `expected_store_id` on
subsequent reads and writes to avoid using a replacement store. Read or edit
the store through the CLI so every caller sees the same revisions.

## Import

Run `board.py --store <new-directory> import-kanban --from <source-copy>
--git-dir <source-git-directory>` against a copy of the source Git repository.
The importer replays history into an empty destination and verifies the
resulting cards against the source HEAD. Set `--source-timezone` to interpret
timestamps that lack an offset, if the source used a specific timezone.
