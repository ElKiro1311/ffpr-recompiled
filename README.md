<p align="center"><img src="docs/icon.png" width="112" alt=""></p>

# FFPR Recomp

**English** · [Español](README.es.md)

An unofficial port of the six **Final Fantasy Pixel Remasters** (the PC versions, from Steam) to **Android**. The app
recompiles the code of each game to ARM64 on the device itself, and does for the game what Windows would do: windows, files,
threads, sound, gamepads, and Direct3D 11 on top of Vulkan. There is no Windows, Wine or Box64 inside.

> **Legal notice.** This is a non-profit fan project, **not affiliated with or endorsed by Square Enix**. *FINAL FANTASY* is
> a trademark of Square Enix, and the games are © Square Enix. Neither this repository nor its releases contain any of
> their files, code, graphics, music or text. To play you need **your own copy** of each game for PC. Don't share your
> installation: the files of the games belong to the games.

## Status

Alpha. All six games work: maps, menus, battles, shops, saves, sound, story scenes and endings. A test program has visited
them place by place, 3,131 places and 1,107 battles, and has started their 4,598 story scenes one by one: 3,657 ran to their end, the
others were cut short or need what comes before them in the story, and none of them closed the game. Nobody has played a whole game
from start to finish yet.

It has been tested on one device, an AYN Thor (Snapdragon 8 Gen 2, Android 13), with the Steam versions of December 2026: 1.2.0,
and 1.2.1 for VI. There the six run at 60 fps in 1080p, and take about 20 seconds to get to the title (V takes 30, because of its
own opening).

What changed in each version: [`CHANGELOG.md`](CHANGELOG.md).

## Playing

You need Android 10 or later, a 64-bit ARM processor and Vulkan 1.1.
Each game has to be version 1.2.0 (1.2.1 for VI): with an older copy the app warns you, and the game closes as it starts.
Only Adreno graphics chips have been seen working: on chips that cannot read the compressed textures of the PC games, such as PowerVR,
the games should now open, using more memory.

