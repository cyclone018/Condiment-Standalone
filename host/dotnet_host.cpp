// Hosts the .NET (Mono) runtime inside the game so C# code can run: the base for BepInEx.
//
// On the headset (pushed by ./push_dotnet.sh):
//   files/dotnet/native/   libmonosgen-2.0.so, System.*.Native.so, System.Private.CoreLib.dll
//   files/dotnet/lib/      the .NET class libraries
//   files/dotnet/managed/  our assemblies; H3Mod.Host.dll is the entry (H3Mod.Entry.Start)
//   files/BepInEx/core, files/BepInEx/interop   BepInEx 6 and the generated IL2CPP wrappers
// It also exports a Dobby-compatible hook API (DobbyPrepare/Commit/Destroy/Hook) that BepInEx's
// native detours use; it's backed by the loader's arm64 hook engine.
//
// config.ini:  dotnet_host.load = true/false
#include "../include/mod_helpers.h"
#include <dirent.h>
#include <algorithm>
#include <map>
#include <mutex>
#include <condition_variable>
#include <atomic>
#include <chrono>
#include <sys/mman.h>
#include <signal.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#include <string>
#include <vector>

typedef struct _MonoDomain MonoDomain;
typedef struct _MonoAssembly MonoAssembly;
typedef struct _MonoImage MonoImage;
typedef struct _MonoClass MonoClass;
typedef struct _MonoMethod MonoMethod;
typedef struct _MonoObject MonoObject;
typedef struct _MonoString MonoString;

static int (*monovm_initialize)(int, const char**, const char**);
static MonoDomain* (*mono_jit_init)(const char*);
static MonoAssembly* (*mono_domain_assembly_open)(MonoDomain*, const char*);
static MonoImage* (*mono_assembly_get_image)(MonoAssembly*);
static MonoClass* (*mono_class_from_name)(MonoImage*, const char*, const char*);
static MonoMethod* (*mono_class_get_method_from_name)(MonoClass*, const char*, int);
static MonoObject* (*mono_runtime_invoke)(MonoMethod*, void*, void**, MonoObject**);
static void* (*mono_thread_attach)(MonoDomain*);
static void (*mono_add_internal_call)(const char*, const void*);
static char* (*mono_string_to_utf8)(MonoString*);
static void (*mono_free)(void*);
static MonoString* (*mono_object_to_string)(MonoObject*, MonoObject**);
static void (*mono_set_signal_chaining)(int);

#include "dotnet_hash.inc"

static std::string g_pkg, g_dir, g_cache;

static bool copy_file(const std::string& from, const std::string& to) {
    int in = open(from.c_str(), O_RDONLY); if (in < 0) return false;
    int out = open(to.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0700); if (out < 0) { close(in); return false; }
    char buf[65536]; ssize_t r; bool ok = true;
    while ((r = read(in, buf, sizeof buf)) > 0) if (write(out, buf, r) != r) { ok = false; break; }
    close(in); close(out); return ok && r >= 0;
}
static std::vector<std::string> list(const std::string& dir, const char* ext) {
    std::vector<std::string> v; DIR* d = opendir(dir.c_str()); if (!d) return v;
    size_t el = strlen(ext);
    while (dirent* e = readdir(d)) { std::string n = e->d_name; if (n.size() > el && n.compare(n.size() - el, el, ext) == 0) v.push_back(n); }
    closedir(d); return v;
}
static double now() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

// ---- internal calls the C# side uses (class H3Mod.Native) ----
static void ic_log(MonoString* s) { char* c = mono_string_to_utf8(s); A->log("[C#] %s", c); mono_free(c); }
static void* ic_find_class(MonoString* asm_, MonoString* ns, MonoString* name) {
    char *a = mono_string_to_utf8(asm_), *n = mono_string_to_utf8(ns), *c = mono_string_to_utf8(name);
    void* k = A->find_class(a, n, c); mono_free(a); mono_free(n); mono_free(c); return k;
}

// Hook for Il2CppInterop's detour provider: returns the trampoline to the original, or 0.
static void* ic_hook(void* target, void* detour) {
    void* orig = nullptr;
    if (!A->hook(target, detour, &orig)) { A->log("dotnet_host: hook %p failed", target); return nullptr; }
    return orig;
}

