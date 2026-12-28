# Condiment Standalone

A modloader for **Hot Dogs, Horseshoes & Hand Grenades 2** (H3VR2) running **standalone on Meta Quest**.
It runs C# **BepInEx 6** plugins (HarmonyX, Il2CppInterop) and native C++ mods inside the Quest build of the game.
No PC is needed once a headset is set up.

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

Supported game build: **20261221A** (Unity 6000.3.3f1, arm64). Other builds need their wrappers regenerated
(`./gen_interop.sh`), and mods that patch renamed game code need fixing.

## Documentation

| | |
|---|---|
| [Installing](docs/INSTALL.md) | Patcher app or PC + adb, saves, uninstalling |
| [Building](docs/BUILDING.md) | Toolchain setup, the build scripts, making the patcher app |
| [Making C# mods](docs/PLUGINS.md) | BepInEx plugins: project setup, the Condiment API, IL2CPP pitfalls, debugging |
| [Making native mods](docs/NATIVE_MODS.md) | C++ mods and the `H3ModAPI` |
| [How it works](docs/HOW_IT_WORKS.md) | Loader, .NET host, payload, patcher internals |

## Quick start (PC with adb, Linux)

```bash
./setup.sh                                   # download the toolchain into tools/ (once)
adb shell pm path com.rustltd.h3vr2          # find the installed game's APK, then pull it:
adb pull <path>/base.apk original/base.apk
./gen_interop.sh                             # make the game's C# wrappers (once per game version)
./build_patcher.sh 20261221A                 # -> out/Condiment_Standalone_Patcher.apk
adb install out/Condiment_Standalone_Patcher.apk
```
Then open **Condiment Standalone Patcher** on the headset (Library → Unknown sources) and tap **Patch game**.
Read [Installing](docs/INSTALL.md) first: the first patch deletes the game's saves.

## Layout

```
loader/        libmain.so: the loader (replaces Unity's libmain.so in the APK)
host/          dotnet_host.so: starts .NET + BepInEx, Dobby-compatible hook API, audio for mods
include/       h3mod.h (native mod API), mod_helpers.h
dotnet/        H3Mod.Host (C# side of the host + plugin API), InteropGen (wrapper generator)
patcher/       the on-headset patcher app (plain Java, no Android Studio needed)
examples/      SamplePlugin (C#), native/slowmo.cpp (C++)
plugins/       your C# plugin projects (plugins/<Name>/<Name>.csproj)
mods/          your native mods (mods/<name>.cpp)
scripts/       APK patching and payload packing used by the shell scripts
```

## License

Condiment Standalone's own code is MIT licensed ([LICENSE](LICENSE)).

## Credits

- [BepInEx](https://github.com/BepInEx/BepInEx) 6 (LGPL-2.1), [Il2CppInterop](https://github.com/BepInEx/Il2CppInterop)
  (LGPL-3.0), [HarmonyX](https://github.com/BepInEx/HarmonyX) (MIT): downloaded by `setup.sh` and shipped inside
  the patcher app unmodified.
- .NET 8 Mono runtime for Android ([dotnet/runtime](https://github.com/dotnet/runtime), MIT).
- [And64InlineHook](https://github.com/Rprop/And64InlineHook) (MIT), in `third_party/`, with a fix for decoding
  negative `adr`/`adrp` offsets.
