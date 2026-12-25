# The tour

The tour opens the real app on an emulator and walks through its screens as a person does. The app is connected over SSH
to made-up computers, so nothing in it is replaced for the test. Each step checks what reached the computer and keeps a
picture of the screen. Read the pictures: a script finds text that is cut and buttons that are too small, but not a screen
that is confusing.

It is not part of a release check. One job builds the app and every part uses that build. Start it by hand with the **tour** workflow in GitHub Actions, or push a branch whose
name starts with `hd235-tour`. The artifact `tour-pictures` holds every picture and an index, which lists them with the
screen, state, size, theme and letter size, and what failed.

The tour advances the Compose clock in steps. In the drawer rename test, replacing the name can leave a frame pending.
The clock advances automatically while the test finds and taps **Save**, then returns to its previous setting even if the tap fails.
The test still checks that the server received the new name.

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
  Robolectric never finishes laying out a dialog with a text field on a wide phone, so the scenes that type in dialogs
  (`SMALL` in the test) run at 320 dp only. On other sizes the emulator is the only check for them.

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
- `check_parts.py` proves after each run that every part is there and its checks are exactly those of the run the list
  `parts-before.txt` comes from: none missing, none double. It runs in the index job and fails the run when a part is
  missing, so a part that quietly disappears shows up.
- A scene also fails when the app uses the network on the main thread.

The tour does not test the phone's lock. Where the app asks for it, the scene takes the next step itself. The app keeps
screens with a code out of screenshots, so only the Robolectric pictures show those.

## Adding a scene

Give `Scene` a name, what each computer holds at the start, and the steps. Put each thing to try in a `part`, so that a
failure does not hide the parts after it. Check the computer with `arrived`, which waits for what you look for and fails
if it comes twice. Use made-up names and data only.
