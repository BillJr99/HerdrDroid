# Board plugin

The Board plugin gives each Herdr server a Git-backed board. HerdrDroid uses the
server's existing SSH connection for reads and edits. The plugin does not make
model calls or require a network service of its own.

## Installation

Link the plugin directory with `herdr plugin link ./plugins/board`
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

HerdrDroid copies the files to `~/.local/share/herdrdroid/plugins/board`. To take the
plugin out by hand, back up the board and run `herdr plugin unlink herdrdroid.board`.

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

## Store format

Read and edit the store through `board.py`. This section describes the files so
that backup, inspection and tools that create a new store agree with the
plugin.

- **Layout.** The store directory holds a real `.git` directory (not a gitfile
  or a symlink) for a non-bare repository whose HEAD is a branch under
  `refs/heads/`. The working tree mirrors HEAD. The only tracked files are
  `cards/<id>.json`, one per live card, and `.receipts/`, which the plugin
  reserves for idempotency receipts. The untracked files `.board-id`,
  `.board.lock` (the write lock, taken with `flock`), `.board-mirror` (the
  checkout refresh marker: absent or `synced` means the checkout is up to date,
  `pending` means the next command refreshes it from HEAD) and `.board-freeze`
  (present while the store is frozen) belong to the plugin. Refs other than HEAD's branch
  are ignored.
- **Store identity.** `.board-id` holds 32 lowercase hexadecimal characters and
  a newline. `info` reports it as `store_id`. A new store gets a new identity;
  clients pass the value as `expected_store_id` to detect a replaced store.
- **Card file bytes.** Each card file is UTF-8 JSON with sorted keys, an indent
  of two spaces, non-ASCII characters written as is, and a trailing newline. A
  client that hashes a card's stored content, for example to bind a receipt to
  an exact version, depends on these bytes. Replies add `rev`, the last commit
  that changed the card, which is not stored in the file.
- **Card fields.** `id`, `title`, `status`, `owner`, `requested`, `created`,
  `updated`, `depends_on`, `waiting_on`, `links`, `next`, `goal`, `state`,
  `resume_notes`, `notes` and `extra`. Text fields default to `""`, list
  fields to `[]`, and `extra` to `{}`; `extra` keeps any other keys
  losslessly. A card created by the plugin also has `incarnation`, a random
  identifier; a card without one counts as incarnation `legacy`. A card created
  again under the ID of a removed card has `reincarnated: true`. Card IDs match
  `[a-z0-9][a-z0-9.-]{0,79}`. The statuses are `backlog`, `doing`, `review`,
  `waiting`, `waiting-on-user`, `blocked` and `done` (a card an older plugin stored as
  `todo` is read and counted as `backlog`, and is stored as `backlog` on its next
  edit). A client that still sends `todo` or `waiting-on-bill` gets the current status in the reply. `info` also returns `status_labels`, the display text per status (`waiting-on-user` is shown as "Needs User"); the stored and API values are unchanged.
- **Timestamps.** `created`, `updated` and each note's `at` are ISO 8601 with a
  UTC offset, with either seconds or microseconds. A note is exactly
  `{"at": ..., "by": ..., "text": ...}`.
- **Validation.** `get`, `list`, `changes` and `history` return stored cards
  that the write-time checks would refuse, such as an empty title or a list
  entry that is not a card ID. The status must still be one of the statuses
  above: `info` counts by status and fails on any other value, and `list`
  filters by these statuses by default. A write validates each field it sets,
  then checks the whole resulting card: the title must not be empty, and a
  `waiting` card must have `waiting_on` entries. A write that leaves a card in
  any other status clears its `waiting_on`. So a write to a stored card with an
  empty title is refused until the title is set.
- **Commits.** Every change is one commit. Subjects start with the actor,
  `<by>: ...`, which `history` reports as `by`. A removal is a commit that
  deletes the card file, and its subject ends with `[receipt:<hex>]`. Removed
  cards remain in the Git history.
- **History.** The history is linear. `history` follows Git's default log
  order, which matches commit order only for a linear history.
