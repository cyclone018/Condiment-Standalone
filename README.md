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
  <a href="docs/INSTALL.md">Install guide</a> ·
  <a href="https://github.com/cyclone018/Condiment-Mods">Mod list</a> ·
  <a href="docs/modding/README.md">Make a mod</a> ·
  <a href="docs/LLM.md">For AI assistants</a>
</p>

Condiment Standalone is a modloader for **H3VR2** that runs **on the headset itself**. Install one app, tap
**PATCHR**, and pick mods from a built-in list. Under the hood it runs C# **BepInEx 6** plugins (HarmonyX,
Il2CppInterop) and native C++ mods inside the Quest build of the game.

<p align="center"><img src="patcher/art/screenshot-home.png" width="720" alt="The patcher's home screen: big coloured tiles, one per tool"></p>

## Get started

1. Download `Condiment_Standalone_CMOD_<version>.apk` from [Releases](../../releases/latest).
2. Install it on the Quest with SideQuest, or `adb install Condiment_Standalone_CMOD_<version>.apk`.
3. Close the game, open **Condiment Standalone Patcher** (Library → Unknown sources) and tap **PATCHR**.
4. Start the game. **The first start runs unmodded for a few minutes while Condiment prepares itself for your
   game version. When the controllers buzz, restart the game.** The version on the main menu then ends in
   `_CMOD_<version>`.

> **Read the [install guide](docs/INSTALL.md) first:** the first patch replaces the store game, which deletes its
> saves. The guide shows how to back them up and bring them back.

## The patcher

Everything happens on the headset, in one app.

| Tile | What it does |
|---|---|
| **PATCHR** | Patches the store game in one tap, or updates an already modded game (saves kept). Warns first about mods that need something missing, don't work together, or were made for another game version |
| **LAUNCHR** | Starts the game |
| **MODR** | Your mods (switch each on or off, save mod sets) and the mod lists, with one-tap installs, automatic updates, search, icons and a page per mod |
| **SETTR** | Your mods' settings files, edited on the headset |
| **UPDATR** | Updates the patcher itself when a new release is out |
| **TOOLR** | Start once without mods, find the mod that stops the game from starting, read or save the logs, back up and restore |
| **LOGR** | What the patcher is doing, step by step |
| **HELPR** | Opens the install guide |

The patcher only patches a game installed from the Meta store. It builds the modded game in its own private
storage, encrypted, so it never leaves an installable copy of the game lying around.

## Mods

| Where | What's there |
|---|---|
| [**Condiment-Mods**](https://github.com/cyclone018/Condiment-Mods) | Mods made or checked for Quest. Shown under **MODR > Browse** |
| [**RETUBED-Mods**](https://github.com/TimBuckrue/RETUBED-Mods) | PC mods (BepInEx 5), run on Quest through the **RETUBED Compat Layer** (alpha) from Condiment-Mods. Under **MODR > RETUBED** |
| **Your own lists** | Any GitHub repository laid out like Condiment-Mods, added with **Browse > Repositories...** |
| **A file** | Any `.dll`, `.so` or `.zip` on the headset, with **MODR > Add mods...** |

Every mod shows a **Quest rating** badge, like Steam Deck ratings: **Functional**, **Borked** or **Not Tested**,
with the reason on its page. Mods from outside Condiment-Mods are marked as not reviewed, and the patcher warns
before installing them.

## Make your own

| | |
|---|---|
| **C# plugins** | Normal BepInEx 6 IL2CPP plugins: `BasePlugin`, Harmony patches, config files, your own `MonoBehaviour`s. Plus Condiment's API: one live-reloaded settings file, a **Mods** tab in the game's own settings app, controller buttons and hotkeys with buzz feedback, per-frame callbacks |
| **Native mods** | arm64 `.so` files with a small C API: hooks, IL2CPP lookups, settings, controller input |

```csharp
[BepInPlugin("you.mymod", "My Mod", "1.0.0")]
public class Plugin : H3Plugin {
    protected override string Key => "mymod";
    static Plugin I;
    protected override void Init() {
        I = this;
        Menu.Toggle("Log every shot", "mymod.log_shots", true);           // shows in the game's Mods tab
        Patch(typeof(FirearmBase), nameof(FirearmBase.Fire), postfix: nameof(AfterFire));
    }
    static void AfterFire(FirearmBase __instance) {
        if (Cfg.Bool("mymod.log_shots", true)) I.Log.LogInfo($"bang: {__instance.gameObject.name}");
    }
}
```

Start with the **[modding guide](docs/modding/README.md)**: setup, finding and patching game code, the API,
the IL2CPP and Quest quirks that crash things, debugging and publishing. Working with an AI assistant? Point it
at **[docs/LLM.md](docs/LLM.md)** (or [`llms.txt`](llms.txt)): one page with the rules, a tested template and the
API.

## Compatibility

- **Game build:** tested with **20261221A** (Unity 6000.3.3f1, arm64); see `TESTED_GAME_VERSION`. The loader
  works on other builds (each headset makes its game wrappers from its own copy), but mods that patch renamed game
  code need updating.
- **Leaderboards:** score uploads are always blocked while mods are loaded. If the loader can't block them, it
  loads no mods at all.
- **Version:** see `VERSION`. A new APK is built every week and on every release.

> Unofficial and not affiliated with RUST LTD. H3VR2 belongs to RUST LTD. This repository contains no game files:
> you need your own copy of the game, and everything made from it (the APK, the generated wrappers) stays on your
> machine or headset.

## Documentation

| | |
|---|---|
| [Installing](docs/INSTALL.md) | The patcher app or a PC with adb, saves, uninstalling |
| [Modding guide](docs/modding/README.md) | Everything about making C# mods, from setup to publishing |
| [LLM reference](docs/LLM.md) | The modding rules and API on one page, for AI assistants |
| [Native mods](docs/NATIVE_MODS.md) | C++ mods and the `H3ModAPI` |
| [Building](docs/BUILDING.md) | Toolchain, build scripts, the patcher app, the weekly GitHub build |
| [How it works](docs/HOW_IT_WORKS.md) | The loader, the .NET host, the payload, the patcher's internals |

<details>
<summary><b>Repository layout</b></summary>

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
docs/          install, modding, building and internals docs
.github/       the weekly APK build (GitHub Actions)
```
</details>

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
