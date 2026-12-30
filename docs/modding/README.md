# Making mods for Condiment Standalone

This is the full guide to writing mods for H3VR2 on Quest with Condiment Standalone. If you only want to try
one quickly, [Getting started](getting-started.md) gets a plugin onto your headset in about ten minutes.

Using an AI assistant to write your mod? Give it [`docs/LLM.md`](../LLM.md): one page with the rules, the API
and the mistakes that crash the game, written for a language model to follow.

## Which kind of mod?

| | C# plugin (BepInEx 6) | Native mod (C++) |
|---|---|---|
| Language | C#, .NET 8 | C++17, arm64 |
| Reaches the game through | Generated C# wrappers + HarmonyX | Raw IL2CPP lookups + inline hooks |
| Good for | Almost everything: gameplay changes, new components, UI, settings | Tiny hooks, code that must run before .NET starts |
| Guide | This guide | [Native mods](../NATIVE_MODS.md) |

Pick a C# plugin unless you have a reason not to. Everything below is about C# plugins.

PC mods for H3VR2 (RETUBED, BepInEx 5) can run on Quest through the **RETUBED Compat Layer** in the mod list,
but that's a compatibility path for existing PC mods. New Quest mods should be BepInEx 6 plugins written
against this guide. Mods for the first H3VR (`FistVR`) are a different game and don't run at all.

## The guide

1. [Getting started](getting-started.md): tools, the game's wrappers, your first plugin, the edit-build-test loop
2. [Finding and patching game code](game-code.md): reading the wrappers, Harmony on IL2CPP, what can't be patched
3. [The Condiment API](api.md): settings, the Mods menu, controller input, per-frame code, all of `H3Mod`
4. [IL2CPP and Unity on Quest](il2cpp.md): how the wrappers differ from normal C#, and the things that crash
5. [Debugging](debugging.md): logs, crashes, the patcher's tools, what common errors mean
6. [Publishing](publishing.md): packaging, the Condiment-Mods list, your own list, updates and ratings

## What a plugin is, in one paragraph

The game is a Unity game compiled to native arm64 code (IL2CPP). Condiment starts a .NET 8 runtime inside it
and runs BepInEx 6, which loads your plugin DLL from `BepInEx/plugins/`. Your plugin sees the game's classes
as C# wrapper types (`Il2CppFootlong.FirearmBase`, `UnityEngine.GameObject`, ...) that forward each call to
the native code. You change the game's behaviour by patching its methods with HarmonyX (code that runs before or
after the game's own), by adding your own components to game objects, and by calling the game's methods
yourself. Condiment adds a small API on top (`H3Mod`) for a shared settings file, a Mods tab in the game's
settings app, controller buttons and per-frame callbacks.

## Ground rules

- **Never ship game files** or anything made from them: the APK, `.hdog` content, the generated wrappers in
  `work/interop`. Your mod is your DLL and your own assets.
- **Leaderboards are off while mods are loaded**, by design. Don't try to get around it.
- **Mods for one game build.** Tested build: see `TESTED_GAME_VERSION` (currently `20261221A`). A game update
  can rename or change what you patch; write mods that log and carry on when something is missing.
