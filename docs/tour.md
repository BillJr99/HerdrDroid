# The tour

The tour opens the real app on an emulator and walks through its screens as a person does. The app is connected over SSH
to made-up computers, so nothing in it is replaced for the test. Each step checks what reached the computer and keeps a
picture of the screen. Read the pictures: a script finds text that is cut and buttons that are too small, but not a screen
that is confusing.

It is not part of a release check. Start it by hand with the **tour** workflow in GitHub Actions, or push a branch whose
name starts with `hd235-tour`. The artifact `tour-pictures` holds every picture and `INDEX.md`, which lists them with the
screen, state, size, theme and letter size, and what failed.

## The parts

- `tools/tour/host` is the image of the made-up computers: one SSH server with two users, each a server in the app. Its
  `herdr` answers as the real one does and writes down every key, message and command it gets. It runs no agent: a scene
  says which screen each pane shows, and what it shows after an answer. Screens come from the
  [screen library](screen-fixtures.md). Its `gh` never reaches GitHub. The app's own programs and plugins run there as
  they are.
- `app/src/sharedTest/java/com/billmongan/herdrdroid/tour` holds the scenes (`Scenes.kt`) and what they can do
  (`Tour.kt`).
- `TourTest` in `app/src/androidTest` runs the scenes on the emulator. The usual emulator tests skip it.

## Adding a scene

Give `Scene` a name, what each computer holds at the start, and the steps. Put each thing to try in a `part`, so that a
failure does not hide the parts after it. Check the computer with `arrived`, which waits for what you look for and fails
if it comes twice. Use made-up names and data only.
