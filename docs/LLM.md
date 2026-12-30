# Condiment Standalone: reference for AI assistants writing mods

> This page is written for a language model helping someone write a mod for **Hot Dogs, Horseshoes & Hand
> Grenades 2 (H3VR2) on Meta Quest** with **Condiment Standalone**. It's self-contained: the rules, a working
> template, the API, and the mistakes that crash the game. Human-oriented docs: `docs/modding/`.
> Facts marked (tested) were checked on a Quest 3, game build 20261221A.

## 1. What you're targeting

- Game: H3VR2, package `com.rustltd.h3vr2`, Unity 6000.3.3f1, **IL2CPP, arm64, Android**. Tested build `20261221A`.
- Mod framework: **BepInEx 6 (IL2CPP, build be.794)** + **HarmonyX** + **Il2CppInterop**, on **.NET 8 Mono for
  Android**, started by Condiment's loader. Plus Condiment's own API (`H3Mod` namespace).
- A mod is a C# class library (`net8.0`) that compiles against generated wrapper DLLs of the game.
- **Not** H3VR (the first game, `FistVR`, Mono, BepInEx 5): different game, different code. Never use `FistVR`
  types, H3VR tutorials, `BaseUnityPlugin`, or BepInEx 5 APIs.
- **Not** PC: no Windows APIs, no desktop input, no `UnityEngine.Input` keyboard. Input is VR controllers.

## 2. Hard rules (follow all of them)

1. Plugin class: `[BepInPlugin("author.modname", "Display Name", "1.0.0")]` on a class deriving from
   `H3Mod.H3Plugin` (preferred) or `BepInEx.Unity.IL2CPP.BasePlugin`. Never `BaseUnityPlugin`.
2. Game types are in `Il2Cpp`-prefixed namespaces: `using Il2CppFootlong;` (`Il2CppFootlong.FirearmBase`,
   `Il2CppFootlong.Player`, `Il2CppFootlong.FirearmModules.Chamber`, `Il2CppFootlong.Content.ItemDef`...).
   Unity types stay `UnityEngine.*`. Game .NET types are `Il2CppSystem.*`.
3. **Never invent game classes or members.** You can't see the game's code; the user can (in
   `work/interop/*.dll` with ILSpy, or by compiling). If you need a class or method you aren't sure exists, say
   so, write the code with a clearly marked guess, and ask the user to check the name. Compiler errors are the
   ground truth.
4. Casts: `obj.TryCast<T>()` / `obj.Cast<T>()`. Never `as T`, `is T` or `(T)obj` on game objects.
5. Unity generic methods fail at run time on this game ("not a generic method definition"):
   - never `GetComponent<T>()`, `GetComponentInChildren<T>()`, `GetComponents<T>()`, `Instantiate<T>()`,
     `FindObjectOfType<T>()`, `AddComponent<T>()` on a GameObject;
   - use `go.Comp<T>()`, `go.CompInChildren<T>()`, `go.Comps<T>()`, `go.CompsInChildren<T>()`,
     `UnityX.Clone(obj, parent)` (Condiment helpers), or the `System.Type` overloads with `Il2CppType.Of<T>()`
     plus `.TryCast<T>()`;
   - `go.AddComponent(Il2CppType.Of<T>()).Cast<T>()` to add a component.
6. **Pass exact numeric types to wrapper constructors**: `new WaitForSeconds(5f)`, never `new WaitForSeconds(5)`.
   Every wrapper has a `(IntPtr pointer)` constructor, and in C# 11+ an `int` converts to `IntPtr` (`nint`) in
   preference to `float`, so `WaitForSeconds(5)` wraps address 5 and crashes the game (tested: SIGSEGV, fault addr
   0x5). Cast `int` variables: `new WaitForSeconds((float)n)`. With floats, `WaitForSeconds`,
   `WaitForSecondsRealtime`, `WaitForEndOfFrame` and `WaitForFixedUpdate` all work (tested).
7. Fields of game objects are **properties** on the wrappers. Harmony `___field` injection doesn't work; read
   `__instance.field`. `AccessTools.Field` on a wrapper finds nothing useful.
8. Transpilers can't change game code (there's no game IL). Use prefix/postfix/finalizer only.
9. Don't patch: abstract methods (patch the overrides), struct methods (especially `MoveNext` of struct state
   machines: the game hangs), methods returning a game struct larger than 16 bytes (crash, tested), methods
   taking game structs of more than 8 bytes by value (wrong values, tested), generic methods. Patch a caller or
   callee with simple parameter types instead.
10. Touch game/Unity objects only on the main thread: Harmony patches, `Game.OnFrame` callbacks, MonoBehaviour
    methods, coroutines. Background threads: only your own data; hand results back via a queue drained in
    `Game.OnFrame`.
