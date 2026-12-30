# Finding and patching game code

## Reading the wrappers

`work/interop/` holds one wrapper DLL per game assembly. Open them in a .NET decompiler (ILSpy, dnSpy, or your
IDE's go-to-definition) to see every class, method, field and property the game has.

| Game assembly | Wrapper | Namespace in C# |
|---|---|---|
| The game itself | `Il2CppFootlong.dll` | `Il2CppFootlong`, `Il2CppFootlong.AI`, `Il2CppFootlong.FirearmModules`, ... |
| More of the game | `Il2CppFootlong.Content.Definitions.dll`, `Il2CppFootlong.Damage.dll`, `Il2CppFootlongAI.dll`, `Il2CppFootlong.Save.dll`, ... | `Il2CppFootlong.Content`, ... |
| Unity | `UnityEngine.*.dll` | `UnityEngine` (no prefix) |
| .NET class library inside the game | `Il2Cppmscorlib.dll`, `Il2CppSystem*.dll` | `Il2CppSystem`, `Il2CppSystem.Collections.Generic` |
| Third-party libraries | `Il2Cpp<Name>.dll`, `Unity.TextMeshPro.dll` | `Il2CppFMODUnity`, `Il2CppTMPro`, ... |

If the compiler can't find a game type, it's in one of the other `Il2CppFootlong*.dll` files: add a reference
to it in your `.csproj` (for example `ItemDef` is in `Il2CppFootlong.Content.Definitions.dll`).

Every game namespace gets an `Il2Cpp` prefix: the game's `Footlong.FirearmBase` is `Il2CppFootlong.FirearmBase`
in your code. Anything that takes a type **name** as a string needs the prefixed name too:
`AccessTools.TypeByName("Il2CppFootlong.FirearmBase")`.

The wrappers hold signatures, not the game's logic: every method body just calls into native code. To learn
what a method does, log its arguments and results with a patch (below), watch what happens in game, and read
the names around it. Fields, method names and parameter names are the game's own, so they're usually clear.

### How the wrappers look

```csharp
public class FirearmBase : ... {
    public FirearmBase(IntPtr pointer);           // every wrapper has this: it wraps an existing game object
    public unsafe bool CanPullTrigger();          // methods: call them like normal C#
    public unsafe void Fire(Chamber chamber, Barrel barrel);
    public unsafe ItemDef itemDef { get; }        // properties, as in the game
    public unsafe float someField { get; set; }  // FIELDS ARE PROPERTIES on the wrappers
    public class SomeNested : ... { }             // nested types: FirearmBase.SomeNested
}
```

### Getting hold of game objects

- **From a patch:** `__instance` is the object the game called the method on. Many mods start with a postfix
  on `Awake`, `Start` or `OnEnable` of the class they care about, and keep a list of instances.
- **Singletons:** a lot of game managers derive from `Singleton<T>`; `Singleton<Player>.I` is the instance
  (null until it exists).
- **Searching the scene:** `UnityEngine.Object.FindObjectsOfType(Il2CppType.Of<FirearmBase>(), false)` returns
  an array of `UnityEngine.Object`; turn each into the type you want with `TryCast<FirearmBase>()`. It's slow:
  never call it every frame.
- **The player's hands:** `GameX.Hand(Hand.Right)` (Condiment helper, null until the hands exist).

## Patching with Harmony

Harmony patches add your code before (prefix), after (postfix) or around (finalizer) a game method. On IL2CPP,
HarmonyX works through Il2CppInterop: it hooks the method's **native** code and calls your patch through a
bridge. So patches work, with limits that normal Harmony doesn't have (below).

### Two ways to patch

The `H3Plugin.Patch` helper patches every overload of a method by name, and logs instead of throwing when the
method is gone after a game update:
```csharp
protected override void Init() {
    Patch(typeof(FirearmBase), nameof(FirearmBase.Fire), prefix: nameof(BeforeFire));
    Patch(typeof(FirearmBase), nameof(FirearmBase.CanPullTrigger), postfix: nameof(AfterCanPull));
}
static bool BeforeFire(FirearmBase __instance) { /* ... */ return true; }
static void AfterCanPull(FirearmBase __instance, ref bool __result) { /* ... */ }
```
Patch methods are `static` methods of your plugin class, found by name. Pass `argc:` to pick overloads by
their number of parameters.

Normal Harmony attributes work too:
```csharp
[HarmonyPatch(typeof(FirearmBase), nameof(FirearmBase.Fire))]
static class FirePatch {
    static void Postfix(FirearmBase __instance, Chamber chamber) { /* ... */ }
}
// in Init(): Harmony.PatchAll(typeof(FirePatch));   (or new Harmony("yourname.mymod").PatchAll() in a BasePlugin)
```

### What a patch can take

| Parameter | Is |
|---|---|
| `__instance` | the object (instance methods) |
| `chamber` (the game's parameter name) or `__0`, `__1`, ... | the arguments. `ref` to replace one in a prefix |
| `__result` | the return value; `ref` to change it (postfix), or to set it when a prefix skips the original |
| `__state` | a value passed from your prefix to your postfix (declare `out` in the prefix) |
| `___fieldName` | **doesn't work**: wrapper fields are properties. Use `__instance.fieldName` |

A prefix that returns `bool` skips the game's method when it returns `false` (set `__result` first if the
method returns something). A postfix always runs after the game's code.

```csharp
// Example: a gun with its safety on can't have its trigger pulled.
static void AfterCanPull(FirearmBase __instance, ref bool __result) {
    if (__result && Cfg.Bool("mymod.safety", true) && __instance.IsSafetyEngaged()) __result = false;
}
```

### What can't be patched (or needs care)

The game is native code and IL2CPP changes what "a method" is. These are the cases that bite, most of them seen
on this game:

- **Transpilers do nothing useful.** There's no IL in the game to rewrite: the wrapper's IL only calls native
  code. Use a prefix that replaces the method (`return false`) or patch the methods it calls instead.
- **Abstract methods** can't be patched (no code). `FirearmBase.IsSafetyEngaged` is abstract: patch each
  subclass's override that you care about.
- **Small methods may be inlined.** IL2CPP copies short methods (getters, one-liners) into their callers.
  Patching the method then only catches calls that weren't inlined. Patch the caller, or for a getter that
  should always return the same value use `Game.PatchReturn` (see [the API](api.md#game)).
- **Game structs passed or returned by value.** Il2CppInterop's bridge gets some of these wrong:
  - a method that **returns** a game struct larger than 16 bytes: the patch gets garbage and the game crashes
    (seen on this game);
  - a struct **argument** of 9 to 16 bytes is split wrongly across registers (seen breaking the game's own
    call), and one over 16 bytes is read from the wrong place: values in your patch are wrong;
  - Unity's all-float structs (`Vector3`, `Quaternion`) travel in float registers and are a different case;
    they're less likely to go wrong, but test any patch on a method that takes or returns a struct.
  If you need such a method, patch something that calls it, or a method it calls, that takes simpler types.
- **Methods on structs that change the struct** (most visibly the `MoveNext` of async state machines): Harmony
  runs them on a copy, so the real one never moves on, and the game hangs. Don't patch `MoveNext` of anything
  whose name looks like `<Something>d__12` when it's a struct.
- **Generic methods** (`Foo<T>`) are shared native code for all reference types and separate code per value
  type. Patching them is unreliable: patch a non-generic caller.
- **Exceptions in your patch** don't crash the game: Il2CppInterop logs `During invoking native->managed
  trampoline` with your exception, and the game's call returns a default value (0, null, false). That can still
  break the game's logic, so catch what you expect inside your patch.
- **Patches cost time on every call.** The bridge has overhead. Patching something called thousands of times a
  frame (`Update` of every object, math helpers) costs frame rate on Quest. Prefer methods called on events.

### Calling the original yourself

To call a game method from your own code, just call it on the wrapper: `gun.IsSafetyEngaged()`. Calling the
method you're patching from inside its own prefix runs your patch again; guard against recursion.

## When the game updates

Game updates rename, move and change things. After an update:

1. Regenerate the wrappers (`./gen_interop.sh` with the new APK) and rebuild. Compile errors show what changed.
2. `Patch(...)` logs `X.Y not found (game changed?)` instead of throwing, so one missing method doesn't stop
   the rest of your mod. Do the same for anything you look up by name.
3. Set `game` in your mod's `mod.json` to the build you tested, so the patcher can warn players on another build.

Next: [The Condiment API](api.md).
