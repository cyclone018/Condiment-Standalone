# IL2CPP and Unity on Quest

The wrappers make the game look like C#, but every object is really a native IL2CPP object, and the Quest build
of Unity has parts stripped out. This page is the list of differences, and of things that crash.

Everything marked **(tested)** was checked on a Quest 3 with game build 20261221A.

## Objects

- **Casting.** `obj as T` and `obj is T` look at the wrapper's .NET type, which is often just the declared
  type, not the real game type. Use `obj.TryCast<T>()` (null if it isn't a `T`) and `obj.Cast<T>()`
  (throws if it isn't).
  ```csharp
  var all = UnityEngine.Object.FindObjectsOfType(Il2CppType.Of<FirearmBase>(), false);
  for (int i = 0; i < all.Length; i++) {
      var gun = all[i].TryCast<FirearmBase>();
      if (gun != null) { /* ... */ }
  }
  ```
- **Identity.** Two wrapper objects can stand for the same game object. Compare `a.Pointer == b.Pointer`, and
  key dictionaries by `Pointer` (an `IntPtr`).
- **Destroyed objects.** Unity destroys objects when scenes change. A wrapper you kept then points at a dead
  object. Check `obj == null` (Unity's overload knows about destroyed objects) before using a stored Unity
  object, and drop it from your lists. For non-Unity game objects, `obj.WasCollected` tells you the game's
  garbage collector freed it.
- **Fields are properties.** `__instance.health` reads the game's field directly from native memory; there's
  no separate copy to keep in sync.
- **Game structs.** A game struct made only of numbers (`Vector3`, `Color`, ...) is a real C# struct. A game
  struct that holds references is wrapped as a **class**, and reading it from a field gives you a **copy**.
  Change the copy, then assign it back:
  ```csharp
  var s = thing.someStruct;   // a copy
  s.value = 3;
  thing.someStruct = s;       // write it back, or the game never sees the change
  ```
- **Null checks.** Use `== null` for Unity objects (destroyed ones count as null). For other game types,
  `x is null` is the safe check: a game type's own `==` operator can throw when one side is null.

## Strings, collections, arrays

- C# `string` converts to and from the game's `Il2CppSystem.String` implicitly in method calls and properties.
- Game collections are **IL2CPP types**: `Il2CppSystem.Collections.Generic.List<T>`, `Dictionary<K,V>`,
  `HashSet<T>`, and arrays as `Il2CppReferenceArray<T>` (objects), `Il2CppStructArray<T>` (numbers) or
  `Il2CppStringArray`. They are not .NET collections: LINQ and .NET APIs that take `IEnumerable` don't accept
  them. Index them in a `for` loop, or copy into a .NET `List<T>` first:
  ```csharp
  var mine = new System.Collections.Generic.List<FirearmBase>();
  for (int i = 0; i < gameList.Count; i++) mine.Add(gameList[i]);
  ```
- To make one to pass to the game: `new Il2CppSystem.Collections.Generic.List<T>()` and `.Add(...)`.

## Types and reflection

- `typeof(FirearmBase)` is the wrapper's .NET type. When the game wants a type (`GetComponent`,
  `FindObjectsOfType`, `AddComponent`), pass `Il2CppType.Of<FirearmBase>()` (an `Il2CppSystem.Type`).
- Names in strings need the wrapper's namespace: `AccessTools.TypeByName("Il2CppFootlong.FirearmBase")`
  **(tested)**.
- .NET reflection on a wrapper sees the wrapper, not the game's object layout: `GetFields()` finds nothing useful,
  game fields are properties.

## Unity on Quest

- **Generic Unity methods fail.** `GetComponent<T>()`, `GetComponentsInChildren<T>()`, `Instantiate<T>()` and
  friends throw "not a generic method definition". Use `UnityX` ([the API](api.md#unityx-and-gamex-compiled-into-your-plugin))
  or the non-generic `GetComponent(Il2CppType.Of<T>())` and `TryCast<T>()`.
- **Stripped overloads.** Unity removes members the game never uses from the Quest build, so some familiar
  overloads don't exist in the wrappers. The compiler tells you; pick an overload that's there. **(tested)**:
  `Object.FindObjectsOfType(Type)` is missing (use `FindObjectsOfType(type, false)`), and
  `Transform.Rotate(float, float, float)` is missing (use `Rotate(new Vector3(x, y, z))`). A member that's in
  the wrappers is in the game.
- **Numbers in wrapper constructors:** see [below](#numbers-in-wrapper-constructors): `new WaitForSeconds(5)`
  crashes, `new WaitForSeconds(5f)` works.

## Numbers in wrapper constructors

Every wrapper class has a constructor that takes an `IntPtr`: it wraps an existing native object at that address.
In C# 11 and later (what .NET 8 projects use), `IntPtr` is `nint`, and a C# `int` converts to it implicitly,
**more readily than to `float`**. So a whole number picks the wrong constructor:

```csharp
new WaitForSeconds(5);     // calls WaitForSeconds(IntPtr) with address 5: the game crashes when it's used
new WaitForSeconds(5f);    // calls WaitForSeconds(float): what you meant
```
**(tested)**: the crash is a `SIGSEGV` whose `fault addr` is the number you passed (`0x5`). It hits any wrapper
whose constructor takes one number (`WaitForSeconds`, `WaitForSecondsRealtime`, ...). Always pass the exact type:
`5f` for a `float`, `(double)n` for a `double`, and cast `int` variables too: `new WaitForSeconds((float)delay)`.

## Your own components (MonoBehaviours)

You can write your own `MonoBehaviour`s and put them on game objects. They need a constructor that takes an
`IntPtr`, and IL2CPP has to be told about the class once before it's used:

```csharp
public class Spinner : MonoBehaviour {
    public Spinner(IntPtr ptr) : base(ptr) { }
    public float Speed;                                   // your own fields work as normal C#
    void Update() => transform.Rotate(new Vector3(0, Speed * Time.deltaTime, 0));
}

// once, in Init():
ClassInjector.RegisterTypeInIl2Cpp<Spinner>();
// then, on any GameObject:
var s = go.AddComponent(Il2CppType.Of<Spinner>()).Cast<Spinner>();
s.Speed = 90;
```
**(tested)**. `AddComponent<T>()` on your plugin (from `BasePlugin`) registers the type and puts it on a
GameObject that lives for the whole session: an easy place for code that needs `Update`.

Unity calls `Awake`, `Start`, `Update`, `LateUpdate`, `FixedUpdate`, `OnEnable`, `OnDisable`, `OnDestroy` on
injected components as usual. Register base classes before the classes that derive from them.

## Coroutines

`StartCoroutine` works with a C# iterator wrapped by BepInEx **(tested)**, and so do `WaitForSeconds`,
`WaitForSecondsRealtime`, `WaitForEndOfFrame`, `WaitForFixedUpdate` and yielding another coroutine **(tested)**:

```csharp
using BepInEx.Unity.IL2CPP.Utils.Collections;   // WrapToIl2Cpp

IEnumerator Later() {
    yield return new WaitForSeconds(5f);          // 5f, not 5: see "Numbers in wrapper constructors"
    Plugin.I.Log.LogInfo("5 seconds later");
    yield return null;                             // one frame
}

// from one of your MonoBehaviours:
StartCoroutine(Later().WrapToIl2Cpp());
```
`WaitForSecondsRealtime(5f)` waits real time, ignoring slow motion.

For simple timers, `Game.OnFrame` with a time check is often easier than a coroutine.

## Delegates and events

Game events take IL2CPP delegate types (`UnityEngine.Events.UnityAction`, `Il2CppSystem.Action`, the game's own
delegate types). C# lambdas convert implicitly in most places; where they don't, convert by hand:

```csharp
button.onClick.AddListener((UnityAction)(() => DoIt()));
var a = DelegateSupport.ConvertDelegate<Il2CppSystem.Action>(new System.Action(() => DoIt()));
```
Delegate types with `ref` or `out` parameters can't be converted by Il2CppInterop: patch the method that raises
the event instead.

## Threads

- **Game and Unity objects only on the main thread**: in patches, `Game.OnFrame` callbacks and your
  MonoBehaviour methods. Touching them from another thread crashes or corrupts the game.
- Your own threads and `Task.Run` are fine for files, networking and heavy computation. Hand results back to the
  main thread through a queue drained every frame **(tested)**:
  ```csharp
  static readonly ConcurrentQueue<Action> MainThread = new();
  // in Init():
  Game.OnFrame(() => { while (MainThread.TryDequeue(out var a)) a(); });
  // anywhere:
  Task.Run(() => { var data = LoadStuff(); MainThread.Enqueue(() => Apply(data)); });
  ```

## .NET on Android

The runtime is .NET 8 Mono for Android:

- Synchronous `HttpClient.Send` isn't supported: use `SendAsync(...)` on a worker thread
  (`.GetAwaiter().GetResult()` there is fine).
- Platform crypto (`System.Security.Cryptography`) may be missing. Bring a managed implementation if you need one.
- UDP and TCP sockets work. Files: use your own folder, for example
  `Path.Combine(BepInEx.Paths.ConfigPath, "mymod")`.

## Performance

The Quest is a phone chip running a VR game at 72-120 frames a second, and every call between your code and
the game goes through a bridge:

- Do as little as possible in `Update`, `OnFrame` and in patches on hot methods.
- Don't search the scene (`FindObjectsOfType`, `GameObject.Find`) every frame: cache what you find, and listen
  for new objects with a postfix on their `Awake` / `Start`.
- Avoid allocating in per-frame code; reuse lists.

Next: [Debugging](debugging.md).