// Unity's version straight from the engine (BepInEx needs it before Il2CppInterop is up).
static MonoString* (*mono_string_new_utf16)(void*, const uint16_t*, int32_t);
static void* (*mono_domain_get)();
static MonoString* ic_unity_version() {
    // The game's compiled Application.get_unityVersion (Unity 6 renamed the raw engine call).
    Il2CppClass* k = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Application");
    const MethodInfo* mi = k ? A->find_method(k, "get_unityVersion", 0) : nullptr;
    void* fn = mi ? A->method_ptr(mi) : nullptr;
    void* str = fn ? ((void* (*)(const MethodInfo*))fn)(mi) : nullptr;   // Il2CppString: int32 length at +0x10, UTF-16 at +0x14
    if (!str) return nullptr;
    return mono_string_new_utf16(mono_domain_get(), (const uint16_t*)((char*)str + 0x14), *(int32_t*)((char*)str + 0x10));
}

// ---- the loader's mod services for C# plugins (config.ini, Mods menu, controller input) ----
struct U8 {   // MonoString -> UTF-8 for the duration of a call
    char* p;
    explicit U8(MonoString* s) : p(s ? mono_string_to_utf8(s) : nullptr) {}
    ~U8() { if (p) mono_free(p); }
    operator const char*() const { return p ? p : ""; }
};
static bool ic_cfg_bool(MonoString* k, bool d) { return A->cfg_bool(U8(k), d); }
static float ic_cfg_float(MonoString* k, float d) { return A->cfg_float(U8(k), d); }
static void ic_cfg_set_bool(MonoString* k, bool v) { A->cfg_set_bool(U8(k), v); }
static void ic_cfg_set_float(MonoString* k, float v) { A->cfg_set_float(U8(k), v); }
static bool ic_button(int key, int hand) { return A->button(key, hand); }
static bool ic_button_down(int key, int hand) { return A->button_down(key, hand); }
static void ic_notify(int hand, MonoString* m) { A->notify(hand, U8(m)); }
static void* ic_hand(int hand) { return A->hand(hand); }
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include "firstrun.inc"
static bool ic_first_start(MonoString* step) { firstrun::api_first_start(U8(step)); bool h; { std::lock_guard<std::mutex> l(firstrun::mu); h = firstrun::holding; } return h; }
static void ic_first_start_done(bool ok, MonoString* m) { firstrun::api_first_start_done(ok, U8(m)); }
static void ic_startup_panel(MonoString* t, bool dark) { firstrun::api_startup_panel(U8(t), dark); }
static void ic_restart_game() { firstrun::restart(); }
static void ic_menu_toggle(MonoString* l, MonoString* k, bool d) { A->menu_toggle(U8(l), U8(k), d); }
static void ic_menu_slider(MonoString* l, MonoString* k, float mn, float mx, float d) { A->menu_slider(U8(l), U8(k), mn, mx, d); }
static void ic_menu_choice(MonoString* l, MonoString* k, const float* values, MonoString* labels_nl, int n, float d) {
    std::vector<std::string> labels; std::string all = (const char*)U8(labels_nl);
    for (size_t a = 0; labels.size() < (size_t)n;) { size_t b = all.find('\n', a); labels.push_back(all.substr(a, b == std::string::npos ? b : b - a)); if (b == std::string::npos) break; a = b + 1; }
    while (labels.size() < (size_t)n) labels.push_back("?");
    std::vector<const char*> lp; for (auto& x : labels) lp.push_back(x.c_str());
    A->menu_choice(U8(l), U8(k), values, lp.data(), n, d);
}
static void ic_menu_button(MonoString* l, MonoString* t, void* fn) { A->menu_button(U8(l), U8(t), (void (*)())fn); }
static bool ic_patch_return(void* f, int v) { return A->patch_return(f, v); }
static bool ic_patch_return_float(void* f, float v) { return A->patch_return_float(f, v); }
static bool ic_unpatch(void* f) { return A->unpatch(f); }

