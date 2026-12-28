# Making C# mods (BepInEx plugins)

Condiment Standalone runs **BepInEx 6 IL2CPP** plugins: the same kind of plugin as for any IL2CPP Unity game on PC.
The game's code is reached through generated wrappers (namespace `Il2CppFootlong`, plus `UnityEngine`,
`Il2CppTMPro`, `Il2CppFMODUnity`, ...), and patched with HarmonyX.

H3VR (the first game) and its Thunderstore plugins are a different game on Mono with different code (`FistVR`);
they don't run here.

## Start a plugin

```bash
cp -r examples/SamplePlugin plugins/MyMod
mv plugins/MyMod/SamplePlugin.csproj plugins/MyMod/MyMod.csproj
./build.sh                   # -> out/plugins/MyMod.dll
./push.sh                    # then restart the game
adb logcat -s H3Mod          # plugin log lines start with [C#] [BepInEx
```
Change the namespace and the `[BepInPlugin]` id (a unique id, a name, a version). The project references are
compile-time only (`Private="false"`): only your DLL goes to the headset, into
`files/BepInEx/plugins/`. Plugins load when the game's first scene starts.

Find the game's classes and members by opening `work/interop/Il2CppFootlong.dll` in a decompiler such as ILSpy, or
through your IDE's go-to-definition.

## The sample, piece by piece

[`examples/SamplePlugin/Plugin.cs`](../examples/SamplePlugin/Plugin.cs):

```csharp
[BepInPlugin("example.sample", "Sample", "1.0.0")]
public class Plugin : H3Plugin {
    protected override string Key => "sample";
    protected override void Init() {
        Menu.Toggle("Log every shot", "sample.log_shots", true);
        Patch(typeof(FirearmBase), nameof(FirearmBase.Fire), postfix: nameof(AfterFire));
        Game.OnFrame(() => { if (Controls.Hotkey(H3Mod.Key.Secondary, Hand.Right)) Controls.Notify(Hand.Right, "hi"); });
        AddComponent<Heartbeat>();
    }
    static void AfterFire(FirearmBase __instance) { ... }
}
```
You can also derive from BepInEx's own `BasePlugin` and use `Load()`; `H3Plugin` adds the conveniences below.

## The Condiment API (`H3Mod` namespace, H3Mod.Host.dll)

### `H3Plugin`
A `BasePlugin` that:
- skips loading when `config.ini` has `<Key>.load = false`;
- creates a `Harmony` instance (`Harmony`) and calls your `Init()`, logging any exception instead of failing;
- starts a Mods-menu section named after the plugin;
- offers `Patch(type, "Method", prefix:, postfix:, finalizer:, argc:)`, which patches every overload (or those with
  `argc` parameters) with static methods of your plugin class, and logs a warning when the method is gone
  after a game update instead of throwing.

Ordinary `[HarmonyPatch]` classes with `new Harmony(id).PatchAll()` work too.

### `Cfg`: config.ini
One shared file on the headset, `files/mods/config.ini`, of `key = value` lines. Reads are cheap and always
current: the file is reloaded when it changes, so edit it live from a PC
(`adb pull` / `adb push`), or let the Mods menu write it.
```csharp
bool on   = Cfg.Bool("mymod.enabled", true);
float f   = Cfg.Float("mymod.speed", 1.5f);
int n     = Cfg.Int("mymod.count", 3);
Cfg.Set("mymod.enabled", false);
```
Prefix your keys with your mod's name. BepInEx's own `Config.Bind` files (`BepInEx/config/<id>.cfg`) also work, but
only `config.ini` keys can be shown in the Mods menu.

### `Menu`: the Mods tab in the game's settings app
The tab appears once any mod registers an entry. Register entries from `Init()`/`Load()`. Each is bound to a config.ini key.
```csharp
Menu.Section("My mod");                                       // heading (H3Plugin starts one for you)
Menu.Toggle("Enabled", "mymod.enabled", true);
Menu.Slider("Speed", "mymod.speed", 0.5f, 3f, 1.5f);
Menu.Choice("Mode", "mymod.mode", 0, (0, "Off"), (1, "Low"), (2, "High"));
Menu.Button("Reset", "Do it", () => Reset());                 // runs on the main thread
```

### `Game`
- `Game.OnFrame(Action fn)`: called every frame on the main thread, before the game reads input. A callback
  that throws is logged and removed.
- `GameX.Hand(Hand.Left / Hand.Right)`: the game's `InteractionHand` (null until the hands exist). (From
  `dotnet/PluginHelpers`; `Game.HandPtr(h)` gives the raw pointer.)
- `Game.Version`: Condiment Standalone's version, e.g. `"0.1.0"`.
- `Game.PatchReturn(method, value)` / `Game.Unpatch(method)`: make a tiny game method just return a constant, for
  getters too short for Harmony to hook. Pass the wrapper's `MethodBase`, e.g.
  `AccessTools.PropertyGetter(typeof(X), "Y")`.