11. Your own `MonoBehaviour`: must have `public MyType(IntPtr ptr) : base(ptr) { }`, and
    `ClassInjector.RegisterTypeInIl2Cpp<MyType>()` once before use (or use `AddComponent<MyType>()` on the plugin
    itself, which registers it).
12. Some Unity overloads are stripped from the Quest build (tested: `Object.FindObjectsOfType(Type)`;
    `Transform.Rotate(float, float, float)`). If an overload doesn't compile, use another one
    (`FindObjectsOfType(type, false)`, `Rotate(new Vector3(x, y, z))`). Don't add reflection hacks to call
    missing members: they aren't in the game.
13. Game collections are IL2CPP types (`Il2CppSystem.Collections.Generic.List<T>`, `Il2CppReferenceArray<T>`):
    no LINQ, no `foreach` into .NET APIs. Index with `for (int i = 0; i < list.Count; i++)` (arrays: `.Length`).
14. Type names in strings need the prefix: `AccessTools.TypeByName("Il2CppFootlong.FirearmBase")`. When the
    game wants a type, pass `Il2CppType.Of<T>()`, not `typeof(T)`.
15. Never ship or ask for game files. Never try to re-enable leaderboard uploads (Condiment blocks them while
    mods load, by design).
16. Settings keys in `config.ini` are global: prefix every key with the mod's `Key` (`mymod.speed`).

## 3. Project layout and build

The user works in a clone of `github.com/cyclone018/Condiment-Standalone` on **Linux x64**:
```bash
./setup.sh                          # once: toolchains into tools/
adb pull <game base.apk> original/base.apk && ./gen_interop.sh    # wrappers -> work/interop/
cp -r examples/SamplePlugin plugins/MyMod && mv plugins/MyMod/SamplePlugin.csproj plugins/MyMod/MyMod.csproj
./build.sh                          # -> out/plugins/MyMod.dll   (folder name == .csproj name)
./push.sh                           # pushes to the headset over adb; then restart the game
adb logcat -s H3Mod                 # live log
```
`plugins/MyMod/MyMod.csproj`:
```xml
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>disable</Nullable>
    <ImplicitUsings>disable</ImplicitUsings>
    <Root>$(MSBuildThisFileDirectory)../../</Root>
    <Core>$(Root)tools/dl/bepinex/BepInEx/core/</Core>
    <Interop>$(Root)work/interop/</Interop>
  </PropertyGroup>
  <ItemGroup>
    <Reference Include="$(Core)BepInEx.Core.dll" Private="false" />
    <Reference Include="$(Core)BepInEx.Unity.IL2CPP.dll" Private="false" />
    <Reference Include="$(Core)0Harmony.dll" Private="false" />
    <Reference Include="$(Core)Il2CppInterop.Runtime.dll" Private="false" />
    <Reference Include="$(Root)out/dotnet/H3Mod.Host.dll" Private="false" />
    <Compile Include="$(Root)dotnet/PluginHelpers/*.cs" />
    <Reference Include="$(Interop)Il2Cppmscorlib.dll" Private="false" />
    <Reference Include="$(Interop)UnityEngine.CoreModule.dll" Private="false" />
    <Reference Include="$(Interop)Il2CppFootlong.dll" Private="false" />
    <!-- add more from work/interop as needed, always Private="false": -->
    <!-- UnityEngine.PhysicsModule.dll, UnityEngine.AudioModule.dll, UnityEngine.UI.dll, Unity.TextMeshPro.dll,
         Il2CppSystem.Core.dll, Il2CppFootlong.Content.Definitions.dll (ItemDef), Il2CppFootlongAI.dll,
         Il2CppFootlong.Damage.dll, Il2CppFootlong.Ballistics.dll, Il2CppFootlong.Save.dll, Il2CppFMODUnity.dll -->
  </ItemGroup>
</Project>
```

## 4. Template (compiles and runs, tested)

