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
