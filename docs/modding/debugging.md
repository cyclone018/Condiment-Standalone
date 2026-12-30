# Debugging

## Where the logs are

| Log | How to read it |
|---|---|
| Live, everything | `adb logcat -s H3Mod`. Loader lines, the .NET host, and every BepInEx line as `[C#] [BepInEx Info :My Mod] ...` |
| BepInEx log of this run | `files/BepInEx/LogOutput.log` on the headset |
| Loader log of this run | `files/mods/loader.log` |
| Copies the patcher can read | `/sdcard/Android/obb/com.rustltd.h3vr2/condiment/logs/` (this run) and `logs/previous/` (the run before) |
| Native crashes | `adb logcat -b crash`, or `adb logcat | grep -A40 "Fatal signal"` |

`files/` is `/sdcard/Android/data/com.rustltd.h3vr2/files/`. Players can read and save the logs from the patcher:
**TOOLR > Logs**.

**When the game crashes, read logcat, not the log file.** The log files are written in chunks, so the last
lines before a crash are often missing from them. `adb logcat -d -v time | grep -E "My Mod|Fatal signal"`
shows exactly how far your code got.

## Logging well

```csharp
Log.LogInfo($"found {n} guns");      // in your plugin class (BasePlugin's ManualLogSource)
Log.LogWarning("...");  Log.LogError("...");
Plugin.I.Log.LogInfo("...");          // from elsewhere: keep a static reference to your plugin
```
Log what you found when you set up ("patched 3 overloads", "no Player yet"), and log once instead of every frame.
While working on a patch, logging its arguments and result is the fastest way to learn what a game method does.

## A crash, step by step

The game closing with no exception in the log means native code crashed. To find which line of yours caused it:

1. `adb logcat -d -v time | grep -E "\[My Mod\]|Fatal signal"`: the last line of yours before `Fatal signal` is
   where it went wrong. Add more log lines around it if you need to narrow it down.
2. `adb logcat -b crash -d`: the native backtrace. Frames in `libil2cpp.so` or `libunity.so` are the game and
   Unity; frames in `<anonymous:...>` are .NET code (yours, BepInEx or Il2CppInterop).
3. Remove other mods while you test (move their files out of `BepInEx/plugins/`, or use `<key>.load = false`
   for H3Plugins and native mods). If the crash only happens together with another mod, say so in your bug report
   to its author.
4. Check the [crash list](il2cpp.md) and [what can't be patched](game-code.md#what-cant-be-patched-or-needs-care):
   most crashes are one of those.

If the game freezes instead, set `loader.watchdog_seconds = 10` in `config.ini`: when frames stop for that long,
the loader logs where the main thread is stuck, then crashes the game so you get a backtrace.

## When the game won't start at all

Players (and you) have **TOOLR** in the patcher:

- **Start without mods**: one start with no mods at all (safe mode), to check the game itself is fine.
- **Find the mod that breaks the game**: turns mods off half at a time over a few starts until it finds the one.
- **Logs**: read them, or save them to a zip to attach to a bug report.

## What the messages mean

| Message | Means | Do |
|---|---|---|
| `X.Y not found (game changed?)` | `Patch()` found no method of that name | The game renamed it, or it's in a base class: patch the class that declares it |
| `can't patch X.Y(n args): ...` | Harmony refused the method | Often abstract, or too short to hook: see [patching](game-code.md#what-cant-be-patched-or-needs-care) |
| `init failed: ...` | Your `Init()` threw | The stack trace says where; the rest of `Init()` didn't run |
| `<Class> frame callback failed, removed` | An `OnFrame` callback threw | It won't run again this session. Catch inside it if a failure is expected |
| `During invoking native->managed trampoline` + an exception | A patch (or code the game called into) threw | The game's call returned 0/null/false; read the exception under it |
| `not a generic method definition` | A generic Unity method (`GetComponent<T>()`, ...) | Use `UnityX` or the `Il2CppType.Of<T>()` overloads |
| `MissingMethodException`, `TypeLoadException` on load | Built against wrappers from another game build | Regenerate the wrappers for the build on the headset and rebuild |
| `Could not load file or assembly 'X'` | A DLL your mod uses isn't on the headset | Ship it next to yours (package as a `.zip`) |
| `Fatal signal 11 (SIGSEGV)`, `fault addr` a tiny number like `0x5` | A wrapper made from a whole number: `new WaitForSeconds(5)` wraps address 5 | Pass the exact type: `new WaitForSeconds(5f)` ([numbers in constructors](il2cpp.md#numbers-in-wrapper-constructors)) |
| `<key>.load = false: not loaded` | `config.ini` switches your mod off | Set it to `true` or remove the line |

## Quicker iterations

- `./push.sh` only copies changed files, so it's quick.
- Settings in `config.ini` apply live: put the numbers you're tuning there instead of rebuilding.
- `adb shell am force-stop com.rustltd.h3vr2` closes the game; start it again from the headset.

Next: [Publishing](publishing.md).
