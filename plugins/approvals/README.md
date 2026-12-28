# Approvals (herdr plugin)

This plugin connects HerdrDroid to a server's approval queue: a tool on the server where an agent
files a command that needs your yes or no, and then goes on with other work. The plugin helps in three ways.

- It tells the app that the queue changed, so a new request shows at once. Without the plugin the
  app reads the queue every few seconds while you look at it, and once a minute otherwise.
- It sends several answers at once with one code from your authenticator, on a server where the app
  cannot give the queue tool a code itself.

- It prepares a request for advice from the coordinator on that server.

## Ask the coordinator for a recommendation

On the app's **Coordinator** screen you choose for each server: **Always** (the default), **Only when
the coordinator isn't busy**, or **Never**. With a coordinator set in `~/.herdrdroid/coordinator.json`,
the app waits while that pane has a question, a draft or a hold. With **Always** it also asks a Claude Code
that is working; any other coordinator is asked when it is idle. For a batch that includes the coordinator's own
request, the phone prepares one notice for the whole group and labels that request. The phone groups open requests and
sends each id and digest once. It can retry while the request waits. You can answer at any time.

Since HerdrDroid 2.3.1 the setting also covers questions in chat and **Waiting on you**. The app groups questions that stay open for 20 seconds. It includes the choices and a short excerpt from the message. You can still answer while the coordinator considers them. See [Coordinator recommendations](../../docs/question-cards.md#coordinator-recommendations) for privacy settings and the reply format.

The notice includes the asking agent, folder, reason and command as the queue displays it,
with masking intact. The app treats the fenced command as data. It asks the coordinator to
recommend no if anything is hidden or unclear, and never to run the command or answer for you.

The coordinator can write `~/.local/share/user-suggestions/coordinator/ID.json` with
`{"v":1,"id":"ID","digest":"DIGEST","answer":"no","reason":"One sentence.","by":"name"}`.
The app prefers a matching recommendation there to one in `~/.local/share/user-suggestions/ID.json`.
It cannot verify the writer. Both suggestions follow the same rules. The card marks a suggested
choice when allowed. It leaves Approve unmarked for a hidden, shortened or irreversible command.
You can change the choice. The app never sends an answer without your tap.

The plugin also turns on a notice in the app, **Tell agents how you answer**. The app then tells each agent on
that server to use its question tool when it asks you something. This part works on a server without
an approval queue too. There it is all that the plugin gives you.

The app does not need the plugin to show requests or to answer them. It reads the queue and sends
your answers over its own SSH login wherever that works.

## The plugin decides nothing

Any program on the server can start a herdr plugin, an agent included. A call that reaches this
plugin therefore proves nothing about who made it. For that reason:

- An answer always needs a one-time code. The plugin passes it to the server's approval tool, and
  only that tool checks it. Without a code the plugin does not start the tool to answer.
- The code travels on standard input. It is not an argument, because arguments show in the process
  list and in herdr's command log. The plugin does not store it, print it or try it twice.
- `wait` returns only a fingerprint of the queue and suggestion file changes.
- `advice` takes `{"items":[{"id","digest"}]}` and returns the coordinator, matching open items
  and a notice for the app to deliver. The plugin never writes suggestions or sends notices.
- Each answer names the request and the digest of its text. The tool refuses a request that
  changed since you read it, and the others still go through.
- herdr itself can start only `info`, which reports whether the server has an approval tool.

## What it needs

- herdr 0.9.5 or newer
- Python 3, standard library only
- an approval tool, as described below, for everything about approval requests

## Install, update and remove

In the app, open **Plugins** in the menu, find **Approvals** and tap **Install** in the
server's row. The app shows what it will run and asks once. After an update of the app, the
button says **Update** when the app has a newer copy. **Remove** unlinks the plugin and leaves its
files on the server.

By hand, copy this folder to the server and link it:

```sh
herdr plugin link /path/to/approvals
herdr plugin list --json      # herdrdroid.approvals must be there and enabled
```

To update by hand, replace the files in that folder. To remove the plugin, run
`herdr plugin unlink herdrdroid.approvals`.

## The approval tool

The plugin looks for `user-ask-queue` in the folders named below, then for `ask-queue` in the same
places, and then for a program in `~/.local/bin` or `~/bin` whose name ends in `-ask-queue`. It starts the tool in two ways:

| Call | Standard input | What the tool must do |
|---|---|---|
| `list --json` | nothing | Print `{"items": [{"id", "status", "digest"}, ...]}` |
| `answer - yes ID:DIGEST ... no ID:DIGEST ...` | the code | Check the code once, answer each request whose digest still matches, print `ID approved: ...` or `ID denied: ...` for each on standard output and `NOT answered: ID ...` on standard error. Exit 7 when it does not accept the code |

If your tool has another name, set it for the server in the app. The plugin then starts that one and
no other. A tool that takes other arguments needs a small script in front of it.

The caller's environment does not choose the tool, because the tool gets your code. The plugin takes
your home folder from the account and not from `HOME`. It searches fixed folders and not the `PATH`:
`~/.local/bin`, `~/bin`, `/usr/local/bin`, `/opt/homebrew/bin`, `/usr/bin` and `/bin`. The tool starts
with that home folder and those folders as its `PATH`, and without variables that load other code.

## Commands

The app runs `approvals.py` over its SSH session. Each command reads one JSON object on standard
input and writes one on standard output: `{"ok": true, ...}`, or
`{"ok": false, "error": {"code", "message"}}` with exit code 2.

- `info` returns the interface version (1), the plugin id, and `tool`: whether there is an approval
  tool.
- `wait` takes `{"mark", "seconds"}`. It returns `{"mark", "changed"}` when the queue no longer
  matches the mark, or after that many seconds, at most 50. Without a mark it returns at once.
- `answer` takes `{"code", "answers": [{"id", "digest", "approve"}]}` with 1 to 50 answers. It
  returns one result for each: `approved`, `denied`, `refused` with the tool's words, or `unknown`
  when the tool said nothing about it. Read the list again before you repeat an `unknown` one.

`advice`, `wait` and `answer` also take `"tool"`: the name or path that you set for this server in the app. No
other tool is tried when it is not there.

The error codes are `code_needed`, `code_refused`, `bad_request`, `no_tool`,
`unavailable` and `tool`.

## Tests

```sh
cd plugins/approvals/tests && python3 -I -B -m unittest discover -s . -p 'test_*.py'
```

The tests use an invented approval tool in a temporary folder. They need only the standard library.
