# Contributing to HerdrDroid

Bug reports and pull requests are welcome. The [README](README.md#contributing) says what makes a useful bug report. This file describes how a change is checked and merged.

## Checks and merge process

Every change goes through the same steps, in this order. The full test suite always runs before anything is merged or released. The faster steps only find problems sooner.

### 1. Precheck, before you hand in a change

Run a fast check on your own machine first:

- Compile the app and the test sources: `bash tools/docker-test/docker-test.sh compile`, or `./gradlew compileDebugUnitTestKotlin` with a local Android SDK.
- Run the test classes your change adds or touches: `bash tools/docker-test/docker-test.sh tests '*.ui.CardBodyTest'`, or `./gradlew testDebugUnitTest --tests '*CardBodyTest'`.
- Run the commit checks: `python3 -I tools/repo-checks/repo_checks.py --all`.

The precheck takes a few minutes. It catches compile errors and broken tests before the full gate spends half an hour on them.

### 2. Gate: the full suite

The gate is the `build` workflow (`.github/workflows/build.yml`). It runs on every pushed branch and every pull request, and by hand with `workflow_dispatch`. The **compile** job compiles the app and its tests first, so a compile error stops the run on one machine. The other jobs that need the compiled code start after it and take that code from it. A pull request from a branch of this repository starts no second run, because the push of the same commit already had one. The jobs:

- **repo-checks**: the leak and house-style checks and the refusal registry.
- **lint**: Android lint, which fails only when the error count rises above the baseline.
- **build**: the transcript reader tests (`tools/transcript-tests/`), `tools/tmp-pane/test_tmp_pane.py`, the Hermes Telegram plugin tests, the release APK, and the DEX register check.
- **unit tests shard 0 to 7**: every unit test and Robolectric Compose test, split into eight shards (see below). The Python tests of the readers, plugins and tools run once, in `build`.
- **unit tests summary**: adds the shards up and fails if any shard failed or uploaded no results, or if a class ran in two shards or no test ran at all.
- **ui-emulator**: the Compose UI tests again on an Android emulator.

A change passes the gate when every job passes.  A v* tag release publishes only after every one of these jobs has passed. A test that already fails on the base branch is reported as known, not charged to the change.

### 3. Test shards

For a quick answer while you write a change, `quick-tests.yml` runs only the test classes you name, on one machine:
`gh workflow run quick-tests.yml --ref main -f sha=SHA -f classes="FirstTest ui.SecondTest"`. The commit must be on GitHub. A branch
named `try/...` carries it there without starting the full build. A green quick run never replaces the full build.

The unit tests run in eight shards at once. In 2.3.0 the test classes take about 48 minutes of test time together, so each shard has about 6 minutes of tests, plus the build.

- `tools/test-shards/shards.py` finds every top-level test class in `app/src/test` and `app/src/sharedTest`, and deals them out slowest first, each to the shard with the least time so far. `seconds.txt` in the same folder holds the measured seconds of the slow classes. Add a class there when it takes more than about 5 seconds; a class that is not listed counts as 1. Every class runs in exactly one shard.
- `WsBridgeTest` and `BackendE2ETest` talk to a real server. Only the shard that holds one of them starts its server; `test_workflow.py` fails when another class reads a server's address.
- Each shard passes its classes to Gradle as `--tests` filters and uploads its JUnit XML as `test-results-shard-N`.
- The **unit tests summary** job first checks the split: `shards.py check` fails if a file with `@Test` has no class it could place, or if a shard is empty. It then downloads every shard's XML and prints one line with the totals, for example `TESTS total=4071 failures=0 errors=0 skipped=15 shards=4 classes=462`. It fails if any shard failed or uploaded nothing, if a class ran in two shards, or if no test ran at all. The shard-failed signal is the `needs.unit-tests.result` of the shard matrix, and `shards.py aggregate` exits non-zero when a shard uploaded no results, so the step stops before the summary can print green. It uploads the merged results as `test-results`.
- To see which classes a shard runs: `python3 -I tools/test-shards/shards.py list --shard 2 --of 8`. To run its tests: `python3 -I tools/test-shards/test_shards.py` and `python3 -I tools/test-shards/test_workflow.py`.
- Each shard runs its classes in a separate JVM, so a class no longer runs after every class that sorts before it. The test-order rules in the README's [Test-order hazard](README.md#test-order-hazard) section still apply to every new test class. A test that leaves a coroutine running after it ends can now fail a different test than it did in one job, because the next class in its shard is a different one.

When the slowest shard takes over two minutes longer than the fastest, measure again: download the `test-results-shard-*` artifacts of a green run into `DIR` and replace the lines of `seconds.txt` with the output of `python3 -I tools/test-shards/shards.py measure DIR`.

To change the number of shards, change the `shard` matrix and `SHARDS` in both the `unit-tests` and `unit-tests summary` jobs.

### 4. Review order

1. A quick, low-cost review starts at the same time as the gate.
2. Once the quick review says SHIP, a full first review reads the whole change.
3. Later reviews read only what changed since the last reviewed commit.

A change may be merged only when the gate passed and every review said SHIP, all on the same commit. A new commit needs a new gate and a review of the new part.

### 5. Merge queue

Changes are merged one at a time:

1. Merge the current default branch into the change's branch.
2. If the merge is clean and the default branch touched none of the change's files (changelog files such as `CHANGES*.md` excepted), run the full gate again and merge when it passes.
3. If the merge has code conflicts, the change goes back to its author to resolve them, then through the gate and review again.

Nothing merges while the gate is red.

## Contributing a plugin

A plugin is not installed from a URL or from a folder on your own computer. It becomes part of
this repository first, in a pull request, so the same review and gate cover it as any other
change. That is what keeps a plugin, which runs a program on your own login, inside the code
this repository has already looked at.

`plugins/README.md` is the format reference: every key with its allowed values, a complete
small example, how to compute the checksums, and how to test.

To add one:

1. Add the folder `plugins/<key>/` with `plugin.toml` and the files it lists.
2. Add the plugin to the `AppPlugin` enum in
   `app/src/main/java/com/billmongan/herdrdroid/plugins/AppPlugins.kt`, or
   `PluginList2233Test` fails.
3. Run the checks in section 1 and open the pull request.

The pull request needs one reviewer and a green gate, the same as any other change. The
reviewer reads the script with four questions in mind: does it use the network, does it write
outside its own folders, does it handle a secret, and does it build a command out of text.
A plugin that needs a network service, writes elsewhere, or passes a value from a message
into a shell line needs a stronger reason than "it works on my machine".

The gate runs on a pull request from a fork with no secrets: the workflow checks out the
change read-only and keeps no credentials, so the leak and house-style checks run on the
contributed code itself.
