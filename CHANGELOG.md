# Changelog

## 0.9.0-alpha (2027-01-02)

- **Sound and vibration when you touch the guide**: a new setting under **Guide** (**Touches on the guide**) makes each touch on
  the second screen vibrate, or vibrate and play the game's own menu sound. It is off until you change it. The vibration follows
  Android's setting for vibration on touch. This is the work of [@catmona](https://github.com/catmona)
  ([pull request #22](https://github.com/ElKiro1311/ffpr-recompiled/pull/22)). Thank you!
- **Saves made on a PC show their date**: the list of saves showed the current time on a save whose date says "a. m." or "p. m.",
  as a PC set to the Spanish of the United States, among others, writes it. Those two words are read now, and a date written
  with the day first ("31/01/2025 12:05:09 p. m.") is put in the text the game writes in English (United States), so it reads
  and shows its date; the region of the game is still English (United States), what the game writes does not change and the
  save files are not touched. With a doubtful date (day and month both 12 or less) the date of its own file decides which way
  it goes, then the other saves of the same folder, and if it cannot be known it shows the file's date. On a device set to a
  Spanish that writes the day first (Mexico, Argentina and others) the words "a. m." and "p. m." are not taught, but loaded
  save dates are still normalized to AM/PM.
- **Wide Japanese font** ([issue #24](https://github.com/ElKiro1311/ffpr-recompiled/issues/24)): a new setting, off by default,
  uses the game's Japanese lettering (about 60–70% wider) for English, French, Italian, German, Spanish and Portuguese. It takes
  effect the next time you open a game.
- **PowerVR phones without geometry shaders** (e.g. GE8300): geometry shaders are now enabled only when the graphics chip supports
  them; without them, internal copy/blit/resolve paths skip the fallback geometry shader and geometry shader creation logs a
  warning and returns `E_NOTIMPL` instead of refusing to create the graphics device, so these phones may be able to start.
  **Not tried on any PowerVR phone yet.**

**Tried on an AYN Thor**: in a test build on January 1, all dates showed correctly in **Load Game** for *Final Fantasy IV* and
*Final Fantasy V*. **Wide Japanese font** was tried in *Final Fantasy I* and *VI*.
**Not tried**: **Load Game** dates in *Final Fantasy II* and *III*, **Wide Japanese font** in *II* to *V*, and the geometry
shader change on any PowerVR phone. What was noted as not tried in 0.8.0 still applies. Please
[tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

## 0.8.0-alpha (2026-12-31)

- **The guide on the second screen now covers all six games, with a new look**: in addition to *Final Fantasy I*, the guide now
  works in *Final Fantasy II* to *VI*, with warnings before things can be missed for good, hidden items, and a refreshed look
  matching the app. In *Final Fantasy V*, places on the world map also stand where they belong. This is the work of
  [@catmona](https://github.com/catmona)
  ([pull request #9](https://github.com/ElKiro1311/ffpr-recompiled/pull/9),
  [pull requests #11](https://github.com/ElKiro1311/ffpr-recompiled/pull/11) to
  [#15](https://github.com/ElKiro1311/ffpr-recompiled/pull/15),
  [#16](https://github.com/ElKiro1311/ffpr-recompiled/pull/16) and
  [#17](https://github.com/ElKiro1311/ffpr-recompiled/pull/17)). Thank you! It stays off until you turn on **Guide** under
  **Dual-screen mode**.
- **Battle info on the second screen**: during a battle, the party's HP, MP and conditions now update as the battle goes on
  ([pull request #18](https://github.com/ElKiro1311/ffpr-recompiled/pull/18)); enemies that are not on the field are no longer
  listed, and after a pause there is no stale answer left from before
  ([pull request #20](https://github.com/ElKiro1311/ffpr-recompiled/pull/20)). This is the work of
  [@catmona](https://github.com/catmona). Thank you!
- **Save copies and going back to an older save**: an optional setting (**Keep copies of the saves**), off until you turn it on,
  keeps copies of each game's saves when you open it and when you switch away from it if anything has changed (the last 10, and
  before them one for each of 10 days). **Go back to older saves** restores a copy after saving your current ones first. This is
  the work of [@catmona](https://github.com/catmona) ([pull request #10](https://github.com/ElKiro1311/ffpr-recompiled/pull/10)).
  Thank you!
- **Smoother walking in all six games**: **Walking speed** now works in *Final Fantasy II* to *VI* as well as *I*. It stays
  **As in the game** until you change it, with **Smooth, same speed**, **Smooth, slower (75%)** and **Smooth, faster (150%)**. The
  support for *II* to *VI* is the work of [@catmona](https://github.com/catmona)
  ([pull request #21](https://github.com/ElKiro1311/ffpr-recompiled/pull/21)). Thank you! In *Final Fantasy V*, the world-map fix is off by
  default: the ship was smooth on a console with **Smooth, same speed**, but walking there may still move in jerks. In
  *Final Fantasy VI*, the world map is smooth by default with **Smooth, same speed**; **Smooth, slower (75%)** was measured smooth
  on a console, and **Smooth, faster (150%)** has not been measured yet.
- **Less heat on a game's first start**: the app now prepares each game's known functions using 1 thread with a 100 ms pause
  between batches, so the device stays cooler at the cost of a slower first start.
- **Known functions found by `GameAssembly.dll` alone**: the list of functions translated ahead is now matched using only
  `GameAssembly.dll`, so it is still used when another file has been changed (such as `UnityPlayer.dll` for mods or a different
  walking speed). This is the work of [@catmona](https://github.com/catmona)
  ([pull request #19](https://github.com/ElKiro1311/ffpr-recompiled/pull/19)). Thank you!

**Tried on an AYN Thor**: the new guide was seen in all six games; the enemies on the second screen were seen in *I*, *II* and
*VI*; and smooth walking was seen in *I*, *II*, *III* and *IV*. In a test build on the console, the world map of *Final Fantasy VI*
was smooth with **Smooth, same speed** and with **Smooth, slower (75%)**, and a game's first start ran cooler (preparing with 1 thread, so it
takes longer). With the final APK, saves of *I* and *V* were loaded, and going back to a copy of the saves of *V* restored the same
files.
**Not tried**: walking on foot in *Final Fantasy V*, **Smooth, faster (150%)** on the world map of *Final Fantasy VI*, and the ship in
other games. Please
[tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

## 0.7.0-alpha (2026-12-28)

- **The map on the second screen no longer goes blank at doors**: the old map stays and darkens until the new one is there, and the
  new one comes out of a mist. In all six games. This is the work of [@catmona](https://github.com/catmona)
  ([pull request #7](https://github.com/ElKiro1311/ffpr-recompiled/pull/7)). Thank you! On top of it, a few small fixes, among them
  one for *Final Fantasy IV* and *V*, where changing worlds could show the map of the world you had just left.
- **Walking without jerks in *Final Fantasy I*** ([issue #6](https://github.com/ElKiro1311/ffpr-recompiled/issues/6)): the game walks
  at a speed that does not fit 60 images per second, so the background moves in small jerks. The list of games has a new setting,
  **Walking speed**, off until you change it (**As in the game**): **Smooth, same speed** draws the map finer and keeps the speed
  of the game; **Smooth, slower (75%)** and **Smooth, faster (150%)** change it, and the ship with it. It takes effect the next time
  you open the game. It changes only *Final Fantasy I*.
- **PowerVR phones, a change that may stop a crash** ([issue #1](https://github.com/ElKiro1311/ffpr-recompiled/issues/1)): when the
  game gives memory back, only memory that still belongs to it is touched; on PowerVR graphics the driver's shader cache is neither
  loaded nor saved and shaders are built on a single thread (there may be more stutters during the first minutes); and on every
  phone, a shader cache that the phone did not make is ignored. Not confirmed on a PowerVR phone yet.
- **The exported log has the date and time in its file name.**
- **The guide counts the chests that open later from the start**: where a place still has chests you can open now, its totals now
  include the ones that open later in the story and say how many they are, so opened + left + later adds up to the total.

**Tried on an AYN Thor**: with **Smooth, same speed**, walking moved the background by the same amount in every image, on the world
map and in Castle Cornelia, and so did running; going through a door, the menu and the picture of a saved game looked right. The
slower and faster options were smooth in a test build. The map of the second screen was seen at doors in the six games, and at the
change of world in *IV* and *V* (when diving in *V* it is gone for about half a second). Not tried: the ship with **Smooth, same
speed**, touching the field with it, frame rates other than 60, story scenes that change the map, Android's **Remove animations**,
and the PowerVR change on a PowerVR phone. Please [tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

## 0.6.0-alpha (2026-12-26)

- **A guide on the second screen, for Final Fantasy I**: with the dual-screen mode on, the **Guide** switch under it, in the list
  of games, adds a guide to the other screen. It is off until you turn it on. It counts the chests that are left where you are,
  shows them on the map if you ask, and, when you are stuck, gives a nudge first and the answer only if you ask again. It uses
  no network. This is the work of [@catmona](https://github.com/catmona)
  ([pull request #5](https://github.com/ElKiro1311/ffpr-recompiled/pull/5)). Thank you!
- **A new look for its pages**: the chests stand inside the kind of place where the party is (a shrine, a cave, a castle, a tower,
  the falls), and an owl gives the nudges and sleeps when nothing here can be missed. The chests that open later in the story are
  mentioned once nothing else is left to open in the place.

**Tried on an AYN Thor**: installed over 0.5.1 the saves stayed as they were, and the guide was off. Turned on, it said the right
thing for two saves of *Final Fantasy I* (one with every chest open, one with 4 of the 13 of the last temple still closed) and marked
those four on the map. The game ran at 60 fps with it and without it, and *Final Fantasy VI* does not show it. The hints, and the
count going down as a chest is opened, were tried by @catmona on another AYN Thor before the new look; since then, only in views
drawn on the PC. Please [tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

## 0.5.1-alpha (2026-12-26)

- **The achievement notice has its own corner**: instead of the message Android showed, it now slides in from the right of the
  game, in a blue window with a trophy, and stays for five seconds. Several in a row take turns; several at once (as with a
  save brought from a PC) come as one, with the number. It comes out at the bottom right: for the top right, tick **Show earned
  achievements at the top right** in the list of games. This is the work of
  [@catmona](https://github.com/catmona) ([pull request #4](https://github.com/ElKiro1311/ffpr-recompiled/pull/4)). Thank you!
- **It stays out of your way**: touches and the gamepad still go to the game, it leaves the buttons of the on-screen controls
  uncovered, and while you are out of the game it waits for you to come back.
- **A strip over the top of the game**: the strip that Android paints behind its status bar could stay there after the bar had
  gone. The app now makes it transparent. This fix comes in the same pull request.

**Tried on one Android console only, an AYN Thor**: installed over 0.5.0 the saves stayed as they were, the six games opened
and loaded a save, their achievement lists showed the right counts in English and Spanish and scrolled with the gamepad, the
new notice showed after a battle (*Final Fantasy I*) and when loading a save (*Final Fantasy VI*), and the achievement won in
the battle was still earned after reopening the game. At the bottom right the notice can cover one of the game's button hints
while it is up. **Not tried on a device**: any other device, the notice with the on-screen controls, the top right option, or
the fix for the strip. Please [tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

## 0.5.0-alpha (2026-12-25)

- **Achievements** in the six games: the app now keeps them on your device, says when you earn one and lists them with your
  progress under **Achievements**, in the list of games. A game's list fills in once you have opened it. This is the work of
  [@catmona](https://github.com/catmona) ([pull request #3](https://github.com/ElKiro1311/ffpr-recompiled/pull/3)). Thank you!
- **What only Steam counted starts from zero**: the monsters you have defeated and, in I to III, the gil. The achievements that
  a save proves arrive when you load it, without playing a scene: we saw that with the saves already on our test console. With a
  save brought from a PC, they should arrive when you load it too.
- **They stay in the app**: neither **Copy saves to a folder** nor the RecompLauncher cloud saves take them, they do not reach
  Steam, and uninstalling the app deletes them.
- **Tried on one Android console only, an AYN Thor**: installed over 0.4.2 the saves stayed as they were, the six games opened
  and loaded a save, their achievement lists showed the right counts in English and Spanish and scrolled with the gamepad, and
  an achievement won in a battle (*Final Fantasy I*) showed its notice and was still earned after reopening the game.
  **Not tried**: story achievements earned by playing, any other device, or a save just brought from a PC. Please
  [tell us how it goes](https://github.com/ElKiro1311/ffpr-recompiled/issues).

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
