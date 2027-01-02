# FFPR Recomp: notes for whoever changes the code

Read `README.md` first. The games: six Unity 2019.4.26f1 builds for Windows x86-64 (IL2CPP, metadata 24), with the same engine.
Each one loads five modules: the `.exe` (0x140000000), `UnityPlayer.dll` (0x180000000), `GameAssembly.dll` (0x182000000),
`DiskUtilsWinAPI.dll` (0x185000000) and `sead.dll` (0x186000000).

## Rules

- Never commit files of the games, translated code, saves, keys or captures. `ref/`, `gen/`, `build/`, `work/`, `third_party/`,
  `out/`, `*.apk`, `*.so` and `*.keystore` are ignored by git. `python scripts/audit-clean-tree.py` has to pass. The
  lists in `assets/functions/` hold addresses and nothing else.
- Never write in the folder of a game, nor in the saves of the PC.
- Texts of the app go in `res/values/strings.xml` (English) and `res/values-es/strings.xml` (Spanish).
- A change in the translated code needs a higher `CACHE_VERSION` (`jit/src/cache.rs`), or the devices keep the old code.

## Where things are

| Folder | What |
|---|---|
| `jit/src/decoder.rs` | Finds the instructions of one function: branches, jump tables, calls that never return |
| `jit/src/lower.rs`, `lower_ext.rs` | Each instruction in Cranelift's language. Flags are only computed when something reads them |
| `jit/src/memory.rs`, `arena.rs`, `cache.rs` | Memory helpers, where the code lives, the file that keeps it |
| `jit/src/difftest.rs`, `offline.rs` | Tests: comparison with the real processor, and whole modules at once |
| `runtime/src/core.c` | Calls between the guest and the host, exceptions, crash reports |
| `runtime/src/k32_*.c`, `win_*.c`, `user32.c` | Windows: files, threads, waits, memory, windows, messages |
| `runtime/src/wasapi.c`, `xinput.c`, `ime.c`, `steam.c` | Sound, gamepads, text box, Steam that says it is not there |
| `runtime/src/achievements.c`, `Achievements.java` | The progress and the achievements that a Steam client would remember. The goals are read from the game |
| `runtime/src/guide.c`, `Guide*.java`, `assets/guide/` | The guide of the second screen (see "The guide"): what the game says of the progress, what to say of it, how it looks, our own data |
| `runtime/src/dates.c` | The dates of saves brought from a PC (see "The region and the dates of the saves") |
| `runtime/src/failure.c`, `gfx/dxvk/hp_why.h`, `Failure.java` | Why a game did not get to its first image, and the notice of the list |
| `runtime/src/modules_lazy.c`, `w64_jit.c` | Loads the modules, asks for the translation of what is called |
| `runtime/src/sound.c` | The sound of a touch on the guide, off by default: the running game plays its own one. The app has none |
| `runtime/src/tour.c` | Only in the test build: goes to any map, battle or scene |
| `gfx/hp_d3d11.cpp`, `gfx/dxvk/` | Direct3D entry points, and the changes to DXVK |
| `gfx/bc.cpp`, `bc.h`, `bc7tables.h` | BC texture decompression for graphics chips without it (PowerVR); `hp_d3d11.cpp` uses it |
| `android/native/android_main.c` | The native side of the app |
| `android/app/src/main/java/org/ffpr/android/` | `Launcher` is the list, `PlayActivity` what the shortcuts open, `GameActivity` runs the game. A process runs one game and ends with it. `GameVersions` reads each copy's Unity and game version from its `globalgamemanagers` and holds the versions the app knows. Copying another version over a game, `GameImporter` takes all its files out first; the mark in the folder (`Games.COPY_MARK`) says what is half done, so that a cut copy never mixes two versions |
| `SaveCopies.java`, `App.java` | The copies of the saves and the way back. The number in a copy's name says the order, its date is only shown. A way back makes a whole new folder and then changes the two folders by their names (`saves kept/ready`, `saves kept/was`), so that the saves are never half old and half new. If the app dies between the two names, `finish` ends it: `App` at each start of the process, also when RecompLauncher asks; `GameActivity` before the game runs; `SaveTransfer` and each copy before they touch the saves |
| `host/` | The same runtime as a Linux x86-64 program |

Guest memory is the memory of the process: a guest pointer is a host pointer. Windows functions are tables of
`{dll, name, function}` (`w64_export_t`) that `w64_register` adds. A translated function is `int32_t f(SeCpu *)`.

## Memory order

x86-64 keeps loads and stores in order between threads, and ARM64 does not. The runtime of Unity depends on it.

