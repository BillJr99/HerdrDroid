# Approval queue (herdr plugin)

This plugin puts an approval queue, `user-ask-queue`, on a server. An agent that needs your yes files a request and goes
on with other work. The request shows as a card under **Waiting on you** in HerdrDroid, and the agent reads your answer
from the queue. The program runs nothing and types into no pane: the agent runs its own command after your yes.

The queue gates nothing by itself. It is the place to ask. Your agent's permissions decide what it may do without asking.

## Phone approvals

With Approval code 1.2.0 and a current authenticator setup, each queue has its own identity. Pair each phone separately. The queue checks signed answers against that identity and the exact requests you saw. Every approval here requires the override key because the queue has no trusted policy classifier. You can still type a code. Use `phone-list --json` over SSH to check paired phones and `phone-remove -` with the phone and queue IDs to revoke a lost phone.

See the [phone approval contract](../../docs/approval-code.md#phone-approval-contract-version-1) for setup and removal.

## Install, update and remove

In the app, open **Plugins** in the menu, find **Approval queue** and tap **Install** in the server's row. The app
copies the files to `~/.local/share/herdrdroid/plugins/approval-queue`, links the plugin in herdr, and makes one link,
`~/.local/bin/user-ask-queue`, that points to the program. It never puts that link over a file or a link that is already
there. If the server has an approval queue of its own, the app uses that one, leaves it as it is and installs nothing.

**Remove** takes the plugin out of herdr and deletes the link, if it is still the one that the app made. The requests and
answers stay.

By hand, copy this folder to the server. Then, in the copy:

```sh
chmod 755 user-ask-queue
herdr plugin link "$PWD"
mkdir -p ~/.local/bin && ln -s "$PWD/user-ask-queue" ~/.local/bin/user-ask-queue
```

To undo it, run `herdr plugin unlink herdrdroid.approval-queue` and delete the link.

## For agents

Give the command on standard input, so that no shell reads it a second time:

```sh
user-ask-queue request --reason "Publishing needs your yes." --summary "Publishes release 1.2." --undo no --agent helper <<'END'
make publish
END
```

The reply is one line, such as `{"v": 1, "id": "Q-1a2b3c4d", "digest": "...", "expires": 1800000000}`. `--reason` is
needed. `--undo` is `yes`, `no` or `unknown`. `--minutes` sets how long the request waits, from 1 to 10080; without it
a request waits for a day. A command can be up to 64 KB, and up to 100 requests can be open.

```sh
user-ask-queue result Q-1a2b3c4d --wait 600
```

`result` prints the state and ends with 0 only when the request was approved. It ends with 20 while the request is open,
21 after a no and 22 when it expired. `--wait` waits up to that many seconds for an answer.

## For you

In the app, tap **Approve** or **Deny** on the card. In a terminal on the server:

```sh
user-ask-queue                    # what is waiting
user-ask-queue show ID            # one request with its whole command
user-ask-queue decide ID approve --digest DIGEST
user-ask-queue answer - yes ID:DIGEST no ID:DIGEST    # asks for your code
```

`show` and the list print the digest. The digest stands for the whole request: if anything in it changed after you saw
it, the answer is refused. A request that expired or has an answer takes no other one.

**Without a code.** `decide` answers only over an SSH login, outside Herdr, tmux and screen.

**With a code.** Once the [Approval code plugin](../approval-code/README.md), or another `user-totp`, has a code set up,
every yes needs a code. One code covers all the answers you send together: the app asks for it once, after **Send**, and
`answer` reads it once from standard input. The code is checked before anything is decided. If it is wrong, expired or
already used, nothing is answered. A request that changed in the meantime is left out and stays open, and the others go
through. In a terminal, `decide` asks for the code there and does not show it. Without a terminal, `decide` ends with 5
for a yes. A no lets nothing run, so it needs no code, only your own SSH login outside Herdr, tmux and screen. If the code tool is there but does not work, nothing can be
answered until it is put right or removed.

`list --json` has `"batch_code": true` when a code is set up, so the app knows that one code covers them all. It is true
as well when the code tool is there but does not work.

**Hidden parts.** A part of a command that looks like a password, token or key shows as `[masked]`. Such a request can't
be approved from the app's card. Approve it in a terminal, also the one that **Approve in a terminal** opens in the app.
When a code is set up, the terminal asks for it after your yes.
The hiding works from the shape of the text, so it does not find every secret. Don't put secrets in commands.

## Exit codes

| Exit | Meaning |
|---|---|
| 0 | Done. For `result`: approved |
| 1 | The queue or the code tool can't be used. Nothing was decided |
| 2 | Unknown command or a bad argument |
| 3 | The request changed, expired or is gone |
| 4 | It already has an answer |
| 5 | Not from this login, or a yes needs a code |
| 6 | A part is hidden: approve it in a terminal |
| 7 | The code was not accepted |
| 20, 21, 22 | `result` only: open, denied, expired |

`info` is for the plugin's own check. It names the plugin and reads nothing.

## What it needs

- herdr 0.9.5 or newer
- Python 3 at `/usr/bin/python3`, standard library only
- `ps` at `/usr/bin/ps` or `/bin/ps`

## What it saves

The requests are in `~/.local/state/user-ask-queue`, a folder that only your user can open (mode 0700), in `state.json`
(mode 0600). The file has each command as the agent gave it, hidden parts too, with the answers. A request is deleted a
week after it ended, or earlier when there are more than 400. The program refuses a folder or a file that is a link,
belongs to someone else or is open to other users. A code is never saved.

## What it does not stop

A program that runs as your user and sets out to get around the queue can do it. Such a program can:

- edit the file and mark a request approved,
- replace the queue, the code tool or their links,
- read the code tool's key and work out codes,
- open an SSH login of its own, if it can use one of your SSH keys, and answer without a code. With a code set up, it
  can still say no that way.

The login check also passes an agent that you start in a plain SSH login, outside Herdr, tmux and screen. Set up a code
to close that. If you need protection from a program that sets out to get around the queue, run it under another user.

## Tests

```sh
python3 -I -B plugins/approval-queue/tests/test_user_ask_queue.py
python3 -I -B plugins/approval-queue/tests/test_batch_code.py
```

The tests load the program as a Python module and replace its `home()` function in memory with a temporary folder. No
argument, variable or file changes that for a normal caller.