static void* ic_module_base(void* addr) { Dl_info di{}; return dladdr(addr, &di) ? di.dli_fbase : nullptr; }

// One managed per-frame callback (runs on the game's main thread, which Mono already knows).
static void (*g_managed_frame)() = nullptr;
static void ic_on_frame(void* fp) { g_managed_frame = (void (*)())fp; }
static void cs_frame();
static void frame() { cs_frame(); if (g_managed_frame) g_managed_frame(); }

// ---- Dobby-compatible exports for BepInEx (DllImport "dobby" resolves to this library) ----
// Our engine patches at hook time, so Prepare installs the hook and Commit does nothing.
// Destroy puts the original first instructions back (the trampoline stays valid).
static std::mutex g_dobby_mx;
struct DobbySaved { void* real; std::vector<uint8_t> bytes; };
static std::map<void*, DobbySaved> g_dobby_saved;
// Exports like il2cpp_runtime_invoke are often a lone "b <function>": hook the function itself.
static void* follow_branches(void* p) {
    for (int i = 0; i < 4; i++) {
        uint32_t ins = *(const uint32_t*)p;
        if ((ins & 0xfc000000u) != 0x14000000u) break;
        int64_t off = (int64_t)((int32_t)(ins << 6) >> 6) * 4;
        p = (char*)p + off;
    }
    return p;
}
static bool write_back(void* target, const std::vector<uint8_t>& b) {
    uintptr_t page = (uintptr_t)target & ~(uintptr_t)4095;
    size_t len = ((uintptr_t)target + b.size() - page + 4095) & ~(size_t)4095;
    if (mprotect((void*)page, len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    memcpy(target, b.data(), b.size());
    __builtin___clear_cache((char*)target, (char*)target + b.size());
    mprotect((void*)page, len, PROT_READ | PROT_EXEC);
    return true;
}
extern "C" __attribute__((visibility("default"))) int DobbyPrepare(void* target, void* replacement, void** original) {
    std::lock_guard<std::mutex> lk(g_dobby_mx);
    void* real = follow_branches(target);
    std::vector<uint8_t> saved((uint8_t*)real, (uint8_t*)real + 32);   // more than the hook writes
    void* orig = nullptr;
    if (!A->hook(real, replacement, &orig)) {
        A->log("dobby shim: can't hook %p", target);
        if (original) *original = nullptr;
        return -1;
    }
    g_dobby_saved[target] = {real, saved};
    if (original) *original = orig;
    return 0;
}
extern "C" __attribute__((visibility("default"))) int DobbyCommit(void*) { return 0; }
extern "C" __attribute__((visibility("default"))) int DobbyHook(void* target, void* replacement, void** original) {
    return DobbyPrepare(target, replacement, original);
}
extern "C" __attribute__((visibility("default"))) int DobbyDestroy(void* target) {
    std::lock_guard<std::mutex> lk(g_dobby_mx);
    auto it = g_dobby_saved.find(target);
    if (it == g_dobby_saved.end()) return -1;
    bool ok = write_back(it->second.real, it->second.bytes);
    g_dobby_saved.erase(it);
    return ok ? 0 : -1;
}

// ------------------------------------------------------------------ the C# start, alongside the game
// The C# start (Harmony, the arm64 fix-up, BepInEx's preloader: ~1.4 s on the Quest) used to run inside il2cpp_init, the
// game waiting for it. It now runs on a thread of its own while the game goes on starting. The one thing that has to
// be ready in time is BepInEx's chainloader, which starts the plugins at the game's first scene change: BepInEx
// watches for it by hooking il2cpp_runtime_invoke. We hook it here instead (before the game goes on, so it can't be
// missed), and the C# side tells BepInEx not to (Entry.NoDetour). At the first scene change, on the game's thread:
// wait for the C# start if it isn't done, then start the chainloader just as BepInEx would (Entry.RunChainloader).
// config.ini loader.parallel_start = false: the old way, all of it inside il2cpp_init.
static std::mutex cs_mu;
static std::condition_variable cs_cv;
static bool cs_done = false;
static MonoMethod* cs_entry = nullptr;
static MonoMethod* cs_chainloader = nullptr;
static MonoDomain* cs_domain = nullptr;
static double cs_t0 = 0;
static std::atomic<bool> cs_scene{false};
static void* (*o_runtime_invoke)(const MethodInfo*, void*, void**, void**) = nullptr;
static const char* (*p_method_get_name)(const MethodInfo*) = nullptr;

static bool run_entry() {
    MonoObject* exc = nullptr;
    mono_runtime_invoke(cs_entry, nullptr, nullptr, &exc);
    if (exc) { MonoObject* e2 = nullptr; MonoString* s = mono_object_to_string(exc, &e2); char* c = s ? mono_string_to_utf8(s) : nullptr;
               A->log("dotnet_host: Start threw: %s", c ? c : "?"); if (c) mono_free(c); return false; }
    return true;
}
static void* cs_thread(void*) {
    mono_thread_attach(cs_domain);
    run_entry();
    A->log("dotnet_host: C# start done alongside the game (%.2f s)", now() - cs_t0);
    { std::lock_guard<std::mutex> l(cs_mu); cs_done = true; }
    cs_cv.notify_all();
    return nullptr;
}
static std::atomic<bool> cs_pending{false};   // the first scene came before the C# start was done
static double cs_scene_at = 0;
static void run_chainloader() {
    if (!cs_chainloader) return;
    MonoObject* e = nullptr;
    mono_runtime_invoke(cs_chainloader, nullptr, nullptr, &e);
    if (e) A->log("dotnet_host: RunChainloader threw");
}
static void* h_runtime_invoke(const MethodInfo* m, void* obj, void** params, void** exc) {
    if (!cs_scene.load(std::memory_order_relaxed) && p_method_get_name) {
        const char* n = p_method_get_name(m);
        if (n && !strcmp(n, "Internal_ActiveSceneChanged") && !cs_scene.exchange(true)) {
            bool done; { std::lock_guard<std::mutex> l(cs_mu); done = cs_done; }
            if (done) run_chainloader();
            else if (A->cfg_bool("loader.plugins_wait", true)) {   // default: the first scene waits for the plugins, as BepInEx itself does
                double t = now();
                { std::unique_lock<std::mutex> l(cs_mu);
                  if (!cs_cv.wait_for(l, std::chrono::seconds(60), [] { return cs_done; })) A->log("dotnet_host: the C# start is still running after 60 s: plugins won't load"); }
                A->log("dotnet_host: the first scene waited %.2f s for the C# start", now() - t);
                if (cs_done) run_chainloader();
            } else {
                // the game goes on: the plugins start on the first frame after the C# start is done (cs_frame)
                cs_scene_at = now();
                cs_pending = true;
            }
        }
    }
    return o_runtime_invoke(m, obj, params, exc);
}
// every frame, on the game's thread: the plugins, once the C# start is done, if the first scene didn't wait for it
static void cs_frame() {
    if (!cs_pending.load(std::memory_order_relaxed)) return;
    { std::lock_guard<std::mutex> l(cs_mu); if (!cs_done) return; }
    cs_pending = false;
    A->log("dotnet_host: plugins start %.2f s after the first scene (it didn't wait for them)", now() - cs_scene_at);
    run_chainloader();
}

#define SYM(x) x = (decltype(x))dlsym(h, #x); if (!x) { A->log("dotnet_host: missing %s", #x); return false; }
static bool start() {
    { FILE* f = fopen("/proc/self/cmdline", "r"); char b[256] = {}; if (f) { fread(b, 1, sizeof b - 1, f); fclose(f); } g_pkg = b; }
    g_dir = "/sdcard/Android/data/" + g_pkg + "/files/dotnet";
    g_cache = "/data/data/" + g_pkg + "/cache/h3dotnet";
    std::string native = g_dir + "/native", lib = g_dir + "/lib", managed = g_dir + "/managed";
    auto libs = list(native, ".so");
    if (libs.empty()) { A->log("dotnet_host: no runtime in %s (run ./push_dotnet.sh)", native.c_str()); return false; }

    // Android won't dlopen from /sdcard: copy the runtime's native libraries into app storage.
    mkdir(g_cache.c_str(), 0700);
    for (auto& n : libs) if (!copy_file(native + "/" + n, g_cache + "/" + n)) { A->log("dotnet_host: copy failed %s", n.c_str()); return false; }

    // Remember the game's signal handlers: Mono installs its own on startup.
    static struct sigaction before[65];
    for (int sig = 1; sig < 65; sig++) sigaction(sig, nullptr, &before[sig]);
    // IL2CPP's Boehm GC stops threads with signals; keep Mono off them (cooperative suspend).
    setenv("MONO_THREADS_SUSPEND", "coop", 1);
    double t0 = now();
    // Mono finds its optional components (marshal-ilgen: P/Invoke with ref/out args, etc.) by bare
    // library name; preloading them by full path makes that lookup succeed.
    void* h = dlopen((g_cache + "/libmonosgen-2.0.so").c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!h) { A->log("dotnet_host: dlopen mono: %s", dlerror()); return false; }
    for (auto& n : libs) if (n.rfind("libmono-component-", 0) == 0 && n.find("debugger") == std::string::npos) {
        if (!dlopen((g_cache + "/" + n).c_str(), RTLD_NOW | RTLD_GLOBAL)) A->log("dotnet_host: dlopen %s: %s", n.c_str(), dlerror());
    }
    // Same for the framework's native shims (libSystem.Native etc.): some linkers (the Venture
    // emulator's) don't search NATIVE_DLL_SEARCH_DIRECTORIES for bare names, but find loaded ones.
    for (auto& n : libs) if (n.rfind("libSystem.", 0) == 0) {
        if (!dlopen((g_cache + "/" + n).c_str(), RTLD_NOW | RTLD_GLOBAL)) A->log("dotnet_host: dlopen %s: %s", n.c_str(), dlerror());
    }
    SYM(monovm_initialize) SYM(mono_jit_init) SYM(mono_domain_assembly_open) SYM(mono_assembly_get_image)
    SYM(mono_class_from_name) SYM(mono_class_get_method_from_name) SYM(mono_runtime_invoke)
    SYM(mono_add_internal_call) SYM(mono_string_to_utf8) SYM(mono_free) SYM(mono_object_to_string)
    SYM(mono_set_signal_chaining) SYM(mono_string_new_utf16) SYM(mono_domain_get) SYM(mono_thread_attach)

    std::string tpa = native + "/System.Private.CoreLib.dll";
    for (auto& n : list(lib, ".dll")) tpa += ":" + lib + "/" + n;
    // Our assemblies, then BepInEx's core libraries, then the generated IL2CPP wrappers.
    std::string bx = "/sdcard/Android/data/" + g_pkg + "/files/BepInEx";
    for (const std::string& dir : {managed, bx + "/core", bx + "/interop"})
        for (auto& n : list(dir, ".dll")) tpa += ":" + dir + "/" + n;
    std::string nat = g_cache + ":" + native;
    const char* keys[] = {"TRUSTED_PLATFORM_ASSEMBLIES", "APP_PATHS", "NATIVE_DLL_SEARCH_DIRECTORIES", "System.GC.Server"};
    const char* vals[] = {tpa.c_str(), managed.c_str(), nat.c_str(), "false"};
    // For BepInEx: where the game's native code is, and where our Dobby exports are.
    { Dl_info di{};   // any compiled game method lives in libil2cpp.so
      Il2CppClass* app = A->find_class("UnityEngine.CoreModule", "UnityEngine", "Application");
      const MethodInfo* mi = app ? A->find_method(app, "get_unityVersion", 0) : nullptr;
      void* sym = mi ? A->method_ptr(mi) : nullptr;
      if (sym && dladdr(sym, &di) && di.dli_fname) setenv("BEPINEX_GAME_ASSEMBLY_PATH", di.dli_fname, 1);
      else A->log("dotnet_host: can't find libil2cpp.so's path");
      A->log("dotnet_host: game library %s", getenv("BEPINEX_GAME_ASSEMBLY_PATH") ? getenv("BEPINEX_GAME_ASSEMBLY_PATH") : "?");
      // BepInEx's chainloader looks the game up as "GameAssembly" in the native search path.
      // A symlink resolves to the same (already loaded) libil2cpp.so, not a second copy.
      if (const char* gp = getenv("BEPINEX_GAME_ASSEMBLY_PATH")) {
          std::string link = g_cache + "/libGameAssembly.so";
          unlink(link.c_str());
          if (symlink(gp, link.c_str()) != 0) A->log("dotnet_host: symlink %s failed", link.c_str());
      }
      Dl_info me{}; if (dladdr((void*)&DobbyPrepare, &me) && me.dli_fname) setenv("H3MOD_HOST_LIB", me.dli_fname, 1); }
    // .NET's globalization uses the system ICU. The Quest has it; an emulator may not, and .NET
    // aborts without it: fall back to invariant culture only then.
    if (!dlopen("libicuuc.so", RTLD_NOW | RTLD_GLOBAL) || !dlopen("libicui18n.so", RTLD_NOW | RTLD_GLOBAL)) {
        setenv("DOTNET_SYSTEM_GLOBALIZATION_INVARIANT", "1", 1);
        A->log("dotnet_host: no system ICU, using invariant globalization");
    }
    mono_set_signal_chaining(1);   // pass crashes in game code on to Unity/IL2CPP's handlers
    if (monovm_initialize(4, keys, vals) != 0) { A->log("dotnet_host: monovm_initialize failed"); return false; }
    MonoDomain* dom = mono_jit_init("H3Mod");
    if (!dom) { A->log("dotnet_host: mono_jit_init failed"); return false; }
    A->log("dotnet_host: .NET runtime up in %.2f s", now() - t0);
    // Give the game back every handler Mono replaced, except the crash signals Mono needs for
    // managed exceptions (it chains those to the game's handler). In coop mode Mono doesn't need
    // signals to stop threads, and IL2CPP's GC does: its suspend signal hitting Mono's handler
    // on a game thread is what aborted the game.
    std::string kept, restored;
    for (int sig = 1; sig < 65; sig++) {
        struct sigaction now_{}; sigaction(sig, nullptr, &now_);
        if (now_.sa_sigaction == before[sig].sa_sigaction && now_.sa_handler == before[sig].sa_handler) continue;
        if (sig == SIGSEGV || sig == SIGBUS || sig == SIGFPE || sig == SIGILL || sig == SIGABRT) { kept += " " + std::to_string(sig); continue; }
        sigaction(sig, &before[sig], nullptr); restored += " " + std::to_string(sig);
    }
    A->log("dotnet_host: signals kept for Mono:%s; given back to the game:%s", kept.c_str(), restored.empty() ? " none" : restored.c_str());

    mono_add_internal_call("H3Mod.Native::Log", (void*)ic_log);
    mono_add_internal_call("H3Mod.Native::FindClass", (void*)ic_find_class);
    mono_add_internal_call("H3Mod.Native::Hook", (void*)ic_hook);
    mono_add_internal_call("H3Mod.Native::OnFrame", (void*)ic_on_frame);
    mono_add_internal_call("H3Mod.Native::UnityVersion", (void*)ic_unity_version);
    mono_add_internal_call("H3Mod.Native::ModuleBase", (void*)ic_module_base);
    struct { const char* n; void* f; } ics[] = {
        {"CfgBool", (void*)ic_cfg_bool}, {"CfgFloat", (void*)ic_cfg_float}, {"CfgSetBool", (void*)ic_cfg_set_bool},
        {"CfgSetFloat", (void*)ic_cfg_set_float}, {"Button", (void*)ic_button}, {"ButtonDown", (void*)ic_button_down},
        {"Notify", (void*)ic_notify}, {"Hand", (void*)ic_hand}, {"MenuToggle", (void*)ic_menu_toggle},
        {"MenuSlider", (void*)ic_menu_slider}, {"MenuChoice", (void*)ic_menu_choice}, {"MenuButton", (void*)ic_menu_button},
        {"PatchReturn", (void*)ic_patch_return}, {"PatchReturnFloat", (void*)ic_patch_return_float}, {"Unpatch", (void*)ic_unpatch},
        {"FirstStart", (void*)ic_first_start}, {"FirstStartDone", (void*)ic_first_start_done},
        {"StartupPanel", (void*)ic_startup_panel}, {"RestartGame", (void*)ic_restart_game},
    };
    for (auto& ic : ics) mono_add_internal_call((std::string("H3Mod.Native::") + ic.n).c_str(), ic.f);
    A->on_frame(frame);
    firstrun::maybe_preview();

    MonoAssembly* as = mono_domain_assembly_open(dom, (managed + "/H3Mod.Host.dll").c_str());
    if (!as) { A->log("dotnet_host: can't open H3Mod.Host.dll"); return false; }
    MonoClass* k = mono_class_from_name(mono_assembly_get_image(as), "H3Mod", "Entry");
    MonoMethod* m = k ? mono_class_get_method_from_name(k, "Start", 0) : nullptr;
    if (!m) { A->log("dotnet_host: no H3Mod.Entry.Start()"); return false; }
    cs_entry = m;
    cs_domain = dom;
    // the parallel start: the runtime_invoke watch first (the game can't reach its first scene before we return)
    cs_chainloader = mono_class_get_method_from_name(k, "RunChainloader", 0);
    void* gl = dlopen("libil2cpp.so", RTLD_NOW | RTLD_NOLOAD);
    void* ri = gl ? dlsym(gl, "il2cpp_runtime_invoke") : nullptr;
    p_method_get_name = gl ? (decltype(p_method_get_name))dlsym(gl, "il2cpp_method_get_name") : nullptr;
    bool parallel = A->cfg_bool("loader.parallel_start", true) && cs_chainloader && ri && p_method_get_name
                    && A->hook(follow_branches(ri), (void*)h_runtime_invoke, (void**)&o_runtime_invoke);   // the export is a lone "b"
    if (parallel) {
        setenv("H3MOD_PARALLEL_START", "1", 1);   // Entry: BepInEx mustn't hook runtime_invoke itself
        firstrun::setup_panel();                   // the panel's hooks on the game's thread, before the game goes on
        cs_t0 = t0;
        pthread_t th;
        pthread_attr_t at; pthread_attr_init(&at); pthread_attr_setstacksize(&at, 8 << 20);
        if (pthread_create(&th, &at, cs_thread, nullptr) == 0) {
            pthread_detach(th);
            A->log("dotnet_host: C# start runs alongside the game (%.2f s in il2cpp_init)", now() - t0);
            return true;
        }
        A->log("dotnet_host: no thread for the C# start: it runs here");
        unsetenv("H3MOD_PARALLEL_START");
    } else A->log("dotnet_host: C# start inside il2cpp_init (%s)", !A->cfg_bool("loader.parallel_start", true) ? "loader.parallel_start = false"
                  : !cs_chainloader ? "no RunChainloader" : !gl ? "libil2cpp.so not found" : !ri || !p_method_get_name ? "il2cpp exports missing" : "runtime_invoke can't be hooked");
    if (!run_entry()) return false;
    { std::lock_guard<std::mutex> l(cs_mu); cs_done = true; }
    A->log("dotnet_host: C# entry ran (%.2f s total)", now() - t0);
    return true;
}

extern "C" __attribute__((visibility("default"))) void h3mod_init(const H3ModAPI* api) {
    A = api;
    start();
}

// Calls a game function and swallows any IL2CPP exception it throws. Managed native detours can't let a C++
// exception unwind through them (the game aborts), so the hit hooks call the original through these.
extern "C" __attribute__((visibility("default"))) int h3mod_safe_call3(void (*fn)(void*, void*, void*), void* a, void* b, void* c) {
    try { fn(a, b, c); return 0; } catch (...) { return 1; }
}
extern "C" __attribute__((visibility("default"))) int h3mod_safe_call5(void (*fn)(void*, void*, float, float, void*), void* a, void* b, float x, float y, void* c) {
    try { fn(a, b, x, y, c); return 0; } catch (...) { return 1; }
}
#include <cstring>
#include "voice.inc"
