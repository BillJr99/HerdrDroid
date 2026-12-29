# Set up a Board

On a connected server, open the server menu and choose **Set up a board on this server**.
Review the destination in the confirmation dialog. Setup requires Herdr 0.9.5 or later,
Python 3.12, and Git. The app sends the bundled files over the existing SSH connection
and verifies their checksums.

The app checks the registration with `herdr plugin list --json`. After you confirm,
it calls `herdr plugin config-dir`. Herdr can create that directory or copy retained
settings into it. Setup stops if the returned directory contains data. That command
cannot distinguish an existing empty directory from one it just created.

Herdr provides the state directory when it starts the linked plugin. The plugin
checks that directory before it initializes the new board. It refuses existing data
unless it can verify that the same setup already began initializing that store.
The app verifies the store with the plugin's `locate` and `info` commands.

If setup stops, it reports the failed step and the cleanup result. Setup moves its
own files into a dedicated archive inside the directory from `herdr plugin config-dir`
and checks ownership before unlinking a registration. Herdr reports the state
directory only when the plugin runs, which can be too late for cleanup. If the
filesystem cannot move the files safely into the archive, setup reports that failure.
If unlink fails and ownership still matches, setup tries to disable the registration.
On the same connection, a confirmed retry can re-enable it after rechecking ownership.
Herdr settings and board data are preserved. A newly confirmed retry can resume
initialization if the saved setup files match the app's bundle and the Board can verify
ownership of any data it finds. If setup could not finish cleanup or verify the data,
review the server before retrying.

The app stops a setup that takes longer than its time limit, and a setup stopped that way
cannot clean up. If it had already put its files in place but Herdr was not using them yet,
the next try moves that folder to the same archive and starts again (2.2.20). A folder that
holds anything other than setup's own files is left alone, and setup stops.

## From the Board page (2.2.13)

The Board page lists each saved server without a board. Before it offers an action, the app runs a
read-only check (`board_setup.py probe`). The check reads `herdr plugin list --json` and the Board
state folder at `$XDG_STATE_HOME/herdr/plugins/herdrdroid.board` (by default under
`~/.local/state`). It never calls `herdr plugin config-dir`.

- **Install plugin and create board** runs the setup above. It stops early if a Board store already
  exists, so an existing board is never replaced.
- **Use existing board** (adopt) needs a store whose `.board-id` is a valid identity and whose Git
  repository passes `git fsck --connectivity-only`. Setup installs the plugin without the setup marker,
  so the plugin runs on that store as a hand-linked plugin would. It never writes, moves or
  reinitializes the store. After linking, setup checks that Herdr assigned the plugin this same store
  and that the store kept its identity. If a step fails, setup unlinks its own registration, moves its
  own plugin files into the archive and leaves the store as it was.
- **Create board** (initialize) is for a plugin that is already registered. It enables the plugin if
  it is disabled and runs the plugin's `initialize` action. If that fails, setup disables the plugin
  again, but only when setup enabled it.

Setup links the plugin with `herdr plugin link PATH`, with no option before the path. Some Herdr
0.9.5 builds reject an option in that position with "unknown option". Linking enables the plugin by
default, and setup enables it explicitly if Herdr left it disabled.

## Checking work before you start another agent

A board card can show why it is waiting, what would let it move and when to check again. Look for **Reason**, **Release criteria** and **Review due** on cards that supply these fields. **Done when** shows the check that confirms the work is complete.

When you create a temporary pane, you can ask for a backup if the selected agent is on hold. The phone checks the available agents and their shared quota groups. **Use** selects the suggested backup. **Create** checks it again before opening the pane.

If a working pane goes quiet, the phone checks for a missed update without sending another message. If a launch loses its connection, check the server before trying again. The open task form blocks a repeat while the result is uncertain. Leaving the run clears that protection for a single task. The phone also saves split job progress and refuses to start a recorded job a second time.
