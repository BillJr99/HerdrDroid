# Writing a plugin

A plugin is a folder under `plugins/` with a `plugin.toml` manifest. The app ships a fixed
set of them, and a contribution becomes one of them the same way any other change does: a
pull request that a reviewer checks and the gate passes. There is no way to add a plugin by
URL, and no way to load one from outside this repository. That is deliberate, so a plugin
that can run a command is code this repository has already reviewed.

## The folder

```
plugins/<key>/
  plugin.toml          the manifest, required
  <one or more files>  listed in the manifest, each with its sha256
  README.md            what the plugin does, for people
  tests/               the plugin's own tests, optional
```

`<key>` is a short name of lower-case letters, digits and hyphens, and it is also the folder
name the app uses to find the plugin. Two plugins may not have the same `id` or the same
`name`; the repository check refuses that.

Every file in the folder must be listed in the manifest. The only exceptions are
`plugin.toml`, `README.md`, and the plugin's own tests folder, which the check skips. A file
that is not listed is a finding, because a plugin that ships a file the manifest does not pin
can change under a server that already installed it.

## The manifest

`plugin.toml` is a small fixed format. Unknown keys and sections are refused, so keep to the
list below. A string value is in double quotes; a list of strings is `["a", "b"]`.

Top-level keys:

| Key | Required | Values |
| --- | --- | --- |
| `id` | yes | `a.b.c`, lower-case letters, digits and hyphens only |
| `name` | yes | the title the app shows, any text |
| `version` | yes | three numbers, like `1.0.0` |
| `runs` | yes | `herdr` or `hermes` |
| `description` | yes | one sentence, what the plugin does |
| `min_herdr_version` | no | three numbers, the oldest app that runs it |
| `needs` | yes | a list from `python3`, `git`, `hermes`, `queue` |
| `better` | no | one of the same needs; what it can do without, but does less |
| `shows` | yes | where the app shows it, for example `the Coordinator screen` |
| `answers` | no | one of the files, the one that answers `info` |
| `home` | yes | where the app puts it, see below |

`home` is fixed by the `runs` value and the folder key, and the check compares it for you:

- `runs = "herdr"`: `.local/share/herdrdroid/plugins/<key>`
- `runs = "hermes"`: `.hermes/plugins/<key>`

`[lifecycle]` is also fixed by `runs`:

- `herdr`: `install = "link"`, `update = "relink"`, `remove = "unlink"`, `check = "info"`
- `hermes`: `install = "validate-enable"`, `update = "revalidate-enable"`,
  `remove = "disable"`, `check = "list"`

`[[files]]` has one row per shipped file:

```toml
[[files]]
path = "board.py"
sha256 = "384d024633e11f76e9322d5b4297dc42fc60d928a3d90b0432b1a3eadbabfe627"
```

`path` is a plain file name, no folders and no `..`. The sha256 is the SHA-256 of the file's
bytes, in lower-case hexadecimal.

`[[settings]]` declares an app switch the plugin turns on:

```toml
[[settings]]
key = "message-pause"
label = "Pause messages"
text = "Holds automatic messages for 15 minutes."
scope = "all"
```

`key` is one of `approval-notice` or `message-pause`. `scope` is `per-server` (the switch
belongs to one server) or `all` (one switch for the whole app).

`shipped.sha256` has the hash of every version of every shipped file, the READMEs too. A file on a server with one of these
hashes is the app's own, so an update replaces it and a removal deletes it without a question. Add a line for each changed file.

`needs` can name `python3`, `python3.12`, `usr-python3` (Python at `/usr/bin/python3`), `ps`, `git`, `hermes` and `queue`.
The app looks for them before an install and names a missing one on the plugin's row.

An action with the id `initialize` is the last step of a first install. It must be safe to run twice.

`[[links]]` puts a command in `~/.local/bin`, for a tool that the app or an agent starts by name:

```toml
[[links]]
name = "user-demo"
file = "user-demo"
```

Only a `herdr` plugin can have one. `name` is `user-` and then plain words of lower-case letters, digits and hyphens, so
it can never stand in for another program. `file` is one of the plugin's files, and it must answer `info` with exit code
0 without changing anything. The folder is fixed. The app makes a symbolic link to the file in the plugin's `home` as
the last step of an install. It never puts it over a file or a link that is not its own, and it installs nothing when the
server already has a program of that kind. **Remove** deletes the link only if it still points to the plugin's file.
What the program itself saves, such as a key, belongs outside the plugin's `home`, and the plugin's README says where.

`[[leaves]]` lists the folders and files the plugin leaves on a server, so a removal can
find them:

```toml
[[leaves]]
path = ".local/share/herdrdroid/plugins/board"
```

A leaf must be the plugin's own `home`, its own state folder
`.local/state/herdr/plugins/<id>/`, or `.local/state/herdr-<key>` for a Hermes plugin.

## A complete small example

```toml
id = "herdrdroid.demo"
name = "Demo"
version = "1.0.0"
runs = "herdr"
description = "Does the demo thing."
min_herdr_version = "0.9.5"
needs = ["python3"]
shows = "the demo place"
answers = "demo.py"
home = ".local/share/herdrdroid/plugins/demo"

[lifecycle]
install = "link"
update = "relink"
remove = "unlink"
check = "info"

[[files]]
path = "demo.py"
sha256 = "0000000000000000000000000000000000000000000000000000000000000000"
```

## Computing the checksums

SHA-256 of the file, lower-case, no file name in the output:

```sh
sha256sum plugins/demo/demo.py
```

On a Mac:

```sh
shasum -a 256 plugins/demo/demo.py
```

The number that follows the two spaces is the `sha256` value. Put it in the manifest next to
the file's `path`. The check refuses a file whose bytes no longer match, so recompute it
every time you edit the file.

## Testing

Run the repository checks, which now cover the plugin rules:

```sh
python3 -I tools/repo-checks/test_repo_checks.py
python3 -I tools/repo-checks/repo_checks.py --all
```

The first runs the checker's own tests, including the plugin folder rules. The second scans
the whole tree. A new plugin that follows this page passes both.

The app's reader has its own tests for the manifest, and `app/src/test/java/com/billmongan/herdrdroid/plugins/PluginList2233Test.kt`
checks that every folder in `plugins/` matches an entry in `AppPlugin`. Add your plugin to
that enum when you add the folder, or that test fails.

Test the script itself with a fresh directory, the way `plugins/board/README.md` does, so you
do not need a server:

```sh
python3 -I -B plugins/demo/demo.py --store ./test-demo info
```

## What the reviewer looks for

A plugin runs a program on your own login, where an approval queue may take a yes without a
code. So the reviewer reads the script with these questions in mind:

- **Network use.** A plugin that talks to a service of its own is a different conversation.
  Say so in the pull request and in the README.
- **Files written outside its own folders.** The plugin's leaves are its own home and state
  only. A write anywhere else is a finding.
- **Secrets.** No key, token or password in the manifest or the script, and no reading of a
  secret file to get one.
- **Commands built from text.** A command that takes a value from a message or a card and
  puts it in a shell line is a finding. Pass arguments as separate list items.