### `Controls`: buttons and hotkeys
Only valid inside `Game.OnFrame` callbacks.
```csharp
Controls.Held(Key.Trigger, Hand.Right);       // (inside an H3Plugin, write H3Mod.Key: Key is also its config prefix)
// Key: Primary (A/X), Secondary (B/Y), Stick (click), Trigger, Grip, Menu
Controls.Pressed(Key.Primary, Hand.Left);     // this frame only
Controls.Hotkey(Key.Primary, Hand.Right);     // pressed while the hotkey modifier is held
Controls.Notify(Hand.Right, "Done");          // log + controller buzz
Controls.Toggle("mymod.enabled", Hand.Right, "My mod");   // flip a bool key, buzz, return the new value
```
The hotkey modifier is `hotkeys.modifier_hand` in config.ini: `0` hold left stick click (default), `1` right, `-1`
none. Prefer menu entries; keep hotkeys for things you need mid-fight.

### `UnityX`: component lookups
`UnityX` and `GameX` live in `dotnet/PluginHelpers/` as source that each plugin compiles in (the sample's `.csproj`
does it with `<Compile Include="$(Root)dotnet/PluginHelpers/*.cs" />`), because they use game types and
H3Mod.Host.dll is built without the game. On this game the wrappers' **generic** Unity methods (`GetComponent<T>()`, `Instantiate<T>()`, ...) fail with "not a
generic method definition". Use these instead:
```csharp
var gun = go.Comp<FirearmBase>();             // GetComponent
var all = go.CompsInChildren<Renderer>(true);
var copy = UnityX.Clone(prefab, parent);
```

### Audio and microphone
`dotnet_host.so` exports a small audio engine for mods (AAudio): microphone capture at 16 kHz and up to 8
positioned playback voices with distance gain, stereo pan, a muffle low-pass and reverb. Load it with
`NativeLibrary.Load(Environment.GetEnvironmentVariable("H3MOD_HOST_LIB"))` and look up `h3voice_start`,
`h3voice_mic`, `h3voice_read`, `h3voice_push`, `h3voice_params`; signatures are in
[`host/voice.inc`](../host/voice.inc). The modded game declares the microphone permission; ask for it at run time
with `UnityEngine.Android.Permission.RequestUserPermission(Permission.Microphone, null)` (reference
`UnityEngine.AndroidJNIModule.dll` from `work/interop`).

## IL2CPP pitfalls

The game is compiled to native code; the wrappers make it look like C#, with differences:

- **Casts.** `obj as T` / `obj is T` don't see the game's real types. Use `obj.TryCast<T>()` (null if not a `T`) and
  `obj.Cast<T>()`.
- **Identity.** Two wrapper objects can point at the same game object. Compare `a.Pointer == b.Pointer`, and key
  dictionaries by `Pointer`.
- **Destroyed objects.** A Unity object destroyed by the game leaves your reference dangling. Check `obj == null`
  (Unity's overload) and `obj.WasCollected` before using a stored reference.
- **Collections.** Game lists, dictionaries and arrays are `Il2CppSystem.Collections.Generic.*` and
  `Il2CppReferenceArray<T>`/`Il2CppStructArray<T>`, not the .NET types. Index them in a `for` loop; LINQ over them
  needs copying to a .NET list first.
- **Fields are properties** on the wrappers. Harmony's `___field` parameters and `AccessTools.Field` don't reach
  them; read `__instance.field` instead.
- **Your own MonoBehaviours** need a `(IntPtr ptr) : base(ptr)` constructor. `AddComponent<T>()` on the plugin
  registers the type for you; to add one to a game object yourself, call
  `ClassInjector.RegisterTypeInIl2Cpp<T>()` once, then `go.AddComponent(Il2CppType.Of<T>())`.
- **Delegates** for game events (`UnityAction`, `Il2CppSystem.Action`): convert with
  `DelegateSupport.ConvertDelegate<UnityAction>(myAction)`, or the implicit conversions the wrappers provide.
- **Coroutines**: `StartCoroutine(MyRoutine().WrapToIl2Cpp())` (`BepInEx.Unity.IL2CPP.Utils.Collections`).
- **Threads.** Game and Unity objects only on the main thread (patches, `OnFrame`, MonoBehaviour methods). Network
  or file work on your own threads is fine; hand results back through a queue drained in `OnFrame`.
- **Android .NET**: synchronous `HttpClient.Send` isn't supported (use `SendAsync(...).GetAwaiter().GetResult()`
  on a worker thread); platform crypto (`System.Security.Cryptography`) may be unavailable; UDP/TCP sockets work.

## Debugging

- `adb logcat -s H3Mod` shows the loader, the host and every BepInEx log line live. On the headset:
  `files/mods/loader.log` and `files/BepInEx/LogOutput.log`.
- A plugin that throws in `Load` is logged and skipped; the game keeps running.
- A crash (the game closes) shows up in `adb logcat -b crash` and `adb logcat | grep -A40 "Fatal signal"`.
- `loader.watchdog_seconds = 10` in config.ini: if the game freezes, the log shows where it's stuck.
- Iterate faster: `./push.sh` only pushes changed files. Restart the game from the Quest's app switcher, or
  `adb shell am force-stop com.rustltd.h3vr2`. (Quit to the main menu first if you care about the session.)
