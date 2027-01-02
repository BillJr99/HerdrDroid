# Approval code (herdr plugin)

This plugin puts the code tool, `user-totp`, on a server. The tool makes a key for your authenticator app and checks the
6-digit codes that the app shows. HerdrDroid uses it in two places:

- **Run as me** needs it. A command card runs its command with your own login only after a right code.
- An approval queue can ask it for a code before the queue takes your answer.

## Phone approvals

Pair a phone through Approval queue with a current code. The server issues two phone keys once and activates them after the phone proves it holds both. Replacing or resetting your authenticator key revokes all paired phones. A wrong signature counts toward the code lockout. A valid signature more than two minutes out of date returns exit 8 without counting a failure.

See the [phone approval contract](../../docs/approval-code.md#phone-approval-contract-version-1) for setup and removal.

## Install, update and remove

In the app, open **Plugins** in the menu, find **Approval code** and tap **Install** in the server's row. The app
shows what it will do and asks once. If the server has no code yet, the setup then opens by itself, with a QR code for your
authenticator app. If you close it, **Create** under the same row opens it again.

The app copies the files to `~/.local/share/herdrdroid/plugins/approval-code`, links the plugin in herdr, and makes one
link, `~/.local/bin/user-totp`, that points to the program. It never puts that link over a file or a link that is
already there.

**A server with an older code tool of its own.** The app says that an update is available, at the start and in the server's
row. **Update** puts this plugin's tool beside the older one, without a link, and uses it by its full path. The older file is
never changed, renamed or deleted, and it stays in use until the new tool has a key. The app then offers a key: the one of
another server, the one in a key file that you name, or a new one. A tool of your own that is as new as this one stays the
one in use, and nothing is installed.

If you say **Not now**, **Run as me** still works with an older tool that prints its status in two plain lines and takes the
code only as an argument. The code is then in the server's process list for a moment. It works only once.

**A known limit.** The [Approval queue plugin](../approval-queue/README.md) looks for the code tool by its name in the usual
folders. If it finds an older tool there that has no JSON replies, it takes no answers. Nothing is approved by mistake. The app
says so in that server's lines. It ends when the older tool is updated or removed by you.

**Remove** takes the plugin out of herdr and deletes the link, if it is still the one that the app made. After that,
**Remove leftovers** deletes the program folder. Your key stays, so a later install goes on with the same codes. To
forget the key, run `user-totp reset` in a terminal on the server before you remove the plugin.

By hand, copy this folder to the server. Then, in the copy:

```sh
chmod 755 user-totp
herdr plugin link "$PWD"
mkdir -p ~/.local/bin && ln -s "$PWD/user-totp" ~/.local/bin/user-totp
```

`ln` stops if the name is taken. To undo it, run `herdr plugin unlink herdrdroid.approval-code` and delete the link.

## What it needs

- herdr 0.9.5 or newer
- Python 3 at `/usr/bin/python3`, standard library only
- `ps` at `/usr/bin/ps` or `/bin/ps`

## What it saves

The key is made on the server while you set up a code, or copied from another server of yours. The install makes none. No key comes with the app or the repository. It is kept in
`~/.local/state/user-totp`, a folder that only your user can open (mode 0700), in `state.json` (mode 0600), with the
times of recent wrong codes and the codes that were used. The tool refuses a key file that is a link, belongs to someone
else or can be read by other users. In that case, make it private again with `chmod 600`, or replace the key if somebody
may have read it.

## One key on several servers

A server without a code can take the key of another server, so that one entry in your authenticator app works on both. In
the app, tap **Use the code from** the other one at the new server, or **Copy this code to another server** at the one that
has it. Then type a current code of the server that has the key. Without it, the key does not leave that server. Wrong codes
count toward the lock of ten minutes, as they do everywhere else.

The new server checks the same code once, and only then does the key work there. If the code ran out on the way, the app
asks for the next one.

The key goes from one server to the phone and on to the other, over the SSH connections that the app has already, on
standard input and output. It is on the phone only in memory and only for that moment. A server that already has a code
takes no other key. Both servers need version 1.1.0 of this plugin. If the server with the key has a code tool of its own,
the app can read the key from a file there that you name, and checks your code itself before it sends anything.
If you stop, the app has the new server forget the key. If the connection is gone by then, the unconfirmed key can't be
used after ten minutes, and the tool deletes it the next time the app asks for its state.

Know what you share:

- **One stolen key opens every server that has it.** With a key of its own, each server stands alone.
- **A code is used up on one server only.** Somebody who sees the code you typed for one server can still use it on
  another one that shares the key, until the code runs out. That is about 30 seconds, and up to 60 with the time that the
  tool allows for clocks that differ.
- **Replace** changes the key on one server. The others keep the old one.

If you don't want that, create a new code for each server.

## Commands

[docs/approval-code.md](../../docs/approval-code.md) lists the commands, replies and exit codes. Keys and codes travel on
standard input and output only, never in an argument. A code works once. Five wrong codes in ten minutes close the tool
for ten minutes.

`info` is for the plugin's own check. It names the plugin and reads nothing.

## What it does not stop

`create`, `replace`, `confirm`, `export`, `import` and `forget` refuse to run inside Herdr, tmux or screen, and without an SSH login. That stops an
agent that calls them from its pane. It does not stop a program that runs as your user and sets out to get around the
tool. Such a program can:

- read the key file and work out codes itself,
- replace the program or its link, and see the codes you type,
- give five wrong codes and so lock the tool for ten minutes, again and again,
- open an SSH login of its own, if it can use one of your SSH keys.

If you need protection from that, run the tool and keep its key under another user.

## Tests

```sh
python3 -I -B plugins/approval-code/tests/test_user_totp.py
```

The tool takes your home folder from the password database, and no variable, argument or file changes that. The tests load
the program as a Python module and replace its `home()` function in memory with a temporary folder. A normal caller
starts the program and can't do that.