- Shared loads and stores of general registers become LDAPUR and STLUR (LDAR and STLR without RCPC). `lower.rs` marks them and
  changes the instruction after Cranelift is done (`ordered_form`). Stack accesses and XMM registers stay plain.
- `XCHG` with memory is a SWPAL (`exchange_form`). A LDAXR/STLXR loop is not a full barrier, and with it the garbage collector and
  the job system lose work now and then: an endless "Loading" after dozens of map changes.
- Cranelift may merge two equal loads, or drop a store that is overwritten. When a function loses a marked access, it is compiled
  again with volatile accesses (`Pass::exact`), which Cranelift never touches. It costs speed, so only those functions get it.
- Source locations are the marks: 1 for ordered accesses, 3 for exchanges. Never 2: Cranelift keeps the distance from the first mark,
  and -1 means "none".
- An access that crosses 16 bytes raises SIGBUS with these instructions; `w64_jit_misaligned` does it by hand.

`W64_JIT_ORDER=0` turns the order off (to see whether a fault comes from it), and `2` uses LDAR/STLR.

## The region and the dates of the saves

The game must see `en-US`, every way it asks: `GetThreadLocale`, `GetUserDefaultLCID`, `GetLocaleInfoW`, `GetUserDefaultLocaleName`
(only `UnityPlayer.dll` hears the language of the device). Do not give it the region of the device: a save keeps its date as
`DateTime.Now.ToString()`, and `SaveSlotManager.GetLatestSaveSlotData` ("Game Over", the cursor of the list) finds the newest one
by writing the newest date back to text and looking for the save with exactly that text. In a region that writes dates another
way, no save made so far is found (with `es-US`, `PM` comes back as `p. m.`).

Saves brought from a PC can say "a. m." and "p. m.". `dates.c` adds those two words to the table that DateTime reads with, so they
are read and nothing that is written changes. It does not on devices set to a Spanish that writes the day first with those words:
their PC saves would mostly be read with day and month swapped. A PC save newer than every save of the app is now read, but not
found by its text: the game takes the autosave for the newest (it did the same when every save was from the PC).

`python -X utf8 tools/test_region.py ["<game folder>"]` checks all of this, with a game on its own .NET.

## The guide

Off unless the player turns it on (`Launcher.PREF_GUIDE`). While it is off, `Deck` opens no data and shows no tab, and `guide.c` asks the
game nothing; the same in a game without data. `guide.c` says how far the player is (also the words and abilities
learned, the enemies and visits that any save remembers, and whether a thing that a warning is about is in the bag), and that no save is loaded until the opening
scene is over and the party has walked; `Guide.java` works out what to say (no Android in it,
so that it runs on a PC), `GuideView.java` draws it: four tiles that never change their place, and beside them the page of the chosen one.
`GuideFilm.java` and `GuideMoves.java` are the movements of the page and of the map, `GuideArt.java` has the drawings and `GuideScene.java` the places, by the
same number as their drawing. The sentences and the drawings are ours, none is
taken from the games. The `answer` of a hint names places, people and items of the game, because that is what the player asks for; nothing
else in our texts does. The other names on the screen come from the running game, and only those of places where the player has been.

`assets/guide/ff<n>.json`: numbers and our sentences in both languages.

