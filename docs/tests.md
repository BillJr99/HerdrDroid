## Tests

- **Unit tests** (JUnit, with Robolectric for the Android parts) run in every build: the question parsers against real screens from every agent, the chat view, the usage parsers, the key migration and the kept-chat store interrupted at every step, the notification answer checks, SSH over a WebSocket against a local server, and more. `./gradlew testDebugUnitTest` runs them.
- **The screen library.** `app/src/test/resources/screens/<agent>/<version>/` holds agents' screens: question cards, error screens and fallback cases, each with an `.expect` file that says what the parsers must make of it (a card with these options, the fallback card, no card, or an error banner naming these errors). Each fixture says where it came from: captured live, taken from the agent program's own strings, or modelled on the agent's style. A new capture with no `.expect` file must parse as a real card if it looks like a question; `ScreenLibraryTest` lists every screen that doesn't, so a card that stops parsing after an agent update shows up.
- **Reader tests.** `tools/transcript-tests/` tests the log readers in `transcript.py` (for example Kiro's and Vibe's) on synthetic session stores: `python3 -I tools/transcript-tests/test_kiro_reader.py`. Muse Code's is `test_muse_reader.py`.
- **Undo to here.** `tools/checkpoint/` runs the checkpoint program on real temporary git repositories: `python3 -I tools/checkpoint/test_checkpoint.py`, and `test_checkpoint_secrets.py` for the files that must stay out.
- **Commit checks.** `tools/repo-checks/` checks for leaks and house style before each commit and in CI; see [Commit checks](#commit-checks).
- **End-to-end.** `tools/ws-test-server/` is a throwaway sshd behind a WebSocket bridge for the WebSocket test, and `tools/hc-e2e/` checks the herdr-core backend.
- **Emulator checks.** Each release is also checked by hand-scripted runs in an Android emulator against a herdr host whose panes run small stand-in agents that draw each agent's cards, errors and logs: upgrading over the previous release with saved data, answering cards and alerts, the terminal view, and the error banners.
- **Feature tour.** `tools/tour/` walks every screen of the real app on an emulator against made-up computers, and in other sizes and themes with Robolectric (`docs/tour.md`). The tour runs in parts of about the same time, spread over the parts by measured time in `TourTimes`, and `check_parts.py` proves after each run that every part ran and its checks are exactly those of the run the list came from: none missing, none double.

### Commit checks

`tools/repo-checks/repo_checks.py` (Python 3.10 or later, standard library only) checks what goes into the repository for leaks and house style: private network addresses, email addresses, home folder paths, private key headers, token-shaped strings, em dashes, README and `docs/` paths that do not exist, and files over their size budget. It runs in two places:

- **Before each commit**, as a git pre-commit hook on the staged content. Install it once per clone (every worktree of the clone shares it):

  ```bash
  sh tools/repo-checks/install-hook.sh                              # generic rules only
  sh tools/repo-checks/install-hook.sh --patterns /path/to/patterns  # plus your private patterns
  ```

  An existing pre-commit hook is kept and run first. A blocked commit lists each finding as `file:line: [rule/name]`, with any matched value masked. A branch without the script commits as before, with a note.
- **In CI**, as the `repo-checks` job of `.github/workflows/build.yml` on every pull request: the script's unit tests, then the generic rules over every tracked file.

**Private patterns** (your own host names, names and addresses) never go into the repository. Keep them in a local file, one regular expression per line (`NAME :: regex` names a pattern), and either link it with `--patterns`, save it as `repo-checks-patterns.txt` in the clone's `.git/info` folder, or name it in `REPO_CHECKS_PATTERNS`. CI has none, so it runs the generic rules only.

**The baseline.** `.repo-checks.json` holds what the checks accept, each entry with its reason: the captured agent screens (which keep upstream em dashes byte for byte), the test fixtures' fake keys, the licence's copyright name, a few README paths that refer to other trees, and the size budgets of the release APKs. Token and key findings are accepted only line by line, by a fingerprint of the file, rule and line text, never by a whole file. To accept a new finding, run

```bash
python3 -I tools/repo-checks/repo_checks.py --all --suggest
```

and copy the entry it prints into `allowlist`, with a reason. `--all` also reports fingerprints that no longer match anything. Run `python3 -I tools/repo-checks/repo_checks.py --all` for a full scan and `python3 -I tools/repo-checks/test_repo_checks.py` for its tests. `tools/repo-checks/README.md` lists every option.

### Tests that run two operations at once

The temporary tab test starts two processes together. Each fake Herdr command locks the shared state file while it reads and updates it. The two callers still compete for tab numbers. The Changes screen test holds the key store until the file appears. It leaves the screen’s 20-second deadline in place and gives the simulated key store a longer timeout.

### Running the tests in Docker

Two scripts in `tools/docker-test/` run the unit tests in a throwaway `eclipse-temurin:17-jdk` container, so a computer with Docker, git, bash and tar needs no JDK, Android SDK or Gradle of its own. The checkout must be a git working tree with at least one commit.

- `docker-test.sh` runs on your computer. It checks the cache and output paths, takes the run locks, makes a new output folder for the run, streams the committed tree (or, on request, your working tree's changes) into a `--rm` container with `git archive`, and prints the summary at the end. It exits with the run's status.
- `run.sh` runs inside the container, as your user rather than root. It unpacks the source, installs the Android SDK on first use, runs Gradle in the chosen mode, and writes the results to the run's output folder. Do not run it on your computer directly.

Run these commands from the repository root:

```
bash tools/docker-test/docker-test.sh compile                                          # compile check
bash tools/docker-test/docker-test.sh tests '*.ui.CardBodyTest'                       # one test class
bash tools/docker-test/docker-test.sh tests '*PanePrefetch*' '*CardBody*'              # several patterns
bash tools/docker-test/docker-test.sh full                                             # full suite and debug APK
HD_TEST_WORKTREE=1 bash tools/docker-test/docker-test.sh compile                       # include uncommitted edits
HD_TEST_MIRROR=1 bash tools/docker-test/docker-test.sh full                            # Robolectric jars from Google's mirror
```

A computer can opt out of these local runs: create `~/.herdrdroid-no-local-docker-test` and put a short note in it (for example, the command that runs the same tests on a build host). While that file exists, `docker-test.sh` prints it, prints that it did not run, and exits 3 before it touches Docker or takes a lock, so a local Gradle run cannot start on a computer that has turned it off. No environment variable overrides the marker.

**Modes.** `compile` compiles the app, unit-test and androidTest sources, which takes about two minutes once the cache is warm. `tests` runs the unit tests that match the Gradle `--tests` patterns, or all of them when no pattern is given. Each pattern is passed on as one argument, so quote a pattern with `*` in it. `full` is the default: it runs every unit test and then builds the debug APK.

**What the container sees.** The container gets the committed tree: the script runs `git archive HEAD`, which writes the files from git's own objects without reading the working tree, and leaves out `keystore/`, `release/` and `local.properties`. Uncommitted changes are not tested unless you ask. With `HD_TEST_WORKTREE=1` the script first builds a tree from your working tree's changes to tracked files (edits and deletions) in a separate index inside the run folder, and `HD_TEST_INCLUDE_UNTRACKED=1` also adds untracked files that git does not ignore. Git does that staging itself: it records a symlink as a link and never reads files through one, so a symlinked folder cannot bring in files from outside the checkout. The staging skips `keystore/`, `release/` and `local.properties` too, so git never reads those files or stores them in the repository. Your own index and stash are left alone, though git adds the new file contents to the repository's object store, as `git add` does. Ignore rules only filter untracked files: a file already tracked is sent even if `.gitignore` names it, unless it is in `keystore/`, `release/` or is `local.properties`. The signing key and `signing.properties` are ignored and not tracked, so they never reach the container, and the build points at an empty signing-key folder. The checkout is never mounted, and its files are never written. `run.sh` writes its own `local.properties` in its copy. Tests and the debug APK need no signing key.

**Where results land.** Each run gets a new folder, `run-<date>-<time>-<random>`, in `$HOME/.cache/herdrdroid-docker-test-runs` (or the folder named by `HD_TEST_OUT`). In the default folder only, a `latest` link points at the newest run; the script replaces `latest` only when it is your own symlink, and leaves anything else of that name alone. Nothing in a run's folder comes from an earlier run:

- `build.log`, Gradle's full output, ending with a line such as `exit=0 seconds=150`;
- `summary.txt`, the exit status, any setup or compile errors, the failing tests and the totals, which the script also prints at the end;
- `test-results/`, the JUnit XML for each test class that ran;
- the debug APK, in `full` mode only.

A run that Gradle passed must also leave what its mode promises: the test XML for `tests` and `full`, and the debug APK for `full`. If an export fails, the run fails with an `EXPORT:` line. If the summary cannot be written in full, the run fails and leaves no `summary.txt`. In both cases a Gradle failure keeps its own status. The script also fails when the run left no summary of its own. The unpacked source is removed from the run's folder at the end; set `HD_TEST_KEEP_SRC=1` to keep it. Old run folders stay until you delete them.

**The cache.** The Android SDK, Gradle's files and Robolectric's `~/.m2` folder stay in `$HOME/.cache/herdrdroid-docker-test` between runs. Set `HD_TEST_CACHE` to use another folder.

**Path checks.** Before it creates or mounts anything, the script resolves the cache and output paths, symlinks included. It refuses a path that is `/` or your home folder, a path that is inside the checkout or holds it, a path that overlaps `keystore/` (wherever its symlink points), a relative path or one with `.` or `..` in it, and a cache and output folder that overlap each other. Every folder that is mounted into the container (the cache, its `sdk`, `gradle` and `m2` folders, and the output folder) must be a real folder owned by you, not a symlink; the script makes the missing ones and refuses the rest.

**The first run.** When the cache has no SDK, `run.sh` downloads Google's SDK command-line tools, accepts the licences, and installs the platform and build-tools that `app/build.gradle.kts` asks for (platform 34 and build-tools 34.0.0 today). Gradle and Robolectric download their files on the first run too. The first run takes several minutes longer than later runs, which reuse everything in the cache. If the SDK cannot be downloaded or installed, the run stops with a `SETUP:` line in the summary and a non-zero exit status.

**The Maven mirror for Robolectric.** Robolectric downloads an Android runtime jar (android-all) from Maven Central the first time each SDK level is used. Maven Central rate-limits busy addresses and answers with HTTP 429; on 2026-11-21 it did this to a build machine, and the test run failed with a download error. `HD_TEST_MIRROR=1` makes Robolectric use Google's copy of Maven Central (`https://maven-central.storage-download.googleapis.com/maven2/`) instead. `ROBOLECTRIC_REPO_URL` names any other repository. Both reach Gradle as `-Probolectric.repo.url`, which `app/build.gradle.kts` passes to Robolectric. Without them, Robolectric uses Maven Central.

**The run locks.** The script holds two locks with `flock`: one for your user on this computer (`$HOME/.cache/herdrdroid-docker-test-locks/user.lock`), whatever cache you choose, and one for the cache (`<cache>/lock`), which also covers another user sharing that cache. A lock file is opened without being truncated or written, and the script refuses a lock path that is a symlink or not a regular file. A second run waits until the first one ends. Runs must not overlap: two Robolectric suites at once starve each other of CPU, and Compose tests then fail with false `AppNotIdleException` errors that look like real hangs. Where `flock` is missing (for example on macOS), the script warns and runs without locks, so do not start two runs at once there. The checkout needs no lock, since no run writes to it.

**Other settings.** `HD_DOCKER` changes the docker command (for example `sudo -n docker`), `HD_DOCKER_ARGS` adds `docker run` options, and `HD_TEST_IMAGE` changes the image. `HD_DOCKER` and `HD_DOCKER_ARGS` are split on spaces, and quotes inside them are not honoured.

### Test-order hazard

Gradle runs every unit-test class in one JVM, in name order. In 2.1.4, the full suite took about 45 minutes instead of 2 to 4, because every Compose test after a certain point failed after 60 seconds with `AppNotIdleException` ("Compose did not get idle"). It happened only when a Compose test class ran before `HandsFreeAppLockTest`.

The cause was in the test, not the app. Once any Compose test has run, Compose watches every state change in the JVM. On the first change it posts one callback to the main looper and waits for that callback to run before it posts another. `HandsFreeAppLockTest` changed the view model's lock state and ended without running the main looper. Robolectric empties the main looper between tests, so the callback was dropped, Compose kept waiting for it, and nothing Compose scheduled on the main thread ran again in that JVM. A real device never empties its main looper, so the app itself is not affected.

`AaaComposeOrderProbeTest` is a smoke sentinel for the full suite's usual order. It renders a trivial Compose screen and its name sorts first, so in a normal full run every other class runs after a Compose test, and a test that leaves Compose stuck makes the next Compose test fail. Name order is how Gradle happens to run the classes, not a promise, and a filtered run may leave the sentinel out. `ComposeMainLooperRegressionTest` is the real check: in one class, with its methods in a fixed order, it renders Compose, changes state and ends a test without running the main looper, and then checks that a later Compose render still recomposes and that the clock did not jump. It fails without `IdleMainLooperRule` and passes with it.

A second, smaller effect showed up once the hang was fixed. The same Compose dispatcher keeps the first Compose test's frame timer, which remembers the time of its last frame, while Robolectric starts every test's clock again at 100 ms. In a later test that timer asks for a frame every millisecond until the clock catches up, and Robolectric moves its clock forward for each one. One idle of the main looper could then move a test's clock forward by as long as an earlier test ran (29 seconds after `HeldAcrossServersTest`), so a 5-second notice timer fired in `ManualAnswerDispatchTest` before the test checked the notice. `IdleMainLooperRule` sets that frame time back to zero before and after each test, and fails the test if it cannot, so a change in Compose or Robolectric cannot switch the fix off unnoticed.

In 2.2.0 the same hang came back once on CI: 23 Compose tests in the `ui` and `update` packages failed, one every 60 seconds, starting in `CrossServerHermesDestinationTest`, and a rerun passed. That class and about twenty other Robolectric classes, most of them Compose classes, did not use `IdleMainLooperRule`, so nothing drained the main looper after their Compose rule closed its activity or set the frame time back before they started. Somewhere between the end of `theMessageBoxStillFitsUnderATallCardInAShortWindow` and the start of `theCardKeepsTheFullLabelOfAnUnnamedServer`, a state write landed after the last drain, and Compose's callback was dropped. That timing did not happen on the build machine in four full runs. When the lost callback is forced in a fixed order, the run fails the way CI did. Every Compose test that waits for Compose to go idle fails after 60 seconds, such as all of `PaneDraftCardTest` and the card tests in `CrossServerHermesDestinationTest`. Tests that open a dialog still pass, because a dialog draws a frame on the dispatcher's own Choreographer and so runs the lost callback, but the next test loses it again.

`IdleMainLooperRule` now also repairs the dispatcher before each test. The main looper is empty at that point, so a dispatcher that still says a callback is scheduled has lost it. The rule runs that callback itself, and clears the lost frame on the dispatcher's own Choreographer, which otherwise never asks for another frame. A lost callback now costs nothing, whichever test lost it.

To keep a new test class safe:

- Every Robolectric test class declares the rule outside any other rule: `@get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()`. In `src/sharedTest`, whose classes also run on an emulator without Robolectric, use `idleMainLooperRule()` instead, which does nothing on a device. Outside the Compose rule, it repairs and resets the dispatcher before the Compose rule opens its activity, and drains the main looper after the activity closes. A view-model test still cancels its view model in `@After`.
- `ComposeRuleGuardTest` reads the test sources and fails if a Robolectric class has no `IdleMainLooperRule`, or if a class with a Compose rule does not declare the rule with `order = OUTERMOST_RULE`.
- `ComposeFrameTimeOrderTest` runs the two 2.2.0 hazards in a fixed order, whatever order Gradle picks. One sequence is a Compose test, `LostComposeCallbackTest` (which loses Compose's callback on purpose, after the last drain), and a Compose test. The other is a Compose test, `MenuWriteGuard220Test`'s longest test (which runs the clock about a minute forward and left Compose's frame time 40 seconds into the old clock before it had the rule), and a Compose test. `ComposeFrameTimeFollowerTest` is that last Compose test. It fails if the test before it left a stale frame time, or if one render moves the clock, and it hangs for 60 seconds if the callback was not repaired. A third sequence runs `LostComposeCallbackTest` before `ComposeActivityFollowerTest`, an activity's own composition, which never recomposes if the lost frame on the dispatcher's Choreographer was not cleared. A Compose test rule drives its own frames, so only an activity shows that.
- Keep `AaaComposeOrderProbeTest` in the root test package with a name that sorts first, and keep `ComposeMainLooperRegressionTest` passing.
- Run the full suite before a release. A run much longer than 4 minutes, or a run of `AppNotIdleException` failures, means a test has left Compose stuck. Run the probe, the classes before the first failure, and that failing class with `docker-test.sh tests` to find it.
