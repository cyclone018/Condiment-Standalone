# Installing Condiment Standalone

There are two ways in. Both end with the same modded game on the headset.

- **A. The patcher app**: one APK that patches the game on the headset. Easiest, and the way to give it to
  someone else.
- **B. From a PC with adb**: build the modded APK on the PC and push files with `push.sh`. Best while making mods.

Both need **developer mode** on the Quest (Meta Horizon app → your headset → Developer mode) and the game
installed from the Meta store, **launched once** so it has downloaded its content (several GB).

## Before you start: saves

Android only installs an app over another one signed with the same key. The store game is signed by its
publisher, so the **first** install of the modded game requires uninstalling the store game, which **deletes its
saves and settings**. (Later updates of the modded game keep them.)

To keep your progress, back up the saves first, from a PC:
```bash
adb pull /sdcard/Android/data/com.rustltd.h3vr2/files/SaveData saves_backup
```
To restore them into the modded game, push each file into the `mods/` folder with its path flattened (`/` → `__`),
prefixed with `import__`, before the modded game's first start:
```bash
cd saves_backup && find . -type f | while read f; do
  n="import__$(echo "${f#./}" | sed 's|/|__|g')"
  adb push "$f" "/sdcard/Android/data/com.rustltd.h3vr2/files/mods/$n"
done
```
The loader rebuilds `SaveData` from them on the next start. It only does so when there's no `SaveData` yet, so it
can never overwrite progress.

## A. The patcher app

1. Get `Condiment_Standalone_CMOD_<version>.apk` from the repository's Releases page (a new build every week), or
   build it yourself ([Building](BUILDING.md), `./build_patcher.sh`).
2. Install it: `adb install Condiment_Standalone_CMOD_<version>.apk`, or sideload it with SideQuest. A newer patcher
   that won't install over an older one ("signatures do not match") needs the old patcher uninstalled first; that
   only removes the patcher app, not the game.
3. **Close the game.** The game takes over the screen and would close the installer's prompts.
4. On the headset open **Library → Unknown sources → Condiment Standalone Patcher**.
5. It shows the installed game version and the version the patcher was tested with (it still patches others,
   with a warning). Tap **Patch game**
   (**Update game** / **Refresh game** on an already-modded game).
   - The first time it asks to be allowed to install apps; allow it and tap Patch again.
   - Building the modded game takes about a minute.
   - **Only a store copy is patched.** Before the first patch the patcher checks that the game was installed by
     the Meta store and is signed by its developer; a copy from anywhere else (sideloaded, or changed) is refused.
     A game the patcher already modded is updated as usual.
   - The modded game is built in the patcher's private storage, encrypted with a key that never leaves the headset,
     so no installable copy of the game is left where other apps, file managers or adb can reach it. The last build
     is kept there, so the modded game can be installed again without rebuilding.
   - **First patch over the store game:** it moves the game's content (the `.hdog` files in
     `Android/obb/com.rustltd.h3vr2`) aside, asks you to confirm uninstalling the store version, installs the
     modded game, then puts the content back. If it can't move the content safely, it stops before uninstalling.
   - **Already modded:** it installs over it and keeps your saves.
6. Start the game (the patcher has a **Launch game** button).
   - **First start** (and the first start after every game update): the mods unpack, then Condiment builds the
     game's C# wrappers in the background, which takes a few minutes. Meanwhile the game runs normally but without
     C# mods. When it's done the controllers buzz three times ("mods ready"): **restart the game**.
   - From then on, every start loads the mods. The main menu's version text ends in `_CMOD_<version>`, and once a
     mod registers settings, the game's settings app has a **Mods** tab.

### Signing keys

Each headset's patcher makes its own signing key in the Android Keystore on first use, so games it patches can be
updated in place by the same patcher later. A patcher built with `EMBED_KEY=1` carries *your* PC key instead, so the
headset and `patch_apk.sh` builds can update each other. Keep such a patcher to yourself.

## Adding mods on the headset (mod installer)

The patcher's **Mods** list has two tabs.