| Key | What |
|---|---|
| `places` | `[area, number of its name in the game, story flag of the visit, drawing (GuideArt.place)]`, in the order of the story; a list of flags: any of them; the key of a text instead of its number: a name of another kind; where the game takes the visit back, a fifth number is the flag that is on from then on: the record of all saves still knows it |
| `chests` | `[treasure flag, area, map, x, y]`, in pixels of the game's map from its upper left corner. Twice in a row: the same one on another version of its map. From 2048 on it is no treasure flag but that story flag (so everywhere) |
| `hidden` | The same for what lies hidden. `[flag, area]` alone: somebody gives it |
| `later` | `[[story flags], [treasure flags]]`: these can only be reached once all those flags are on. A third list: until all of these are on; a fourth: not from these maps. In two rows: either way will do |
| `cards` | The parts of the story, by flags: `from` until `to`; `optional` and `branch`: beside the main way |
| `warnings` | What can be missed: `id` is its own, `p` says how urgent it is (1 may be a last chance, 3 is only told when asked), `within`: only during this card; `kind` as in `Guide.java`, `ids` of what is stored `in` (`Guide.has`). Shown from the story flags `from` until `late`, when it is lost; `last`: a last chance from then on; `hide`, `done`: not shown any more; `needs`: only with these; `by`: without them it is lost by then; `areas`: only there; `maps`: who is on one of these is not too late yet; `keep`: it says more than the count of the place, and is shown beside it; `closes`: the areas in which its end lies; `soon`: while this flag is off it is still ahead (`soon` is also the sentence for that); `cost`: 2 = an achievement is lost in this save, 1 = another save makes up for it. Its texts are `text`, and in two short lines `head` (what) and `sub` (where and by when), `_one` for a single thing; `when`: by when, in a few words (`timed`: `sub` says it already); `now`: instead of `more` while it is a last chance. `end`: how far into the story its end lies |
| `also` | In a warning: more things, each with its own `kind`, `in` and `ids`. `if`: only once these flags are on; `late`: its own end; `calm`: that end is far away. `ahead`, also in the warning itself: what cannot be reached yet counts too |
| `lost` | `[treasure flag, text of what is in it, whether other chests hold the same]` of the chests that can be lost; no text: money, `-`: nothing |
| `sea` | The enemies that are only met at sea |
| `hints` | Shown from the story flag `from` until `until` (empty: to the end; or `["s", n, …]`: any of these flags, `["t", …]`: of the chests, `["w", n]`: a word that is learned): a nudge (`first`) and the `answer`. `areas`: where it comes before the others; `optional`: only there |
| `unless` | In a warning: the areas where it is not shown |
| `at` | In a warning or a hint whose sentence says "here" or "this place": the areas that it means. Elsewhere the name of that place stands before it |
| `live` | Where the enemies live that come while walking about: `[number, 1 = comes seldom, home, …]`, a home `[area, story flags from, story flags until, names of floors …]`. Instead of an area: -2 times the number of a map of the world is its open country, one less its sea |
| `ways` | How to get an achievement (`goal`) that no warning and no hint leads to, for who asks |
| `say` | Our words for counts and for the achievements (`goals`, by the game's name for each): one and many, `{n}` is the number. In a warning `{n}` is all that is missing; beside `{m}` enemies or `{p}` places only what is to be found |

## Testing

```sh
cd jit && cargo test --release                                     # x86-64 Linux; compares with the processor it runs on
JIT_PE=<GameAssembly.dll> JIT_BASE=182000000 JIT_ISA=arm cargo test --release offline::all -- --nocapture     # a whole module
JIT_VA=<address> … offline::clif                                   # one function, before and after the optimizer
tools/build_host_lazy.sh                                           # the Linux program: build/host-lazy/ffprhost
python -X utf8 tools/test_region.py                                # the region of the game and the dates of the saves
python -X utf8 tools/test_bc.py                                    # bc.cpp against Pillow and the games' textures; BC safety net on WARP (Windows, msys2)
```

The program and the app read settings from the environment. On Android they come from the property `debug.ffpr.env` (`A=1;B=2`) or from
`files/user/<game>/debug.env`. The useful ones:

| Setting | What it does |
|---|---|
| `W64_TRACE=1\|2\|3`, `W64_FILES=1`, `W64_EH_TRACE=1` | Windows calls, files, exceptions |
| `W64_WATCH=<s>` | Every so many seconds, says what each thread is doing if the game has stopped |
| `W64_PROF=1` | Samples all the threads to `prof.txt`; `tools/prof.py` reads it |
| `W64_INPUT`, `W64_CTL=<file>` | Orders for the keyboard, mouse and gamepad: at the start, or added to a file while it runs |
| `W64_RENDER_SIZE`, `W64_LANG`, `W64_CPUS` | Resolution, language, processors that the game sees |
| `W64_AHEAD`, `W64_AHEAD_PAUSE` | Threads and pause in ms between batches while translating ahead (`W64_AHEAD=0` turns it off; factory: `1` thread, `100` ms; `W64_AHEAD_PAUSE=0` removes the pause) |
| `HP_DXVK_LACKS=<feature or extension>,…` | DXVK sees a graphics chip without them (`tools/test_failure.sh`) |
| `W64_JIT_ORDER`, `NINAH_JIT_VERBOSE` | Memory order, messages of the translator |

Orders: `click:x:y`, `key:vk`, `pad:buttons[:frames]`, `hold:buttons:ms`, `stick:x:y[:ms]`, `text:abc`, `wait:ms`, separated by `;`. The
test build also takes `map:<map>:<point>`, `fight:<party>`, `event:<scene>`, `win:`, `state:<n>` and `peek:<address>`.

Not faults, although the log shows them, because the PC does the same: `FileNotFoundException (pal_anim)`, `callback is not
registered` on quitting. A `FormatException` when the list of saves opens is a date the game cannot read (see "The region and the
dates of the saves"): that save shows the current time.
