# Board UI snapshot test

`BoardSnapshotTest` renders `BoardScreen` with fixed fake cards under
Robolectric native graphics and compares the result against the golden
image at `app/src/test/snapshots/board.png`. A change that moves pixels
(a color, a label, a layout shift) fails the test.

The test pins its environment so the image is stable: SDK 34, the
`w411dp-h891dp-xxhdpi` qualifiers, native graphics mode, and fixed card
data (including a fixed `updated` timestamp). Fixed locale and clock
follow the same rule if a later snapshot needs them: pin them in
`@Config` rather than reading the host environment.

## Run the test

From the repository root, on the build host through the repo's own
runner (never Gradle on the agent host):

```sh
bash tools/docker-test/docker-test.sh tests '*BoardSnapshotTest*'
```

A plain run records the golden. To compare against the committed golden
instead, add the Roborazzi verify property to the Gradle invocation
(`-Proborazzi.test.verify=true`); the runner's `tests` mode takes
`--tests` patterns only. Run verify twice in a row after recording to
confirm the image is stable.

## Record a new golden

When a Board screen change is intentional, re-record the golden and
commit the new `app/src/test/snapshots/board.png` with the change. The
runner's `tests` mode records when the verify property is absent; the
recorded image lands in the run's output folder, so copy it into
`app/src/test/snapshots/board.png`, verify it passes in verify mode, and
commit it.

## When to re-record

Re-record only when the Board screen change is deliberate and the new
image shows exactly that change. Never re-record to make a failing
test pass without looking at the diff. Review the golden image itself
before committing it.