1. Install `FFPR-Recomp-VERSION.apk` from the
   [latest release](https://github.com/ElKiro1311/ffpr-recompiled/releases/latest).
2. Copy the folder of your PC installation to the device, to a card or to a USB drive: the one that holds
   `FINAL FANTASY….exe` next to its `_Data` folder. Each game takes between 0.4 and 1 GB.
3. Open the app, tap **Add a game** and choose that folder. If you prefer, copy it over USB straight to
   `Android/data/org.ffpr.android/files/games/ANY_NAME/`.
4. Tap the game. The first start takes longer: the app recompiles the code and keeps the result, about 90 MB per game.

One app holds the six games. If you only have one of them, add just that one.

**Shortcuts.** **Create shortcut**, next to each game, puts it on your home screen: *FF1PR Recomp* to *FF6PR Recomp*, each with
the picture that your own copy carries. A front end can open a game directly too:

```sh
am start -n org.ffpr.android/.Launcher --es play "FINAL FANTASY IV"
```

**Saves.** **Bring saves from PC** takes the `Documents\My Games\FINAL FANTASY … PR` folder of your PC, and keeps the saves that
were on the device in a folder next to them. **Copy saves to a folder** is the way back. Do that before uninstalling the app:
Android deletes its games and saves with it.

**Older saves.** With **Keep copies of the saves** on, the app copies the saves of a game when you open it, before the game runs, and
when you switch to another app or the device goes to sleep, if something has changed. After you quit in the game's own menu, the copy
is made the next time you open it. The last 10 copies stay, and before them one for each of 10 days: usually less than half a megabyte
each. **Go back to older saves** puts one of them back, and copies the saves of now first. The copies are in `saves kept`, in the
folder of each game's saves and settings. RecompLauncher does not see them, and uninstalling the app deletes them too. With less than
64 MB free, no copy is made and there is no going back.

**Cloud saves.** With [RecompLauncher](https://recomplauncher.com) on the same device, its cloud saves work with nothing to set up:
the app has RecompLauncher's save door, which lets RecompLauncher alone (it checks its name and signature) copy the saves of the
six games, and nothing else, while no game is open.

**Achievements.** The app keeps the achievements of the six games on the device, says when you earn one, and lists them with your
progress in **Achievements**. The goals are the game's own. With a save brought from a PC, the ones that the save proves arrive
when you load it or after its next scene. What only Steam counted, the defeated monsters and (in I to III) the gil, starts from
zero. Uninstalling the app deletes them, and **Copy saves to a folder** does not take them.

**Controls.** Gamepads work, and the games draw the buttons of the one you use. Without a gamepad there is one on the screen, and
the menus can be tapped: the first tap selects and the second one confirms.

**Walking speed.** The games walk at a speed that does not fit 60 images per second, so the background moves in small jerks.
**Walking speed**, in the list of games, offers **Smooth, same speed**, **Smooth, slower (75%)** and **Smooth, faster (150%)**, for
all six games; it stays **As in the game** until you change it, and takes effect the next time you open a game.

**Dual-screen mode.** On a device with two screens of its own, such as the AYN Thor, the switch above the list of games turns it on.
The other screen then shows the map of the place with its
doors and shops, your party, the items with what they do, the enemies and their HP in a battle, and the boosts of the game, to
change with a tap. **Hide** closes it until you come back to the game. It is off until you turn it on. A TV or a monitor keeps mirroring the game.

**Guide.** With the dual-screen mode on, the **Guide** switch under it adds a guide to the other screen. It knows the games below;
with the others nothing changes. It counts the chests that are left where you are, and shows them on the map if you ask. When you
are stuck it gives a nudge first, and the answer only if you ask again. It also remembers what you found in the places behind you,
and in which of them there are enemies that you have never beaten. From Final Fantasy II on it warns you before something can be missed
for good: where, by when, and what is lost with it. It says how far each achievement is.
It follows the game by itself, names nothing that you have not met unless you ask for it, and its settings say
how much it shows. It uses no network. It is off until you turn it on.

- I: 249 chests and 37 nudges.

- II: 234 chests, 21 warnings and 63 nudges.

- III: 367 chests, 77 hidden things, 19 warnings and 83 nudges.

- IV: 342 chests, 54 hidden things, 15 warnings and 81 nudges.

- V: 216 chests, 45 hidden things, 47 warnings and 122 nudges.

- VI: 214 chests, 50 hidden things, 61 warnings and 172 nudges.

**Settings.** If the device gets hot, **Lower resolution** helps a little. If its own Vulkan driver gives trouble, the app can
use one that you import: an Adrenotools `.zip` or an `.so`. **Wide Japanese font** uses the game's Japanese lettering (about 60–70%
wider) for English, French, Italian, German, Spanish and Portuguese. **Touches on the guide**, under the **Guide** switch, lets what
you touch there answer with a vibration, or with that and the sound of the game's own menus. Both are off until you choose one.

The games follow the language of the device, among the twelve that they have. The app is in English and Spanish.

## Known issues

- One device tested. Reports from others are welcome, above all from those without an Adreno graphics chip.
- No Steam Cloud, and what is earned here does not reach Steam. RecompLauncher's cloud saves do work.
- The list of saves reads dates written on a PC with the day first and turns them into the text the game writes in English
  (United States), which is still the region. When the day and the month are doubtful (both 12 or less), it decides with the
  save file's date, or with the other saves of its folder, and if it cannot tell it shows the file's date. A device set to the
  Spanish of Mexico, Argentina and other countries that write the day first does not add "a. m." and "p. m.", but still
  normalizes loaded save dates to AM/PM. The save itself is fine.

## Building

On Windows, with Git Bash. It needs the Android SDK (platform 36, build-tools 36.1.0) with NDK 29.0.14206865, CMake and Ninja,
JDK 21, Python 3, and Rust with the `aarch64-linux-android` target. Write the paths in `tools/local.env`: `ANDROID_SDK`,
`JAVA_HOME` and `KEYSTORE`, the key that signs the app (`keytool` makes one; `KEYSTORE_PASSWORD` and `KEY_ALIAS` too).

```sh
sh tools/fetch_deps.sh            # DXVK Native, SDL 3 and libadrenotools, into third_party/
sh tools/build_android_win.sh     # the translator, DXVK, the runtime and SDL
sh tools/build_apk_win.sh         # out/FFPR-Recomp-VERSION.apk
```

`tools/build_host_lazy.sh` builds the same runtime as a Linux x86-64 program, inside the image of `docker/Dockerfile`. Most of
the testing is done there.

## How it works

- **`jit/`**, the translator, reads the x86-64 code of the game function by function and compiles it with Cranelift the first time
  that each one is needed. The result goes to a file, so it is done once. It keeps the memory order of x86-64, which ARM does not
  give for free, and it has been compared with a real processor: 516 instructions, 427,000 cases.
- **`runtime/`** loads the `.exe` and `.dll` files of the game and offers the Windows functions that they call.
- **`gfx/`** is DXVK Native 1.9.2b, which turns Direct3D 11 into Vulkan, with what it needs to draw on Android.
- **`android/`** is the app: the list of games, the import, the saves and the on-screen pad.
- `android/app/src/main/assets/functions/` lists the functions that each game uses, to have them ready before they are needed. They
  are addresses and nothing else.

[`AGENTS.md`](AGENTS.md) has the details for whoever wants to change something.

## Credits and licences

This project starts from **[No, I'm not a Human for Android](https://github.com/zwaetschge/no-im-not-a-human-android)** by
zwaetschge (MIT): its runtime, its translator and its way of using DXVK made it possible. The state of the processor and the C++
exceptions (`runtime/include/`) come from [pcrecomp](https://github.com/sp00nznet/pcrecomp) by sp00nz (MIT). It also uses
[DXVK Native](https://github.com/Joshua-Ashton/dxvk-native) (zlib), [SDL 3](https://libsdl.org) (zlib),
[Cranelift](https://cranelift.dev) (Apache 2.0 with LLVM exception), [iced-x86](https://github.com/icedland/iced) (MIT) and
[libadrenotools](https://github.com/bylaws/libadrenotools) (BSD 2-clause). [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) has the
list, and the app shows their licences in **About and licences**.

The code of this project has the MIT licence ([`LICENSE`](LICENSE)). It covers nothing of Square Enix. The app also includes
RecompLauncher's save door ([`RecompSaveDoor.java`](android/app/src/main/java/com/recomplauncher/savedoor/RecompSaveDoor.java),
unchanged, from [RecompLauncher](https://github.com/elripalda/RecompLauncher) by elripalda), which is under the GNU GPL 3.0
([its licence](android/app/src/main/java/com/recomplauncher/savedoor/LICENSE)). Because of that file, the APK as a whole is
distributed under the GPL 3.0, and its full source is this repository.

## Problems and suggestions

Open an [issue here](https://github.com/ElKiro1311/ffpr-recompiled/issues). Say which device and which game, and attach what
**Export log** saves. Please don't report them to the authors of the projects above: this port is not theirs.
