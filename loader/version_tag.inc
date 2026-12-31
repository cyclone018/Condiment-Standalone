// ---------------------------------------------------------- version tag ---
// Appends "_CMOD_<version>" to the game's version text on the main menu and the wrist menu
// (e.g. 20261221A_CMOD_0.1.0), so a modded game is easy to tell apart, in screenshots too.
// Under it goes the status line (notify(2, msg) in loader.cpp), e.g. the first-start "preparing mods" warning,
// then the plugin line (notify(3, msg)): "N Plugins loaded.  A, B, C (RT)".
// CONDIMENT_VERSION comes from the VERSION file (build.sh). Included by loader.cpp.
#ifndef CONDIMENT_VERSION
#define CONDIMENT_VERSION "dev"
#endif

namespace vtag {
static void* (*get_text)(void*, const MethodInfo*) = nullptr;
static void (*set_text)(void*, void*, const MethodInfo*) = nullptr;
static const MethodInfo *mi_get = nullptr, *mi_set = nullptr;

static void tag(void* label) {
    if (!label) return;
    void* s = get_text(label, mi_get);
    if (!s) return;
    int32_t n = *(int32_t*)((char*)s + 0x10);                 // System.String: length, then UTF-16 chars
    const uint16_t* c = (const uint16_t*)((char*)s + 0x14);
    if (n <= 0 || n > 200) return;
    std::string u;
    for (int i = 0; i < n; i++) { if (c[i] >= 0x80) return; u += (char)c[i]; }   // plain ASCII only, never mangle
    std::string want = u.substr(0, u.find("_CMOD"));          // the game's own text, without what we added before
    while (!want.empty() && (want.back() == ' ' || want.back() == '\n' || want.back() == '\r')) want.pop_back();
    want += "_CMOD_" CONDIMENT_VERSION;
    {
        std::lock_guard<std::mutex> lock(g_status_mu);
        for (char ch : g_status) if ((unsigned char)ch >= 0x80) return;   // ASCII only, like the label
        if (!g_status.empty()) want += "\n<b><color=#FFC040>" + g_status + "</color></b>";
        for (char ch : g_plugins) if ((unsigned char)ch >= 0x80) return;
        if (!g_plugins.empty()) want += "\n<size=75%>" + g_plugins + "</size>";
    }
    if (want == u) return;
    set_text(label, api_string_new(want.c_str()), mi_set);
}

struct Menu { const char* cls; int off = -1; void (*orig)(void*, const MethodInfo*) = nullptr; int frames = 0; };
static Menu menus[2] = {{"MainMenuController"}, {"WristMenuManager"}};

template <int I> static void h_update(void* self, const MethodInfo* mi) {
    menus[I].orig(self, mi);
    if (self && menus[I].off >= 0 && menus[I].frames++ % 30 == 0) tag(*(void**)((char*)self + menus[I].off));
}

static void setup() {
    Il2CppClass* tmp = api_find_class("Unity.TextMeshPro", "TMPro", "TMP_Text");
    mi_get = api_find_method(tmp, "get_text", 0);
    mi_set = api_find_method(tmp, "set_text", 1);
    get_text = (decltype(get_text))api_method_ptr(mi_get);
    set_text = (decltype(set_text))api_method_ptr(mi_set);
    if (!get_text || !set_text) { LOG("version tag: TMP_Text.text not found"); return; }
    void (*hooks[2])(void*, const MethodInfo*) = {h_update<0>, h_update<1>};
    for (int i = 0; i < 2; i++) {
        Il2CppClass* k = api_find_class("Footlong", "Footlong", menus[i].cls);
        menus[i].off = api_field_offset(k, "_versionLabel");
        void* upd = api_method_ptr(api_find_method(k, "Update", 0));
        bool ok = menus[i].off >= 0 && upd && api_hook(upd, (void*)hooks[i], (void**)&menus[i].orig);
        LOG("version tag on %s: %s", menus[i].cls, ok ? "yes" : "no");
    }
}
}  // namespace vtag
