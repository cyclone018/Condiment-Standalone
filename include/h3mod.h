// h3mod.h - API shared between the H3VR2 modloader (libmain.so) and mods.
// A mod is an arm64 .so that exports:
//     extern "C" void h3mod_init(const H3ModAPI* api);
// It is called once, on the Unity main thread, right after il2cpp has initialised
// (before any scene loads). Install hooks there.
#pragma once
#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define H3MOD_API_VERSION 3

typedef struct Il2CppClass Il2CppClass;
typedef struct MethodInfo MethodInfo;

// Footlong.Input.XRKeyCode / XRHand
enum H3Key { H3_PRIMARY = 0, H3_SECONDARY = 1, H3_STICK_BUTTON = 3, H3_TRIGGER = 4, H3_GRIP = 5, H3_MENU = 6 };
enum H3Hand { H3_LEFT = 0, H3_RIGHT = 1 };

typedef void (*H3FrameCallback)(void);

typedef struct H3ModAPI {
    int version;

    // Logging -> adb logcat -s H3Mod
    void (*log)(const char* fmt, ...) __attribute__((format(printf, 1, 2)));

    // Inline-hook a native function. *original receives a callable trampoline.
    // Refuses (returns false) for functions too short to hook safely (< 20 bytes);
    // use patch_return for tiny getters instead.
    bool (*hook)(void* target, void* replacement, void** original);
    // Overwrite a function's body with "return value" (0..65535). For tiny getters.
    bool (*patch_return)(void* target, int value);
    // Same, for functions returning float.
    bool (*patch_return_float)(void* target, float value);
    // Undo a patch_return* on target (restores the original code).
    bool (*unpatch)(void* target);

    // il2cpp lookups. assembly is without ".dll" (e.g. "Footlong").
    // Nested classes: "Outer/Inner".
    Il2CppClass* (*find_class)(const char* assembly, const char* ns, const char* name);
    // argc = -1 matches any overload (first found).
    const MethodInfo* (*find_method)(Il2CppClass* klass, const char* name, int argc);
    // MethodInfo* -> native code pointer (first field of MethodInfo).
    void* (*method_ptr)(const MethodInfo* m);
    // Instance field byte offset, or -1.
    int (*field_offset)(Il2CppClass* klass, const char* field);
    void* (*object_new)(Il2CppClass* klass);
    // C string -> System.String
    void* (*string_new)(const char* utf8);
    // Read/write a static field (value is copied raw, e.g. float* for a float).
    bool (*static_get)(Il2CppClass* klass, const char* field, void* out);
    bool (*static_set)(Il2CppClass* klass, const char* field, const void* in);

    // Config: /sdcard/Android/data/com.rustltd.h3vr2/files/mods/config.ini
    // "key = value" lines. Reloaded automatically when the file changes.
    bool (*cfg_bool)(const char* key, bool def);
    float (*cfg_float)(const char* key, float def);
    // Persist a value back to config.ini (used by hotkey toggles).
    void (*cfg_set_bool)(const char* key, bool value);

    // Called every frame on the main thread (from Footlong.Input.Update).
    void (*on_frame)(H3FrameCallback cb);
    // Raw controller state for this frame. Only valid inside on_frame callbacks.
    bool (*button)(int key, int hand);
    bool (*button_down)(int key, int hand);
    // Feedback for hotkey toggles: logs it and buzzes the given controller.
    void (*notify)(int hand, const char* msg);

    // ---- v2 (check api->version >= 2 before using) ----
    void (*cfg_set_float)(const char* key, float value);
    // Entries in the "Mods" tab of the in-game settings app (VendOS ConfiguR).
    // Register them from h3mod_init. Values live in config.ini under `key`.
    void (*menu_toggle)(const char* label, const char* key, bool def);
    void (*menu_slider)(const char* label, const char* key, float min, float max, float def);
    // Stepped slider: picks one of values[] (labels[] shown; NULL = the numbers).
    void (*menu_choice)(const char* label, const char* key, const float* values,
                        const char* const* labels, int n, float def);
    void (*menu_button)(const char* label, const char* button_text, void (*on_press)(void));

    // ---- v3 ----
    // The game's Footlong.InteractionHand for H3_LEFT / H3_RIGHT (NULL until first seen).
    void* (*hand)(int hand);
} H3ModAPI;

typedef void (*h3mod_init_fn)(const H3ModAPI* api);

#ifdef __cplusplus
}
#endif
