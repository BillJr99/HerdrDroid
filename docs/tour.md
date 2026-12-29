# The tour

The tour opens the real app on an emulator and walks through its screens as a person does. The app is connected over SSH
to made-up computers, so nothing in it is replaced for the test. Each step checks what reached the computer and keeps a
picture of the screen. Read the pictures: a script finds text that is cut and buttons that are too small, but not a screen
that is confusing.

It is not part of a release check. One job builds the app and every part uses that build. Start it by hand with the **tour** workflow in GitHub Actions, or push a branch whose
name starts with `hd235-tour`. The artifact `tour-pictures` holds every picture and an index, which lists them with the
screen, state, size, theme and letter size, and what failed.

The emulator taps **Save** after typing a new session name. Robolectric can stall while looking up the button
after the edit, so the size tests find the visible, enabled button first and use its click action after the edit.
Both tests check that the server received the new name.

## The parts

- `tools/tour/host` is the image of the made-up computers: one SSH server with two users, each a server in the app. Its
  `herdr` answers as the real one does and writes down every key, message and command it gets. It runs no agent: a scene
  says which screen each pane shows, and what it shows after an answer. Screens come from the
  [screen library](screen-fixtures.md); only an idle Claude is drawn from its own chat, as the real one shows it. Its `gh` never reaches GitHub. The app's own programs and plugins run there as
  they are.
- `app/src/sharedTest/java/com/billmongan/herdrdroid/tour` holds the scenes and what they can do.
- `TourTest` in `app/src/androidTest` runs the scenes on the emulator. The usual emulator tests skip it.
- `TourSizesTest` in `app/src/test` runs them under Robolectric in the dark theme, with larger letters, on a small phone
  and on a wide screen. The usual unit tests skip it.
  Robolectric can time out while typing in a dialog on the tall phone layouts. The scenes in `SMALL` run at 320 dp.
  The split-job form runs at 320 dp and on the wide screen. The emulator checks it at 411 dp with the default font.
  These checks leave the larger phone fonts and the 412 dp dark theme untested for that form.

- `SpeedTest` in `app/src/androidTest` takes the time from a tap until its screen shows, for the chat, a question, the left
  menu, **Waiting on you**, **Settings**, **Plugins** and **Usage**. The job `speed` runs it for this
  version and an earlier one (the branch in `tour.yml`) in turn, twice each, on one emulator: two runners are not equally
  fast. The table is `speed.txt` in the artifact `tour-emulator-speed`. The emulator is slower than a phone, so compare
  two versions with each other and never with a phone.
- `MemoryTest` opens the setup of an approval code at two widths and two letter sizes, leaves it open for a minute, opens
  it 20 times, and fails when the memory in use grows. The job runs as two parts, `memory-1` (320 dp) and `memory-2`
  (360 dp), each with every measurement whole. Its artifacts are `tour-emulator-memory-1` and `tour-emulator-memory-2`.
- `StillTest` keeps a question card on the screen while the made-up agent changes its screen, status and log every 0.8 s,
  and fails when anything on the screen moves away and back. `still.txt` in `tour-emulator-still-1` and
  `tour-emulator-still-2` has every move with what changed in that frame, half the cards each, with every watch whole;
  the waiting checks are part 2. The jobs `still-1` and `still-2` turn the phone's animations on, which the other parts
  leave off.
- `TourTimes` holds how long each walk took, measured from the "passed" lines of a run, and `spreadByTime` gives each
  part about the same time: the heaviest walk goes to the least busy part, and every part computes the same answer from
  the same list, so each walk runs exactly once however many parts there are. After a run, refresh its numbers from
  the `.jsonl` the part uploaded.
- `check_parts.py` checks each artifact and each entry in `parts-before.txt`. The index job reports a new check
  the first time it appears. A missing artifact, a missing listed check or a duplicate fails the job.
- A scene also fails when the app uses the network on the main thread.

The tour does not test the phone's lock. Where the app asks for it, the scene takes the next step itself. The app keeps
screens with a code out of screenshots, so only the Robolectric pictures show those.

## Draft answers and split jobs

`structured-drafts` opens the writer pane and waits for the transcript to identify all four sample steps.
It then opens Waiting on you and saves an answer for
step two, visits step three and returns to step one. After answering step one, it
tries to send the draft. The fixture keeps the same screen on the first attempt.
The tour checks that the draft survives and that a successful retry clears it.
The scene sends Enter for the selected first option. It does not test typed
answers, multiple selections or the review page.

`split-job` uses a preinstalled board and three simulated agents. It checks the
total number of pending requests, looks for a different summary for each part
and checks each pane for its own result. It does not install the board or run
real agents.

## Rebuilding the tour image

Rebuild the image after changing the fixture, captures or packaged plugins.
The Dockerfile in `tools/tour/host` copies them into the image. Reset clears
the fixture accounts. Run it only inside the marked tour container.

## Adding a scene

Give `Scene` a name, what each computer holds at the start, and the steps. Put each thing to try in a `part`, so that a
failure does not hide the parts after it. Check the computer with `arrived`, which waits for what you look for and fails
if it comes twice. Use made-up names and data only.