**Browse** lists the mods in the public [Condiment-Mods](https://github.com/cyclone018/Condiment-Mods) repo (the
headset needs to be online). Tap **Install** on a mod, then **Update game**. The patcher checks every download
against the size and SHA-256 in the repo's list. **Update** means a different file of that name is installed, e.g.
an older version. To list a mod there, see that repo's README.

**Updates.** When the patcher opens, it checks for a newer patcher release here on GitHub; if there is one, tap
**Update patcher** (the download is checked against GitHub's SHA-256, and Android only installs it over a patcher
signed with the same key). Mods installed from **Browse** that have a new version in the list are downloaded on
their own, unless the new version was made for another game version; a ● badge marks them until the next
**Update game** puts them in the game.

**Installed** shows the mods the next patch or update puts in the game. To add a file you have, download it on the
Quest (e.g. with its browser into Downloads), then:
1. Open the patcher, tap **Add mods...** and pick one or more files:
   - `.dll`: a BepInEx 6 IL2CPP plugin, goes to `BepInEx/plugins/`
   - `.so`: a native Condiment mod, goes to `mods/`
   - `.zip`: a mod package. Its `BepInEx/plugins/`, `BepInEx/config/` and `mods/` folders are installed as they
     are (also `plugins/` and `config/` at the top); other `.so` files go to `mods/`, everything else to
     `BepInEx/plugins/<zip name>/`. Nothing can replace BepInEx itself, the runtime or your `mods/config.ini`.
2. Tap **Update game**. The patcher rebuilds the game with them (about a minute) and installs the update, which
   keeps your saves.

**Remove** takes a mod off the list; the next **Update game** deletes it from the game too.
Mods made for H3VR (the first game) or for BepInEx 5 don't work.

## B. From a PC with adb

Needs the toolchain ([Building](BUILDING.md)).

```bash
adb shell pm path com.rustltd.h3vr2                     # -> package:/data/app/.../base.apk
adb pull /data/app/<...>/base.apk original/base.apk
./gen_interop.sh                                        # game wrappers for this version
./patch_apk.sh                                          # -> out/h3vr2_modded.apk, signed with keystore/condiment.jks
```
First install only (this deletes saves: back them up first, see above):
```bash
adb pull /sdcard/Android/obb/com.rustltd.h3vr2 obb_backup      # the game content: uninstalling deletes it
adb uninstall com.rustltd.h3vr2
adb install out/h3vr2_modded.apk
adb shell mkdir -p /sdcard/Android/obb/com.rustltd.h3vr2
adb push obb_backup/. /sdcard/Android/obb/com.rustltd.h3vr2/
```
Then push the runtime, BepInEx and your mods (do this with the game closed):
```bash
./push.sh
```
If you made wrappers with `./gen_interop.sh`, `push.sh` pushes them too and the first start loads mods right away;
without them the headset builds its own on the first start, as above.
Later loader updates: `./patch_apk.sh && adb install -r out/h3vr2_modded.apk` (keeps data, same key).
Mod changes: `./push.sh`, then restart the game.

**Keep `keystore/condiment.jks`.** A modded game signed with a different key can't be updated in place.

## Checking it works

```bash
adb logcat -s H3Mod
```
You should see `Condiment Standalone <version>`, `leaderboard uploads blocked: yes / yes`, the .NET host start
BepInEx (or, on a first start, `interop: ... wrappers ready`), and your plugins load when the first scene starts. The same lines are in `files/mods/loader.log` on the headset, and
BepInEx writes `files/BepInEx/LogOutput.log`.

## Turning mods off, and uninstalling

- One mod: `<name>.load = false` in `config.ini` (on the headset at
  `/sdcard/Android/data/com.rustltd.h3vr2/files/mods/config.ini`), then restart the game.
- All C# mods: `dotnet_host.load = false`.
- Back to the store game: uninstall the game, reinstall it from the Meta store. (Uninstalling deletes saves and
  content; back them up as above.)

## Game updates

A store update can't install over the modded game (different signature). To move to a new game version: back up
saves, uninstall, install and launch the new store version once, then patch again (the first start then builds
wrappers for the new version). Check the log for `FAILED` hooks and plugin warnings like
`... not found (game changed?)`: those mods need fixing for the new version; the rest keep working.
