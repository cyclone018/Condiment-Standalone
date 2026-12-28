// Example native mod: slow motion through the game's own TimeManager (so audio and physics slow properly).
// Copy it to mods/ and run ./push.sh. Shows: finding classes/methods, calling game code, a hook, the Mods menu, a hotkey.
//   hotkey: [modifier] + A
//   slowmo.timescale = 0.3              0.1 .. 1.0
//   slowmo.affect_player = false        true = your own movement slows too
#include "mod_helpers.h"

static void* g_tm = nullptr;
static bool g_active = false;

static void (*StartSlowdown)(void*, float, float, float, float, bool, void*, const MethodInfo*) = nullptr;
static const MethodInfo* mi_Start = nullptr;
static void (*StopAll)(void*, const MethodInfo*) = nullptr;
static const MethodInfo* mi_Stop = nullptr;

static void (*o_Update)(void*, const MethodInfo*) = nullptr;
static void h_Update(void* self, const MethodInfo* mi) { g_tm = self; o_Update(self, mi); }

static void slowmo_toggle() {
    if (!g_tm) return;
    g_active = !g_active;
    if (g_active) {
        float ts = A->cfg_float("slowmo.timescale", 0.3f);
        if (ts < 0.1f) ts = 0.1f; if (ts > 1.0f) ts = 1.0f;
        StartSlowdown(g_tm, ts, 1.0e6f, 0.25f, 0.25f, A->cfg_bool("slowmo.affect_player", false),
                      A->string_new("h3mod_slowmo"), mi_Start);
    } else {
        StopAll(g_tm, mi_Stop);
    }
    A->notify(H3_RIGHT, g_active ? "Slow-mo: ON" : "Slow-mo: OFF");
}

static void frame() {
    if (hotkey(H3_PRIMARY, H3_RIGHT)) slowmo_toggle();
}

extern "C" __attribute__((visibility("default"))) void h3mod_init(const H3ModAPI* api) {
    A = api;
    Il2CppClass* tm = CLS("Footlong", "TimeManager");
    mi_Start = FIND(tm, "StartSlowdown", 6); StartSlowdown = (decltype(StartSlowdown))A->method_ptr(mi_Start);
    mi_Stop = FIND(tm, "StopAllSlowdowns", 0); StopAll = (decltype(StopAll))A->method_ptr(mi_Stop);
    if (!StartSlowdown || !StopAll) { A->log("slowmo: game changed, mod disabled"); return; }
    if (A->hook(PTR(tm, "Update", 0), (void*)h_Update, (void**)&o_Update)) A->log("slowmo: ready");
    if (has_menu()) {
        A->menu_button("Slow-mo", "On / Off", slowmo_toggle);
        static const float speeds[] = {0.1f, 0.2f, 0.3f, 0.5f, 0.75f};
        static const char* const names[] = {"10%", "20%", "30%", "50%", "75%"};
        A->menu_choice("Slow-mo speed", "slowmo.timescale", speeds, names, 5, 0.3f);
        A->menu_toggle("Slow-mo affects you too", "slowmo.affect_player", false);
    }
    A->on_frame(frame);
}
