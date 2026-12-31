// ---------------------------------------------------------- first start ---
// The first start of a game version (right after patching, or after a game update) makes the C# wrappers that
// BepInEx and the plugins run against (dotnet/H3Mod.Host/InteropBuilder.cs, 2-3 minutes). Mods can't load until the
// game is started again. So instead of letting the game run unmodded with a buzz at the end, the game waits on its
// first screen (the grid with the Unity and FMOD logos): the logos are hidden, a panel says what is going on and
// how far it got, and when it's done the game counts down and restarts by itself.
//
// InteropBuilder drives it (Native.FirstStart / FirstStartDone): first_start(status) holds the game and shows/updates the panel (from any thread),
// first_start_done(ok, message) ends it: ok = "Done!", a countdown and a restart; not ok = the message, then the
// game goes on without mods. All game calls happen on the main thread, from the loading screen's per-frame
// UpdateTransform. config.ini firstrun.preview = true shows it once with made-up steps (for checking how it looks).
//
// Every other start it's the startup panel (startup_panel(text, dark), from H3Mod.Host's Startup): under the logos,
// what is loading and then "Done! N plugins loaded"; dark = the logos hidden and the panel in their place (the
// RETUBED compat layer converting mods). It never holds the game itself.
// It lives in the host (not the loader) so it updates with the mods payload. Included by dotnet_host.cpp (uses A).
namespace firstrun {

// what the loader's API hasn't got, straight from libil2cpp and Android
static void* (*p_il2cpp_type_get_object)(const void*) = nullptr;
static const void* (*p_il2cpp_class_get_type)(Il2CppClass*) = nullptr;
static uint32_t (*p_il2cpp_gchandle_new)(void*, bool) = nullptr;
static const MethodInfo* (*p_class_get_methods)(Il2CppClass*, void**) = nullptr;
static const char* (*p_method_get_name)(const MethodInfo*) = nullptr;
static uint32_t (*p_method_get_param_count)(const MethodInfo*) = nullptr;
static const void* (*p_method_get_param)(const MethodInfo*, uint32_t) = nullptr;
static char* (*p_type_get_name)(const void*) = nullptr;
static void (*p_il2cpp_free)(void*) = nullptr;
static void* (*p_array_new)(Il2CppClass*, uintptr_t) = nullptr;
static std::string g_pkg = "com.rustltd.h3vr2";
static int64_t now_ms() { timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000; }
static bool resolve() {
    void* h = dlopen("libil2cpp.so", RTLD_NOLOAD | RTLD_NOW);
    if (!h) return false;
    p_il2cpp_type_get_object = (decltype(p_il2cpp_type_get_object))dlsym(h, "il2cpp_type_get_object");
    p_il2cpp_class_get_type = (decltype(p_il2cpp_class_get_type))dlsym(h, "il2cpp_class_get_type");
    p_il2cpp_gchandle_new = (decltype(p_il2cpp_gchandle_new))dlsym(h, "il2cpp_gchandle_new");
    p_class_get_methods = (decltype(p_class_get_methods))dlsym(h, "il2cpp_class_get_methods");
    p_method_get_name = (decltype(p_method_get_name))dlsym(h, "il2cpp_method_get_name");
    p_method_get_param_count = (decltype(p_method_get_param_count))dlsym(h, "il2cpp_method_get_param_count");
    p_method_get_param = (decltype(p_method_get_param))dlsym(h, "il2cpp_method_get_param");
    p_type_get_name = (decltype(p_type_get_name))dlsym(h, "il2cpp_type_get_name");
    p_il2cpp_free = (decltype(p_il2cpp_free))dlsym(h, "il2cpp_free");
    p_array_new = (decltype(p_array_new))dlsym(h, "il2cpp_array_new");
    FILE* f = fopen("/proc/self/cmdline", "r");
    if (f) { char b[256] = {}; fread(b, 1, sizeof b - 1, f); fclose(f); if (b[0]) g_pkg = b; }
    return p_il2cpp_type_get_object && p_il2cpp_class_get_type && p_il2cpp_gchandle_new;
}
static JavaVM* java_vm() {
    using Fn = jint (*)(JavaVM**, jsize, jsize*);
    Fn get = (Fn)dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs");
    if (!get) for (const char* lib : {"libnativehelper.so", "libart.so"})
        if (void* h = dlopen(lib, RTLD_NOLOAD | RTLD_NOW)) if ((get = (Fn)dlsym(h, "JNI_GetCreatedJavaVMs"))) break;
    JavaVM* vm = nullptr; jsize n = 0;
    if (get && get(&vm, 1, &n) == JNI_OK && n > 0) return vm;
    return nullptr;
}

struct V2 { float x, y; };
struct V3 { float x, y, z; };
struct Q4 { float x, y, z, w; };
struct C4 { float r, g, b, a; };


static std::mutex mu;
static std::string status;                 // the step it's on (host thread -> main thread)
static bool dirty = false, holding = false, finished = false, ok = false;
static std::string end_message;
static int64_t began_ms = 0, end_ms = 0, last_draw_ms = 0;
static int64_t done_shown_ms = 0;   // when "Done!" was first drawn: the countdown runs from there (the game may not
                                    // draw for a while right after the wrappers are saved)
static const int RESTART_IN = 5, FAIL_SHOWN_FOR = 8;
// the startup panel (every other start)
static std::string panel_text;
static bool panel_on = false, panel_dark = false, panel_dirty = false;

// the game
static Il2CppClass *k_screen, *k_go, *k_type_tmp;
static int off_screens = -1, off_head = -1;
static void (*o_LoadingSequence)(void*, const MethodInfo*) = nullptr;
static const MethodInfo* mi_LoadingSequence = nullptr;
static void (*o_UpdateTransform)(void*, bool, const MethodInfo*) = nullptr;
static void* g_screen = nullptr;           // the StartupLoadingScreen, once it asked to go on
static void* g_text = nullptr;             // our TextMeshPro
static void* g_text_go = nullptr;
static std::vector<void*> g_hidden;

template <class F> struct M { F f = nullptr; const MethodInfo* mi = nullptr; };
template <class F> static M<F> method(Il2CppClass* k, const char* name, int argc) {
    M<F> m; m.mi = k ? A->find_method(k, name, argc) : nullptr;
    if (m.mi) m.f = (F)A->method_ptr(m.mi);
    else A->log("first start: %s/%d not found", name, argc);
    return m;
}
static M<void (*)(void*, void*, const MethodInfo*)> go_ctor, tmp_set_text, tmp_set_font, tmp_set_mat, tr_set_parent_1;
static M<void (*)(void*, bool, const MethodInfo*)> go_set_active, tmp_wrap;
static M<void* (*)(void*, const MethodInfo*)> go_transform, comp_transform, tmp_get_font, tmp_get_mat, tmp_rect;
static M<void* (*)(void*, void*, const MethodInfo*)> go_add_component;
static M<void (*)(void*, float, const MethodInfo*)> tmp_set_size;
static M<void (*)(void*, int, const MethodInfo*)> tmp_set_align;
static M<void (*)(void*, V2, const MethodInfo*)> rt_set_size;
static M<V3 (*)(void*, const MethodInfo*)> tr_get_pos, tr_get_fwd;
static M<void (*)(void*, V3, const MethodInfo*)> tr_set_pos, tr_set_scale;
static M<void (*)(void*, Q4, const MethodInfo*)> tr_set_rot;
static M<void (*)(void*, void*, bool, const MethodInfo*)> tr_set_parent;
static M<void (*)(void*, const MethodInfo*)> obj_destroy;
static M<void* (*)(void*, const MethodInfo*)> res_find_all, comp_go, obj_name;
static M<int (*)(void*, const MethodInfo*)> tr_child_count;
static M<void* (*)(void*, int, const MethodInfo*)> tr_child;
static M<bool (*)(void*, const MethodInfo*)> go_active_self;
static M<void* (*)(const MethodInfo*)> cam_main;
static M<void (*)(void*, C4, const MethodInfo*)> tmp_set_color;

static void* type_of(Il2CppClass* k) { return k ? p_il2cpp_type_get_object(p_il2cpp_class_get_type(k)) : nullptr; }
static void keep(void* o) { if (o) p_il2cpp_gchandle_new(o, false); }

static const char* BLURB =
    "<size=120%>Setting up Condiment</size>\n\n"
    "<size=65%>This is the first start since patching (or since the game updated).\n"
    "Condiment is reading this version of the game so your mods can hook into it.\n"
    "It takes 2-3 minutes and only happens once per game version.\n"
    "Keep the game open: it restarts on its own when it's done.</size>";

static std::string elapsed(int64_t ms) {
    char b[16]; int s = (int)(ms / 1000); snprintf(b, sizeof b, "%d:%02d", s / 60, s % 60); return b;
}

static std::string compose(int64_t now) {
    std::lock_guard<std::mutex> lock(mu);
    if (finished && ok) {
        int left = RESTART_IN - (int)((now - (done_shown_ms ? done_shown_ms : now)) / 1000);
        if (left < 1) left = 1;
        char b[160];
        snprintf(b, sizeof b, "<size=150%%>Done!</size>\n\nYour mods are ready.\nRestarting the game in %d...", left);
        return b;
    }
    if (finished) return "<size=120%>Setting up Condiment</size>\n\n<size=80%>" + end_message
                         + "</size>\n\n<size=65%>The game starts without mods.</size>";
    return std::string(BLURB) + "\n\n<size=80%>" + status + "\n" + elapsed(now - began_ms) + "</size>";
}

// ------------------------------------------------------------ main thread
// the eyes: the main camera, else the loading screen's head reference
static void* eyes() {
    void* cam = cam_main.f ? cam_main.f(cam_main.mi) : nullptr;
    if (cam && comp_transform.f) return comp_transform.f(cam, comp_transform.mi);
    return off_head >= 0 && g_screen ? *(void**)((char*)g_screen + off_head) : nullptr;
}
// turns the panel to face the eyes square on (yaw and pitch, no roll); every frame, as the head moves
static void aim(void* tr) {
    void* e = eyes();
    if (!tr || !e || !tr_get_pos.f || !tr_set_rot.f) return;
    V3 p = tr_get_pos.f(tr, tr_get_pos.mi), h = tr_get_pos.f(e, tr_get_pos.mi);
    V3 f{p.x - h.x, p.y - h.y, p.z - h.z};               // away from the eyes = facing them, for text (+Z)
    float flat = sqrtf(f.x * f.x + f.z * f.z);
    if (flat < 0.05f) return;                             // no tracking yet (all at the origin)
    float yaw = atan2f(f.x, f.z), pitch = -atan2f(f.y, flat);
    float sy = sinf(yaw / 2), cy = cosf(yaw / 2), sx = sinf(pitch / 2), cx = cosf(pitch / 2);
    tr_set_rot.f(tr, Q4{cy * sx, cx * sy, -sy * sx, cy * cx}, tr_set_rot.mi);
}

// where the logos are (centred) or under them, facing the eyes
static void place() {
    void* tr = g_text_go && go_transform.f ? go_transform.f(g_text_go, go_transform.mi) : nullptr;
    void* st = comp_transform.f && g_screen ? comp_transform.f(g_screen, comp_transform.mi) : nullptr;
    if (!tr || !st || !tr_get_pos.f || !tr_set_pos.f) return;
    bool centred; { std::lock_guard<std::mutex> lock(mu); centred = holding || panel_dark; }
    V3 p = tr_get_pos.f(st, tr_get_pos.mi);
    if (!centred) p.y -= 0.45f;
    tr_set_pos.f(tr, p, tr_set_pos.mi);
    aim(tr);
}

static void make_text() {
    if (!go_ctor.f || !go_add_component.f || !k_type_tmp) return;
    void* go = A->object_new(k_go);
    go_ctor.f(go, A->string_new("Condiment first start"), go_ctor.mi);
    void* text = go_add_component.f(go, type_of(k_type_tmp), go_add_component.mi);
    if (!text) { A->log("first start: no text component"); return; }
    keep(go); keep(text);
    // the game's own font, from any text that's loaded (TMP's default font is used otherwise)
    if (res_find_all.f && tmp_get_font.f && tmp_set_font.f) {
        void* all = res_find_all.f(type_of(A->find_class("Unity.TextMeshPro", "TMPro", "TMP_Text")), res_find_all.mi);
        uintptr_t n = all ? *(uintptr_t*)((char*)all + 0x18) : 0;
        for (uintptr_t i = 0; i < n; i++) {
            void* t = ((void**)((char*)all + 0x20))[i];
            if (!t || t == text) continue;
            void* font = tmp_get_font.f(t, tmp_get_font.mi);
            if (!font) continue;
            tmp_set_font.f(text, font, tmp_set_font.mi);
            if (tmp_get_mat.f && tmp_set_mat.f) tmp_set_mat.f(text, tmp_get_mat.f(t, tmp_get_mat.mi), tmp_set_mat.mi);
            break;
        }
    }
    if (tmp_set_align.f) tmp_set_align.f(text, 514, tmp_set_align.mi);    // TextAlignmentOptions.Center
    if (tmp_set_size.f) tmp_set_size.f(text, 4.3f, tmp_set_size.mi);
    if (tmp_set_color.f) tmp_set_color.f(text, C4{1.f, 1.f, 1.f, 1.f}, tmp_set_color.mi);
    if (tmp_wrap.f) tmp_wrap.f(text, false, tmp_wrap.mi);
    if (tmp_rect.f && rt_set_size.f) rt_set_size.f(tmp_rect.f(text, tmp_rect.mi), V2{36.f, 19.f}, rt_set_size.mi);

    // where the logos were, turned (and tilted) to face the player's head: the loading screen keeps itself in
    // front of the head, and the panel goes along with it
    void* tr = go_transform.f ? go_transform.f(go, go_transform.mi) : nullptr;
    void* st = comp_transform.f && g_screen ? comp_transform.f(g_screen, comp_transform.mi) : nullptr;
    if (tr && st && tr_get_pos.f && tr_get_fwd.f && tr_set_pos.f && tr_set_rot.f && tr_set_scale.f) {
        V3 p = tr_get_pos.f(st, tr_get_pos.mi), f = tr_get_fwd.f(st, tr_get_fwd.mi);
        float yaw = (f.x * f.x + f.z * f.z) > 1e-6f ? atan2f(f.x, f.z) : 0.f;
        tr_set_rot.f(tr, Q4{0.f, sinf(yaw / 2), 0.f, cosf(yaw / 2)}, tr_set_rot.mi);
        tr_set_pos.f(tr, p, tr_set_pos.mi);
        tr_set_scale.f(tr, V3{0.1f, 0.1f, 0.1f}, tr_set_scale.mi);
        if (tr_set_parent.f) tr_set_parent.f(tr, st, true, tr_set_parent.mi);
    }
    g_text = text; g_text_go = go;
    A->log("first start: panel up");
}

static std::string name_of(void* o) {
    void* s = o && obj_name.f ? obj_name.f(o, obj_name.mi) : nullptr;
    if (!s) return "?";
    int32_t n = *(int32_t*)((char*)s + 0x10); const char16_t* c = (const char16_t*)((char*)s + 0x14);
    std::string out; for (int i = 0; i < n && i < 64; i++) out += c[i] < 128 ? (char)c[i] : '?';
    return out;
}
static void hide(void* g, bool log) {
    if (!g || g == g_text_go) return;
    if (go_active_self.f && !go_active_self.f(g, go_active_self.mi)) return;   // already off (by us or the game)
    go_set_active.f(g, false, go_set_active.mi);
    if (std::find(g_hidden.begin(), g_hidden.end(), g) == g_hidden.end()) g_hidden.push_back(g);
    if (log) A->log("first start: hid %s", name_of(g).c_str());
}
// The logos: the loading screen's screens, and anything else under it, kept off every frame (the game's own
// loading code may turn a screen on again on its timer)
static void hide_logos(bool log) {
    if (!g_screen || !go_set_active.f) return;
    if (off_screens >= 0) {
        void* arr = *(void**)((char*)g_screen + off_screens);
        uintptr_t n = arr ? *(uintptr_t*)((char*)arr + 0x18) : 0;
        for (uintptr_t i = 0; i < n; i++) hide(((void**)((char*)arr + 0x20))[i], log);
    }
    void* st = comp_transform.f ? comp_transform.f(g_screen, comp_transform.mi) : nullptr;
    if (st && tr_child_count.f && tr_child.f && comp_go.f) {
        int n = tr_child_count.f(st, tr_child_count.mi);
        for (int i = 0; i < n; i++) {
            void* c = tr_child.f(st, i, tr_child.mi);
            if (c) hide(comp_go.f(c, comp_go.mi), log);
        }
    }
}

// the game, given back: logos on, panel gone, and the loading screen goes on to the first scene
static void release() {
    for (void* g : g_hidden) go_set_active.f(g, true, go_set_active.mi);
    g_hidden.clear();
    if (g_text_go && obj_destroy.f) obj_destroy.f(g_text_go, obj_destroy.mi);
    g_text = g_text_go = nullptr;
    { std::lock_guard<std::mutex> lock(mu); holding = false; }
    void* s = g_screen; g_screen = nullptr;
    A->log("first start: the game goes on without mods");
    if (s && o_LoadingSequence) o_LoadingSequence(s, mi_LoadingSequence);
}

// Starts this app again in a new process: a restart activity task for the launcher activity, then this process
// ends, so the next one loads BepInEx and the mods.
static void restart() {
    A->log("first start: restarting the game");
    JNIEnv* env = nullptr;
    JavaVM* vm = java_vm();
    if (!vm || vm->AttachCurrentThread(&env, nullptr) != JNI_OK || !env) { A->log("first start: no JNI"); _exit(0); }
    jclass at = env->FindClass("android/app/ActivityThread");
    jobject app = env->CallStaticObjectMethod(at, env->GetStaticMethodID(at, "currentApplication", "()Landroid/app/Application;"));
    jclass ctx = env->FindClass("android/content/Context");
    jobject pm = env->CallObjectMethod(app, env->GetMethodID(ctx, "getPackageManager", "()Landroid/content/pm/PackageManager;"));
    jclass pmc = env->FindClass("android/content/pm/PackageManager");
    jobject launch = env->CallObjectMethod(pm, env->GetMethodID(pmc, "getLaunchIntentForPackage", "(Ljava/lang/String;)Landroid/content/Intent;"),
                                           env->NewStringUTF(g_pkg.c_str()));
    if (!launch || env->ExceptionCheck()) { env->ExceptionClear(); A->log("first start: no launch intent"); _exit(0); }
    jclass ic = env->FindClass("android/content/Intent");
    jobject comp = env->CallObjectMethod(launch, env->GetMethodID(ic, "getComponent", "()Landroid/content/ComponentName;"));
    jobject again = env->CallStaticObjectMethod(ic, env->GetStaticMethodID(ic, "makeRestartActivityTask",
                                                "(Landroid/content/ComponentName;)Landroid/content/Intent;"), comp);
    env->CallVoidMethod(app, env->GetMethodID(ctx, "startActivity", "(Landroid/content/Intent;)V"), again);
    if (env->ExceptionCheck()) { env->ExceptionDescribe(); env->ExceptionClear(); A->log("first start: startActivity failed"); }
    usleep(150 * 1000);
    _exit(0);
}

// ------------------------------------------------- the last logo on the loading screen: the Condiment "C" instead
#include "condiment_mark.inc"
struct R4 { float x, y, w, h; };
// a method by name, count and the type name of its first parameter (where overloads share a count)
static const MethodInfo* find_m(Il2CppClass* k, const char* name, uint32_t argc, const char* first, uint32_t at = 0) {
    if (!k || !p_class_get_methods) return nullptr;
    void* it = nullptr;
    while (const MethodInfo* m = p_class_get_methods(k, &it)) {
        if (strcmp(p_method_get_name(m), name) || p_method_get_param_count(m) != argc) continue;
        if (!first) return m;
        char* t = p_type_get_name(p_method_get_param(m, at));
        bool same = t && !strcmp(t, first);
        if (t && p_il2cpp_free) p_il2cpp_free(t);
        if (same) return m;
    }
    return nullptr;
}
static bool mark_tried = false;
static void* g_mark = nullptr;   // our Sprite
static void* make_mark() {
    // raw pixels (Unity's PNG loader is stripped from the game)
    Il2CppClass* k_tex = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Texture2D");
    Il2CppClass* k_sprite = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Sprite");
    Il2CppClass* k_c32 = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Color32");
    const MethodInfo* ctor = find_m(k_tex, ".ctor", 4, "UnityEngine.TextureFormat", 2);   // (w, h, format, mipChain)
    const MethodInfo* setp = find_m(k_tex, "SetPixels32", 1, nullptr);
    const MethodInfo* apply = find_m(k_tex, "Apply", 2, nullptr);
    const MethodInfo* create = find_m(k_sprite, "Create", 4, nullptr);
    if (!ctor || !setp || !apply || !create || !k_c32 || !p_array_new) {
        A->log("startup logo: picture calls missing (texture %d, pixels %d, apply %d, sprite %d)", !!ctor, !!setp, !!apply, !!create);
        return nullptr;
    }
    const int W = 256;
    void* tex = A->object_new(k_tex);
    ((void (*)(void*, int, int, int, bool, const MethodInfo*))A->method_ptr(ctor))(tex, W, W, 4 /* RGBA32 */, true, ctor);
    void* px = p_array_new(k_c32, W * W);
    memcpy((char*)px + 0x20, condiment_mark_rgba, W * W * 4);
    ((void (*)(void*, void*, const MethodInfo*))A->method_ptr(setp))(tex, px, setp);
    ((void (*)(void*, bool, bool, const MethodInfo*))A->method_ptr(apply))(tex, true, false, apply);
    keep(tex);
    void* sp = ((void* (*)(void*, R4, V2, float, const MethodInfo*))A->method_ptr(create))(tex, R4{0, 0, (float)W, (float)W}, V2{0.5f, 0.5f}, 100.f, create);
    keep(sp);
    return sp;
}
static void swap_logo() {
    if (mark_tried || !g_screen) return;
    mark_tried = true;
    Il2CppClass* k_img = A->find_class("UnityEngine.UI", "UnityEngine.UI", "Image");
    Il2CppClass* k_sr = A->find_class("UnityEngine.CoreModule", "UnityEngine", "SpriteRenderer");
    Il2CppClass* k_tr = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Transform");
    Il2CppClass* k_comp = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Component");
    const MethodInfo* all = find_m(k_comp, "GetComponentsInChildren", 2, "System.Type");
    const MethodInfo* parent = find_m(k_tr, "get_parent", 0, nullptr);
    const MethodInfo* img_get = find_m(k_img, "get_sprite", 0, nullptr), *img_set = find_m(k_img, "set_sprite", 1, nullptr);
    const MethodInfo* img_aspect = find_m(k_img, "set_preserveAspect", 1, nullptr);
    const MethodInfo* sr_get = find_m(k_sr, "get_sprite", 0, nullptr);
    void* st = comp_transform.f(g_screen, comp_transform.mi);
    if (!parent || !st || !tr_child_count.f || (!all && !res_find_all.f)) {
        A->log("startup logo: calls not found (children %d, parent %d, screen %d)", !!all, !!parent, !!st); return;
    }
    int n = tr_child_count.f(st, tr_child_count.mi);
    void* last = nullptr;   // the last of the game's own logos (not our panel text, also under the screen)
    for (int i = n - 1; i >= 0 && !last; i--) {
        void* c = tr_child.f(st, i, tr_child.mi);
        if (c && comp_go.f(c, comp_go.mi) != g_text_go) last = c;
    }
    auto P = (void* (*)(void*, const MethodInfo*))A->method_ptr(parent);
    auto under_last = [&](void* c) {
        for (void* t = comp_transform.f(c, comp_transform.mi); t; t = P(t, parent)) if (t == last) return true;
        return false;
    };
    auto under_screen = [&](void* c) {
        for (void* t = comp_transform.f(c, comp_transform.mi); t; t = P(t, parent)) if (t == st) return true;
        return false;
    };
    int swapped = 0;
    for (Il2CppClass* k : {k_img, k_sr}) {
        if (!k) continue;
        // every one in the game (Resources) where the children call was stripped, those under the last logo only
        void* arr = all ? ((void* (*)(void*, void*, bool, const MethodInfo*))A->method_ptr(all))(g_screen, type_of(k), true, all)
                        : res_find_all.f(type_of(k), res_find_all.mi);
        uintptr_t m = arr ? *(uintptr_t*)((char*)arr + 0x18) : 0;
        for (uintptr_t i = 0; i < m; i++) {
            void* c = ((void**)((char*)arr + 0x20))[i];
            const MethodInfo* get = k == k_img ? img_get : sr_get;
            void* sp = get ? ((void* (*)(void*, const MethodInfo*))A->method_ptr(get))(c, get) : nullptr;
            bool mine = under_last(c);
            if (!all && !under_screen(c)) continue;
            A->log("startup logo: %s %s on %s, picture %s%s", k == k_img ? "Image" : "SpriteRenderer", mine ? "(last logo)" : "",
                   name_of(comp_go.f(c, comp_go.mi)).c_str(), sp ? name_of(sp).c_str() : "none", "");
            // the game's logo picture under the last logo: ours instead (an Image keeps its box, the picture fits in it)
            if (mine && k == k_img && sp && img_set) {   // the last screen's game logo only
                std::string pn = name_of(sp);
                std::string low; for (char ch : pn) low += (char)tolower(ch);
                if (low.find("logo_stacked") == std::string::npos) continue;   // the game's own logo
                if (!g_mark) g_mark = make_mark();
                if (!g_mark) return;
                ((void (*)(void*, void*, const MethodInfo*))A->method_ptr(img_set))(c, g_mark, img_set);
                if (img_aspect) ((void (*)(void*, bool, const MethodInfo*))A->method_ptr(img_aspect))(c, true, img_aspect);
                swapped++;
            }
        }
    }
    A->log("startup logo: %d picture(s) swapped for the Condiment C (last logo: %s)", swapped, last ? name_of(comp_go.f(last, comp_go.mi)).c_str() : "none");
}

static void panel_frame() {
    std::string t; bool on, dark, changed;
    { std::lock_guard<std::mutex> lock(mu); on = panel_on; dark = panel_dark; changed = panel_dirty; panel_dirty = false; t = panel_text; }
    if (!on) return;
    if (!g_text) { make_text(); changed = true; }
    if (dark) hide_logos(true);
    if (g_text && changed && tmp_set_text.f) tmp_set_text.f(g_text, A->string_new(t.c_str()), tmp_set_text.mi);
    place();
}

static void frame() {
    int64_t now = now_ms();
    bool hold, fin, good; int64_t ended;
    { std::lock_guard<std::mutex> lock(mu); hold = holding; fin = finished; good = ok; ended = end_ms; }
    if (!g_screen) return;
    if (!hold) { panel_frame(); return; }
    if (!g_text) {
        hide_logos(true);
        A->log("first start: %zu thing(s) under the loading screen hidden", g_hidden.size());
        make_text(); last_draw_ms = 0;
    } else hide_logos(true);
    place();
    bool changed; { std::lock_guard<std::mutex> lock(mu); changed = dirty; dirty = false; }
    if (g_text && tmp_set_text.f && (changed || now - last_draw_ms >= 500)) {
        tmp_set_text.f(g_text, A->string_new(compose(now).c_str()), tmp_set_text.mi);
        last_draw_ms = now;
        if (fin && good && !done_shown_ms) { done_shown_ms = now; A->log("first start: counting down"); }
    }
    if (fin && good && done_shown_ms && now - done_shown_ms >= RESTART_IN * 1000) restart();
    if (fin && !good && now - ended >= FAIL_SHOWN_FOR * 1000) release();
}

static void h_UpdateTransform(void* self, bool lerp, const MethodInfo* mi) {
    o_UpdateTransform(self, lerp, mi);
    if (!g_screen) { std::lock_guard<std::mutex> lock(mu); if (holding || panel_on) g_screen = self; }
    if (self == g_screen) frame();
    else if (!g_screen) { g_screen = self; }
    if (self == g_screen && A->cfg_bool("startup.logo", true)) swap_logo();
}

// the call that loads the first real scene: held while the wrappers are made
static void h_LoadingSequence(void* self, const MethodInfo* mi) {
    bool hold; { std::lock_guard<std::mutex> lock(mu); hold = holding; }
    if (!hold) { o_LoadingSequence(self, mi); return; }
    g_screen = self;
    A->log("first start: the game waits on its first screen");
}

// --------------------------------------------------------------- set up
static bool panel_hooked = false, hooked = false;
static bool setup_panel() {
    if (panel_hooked) return true;
    if (!resolve()) { A->log("first start: il2cpp exports missing"); return false; }
    k_screen = A->find_class("Footlong", "Footlong", "StartupLoadingScreen");
    k_go = A->find_class("UnityEngine.CoreModule", "UnityEngine", "GameObject");
    k_type_tmp = A->find_class("Unity.TextMeshPro", "TMPro", "TextMeshPro");
    Il2CppClass* tmp = A->find_class("Unity.TextMeshPro", "TMPro", "TMP_Text");
    Il2CppClass* comp = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Component");
    Il2CppClass* tr = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Transform");
    Il2CppClass* rt = A->find_class("UnityEngine.CoreModule", "UnityEngine", "RectTransform");
    Il2CppClass* obj = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Object");
    Il2CppClass* res = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Resources");
    if (!k_screen || !k_go || !k_type_tmp || !tmp) return false;
    off_screens = A->field_offset(k_screen, "screens");
    off_head = A->field_offset(k_screen, "_playerHead");
    go_ctor = method<decltype(go_ctor.f)>(k_go, ".ctor", 1);
    go_set_active = method<decltype(go_set_active.f)>(k_go, "SetActive", 1);
    go_transform = method<decltype(go_transform.f)>(k_go, "get_transform", 0);
    go_add_component = method<decltype(go_add_component.f)>(k_go, "AddComponent", 1);
    comp_transform = method<decltype(comp_transform.f)>(comp, "get_transform", 0);
    tmp_set_text = method<decltype(tmp_set_text.f)>(tmp, "set_text", 1);
    tmp_get_font = method<decltype(tmp_get_font.f)>(tmp, "get_font", 0);
    tmp_set_font = method<decltype(tmp_set_font.f)>(tmp, "set_font", 1);
    tmp_get_mat = method<decltype(tmp_get_mat.f)>(tmp, "get_fontSharedMaterial", 0);
    tmp_set_mat = method<decltype(tmp_set_mat.f)>(tmp, "set_fontSharedMaterial", 1);
    tmp_set_size = method<decltype(tmp_set_size.f)>(tmp, "set_fontSize", 1);
    tmp_set_align = method<decltype(tmp_set_align.f)>(tmp, "set_alignment", 1);
    tmp_wrap = method<decltype(tmp_wrap.f)>(tmp, "set_enableWordWrapping", 1);
    tmp_rect = method<decltype(tmp_rect.f)>(tmp, "get_rectTransform", 0);
    rt_set_size = method<decltype(rt_set_size.f)>(rt, "set_sizeDelta", 1);
    tr_get_pos = method<decltype(tr_get_pos.f)>(tr, "get_position", 0);
    tr_get_fwd = method<decltype(tr_get_fwd.f)>(tr, "get_forward", 0);
    tr_set_pos = method<decltype(tr_set_pos.f)>(tr, "set_position", 1);
    tr_set_rot = method<decltype(tr_set_rot.f)>(tr, "set_rotation", 1);
    tr_set_scale = method<decltype(tr_set_scale.f)>(tr, "set_localScale", 1);
    tr_set_parent = method<decltype(tr_set_parent.f)>(tr, "SetParent", 2);
    obj_destroy = method<decltype(obj_destroy.f)>(obj, "Destroy", 1);
    res_find_all = method<decltype(res_find_all.f)>(res, "FindObjectsOfTypeAll", 1);
    comp_go = method<decltype(comp_go.f)>(comp, "get_gameObject", 0);
    obj_name = method<decltype(obj_name.f)>(obj, "get_name", 0);
    tr_child_count = method<decltype(tr_child_count.f)>(tr, "get_childCount", 0);
    tr_child = method<decltype(tr_child.f)>(tr, "GetChild", 1);
    cam_main = method<decltype(cam_main.f)>(A->find_class("UnityEngine.CoreModule", "UnityEngine", "Camera"), "get_main", 0);
    go_active_self = method<decltype(go_active_self.f)>(k_go, "get_activeSelf", 0);

    tmp_set_color = method<decltype(tmp_set_color.f)>(tmp, "set_color", 1);

    const MethodInfo* upd = A->find_method(k_screen, "UpdateTransform", 1);
    panel_hooked = upd && A->hook(A->method_ptr(upd), (void*)h_UpdateTransform, (void**)&o_UpdateTransform);
    A->log("startup panel: %s", panel_hooked ? "yes" : "NO");
    return panel_hooked;
}
// a first start also holds the game: LoadingSequence (the call that loads the first real scene) waits
static bool setup() {
    if (hooked) return true;
    if (!setup_panel()) return false;
    mi_LoadingSequence = A->find_method(k_screen, "LoadingSequence", 0);
    bool a = mi_LoadingSequence && A->hook(A->method_ptr(mi_LoadingSequence), (void*)h_LoadingSequence, (void**)&o_LoadingSequence);
    A->log("first start: loading screen hold %s, panel yes", a ? "yes" : "NO");
    hooked = a;
    return hooked;
}

// --------------------------------------------------------------- the api (any thread)
static void api_first_start(const char* step) {
    std::lock_guard<std::mutex> lock(mu);
    if (!holding && !finished) {
        if (!setup()) { A->log("first start: the game can't be held here; it runs without mods meanwhile"); finished = true; return; }
        holding = true; began_ms = now_ms();
    }
    status = step ? step : "";
    dirty = true;
}

static void api_first_start_done(bool success, const char* message) {
    std::lock_guard<std::mutex> lock(mu);
    if (!holding) return;
    finished = true; ok = success; end_ms = now_ms(); dirty = true;
    end_message = message ? message : "";
    A->log("first start: %s", success ? "done" : end_message.c_str());
}

static void api_startup_panel(const char* text, bool dark) {
    std::lock_guard<std::mutex> lock(mu);
    if (holding) return;                          // a first start has the screen
    if (!panel_hooked && !setup_panel()) return;
    panel_text = text ? text : "";
    panel_on = !panel_text.empty();
    if (dark && !panel_dark) A->log("startup panel: dark (the logos hidden)");
    panel_dark = panel_dark || dark;              // once dark, it stays so until the loading screen goes
    panel_dirty = true;
}

// config.ini firstrun.preview = true: once, with made-up steps, to see how it looks (and that the restart works)
static void* preview(void*) {
    const char* steps[] = {"Reading the game", "Reading the game's code", "Building the game's assemblies",
                           "Making the C# wrappers: types", "Making the C# wrappers: methods", "Saving the wrappers"};
    for (const char* s : steps) { api_first_start(s); sleep(3); }
    api_first_start_done(true, nullptr);
    return nullptr;
}
static void maybe_preview() {
    if (!A->cfg_bool("firstrun.preview", false)) return;
    A->cfg_set_bool("firstrun.preview", false);
    A->log("first start: preview");
    api_first_start("Starting");
    pthread_t t; pthread_create(&t, nullptr, preview, nullptr); pthread_detach(t);
}

}  // namespace firstrun
