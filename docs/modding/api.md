# The Condiment API

Everything here is in the `H3Mod` namespace, in `H3Mod.Host.dll` (already loaded on the headset before any
plugin) plus two helper classes compiled into your plugin from `dotnet/PluginHelpers/`. It's optional: a plain
BepInEx `BasePlugin` works too, and you can use as much or as little of this as you like.

## `H3Plugin`

A BepInEx `BasePlugin` with conveniences. Derive from it, override `Key` and `Init()`:

```csharp
[BepInPlugin("yourname.mymod", "My Mod", "1.0.0")]
public class Plugin : H3Plugin {
    protected override string Key => "mymod";
    protected override void Init() { /* set up here */ }
}
```

What it does for you, in `Load()`:

1. If `config.ini` has `mymod.load = false`, it logs that and stops: players can switch your mod off without
   deleting it.
2. Creates `Harmony` (a `HarmonyLib.Harmony` with id `h3mod.mymod`) for your patches.
3. Starts a Mods-menu section named after your plugin's display name.
4. Calls `Init()`. An exception there is logged as `init failed: ...` instead of failing the plugin load.

And `Patch(type, "Method", prefix:, postfix:, finalizer:, argc:)`, which patches every overload of a method
with static methods of your class by name, logs a warning when the method doesn't exist (game updated), and
returns how many overloads it patched. See [patching](game-code.md#patching-with-harmony).

From `BasePlugin` you also have `Log` (a BepInEx `ManualLogSource`), `Config` (your BepInEx config file) and
`AddComponent<T>()`.

## `Cfg`: config.ini

One shared settings file for all Condiment mods, on the headset at
`/sdcard/Android/data/com.rustltd.h3vr2/files/mods/config.ini`: `key = value` lines.

```csharp
bool on  = Cfg.Bool("mymod.enabled", true);    // default if the key is missing
float f  = Cfg.Float("mymod.speed", 1.5f);
int n    = Cfg.Int("mymod.count", 3);
Cfg.Set("mymod.enabled", false);               // writes the file
Cfg.Set("mymod.speed", 2f);
```

- **Reads are cheap and always current.** The loader reloads the file within about a second of it changing,
  so read the value where you use it (even every frame) instead of caching it at start. That's what makes
  live tuning work: `adb pull` the file, edit, `adb push` it back, and the game picks it up.
- **Values are bools and numbers.** There's no string type; use a number for a choice of modes.
- **Prefix every key with your mod's key** (`mymod.`). Keys are shared by every mod.

## `Menu`: the Mods tab

The game's settings app gets a **Mods** tab as soon as any mod registers an entry. Each entry is bound to a
`config.ini` key, so the menu and `Cfg` always agree.

```csharp
Menu.Section("My Mod");                                   // heading for what follows (H3Plugin starts one for you)
Menu.Toggle("Enabled", "mymod.enabled", true);
Menu.Slider("Speed", "mymod.speed", 0.5f, 3f, 1.5f);      // label, key, min, max, default
Menu.Choice("Mode", "mymod.mode", 0, (0, "Off"), (1, "Low"), (2, "High"));   // default value, then (value, name) pairs
Menu.Button("Reset stats", "Reset", () => Reset());       // runs on the main thread; exceptions are logged
```

- Register entries in `Init()` / `Load()`. They're handed to the game on the first frame, grouped by section.
  Sections called `Player`, `Guns`, `Spawner`, `World`, `Multiplayer`, `GunKit` and `Tools` come first in that
  order, so a mod can add its entries to one of those shared sections instead of its own.
- Keep labels short: the game's widgets have room for a few words.

## BepInEx config files and SETTR

BepInEx's own config works as on PC and gives you strings, lists and descriptions:

```csharp
ConfigEntry<float> volume = Config.Bind("Audio", "Volume", 0.8f,
    new ConfigDescription("How loud.", new AcceptableValueRange<float>(0f, 1f)));
ConfigEntry<string> mode = Config.Bind("General", "Mode", "Normal",
    new ConfigDescription("Which mode.", new AcceptableValueList<string>("Normal", "Hard")));
// read: volume.Value
```
That writes `BepInEx/config/yourname.mymod.cfg`. The patcher's **SETTR** tile edits these files on the headset:
it shows your description, the type and the default, and an `AcceptableValueList` (or a `bool`) becomes a list
to pick from. A changed file is put in place the next time the game starts.

**Which to use?** `config.ini` + `Menu` for things players change while playing (they apply live and show in
the game's own Mods tab). A BepInEx `.cfg` for setup-type settings, text and lists, edited from the patcher.

## `Game`

```csharp
Game.OnFrame(() => { /* every frame, main thread, before the game reads input */ });
string v = Game.Version;                 // Condiment Standalone's version, e.g. "0.2.1"
IntPtr hand = Game.HandPtr(Hand.Left);   // raw pointer to the game's InteractionHand (or IntPtr.Zero)
Game.PatchReturn(method, 1);             // make a tiny game method just return a constant
Game.PatchReturn(method, 1.5f);
Game.Unpatch(method);
```

- `OnFrame` callbacks run in the order they were added. One that throws is logged as
  `<YourClass> frame callback failed, removed` and isn't called again.
- `PatchReturn` is for getters too short for Harmony's hook. Pass the wrapper's method:
  `Game.PatchReturn(AccessTools.PropertyGetter(typeof(SomeClass), "SomeBool"), 1)`. `int` covers `bool`
  (0/1) and `int` results; use the `float` overload for `float` results. It rewrites the start of the native
  method, so it affects every caller (unless the getter was inlined into a caller: see
  [inlining](game-code.md#what-cant-be-patched-or-needs-care)).

## `Controls`: buttons, hotkeys, buzz

Only valid **inside `Game.OnFrame` callbacks** (that's when the loader has read the controllers).

```csharp
Controls.Held(H3Mod.Key.Trigger, Hand.Right);       // held this frame
Controls.Pressed(H3Mod.Key.Primary, Hand.Left);     // went down this frame
Controls.Hotkey(H3Mod.Key.Secondary, Hand.Right);   // pressed while the hotkey modifier is held
Controls.Notify(Hand.Right, "Saved");               // log line + a short buzz on that controller
bool now = Controls.Toggle("mymod.enabled", Hand.Right, "My Mod");   // flip a bool key, buzz, return the new value
```
`Key`: `Primary` (A/X), `Secondary` (B/Y), `Stick` (click), `Trigger`, `Grip`, `Menu`. Inside an `H3Plugin`
write `H3Mod.Key`, because `Key` there is your config prefix.

The **hotkey modifier** is set by the player in `config.ini` as `hotkeys.modifier_hand`: `0` hold the left stick
click (default), `1` the right stick, `-1` no modifier. Use `Hotkey` rather than `Pressed` for anything that's
not a normal game action, so your mod doesn't fire when the player just presses B. Prefer menu entries over
hotkeys; keep hotkeys for things needed mid-fight.

## `UnityX` and `GameX` (compiled into your plugin)

These live in `dotnet/PluginHelpers/UnityX.cs` and are compiled into each plugin (the sample `.csproj` includes
them), because they use game types.

On this game, Unity's **generic** methods in the wrappers (`GetComponent<T>()`, `GetComponentsInChildren<T>()`,
`Instantiate<T>()`) fail with "not a generic method definition". Use these instead:

```csharp
var gun   = go.Comp<FirearmBase>();                  // GetComponent, null if none
var gun2  = someComponent.Comp<FirearmBase>();       // on the same GameObject
var child = go.CompInChildren<Renderer>(includeInactive: true);
var all   = go.Comps<Collider>();                    // T[] on this GameObject
var deep  = go.CompsInChildren<Renderer>(true);      // T[] including children
var copy  = UnityX.Clone(prefab, parentTransform);   // Instantiate
var hand  = GameX.Hand(Hand.Right);                  // the game's InteractionHand, null until it exists
```

## Audio and the microphone

`dotnet_host.so` exports a small native audio engine (AAudio) for mods that need their own sound, for example
voice chat: microphone capture at 16 kHz and up to 8 positioned voices with distance gain, stereo pan, a
muffle low-pass and reverb.

```csharp
IntPtr lib = NativeLibrary.Load(Environment.GetEnvironmentVariable("H3MOD_HOST_LIB"));
IntPtr start = NativeLibrary.GetExport(lib, "h3voice_start");   // also h3voice_mic, _read, _push, _params
```
The signatures are in [`host/voice.inc`](../../host/voice.inc). The modded game declares the microphone
permission; ask the player for it at run time with
`UnityEngine.Android.Permission.RequestUserPermission(Permission.Microphone, null)` (reference
`UnityEngine.AndroidJNIModule.dll`).

Next: [IL2CPP and Unity on Quest](il2cpp.md).
