# Run as me: commands and replies

Since 2.3.0 a command card can run its command with your own login, outside the agent. You type a 6-digit code on the form first, and the server checks it. This page describes how the app and the server do that.

It is off until you turn it on for a server, under **Plugins > Approval code**. It needs the server's code tool with a code set up (see [approval-code.md](approval-code.md)) and `python3`.

## One request, one program

The app opens one SSH channel without a terminal and starts `python3` with a short loader on the command line. The loader is the same for every run. Everything else goes over standard input:

1. The program, [run_as_me.py](../app/src/main/assets/run_as_me.py), in base64 on one line. Nothing is installed or left on the server.
2. The request, one line of JSON: `{"v":1,"code":"...","tool":"/path","folder":"/path","steps":[...]}`.
3. Later, `go` to start the next command and `stop` to end the running one.

Each step is `{"line":"the command"}`. For a command that runs a script file it is `{"line":"...","script":"what the file held on the form"}`.

A server can have an older code tool of its own that prints its status in two plain lines and takes the code only as an argument. The request then has `"plain":true`. The program runs `TOOL check CODE` once for each code you type and goes on only if the tool ends with exit 0 and prints exactly `PASS`. For that moment the code is in the server's process list, where other users of that server may see it. It works only once.

For every other tool, the program runs `TOOL check` and writes the code to its standard input. It goes on only if the tool ends with exit 0 and replies with `{"v":1,"ok":true}`. Then the same process starts the first command, so nothing can come between the check and the start. The command goes to your login shell as one argument, with every byte as the form showed it. On a server that shows process arguments to all users, others can see the command while it runs, as with any command. They can't see the code, except in the moment described above.

## Replies

Each reply is one JSON object on its own line.

| Reply | Meaning |
|---|---|
| `{"no":"code","exit":7}` | The tool refused the code, with its exit code. Nothing ran. |
| `{"no":"tool"}`, `{"no":"folder"}`, `{"no":"request"}` | The tool did not answer, the folder is gone, or the request was not whole. Nothing ran. |
| `{"ok":true}` | The code was right. The first command starts. |
| `{"out":"text"}` | Output and errors of the running command. |
| `{"waits":true}` | The command waits for something to be typed. Known on Linux only, on x86-64 and 64-bit ARM. |
| `{"quiet":20}` | Nothing was printed for 20 seconds. |
| `{"cut":true}` | Part of a very long output was left out. |
| `{"exit":0}` | The command ended. `"stopped":true` is added after a stop. |

## Rules

- A command gets no terminal, and its input stays open and empty. The program never answers a question for you.
- Several commands share one code. Each runs in a new shell, and the next starts only after exit 0 and the app's `go`.
- If the link breaks, the running command finishes and no other starts. The app says that it may or may not have run, and never sends it again by itself.
- **Stop** ends the command and what it started in its process group. A program that moved itself to a session of its own goes on.
- The code is not in a file, the environment, a log, a reply or the app's saved state. It is in a command line only on a server with a plain code tool of its own.

## What this does not stop

- Someone who has your unlocked phone with your authenticator app on it has both parts. Lock the authenticator app, or keep it on another device.
- A program that already runs as your user on the server can replace the code tool, or run anything itself. The form shows which tool checks the code.
- Your code proves that you agreed, not that a command is safe. The form does not show other files and programs that the command calls.

The tests are in [tools/run-as-me](../tools/run-as-me). They use a made-up code tool.
