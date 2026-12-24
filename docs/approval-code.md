# The code tool: commands and replies

A server's approval queue can ask for a 6-digit code before it takes an answer, and **Run as me** always does. HerdrDroid sets up the key behind these codes under **Plugins > Approval code**. This page is the contract between the app and the program on the server. The app brings one such program along, [user-totp](../plugins/approval-code/user-totp), and installs it as the [Approval code plugin](../plugins/approval-code/README.md). After that install the app opens the setup by itself if the server has no code yet. The install makes no key: the program makes it on the server when you go on with the setup. A server that already has a program of this kind keeps its own.

The app also brings an approval tool for a server that has none, the [Approval queue plugin](../plugins/approval-queue/README.md).

## The two programs

| Program | Usual name | What the app uses it for |
|---|---|---|
| Approval tool | `user-ask-queue` | Lists requests and takes answers. See [question-cards.md](question-cards.md). |
| Code tool | `user-totp` | Makes the key and says whether one is set up. |

The approval tool checks each code against the key of the code tool. `user-totp check` does that. **Run as me** uses the same command, also on a server without an approval tool. See [run-as-me.md](run-as-me.md).

The app finds both programs itself, and there is no name to set. It looks for the usual name, then for the same name without `user-`, in `~/.local/bin`, `~/bin`, `/usr/local/bin`, `/opt/homebrew/bin`, `/usr/bin` and `/bin`, in this order, and not through `PATH`. Then it looks for a program in `~/.local/bin` or `~/bin` whose name ends in `-ask-queue` or `-totp`.

## Rules

- Keys and codes go over standard input and standard output only, never in an argument, a file name, the environment or a log.
- A reply is one JSON object on standard output, with `"v": 1`. A problem is an exit code, with a sentence for people on standard error that holds no key and no code.
- A new key is not active until `confirm` got a right code for it.
- An active key is never shown again, and never replaced without a current code.
- Neither program trusts its caller's environment. It takes its home folder from the password database, not from `HOME` or `XDG_*`, and starts other programs by whole path, not through `PATH`. This also holds for the approval tool when it calls the code tool. Otherwise an agent could point them at a key of its own.
- A code is six ASCII digits. Anything else counts as a wrong code.
- `create`, `replace` and `confirm` refuse to run inside Herdr, tmux or screen, and outside an SSH login.

## Commands

| Command | Standard input | Reply with exit 0 |
|---|---|---|
| `status --json` | nothing | `{"v":1,"code":"none"}`, `{"v":1,"code":"pending"}`, or `{"v":1,"code":"set","id":"ID"}` |
| `create` | nothing | `{"v":1,"key":"KEY","id":"ID","expires":600}` |
| `confirm ID` | the first code from the new key | `{"v":1,"code":"set","id":"ID"}` |
| `replace` | a current code from the old key | the same as `create` |
| `check` | a current code | `{"v":1,"ok":true}` |

`KEY` is base32 without padding, 16 to 128 characters. Codes are the usual ones: SHA-1, 6 digits, 30 seconds. `ID` names the setup, is not secret, and has 1 to 64 letters, digits, `-` or `_`. `expires` is in seconds. A new `create` or `replace` ends an earlier setup that was not confirmed. The old key works until `confirm` succeeds.

The `id` in `status` is the one of the setup that made the active key. If the connection breaks during `confirm`, the app compares it to learn whether the new key is active.

| Exit | Meaning | What the app does |
|---|---|---|
| 0 | Done | Goes on |
| 2 | Unknown command | Says **Update the approval tool on the server** |
| 3 | The setup is over: too late, or a newer one was started. For `check`: no code is set up | Starts again, or says that no code is set up |
| 4 | `create`, but a code is already set up | Points to **Replace** |
| 5 | Not from this login | Says so |
| 7 | Wrong, old or used code | Asks for the next one |
| 9 | Too many wrong codes | Says to wait ten minutes |

Any other exit, or a reply that is not this JSON, counts as a tool that needs an update.

## What this does not stop

A program that runs as the same user on the server can read the key file, or start a login of its own. The checks stop an agent that calls the tool from its pane. They do not protect against a program that sets out to get around them. If you need that, run the tool and keep its key under another user.

## A lost phone

The app can't show the key again. Open a terminal on the server yourself and remove the key there, with `user-totp reset`. Then create a new one in the app.
