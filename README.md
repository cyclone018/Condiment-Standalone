<p align="center"><img src="patcher/art/icon-512.png" width="140" alt="Condiment Standalone icon: a mustard squeeze bottle"></p>

<h1 align="center">Condiment Standalone</h1>

<p align="center">
  <b>Mods for Hot Dogs, Horseshoes &amp; Hand Grenades 2 on Meta Quest. No PC needed.</b><br>
  <a href="https://github.com/cyclone018/Condiment-Standalone/releases/latest">Download the patcher</a> ·
  <a href="docs/INSTALL.md">Install guide</a> ·
  <a href="https://github.com/cyclone018/Condiment-Mods">Mods</a> ·
  <a href="docs/PLUGINS.md">Make a mod</a>
</p>

A modloader for **H3VR2** running **standalone on Meta Quest**. It runs C# **BepInEx 6** plugins (HarmonyX,
Il2CppInterop) and native C++ mods inside the Quest build of the game. Install the patcher on the headset, tap
**PATCHR**, and pick mods from the built-in list.

<p align="center"><img src="patcher/art/screenshot-home.png" width="720" alt="The patcher's home screen: PATCHR, LAUNCHR, MODR, UPDATR, LOGR and HELPR tiles"></p>

## The patcher

| Tile | What it does |
|---|---|
| **PATCHR** | Patches the store game in one tap, or updates / refreshes an already modded game (saves kept). Warns first about mods that need something missing, don't work together, or were made for another game version |
| **LAUNCHR** | Starts the game |
| **MODR** | Your mods (turn each on or off, save mod sets), the [Condiment-Mods](https://github.com/cyclone018/Condiment-Mods) list, [RETUBED-Mods](https://github.com/TimBuckrue/RETUBED-Mods) (PC mods, untested on Quest) and repositories you add. One-tap install with what a mod needs, automatic updates, search, icons, and a full page per mod |
| **SETTR** | Your mods' settings files, edited on the headset |
| **UPDATR** | Updates the patcher itself when a new release is out |
| **TOOLR** | Start the game once without mods, find the mod that stops it from starting, read or save the logs, back up and restore |
| **LOGR** | What the patcher is doing, step by step |
| **HELPR** | Opens the install guide |

It only patches a game installed from the Meta store, and keeps the modded game it builds encrypted in its own
private storage, so it never leaves an installable copy of the game lying around.

> Unofficial and not affiliated with RUST LTD. H3VR2 belongs to RUST LTD. This repository contains no game files:
> you need your own copy of the game, and everything game-derived (the APK, the generated wrappers) stays on
> your machine. Leaderboard uploads are always blocked while mods are loaded (see [How it works](docs/HOW_IT_WORKS.md)).

## What you get

- **BepInEx 6 (IL2CPP) on Android**: normal BepInEx plugins (`BasePlugin`, Harmony patches, config files,
  injected `MonoBehaviour`s), on the .NET 8 Mono runtime, started inside the game by the loader.
- **Native mods**: arm64 `.so` files with a small C API (hooks, il2cpp lookups, config, controller input).
- **A "Mods" tab in the game's own settings app**: toggles, sliders, choices and buttons that mods register,
  saved in one live-reloaded `config.ini`.
- **Controller hotkeys** with haptic feedback, a frame callback, and microphone / positioned-audio support for mods.
- **Condiment Standalone Patcher**: an Android app for the headset that patches the installed game in one tap,
  keeping the game's downloaded content, and updates an already-patched game in place (saves kept).

Tested game build: **20261221A** (Unity 6000.3.3f1, arm64), see `TESTED_GAME_VERSION`. Other builds work as far as
the loader goes (wrappers are made per game version on the headset); mods that patch renamed game code need fixing.
The current version is in `VERSION`.

## Documentation

| | |
|---|---|
| [Installing](docs/INSTALL.md) | Patcher app or PC + adb, saves, uninstalling |
| [Building](docs/BUILDING.md) | Toolchain setup, the build scripts, making the patcher app, the weekly GitHub build |
| [Making C# mods](docs/PLUGINS.md) | BepInEx plugins: project setup, the Condiment API, IL2CPP pitfalls, debugging |
| [Making native mods](docs/NATIVE_MODS.md) | C++ mods and the `H3ModAPI` |
| [How it works](docs/HOW_IT_WORKS.md) | Loader, .NET host, payload, patcher internals |

## Quick start

1. Download `Condiment_Standalone_CMOD_<version>.apk` from [Releases](../../releases) (built automatically every week).
2. Install it on the Quest: `adb install Condiment_Standalone_CMOD_<version>.apk`, or with SideQuest.
3. Close the game, open **Condiment Standalone Patcher** (Library → Unknown sources), tap **Patch game**.
4. Start the game. **The first time, it runs unmodded for a few minutes while Condiment prepares the mods for your
   game version; when the controllers buzz, restart it. The main menu's version then ends in `_CMOD_<version>`.**

To add more mods later, pick them under **Mods > Browse** in the patcher (from [Condiment-Mods](https://github.com/cyclone018/Condiment-Mods)) or with **Add mods...**, then tap **Update game** (keeps your saves).

Read [Installing](docs/INSTALL.md) first: the first patch deletes the game's saves.

The APK contains nothing from the game: each headset builds the game's C# wrappers itself from its installed copy.

## Layout

```
loader/        libmain.so: the loader (replaces Unity's libmain.so in the APK)
host/          dotnet_host.so: starts .NET + BepInEx, Dobby-compatible hook API, audio for mods
include/       h3mod.h (native mod API), mod_helpers.h
dotnet/        H3Mod.Host (C# side of the host + plugin API, builds the wrappers on the headset),
               PluginHelpers (source compiled into plugins), InteropGen (PC wrapper generator)
patcher/       the on-headset patcher app (plain Java, no Android Studio needed)
examples/      SamplePlugin (C#), native/slowmo.cpp (C++)
plugins/       your C# plugin projects (plugins/<Name>/<Name>.csproj)
mods/          your native mods (mods/<name>.cpp)
scripts/       APK patching and payload packing used by the shell scripts
.github/       the weekly APK build (GitHub Actions)
```

## License

Condiment Standalone's own code is MIT licensed ([LICENSE](LICENSE)).

## AI Disclosure 
Yes, AI was used heavily for this project. This project was mostly intended to be a hobby project to just see if it was possible to mod the game in this context. However, I believe it would be cool to show the world what we had came up with into what pertains to the modding of this amazing game. AS this is a hobby project, don't expect me to be on top of it constantly. If something doesnt work, a report/logs/anything would be amazing! Feature Requests would be appreciated too.

**Models Used:**
- Claude Opus 5.5 (Medium)

## Credits

- [BepInEx](https://github.com/BepInEx/BepInEx) 6 (LGPL-2.1), [Il2CppInterop](https://github.com/BepInEx/Il2CppInterop)
  (LGPL-3.0), [HarmonyX](https://github.com/BepInEx/HarmonyX) (MIT): downloaded by `setup.sh` and shipped inside
  the patcher app unmodified.
- .NET 8 Mono runtime for Android ([dotnet/runtime](https://github.com/dotnet/runtime), MIT).
- [And64InlineHook](https://github.com/Rprop/And64InlineHook) (MIT), in `third_party/`, with a fix for decoding
  negative `adr`/`adrp` offsets.
