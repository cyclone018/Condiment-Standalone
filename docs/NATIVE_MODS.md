# Making native mods (C++)

Native mods are arm64 shared libraries that the loader loads right after the game's IL2CPP runtime starts, before
the first scene. They suit small hooks with no dependencies, or code that must run before .NET starts. For most mods,
[C# plugins](modding/README.md) are easier.

## Start one

```bash
cp examples/native/slowmo.cpp mods/my_mod.cpp
./build.sh            # -> out/mods/my_mod.so
./push.sh             # then restart the game
```
A mod exports one function:
```cpp
#include "mod_helpers.h"     // include/h3mod.h + small helpers

extern "C" __attribute__((visibility("default"))) void h3mod_init(const H3ModAPI* api) {
    A = api;                                     // mod_helpers.h keeps the API in A
    A->log("my_mod: hello");
}
```
`h3mod_init` runs once on the Unity main thread. Install hooks there. `my_mod.load = false` in config.ini skips the
mod.

## Finding game code

Native mods work on raw IL2CPP: classes, methods and fields by name. Look names up in the generated wrappers
(`work/interop/Il2CppFootlong.dll` in ILSpy: the same names without the `Il2Cpp` namespace prefix).

```cpp
Il2CppClass* tm = A->find_class("Footlong", "Footlong", "TimeManager");   // assembly (no .dll), namespace, class
// mod_helpers.h: CLS("Footlong", "TimeManager") does the same for the Footlong assembly.
// Nested classes: "Outer/Inner".
const MethodInfo* mi = A->find_method(tm, "StopAllSlowdowns", 0);        // argc -1 = any overload
void* code = A->method_ptr(mi);
int off = A->field_offset(tm, "someField");                             // instance field byte offset, or -1
```
IL2CPP methods are plain C functions: `this` first (instance methods), then the arguments, then the `MethodInfo*`:
```cpp
static void (*StopAll)(void* self, const MethodInfo*);
StopAll = (decltype(StopAll))A->method_ptr(mi);
StopAll(timeManager, mi);
```

## Hooks

```cpp
static void (*o_Update)(void*, const MethodInfo*);
static void h_Update(void* self, const MethodInfo* mi) {
    // before
    o_Update(self, mi);       // the original
    // after
}
A->hook(PTR(tm, "Update", 0), (void*)h_Update, (void**)&o_Update);
```
`hook` refuses functions shorter than 20 bytes. For tiny getters use
`A->patch_return(code, value)` / `A->patch_return_float(code, f)`, and `A->unpatch(code)` to undo.

Always check lookups for null and log what's missing: game updates rename things, and a mod that bails out
cleanly is much better than a crash.

## The API (`include/h3mod.h`)

Check `api->version` before using newer members (current: 3).

| Member | Does |
|---|---|
| `log(fmt, ...)` | printf-style, to `adb logcat -s H3Mod` and `mods/loader.log` |
| `hook`, `patch_return`, `patch_return_float`, `unpatch` | code patching (above) |
| `find_class`, `find_method`, `method_ptr`, `field_offset` | IL2CPP lookups |
| `object_new(klass)`, `string_new("utf8")` | make game objects / `System.String`s |
| `static_get` / `static_set(klass, "field", ptr)` | read / write static fields (raw bytes) |
| `cfg_bool`, `cfg_float`, `cfg_set_bool`, `cfg_set_float` (v2) | config.ini, live-reloaded |
| `on_frame(cb)` | every frame, main thread |
| `button(key, hand)`, `button_down(key, hand)` | controller state, inside `on_frame` only |
| `notify(hand, msg)` | log + buzz; hand 2 instead sets the status line under the menus' version text (`""` clears it) |
| `menu_toggle`, `menu_slider`, `menu_choice`, `menu_button` (v2) | entries in the Mods tab |
| `hand(H3_LEFT / H3_RIGHT)` (v3) | the game's `InteractionHand` object |

`mod_helpers.h` adds `CLS`, `FIND`, `PTR`, `field<T>(obj, offset)`, `hotkey(key, hand)` (respects
`hotkeys.modifier_hand`) and `toggle(key, hand, label)`.

The example [`examples/native/slowmo.cpp`](../examples/native/slowmo.cpp) uses most of these: it finds the game's
`TimeManager`, hooks its `Update` to catch the instance, calls its methods to start and stop slow motion, and adds
a menu button, a choice and a hotkey.
