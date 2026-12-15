# Board UI snapshot test

`BoardSnapshotTest` renders `BoardScreen` with fixed fake cards under
Robolectric native graphics and compares the result against the golden
image at `app/src/test/snapshots/board.png`. A change that moves pixels
(a color, a label, a layout shift) fails verification.

The test pins its environment so the image is stable: SDK 34, the
`w411dp-h891dp-xxhdpi` qualifiers, native graphics mode, and fixed card
data (including a fixed `updated` timestamp). Fixed locale and clock
follow the same rule if a later snapshot needs them: pin them in
`@Config` rather than reading the host environment.

## Run the test

CI enables Roborazzi verification on every unit-test run with
`-Proborazzi.test.verify=true`. To verify locally inside the Docker
test runner:

```sh
./gradlew --no-daemon -Proborazzi.test.verify=true :app:testDebugUnitTest --tests '*BoardSnapshotTest*'
```

(Or run `:app:verifyRoborazziDebug --tests '*BoardSnapshotTest*'`.)
Run verification twice in a row after recording to confirm the image is
stable.

## Record a new golden

When a Board screen change is intentional, re-record the golden with
Roborazzi record mode and commit the updated
`app/src/test/snapshots/board.png` with the change:

```sh
./gradlew --no-daemon :app:recordRoborazziDebug --tests '*BoardSnapshotTest*'
```

(Equivalently, pass `-Proborazzi.test.record=true` to
`:app:testDebugUnitTest`.) Then run verify mode to confirm it passes,
and commit the updated PNG.

## When to re-record

Re-record only when the Board screen change is deliberate and the new
image shows exactly that change. Never re-record to make a failing
test pass without looking at the diff. Review the golden image itself
before committing it.