```csharp
using System;
using System.Collections;
using System.Collections.Concurrent;
using BepInEx;
using BepInEx.Unity.IL2CPP.Utils.Collections;   // WrapToIl2Cpp
using H3Mod;
using HarmonyLib;
using Il2CppFootlong;
using Il2CppFootlong.FirearmModules;              // Chamber, Barrel
using Il2CppInterop.Runtime;                      // Il2CppType
using Il2CppInterop.Runtime.Injection;            // ClassInjector
using UnityEngine;

namespace MyMod;

[BepInPlugin("author.mymod", "My Mod", "1.0.0")]
public class Plugin : H3Plugin {
    protected override string Key => "mymod";     // config.ini prefix; "mymod.load = false" disables the mod
    internal static Plugin I;
    static readonly ConcurrentQueue<Action> MainThread = new();

    protected override void Init() {               // called from Load(); exceptions are logged, not thrown
        I = this;
        Menu.Toggle("Safety locks the trigger", "mymod.safety", true);          // Mods tab, bound to config.ini
        Patch(typeof(FirearmBase), nameof(FirearmBase.CanPullTrigger), postfix: nameof(AfterCanPull));
        Patch(typeof(FirearmBase), nameof(FirearmBase.Fire), prefix: nameof(BeforeFire));
        Game.OnFrame(() => {
            while (MainThread.TryDequeue(out var a)) a();
            if (Controls.Hotkey(H3Mod.Key.Secondary, Hand.Right)) Controls.Notify(Hand.Right, "hello");
        });
        ClassInjector.RegisterTypeInIl2Cpp<Spinner>();
        AddComponent<Runner>();                    // a persistent GameObject with our component
        Log.LogInfo("loaded");
    }

    static void AfterCanPull(FirearmBase __instance, ref bool __result) {
        if (__result && Cfg.Bool("mymod.safety", true) && __instance.IsSafetyEngaged()) __result = false;
    }
    static bool BeforeFire(FirearmBase __instance, Chamber chamber) {
        I.Log.LogInfo($"fire: {__instance.gameObject.name}");
        return true;                               // false skips the game's method
    }
}

public class Runner : MonoBehaviour {
    public Runner(IntPtr ptr) : base(ptr) { }
    void Start() => StartCoroutine(Later().WrapToIl2Cpp());
    IEnumerator Later() {
        yield return new WaitForSeconds(5f);         // 5f, never 5 (rule 6)
        var go = new GameObject("mymod-spinner");
        DontDestroyOnLoad(go);
        go.AddComponent(Il2CppType.Of<Spinner>()).Cast<Spinner>().Speed = 90;
    }
}

public class Spinner : MonoBehaviour {
    public Spinner(IntPtr ptr) : base(ptr) { }
    public float Speed;
    void Update() => transform.Rotate(new Vector3(0, Speed * Time.deltaTime, 0));
}
```

## 5. Condiment API (`using H3Mod;`)

```csharp
// H3Plugin : BasePlugin
protected abstract string Key { get; }            // config prefix
protected abstract void Init();
protected Harmony Harmony;                        // id "h3mod.<Key>"
protected int Patch(Type type, string method, string prefix = null, string postfix = null,
                    string finalizer = null, int argc = -1);   // all overloads; patch methods = static methods of
                                                               // the plugin class by name; logs if missing
// inherited: Log (ManualLogSource), Config (ConfigFile), AddComponent<T>()

// config.ini (files/mods/config.ini), live-reloaded within ~1 s; values are bool/float only
static class Cfg { bool Bool(string key, bool def = false); float Float(string key, float def = 0);
                   int Int(string key, int def = 0); void Set(string key, bool v); void Set(string key, float v); }

// Mods tab in the game's settings app; register in Init(); each entry bound to a config.ini key
static class Menu { void Section(string name);
                    void Toggle(string label, string key, bool def);
                    void Slider(string label, string key, float min, float max, float def);
                    void Choice(string label, string key, float def, params (float value, string name)[] options);
                    void Button(string label, string buttonText, Action onPress); }

static class Game { void OnFrame(Action fn, string who = null);   // main thread, every frame; throwing removes it
                    string Version;                               // Condiment version
                    IntPtr HandPtr(Hand h);
                    bool PatchReturn(MethodBase m, int value);    // tiny methods: always return value
                    bool PatchReturn(MethodBase m, float value);
                    bool Unpatch(MethodBase m); }

// only inside Game.OnFrame callbacks
enum Key { Primary /*A/X*/, Secondary /*B/Y*/, Stick, Trigger, Grip, Menu }   // write H3Mod.Key inside H3Plugin
enum Hand { Left, Right }
static class Controls { bool Held(Key k, Hand h); bool Pressed(Key k, Hand h);
                        bool Hotkey(Key k, Hand h);              // pressed while the modifier (stick click) is held
                        void Notify(Hand h, string msg);         // log + buzz
                        bool Toggle(string key, Hand h, string label, bool def = false); }

// compiled in from dotnet/PluginHelpers/UnityX.cs
static class UnityX { T Comp<T>(this GameObject go); T Comp<T>(this Component c);
                      T CompInChildren<T>(this GameObject go, bool includeInactive = false);
                      T[] Comps<T>(this GameObject go); T[] CompsInChildren<T>(this GameObject go, bool includeInactive = false);
                      T Clone<T>(T original, Transform parent, bool worldSpace = false); }
static class GameX { Il2CppFootlong.InteractionHand Hand(Hand h); }   // null until the hands exist
```
BepInEx config also works and is editable in the patcher (SETTR):
`Config.Bind("Section", "Key", 0.8f, new ConfigDescription("desc", new AcceptableValueRange<float>(0f, 1f)))`;
`AcceptableValueList<string>(...)` shows as a choice list.

