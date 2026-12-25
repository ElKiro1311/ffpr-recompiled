# Changelog

## 0.4.2-alpha (2026-12-25)

- **PowerVR graphics chips** (Pixel 10, moto g66j): the games should now open. The app required the compressed textures of
  the PC games, which these chips cannot read. It no longer does: there the textures are kept uncompressed, so they take more
  memory; the opera of *Final Fantasy VI* is what asks for the most. **Nobody has tried it on a real PowerVR chip yet**: if
  you have one, please [tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).
- **Old copies of a game**: with a copy older than the version the app needs (1.2.0; 1.2.1 for VI), the app now says so: when
  you add it, in the list, when you tap it there and, if it closes as it starts, first in the notice. You can still add it and
  open it, but a copy from before 1.2.0 closes as it starts. Update the game in Steam and add it again: the old files are taken
  out first, so the two versions never mix.
- **Unfinished copies**: if copying a game stops halfway (battery, no room, the app closed), the list now shows it as
  unfinished, does not open it and offers **Continue copy**. Before, it could look like any other game and close when opened.

## 0.4.1-alpha (2026-12-22)

- The list of games no longer cuts off their names on a narrow upright screen: where a name does not fit beside **Create
  shortcut**, that button goes under the game.
- A game that cannot start on your device no longer drops you back to the list without a word: the list says why (your
  graphics chip and what it lacks, or that the game closed before showing anything), with a button to export the log.

## 0.4.0-alpha (2026-12-18)

- **Cloud saves with [RecompLauncher](https://recomplauncher.com)**, with nothing to set up: the app has RecompLauncher's save door,
  which lets RecompLauncher alone copy the saves of the six games (only the saves) while no game is open.
- Because the save door is under the GNU GPL 3.0, the APK is now distributed under the GPL 3.0. The code of this project keeps the
  MIT licence.

## 0.3.1-alpha (2026-12-17)

- Dual-screen mode: the first time that a session reached the world map of *Final Fantasy II*, *III* or *IV*, the other screen could
  show the towns on an empty background, with no land, until you left and came back.
- A front end that had opened the list and then asks for a game gets the game. Only the list came to the front.

## 0.3.0-alpha (2026-12-17)

- **Dual-screen mode**, on devices with two screens of their own, such as the AYN Thor: a switch above the list of games, off
  until you turn it on. The other screen shows the map of the place with its doors
  and shops, the party, the items with what they do, the enemies and their HP in a battle, and the boosts of the game, to change
  with a tap. **Hide** closes it.

## 0.2.0-alpha (2026-12-16)

- The app is now called **FFPR Recomp**.
- **Create shortcut**, next to each game: it goes to the home screen as *FF1PR Recomp* to *FF6PR Recomp*, with the picture that
  the player's own copy carries. The list shows the same pictures.
- Opening a game from a shortcut or a front end with another one open asks before closing it. It used to go back to the one
  that was open.
- The messages inside the app no longer name the folders of the computer that built it.

## 0.1.0-alpha (2026-12-16)

First version. It starts from [No, I'm not a Human for Android](https://github.com/zwaetschge/no-im-not-a-human-android)
0.2.0 (commit c1e03d3), and adds what the six Pixel Remasters need (Unity 2019.4):

- The app holds several games, finds out which one is in a folder, and keeps the saves, settings and code of each one apart.
- Saves from and to a PC.
- Gamepads with their name, so that the games draw the right buttons; on-screen pad with everything the games use; a text box
  when a game asks for a name.
- Sound without gaps, frames at the pace of the screen, only resolutions with the shape of the screen.
- The functions that each game is known to use are translated while it starts.
- Translator: x87, MMX and the missing SSE2 instructions; direct calls; jump tables; memory order of x86-64; checked against a
  real processor.
- Fixed: the endless "Loading" after many map changes. Exchanges without a full barrier, loads without order and
  accesses that the optimizer merged let the runtime of Unity lose a job now and then.
- Shorter changes of map: what a map leaves in memory is cleaned when it takes some room, or every eight maps, and not at
  each door (half a second of black screen; `W64_UNLOAD_DOORS=0` puts it back).
- Less work per frame: the pointer stays outside the window until the screen is touched.
- Fonts for the characters that the games take from Windows: the arrows and musical notes of VI, and the names of the Asian
  languages in the options.
- Quitting from the menu of the game closes the app cleanly.
