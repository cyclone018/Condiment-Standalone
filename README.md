<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/logo-dark.png">
    <img src="docs/images/logo-light.png" width="560" alt="Condiment Standalone">
  </picture>
</h1>

<p align="center">
  <b>A Standalone Modloader for Hot Dogs, Horseshoes &amp; Hand Grenades 2 on Meta Quest 3/3S.</b>
</p>

<p align="center">
  <a href="https://github.com/cyclone018/Condiment-Standalone/releases/latest"><b>Download the patcher</b></a> ·
  <a href="https://github.com/cyclone018/Condiment-Standalone/wiki">Wiki</a> ·
  <a href="https://github.com/cyclone018/Condiment-Standalone/wiki/Installing">Install guide</a> ·
  <a href="https://github.com/cyclone018/Condiment-Mods">Mod list</a> ·
  <a href="https://github.com/cyclone018/Condiment-Standalone/wiki/Modding-Guide">Make a mod</a> ·
  <a href="https://github.com/cyclone018/Condiment-Standalone/wiki/For-AI-Assistants">For AI assistants</a>
</p>

Condiment Standalone is a modloader for **H3VR2** that runs **on the headset itself**. Install one app, tap
**PATCHR**, and pick mods from a built-in list. Under the hood it runs C# **BepInEx 6** plugins (HarmonyX,
Il2CppInterop) and native C++ mods inside the Quest build of the game.

<p align="center"><img src="patcher/art/screenshot-home.png" width="720" alt="The patcher's home screen: big coloured tiles, one per tool"></p>

## Get started

1. Download `Condiment_Standalone_CMOD_<version>.apk` from [Releases](../../releases/latest).
2. Install it on the Quest with SideQuest, or `adb install Condiment_Standalone_CMOD_<version>.apk`.
3. Close the game, open **Condiment Standalone Patcher** (Library → Unknown sources) and tap **PATCHR**.
4. Start the game. **The first start runs unmodded for a few minutes. When the controllers buzz, restart the game.**

> **The first patch replaces the store game, which deletes its saves.** Back them up first:
> [Saves and Backups](https://github.com/cyclone018/Condiment-Standalone/wiki/Saves-and-Backups).

## Check the Wiki For More Information

| | |
|---|---|
| **Players** | [Installing](https://github.com/cyclone018/Condiment-Standalone/wiki/Installing) · [The Patcher](https://github.com/cyclone018/Condiment-Standalone/wiki/The-Patcher) · [Mods](https://github.com/cyclone018/Condiment-Standalone/wiki/Mods) · [Settings](https://github.com/cyclone018/Condiment-Standalone/wiki/Settings) · [Updating](https://github.com/cyclone018/Condiment-Standalone/wiki/Updating) · [Troubleshooting](https://github.com/cyclone018/Condiment-Standalone/wiki/Troubleshooting) · [FAQ](https://github.com/cyclone018/Condiment-Standalone/wiki/FAQ) · [Reporting Problems](https://github.com/cyclone018/Condiment-Standalone/wiki/Reporting-Problems) |
| **Modders** | [Modding Guide](https://github.com/cyclone018/Condiment-Standalone/wiki/Modding-Guide) · [The Condiment API](https://github.com/cyclone018/Condiment-Standalone/wiki/Modding-API) · [Native Mods](https://github.com/cyclone018/Condiment-Standalone/wiki/Native-Mods) · [For AI Assistants](https://github.com/cyclone018/Condiment-Standalone/wiki/For-AI-Assistants) ([`llms.txt`](llms.txt)) |
| **Internals** | [Building](https://github.com/cyclone018/Condiment-Standalone/wiki/Building) · [How It Works](https://github.com/cyclone018/Condiment-Standalone/wiki/How-It-Works) |

Mods live in [**Condiment-Mods**](https://github.com/cyclone018/Condiment-Mods), and PC mods from
[RETUBED-Mods](https://github.com/TimBuckrue/RETUBED-Mods) run through the RETUBED Compat Layer (alpha).
Tested with game build **20261221A**. Leaderboard score uploads are always blocked while mods are loaded.

> Unofficial and not affiliated with RUST LTD. H3VR2 belongs to RUST LTD. This repository contains no game files:
> you need your own copy of the game, and everything made from it (the APK, the generated wrappers) stays on your
> machine or headset.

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