## 6. Harmony on IL2CPP

| Patch parameter | Meaning |
|---|---|
| `__instance` | the object |
| game's parameter name, or `__0`, `__1`... | arguments (`ref` in a prefix to replace) |
| `__result` | return value (`ref` to change) |
| `__state` | prefix to postfix (`out` in prefix) |
| `___field` | does NOT work |

- Prefix returning `false` skips the original; set `__result` first when the method returns a value.
- An exception in a patch is logged as `During invoking native->managed trampoline`; the game's call then returns
  a default value. Wrap risky patch code in `try/catch`.
- Small methods may be inlined into callers by IL2CPP; patching them misses inlined calls. For constant getters use
  `Game.PatchReturn(AccessTools.PropertyGetter(typeof(T), "Name"), value)`.
- Patches on very hot methods (every-frame `Update`s, math) cost frame rate on Quest.

## 7. IL2CPP object rules

- Same object check: `a.Pointer == b.Pointer`. Dictionary keys: `Pointer`.
- Unity objects can be destroyed under you: check `obj == null` before reuse. Non-Unity: `obj.WasCollected`.
- Game structs that contain references are wrapper **classes**; a field read returns a **copy**: modify, then
  assign back.
- Null check on non-Unity game objects: `x is null` (a game `==` operator can throw on null).
- `string` converts to `Il2CppSystem.String` implicitly.
- Delegates: `(UnityAction)(() => ...)` or `DelegateSupport.ConvertDelegate<Il2CppSystem.Action>(new Action(...))`.
  Delegate types with `ref`/`out` parameters can't be converted.
- Finding objects: patch `Awake`/`Start` of the class and keep the instance; `Singleton<T>.I` for managers
  (e.g. `Singleton<Player>.I`); `Object.FindObjectsOfType(Il2CppType.Of<T>(), false)` + `TryCast<T>()`
  (slow: never per frame).
- .NET on Android: no synchronous `HttpClient.Send` (use `SendAsync` on a worker); crypto may be missing;
  sockets work.

## 8. Packaging and publishing

- One file per mod: `.dll` (to `BepInEx/plugins/`), `.so` (native, to `mods/`) or `.zip` with
  `BepInEx/plugins/<ModName>/...`, `BepInEx/config/...`, `mods/...` inside.
- Build releases with `-p:DebugType=none` (PDB paths leak the author's home folder).
- List entry (github.com/cyclone018/Condiment-Mods, by pull request): `mods/<id>/mod.json` + the one file +
  optional `icon.png` (≤512 KB). `mod.json` required: `name`, `author`, `version`, `description`; optional:
  `game` ("20261221A"), `needs`, `conflicts`, `changes`, `tags`, `home`, `license`. Keep folder and file name
  the same across updates; raise `version`; write `changes` listing everything since the last version.
  Don't edit `index.json`.

## 9. Debugging

- Live log: `adb logcat -s H3Mod`. Files: `/sdcard/Android/data/com.rustltd.h3vr2/files/BepInEx/LogOutput.log`,
  `files/mods/loader.log`; copies in `/sdcard/Android/obb/com.rustltd.h3vr2/condiment/logs/` (+ `previous/`).
- After a crash, use logcat (`adb logcat -d -v time | grep -E "My Mod|Fatal signal"`): log files lose their last
  lines. Native backtrace: `adb logcat -b crash -d`.
- Freeze: `loader.watchdog_seconds = 10` in config.ini.

| Symptom | Cause |
|---|---|
| "not a generic method definition" | generic Unity method (rule 5) |
| SIGSEGV with a tiny fault addr (0x2, 0x5...) | a wrapper constructed from an `int` (rule 6) |
| `X.Y not found (game changed?)` | wrong name / base class declares it / game updated |
| `MissingMethodException` / `TypeLoadException` | wrappers from another game build: regenerate |
| crash right after a patch is called with struct args/returns | rule 9 |
| game hangs after patching `MoveNext` | struct state machine (rule 9) |
| `Could not load file or assembly` | dependency DLL not shipped: package as .zip |
| compile error "no overload takes N arguments" on a Unity method | stripped overload (rule 12) |

## 10. How to work with the user

- Ask for, or have them paste, the wrapper signatures of the classes you're patching (from ILSpy on
  `work/interop/Il2CppFootlong*.dll`) before writing patches against them.
- Give them complete files (`Plugin.cs`, `.csproj`) that build with `./build.sh`, not fragments.
- Add `Log.LogInfo` lines at each setup step and in patches while developing, so a crash can be located from
  logcat.
- When something fails, ask for `adb logcat -d -v time | grep -E "<mod name>|Fatal signal|Exception"` and the
  compiler output rather than guessing.
