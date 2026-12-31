// H3VR2 modloader.
//
// Built as libmain.so and dropped into the APK in place of Unity's libmain.so,
// which is renamed to libmain_orig.so. Java calls System.loadLibrary("main");
// we load the real one, forward JNI_OnLoad, then wait for libil2cpp.so, hook
// il2cpp_init, and once the runtime is up load every mod .so from
//   /sdcard/Android/data/com.rustltd.h3vr2/files/mods/
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <signal.h>
#include <sys/syscall.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <map>
#include <math.h>
#include <stddef.h>
#include <string>
#include <vector>
#include <mutex>
#include <string>
#include <vector>

#include "../include/h3mod.h"
#include "And64InlineHook.hpp"

#define TAG "H3Mod"

// ---------------------------------------------------------------- logging ---
static std::string g_pkg = "com.rustltd.h3vr2";
static std::string g_ext_dir;   // /sdcard/Android/data/<pkg>/files/mods
static FILE* g_logfile = nullptr;
static std::mutex g_log_mx;

static void vlog(const char* fmt, va_list ap) {
    char buf[1024];
    vsnprintf(buf, sizeof buf, fmt, ap);
    __android_log_write(ANDROID_LOG_INFO, TAG, buf);
    std::lock_guard<std::mutex> lk(g_log_mx);
    if (g_logfile) { fprintf(g_logfile, "%s\n", buf); fflush(g_logfile); }
}
static void LOG(const char* fmt, ...) {
    va_list ap; va_start(ap, fmt); vlog(fmt, ap); va_end(ap);
}

// ------------------------------------------------------------ il2cpp api ---
struct Il2CppDomain; struct Il2CppAssembly; struct Il2CppImage; struct FieldInfo; struct Il2CppThread; struct Il2CppType;
#define IL2CPP_FNS(X) \
    X(void*, il2cpp_init, (const char*)) \
    X(const Il2CppImage*, il2cpp_get_corlib, ()) \
    X(Il2CppDomain*, il2cpp_domain_get, ()) \
    X(const Il2CppAssembly**, il2cpp_domain_get_assemblies, (const Il2CppDomain*, size_t*)) \
    X(const Il2CppImage*, il2cpp_assembly_get_image, (const Il2CppAssembly*)) \
    X(const char*, il2cpp_image_get_name, (const Il2CppImage*)) \
    X(Il2CppClass*, il2cpp_class_from_name, (const Il2CppImage*, const char*, const char*)) \
    X(Il2CppClass*, il2cpp_class_get_nested_types, (Il2CppClass*, void**)) \
    X(const char*, il2cpp_class_get_name, (Il2CppClass*)) \
    X(const MethodInfo*, il2cpp_class_get_method_from_name, (Il2CppClass*, const char*, int)) \
    X(FieldInfo*, il2cpp_class_get_field_from_name, (Il2CppClass*, const char*)) \
    X(size_t, il2cpp_field_get_offset, (FieldInfo*)) \
    X(void*, il2cpp_object_new, (Il2CppClass*)) \
    X(void*, il2cpp_string_new, (const char*)) \
    X(void, il2cpp_field_static_get_value, (FieldInfo*, void*)) \
    X(void, il2cpp_field_static_set_value, (FieldInfo*, void*)) \
    X(Il2CppThread*, il2cpp_thread_attach, (Il2CppDomain*)) \
    X(Il2CppClass*, il2cpp_object_get_class, (void*)) \
    X(void*, il2cpp_array_new, (Il2CppClass*, uintptr_t)) \
    X(void, il2cpp_gc_wbarrier_set_field, (void*, void**, void*)) \
    X(const Il2CppType*, il2cpp_field_get_type, (FieldInfo*)) \
    X(Il2CppClass*, il2cpp_class_from_type, (const Il2CppType*)) \
    X(int32_t, il2cpp_class_value_size, (Il2CppClass*, uint32_t*))

#define DECL(r, n, a) static r(*p_##n) a = nullptr;
IL2CPP_FNS(DECL)
#undef DECL

static bool resolve_il2cpp(void* h) {
    bool ok = true;
#define RES(r, n, a) p_##n = (r(*) a)dlsym(h, #n); if (!p_##n) { LOG("missing export %s", #n); ok = false; }
    IL2CPP_FNS(RES)
#undef RES
    return ok;
}

// ------------------------------------------------------------------ hooks ---
static bool too_short_to_hook(const uint32_t* code) {
    // And64InlineHook may overwrite up to 5 instructions. If the function
    // returns or tail-jumps inside the first 4, hooking would clobber the
    // next function in memory.
    for (int i = 0; i < 4; i++) {
        uint32_t ins = code[i];
        if (ins == 0xd65f03c0u) return true;                 // ret
        if ((ins & 0xfc000000u) == 0x14000000u) return true; // b imm
        if ((ins & 0xfffffc1fu) == 0xd61f0000u) return true; // br xN
    }
    return false;
}

static bool api_hook(void* target, void* repl, void** orig) {
    if (!target) { LOG("hook: null target"); return false; }
    if (too_short_to_hook((const uint32_t*)target)) {
        LOG("hook: %p is too short to hook safely, skipped", target);
        return false;
    }
    A64HookFunction(target, repl, orig);
    if (orig && !*orig) { LOG("hook: failed at %p", target); return false; }
    return true;
}

static bool write_code(void* target, const uint32_t* ins, size_t n) {
    uintptr_t page = (uintptr_t)target & ~(uintptr_t)4095;
    size_t len = ((uintptr_t)target + n * 4 - page + 4095) & ~(size_t)4095;
    if (mprotect((void*)page, len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    memcpy(target, ins, n * 4);
    __builtin___clear_cache((char*)target, (char*)target + n * 4);
    mprotect((void*)page, len, PROT_READ | PROT_EXEC);
    return true;
}

static bool ends_within(const void* target, int n) {
    // true if the function returns/jumps away within its first n instructions
    const uint32_t* c = (const uint32_t*)target;
    for (int i = 0; i < n; i++)
        if (c[i] == 0xd65f03c0u || (c[i] & 0xfc000000u) == 0x14000000u || (c[i] & 0xfffffc1fu) == 0xd61f0000u) return true;
    return false;
}

// Original bytes of patched functions, so patches can be undone.
static std::mutex g_patch_mx;
static std::map<void*, std::vector<uint32_t>> g_patched;

static bool patch_code(void* target, const uint32_t* ins, size_t n) {
    std::lock_guard<std::mutex> lk(g_patch_mx);
    auto it = g_patched.find(target);
    if (it == g_patched.end()) {
        g_patched[target].assign((const uint32_t*)target, (const uint32_t*)target + 4);
    }
    return write_code(target, ins, n);
}

static bool api_patch_return(void* target, int value) {
    if (!target || value < 0 || value > 0xffff) return false;
    if (g_patched.find(target) == g_patched.end() && ends_within(target, 1)) return false;
    uint32_t ins[2] = { 0x52800000u | ((uint32_t)value << 5), 0xd65f03c0u }; // mov w0,#v ; ret
    return patch_code(target, ins, 2);
}

static bool api_patch_return_float(void* target, float value) {
    if (!target) return false;
    if (g_patched.find(target) == g_patched.end() && ends_within(target, 2)) {
        LOG("patch_return_float: %p is only 8 bytes, skipped", target);
        return false;
    }
    uint32_t bits; memcpy(&bits, &value, 4);
    // ldr s0, #8 ; ret ; .word value   (12 bytes; getters are always >= 12)
    uint32_t ins[3] = { 0x1c000040u, 0xd65f03c0u, bits };
    return patch_code(target, ins, 3);
}

static bool api_unpatch(void* target) {
    std::lock_guard<std::mutex> lk(g_patch_mx);
    auto it = g_patched.find(target);
    if (it == g_patched.end()) return false;
    bool ok = write_code(target, it->second.data(), it->second.size());
    g_patched.erase(it);
    return ok;
}

// ---------------------------------------------------------- il2cpp utils ---
static Il2CppClass* api_find_class(const char* assembly, const char* ns, const char* name) {
    size_t n = 0;
    const Il2CppAssembly** asms = p_il2cpp_domain_get_assemblies(p_il2cpp_domain_get(), &n);
    std::string want = std::string(assembly) + ".dll";
    const Il2CppImage* img = nullptr;
    for (size_t i = 0; i < n; i++) {
        const Il2CppImage* im = p_il2cpp_assembly_get_image(asms[i]);
        const char* iname = p_il2cpp_image_get_name(im);
        if (iname && (want == iname || strcmp(assembly, iname) == 0)) { img = im; break; }
    }
    if (!img) { LOG("find_class: no assembly %s", assembly); return nullptr; }

    std::string full(name);
    size_t slash = full.find('/');
    Il2CppClass* k = p_il2cpp_class_from_name(img, ns, full.substr(0, slash).c_str());
    while (k && slash != std::string::npos) {
        size_t next = full.find('/', slash + 1);
        std::string inner = full.substr(slash + 1, next == std::string::npos ? std::string::npos : next - slash - 1);
        void* it = nullptr; Il2CppClass* found = nullptr;
        while (Il2CppClass* c = p_il2cpp_class_get_nested_types(k, &it))
            if (inner == p_il2cpp_class_get_name(c)) { found = c; break; }
        k = found; slash = next;
    }
    if (!k) LOG("find_class: %s.%s not found in %s", ns, name, assembly);
    return k;
}

static const MethodInfo* api_find_method(Il2CppClass* k, const char* name, int argc) {
    if (!k) return nullptr;
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(k, name, argc);
    if (!m) LOG("find_method: %s/%d not found", name, argc);
    return m;
}

static void* api_method_ptr(const MethodInfo* m) { return m ? *(void* const*)m : nullptr; }

static int api_field_offset(Il2CppClass* k, const char* f) {
    if (!k) return -1;
    FieldInfo* fi = p_il2cpp_class_get_field_from_name(k, f);
    if (!fi) { LOG("field_offset: %s not found", f); return -1; }
    return (int)p_il2cpp_field_get_offset(fi);
}

static void* api_object_new(Il2CppClass* k) { return k ? p_il2cpp_object_new(k) : nullptr; }
static void* api_string_new(const char* s) { return p_il2cpp_string_new(s ? s : ""); }
static bool api_static_get(Il2CppClass* k, const char* f, void* out) {
    FieldInfo* fi = k ? p_il2cpp_class_get_field_from_name(k, f) : nullptr;
    if (!fi) { LOG("static_get: %s not found", f); return false; }
    p_il2cpp_field_static_get_value(fi, out);
    return true;
}
static bool api_static_set(Il2CppClass* k, const char* f, const void* in) {
    FieldInfo* fi = k ? p_il2cpp_class_get_field_from_name(k, f) : nullptr;
    if (!fi) { LOG("static_set: %s not found", f); return false; }
    p_il2cpp_field_static_set_value(fi, const_cast<void*>(in));
    return true;
}

// ----------------------------------------------------------------- config ---
static std::mutex g_cfg_mx;
static std::map<std::string, std::string> g_cfg;
static std::vector<std::string> g_cfg_lines;
static int64_t g_cfg_mtime = 0;

static std::string trim(const std::string& s) {
    size_t a = s.find_first_not_of(" \t\r\n"), b = s.find_last_not_of(" \t\r\n");
    return a == std::string::npos ? "" : s.substr(a, b - a + 1);
}
static std::string cfg_path() { return g_ext_dir + "/config.ini"; }

static int64_t mtime_ns(const struct stat& st) {
    return (int64_t)st.st_mtim.tv_sec * 1000000000LL + st.st_mtim.tv_nsec;
}
static void cfg_load_locked() {
    struct stat st{};
    if (stat(cfg_path().c_str(), &st) != 0) return;
    g_cfg_mtime = mtime_ns(st);
    FILE* f = fopen(cfg_path().c_str(), "r");
    if (!f) return;
    g_cfg.clear(); g_cfg_lines.clear();
    char line[512];
    while (fgets(line, sizeof line, f)) {
        std::string l(line);
        if (!l.empty() && l.back() == '\n') l.pop_back();
        g_cfg_lines.push_back(l);
        std::string t = trim(l);
        if (t.empty() || t[0] == '#' || t[0] == ';') continue;
        size_t eq = t.find('=');
        if (eq == std::string::npos) continue;
        std::string v = t.substr(eq + 1);
        size_t hash = v.find('#');
        if (hash != std::string::npos) v = v.substr(0, hash);
        g_cfg[trim(t.substr(0, eq))] = trim(v);
    }
    fclose(f);
}
static void cfg_load() { std::lock_guard<std::mutex> lk(g_cfg_mx); cfg_load_locked(); }

static void cfg_maybe_reload() {
    struct stat st{};
    if (stat(cfg_path().c_str(), &st) == 0 && mtime_ns(st) != g_cfg_mtime) {
        cfg_load();
        LOG("config.ini reloaded");
    }
}

static bool api_cfg_bool(const char* key, bool def) {
    std::lock_guard<std::mutex> lk(g_cfg_mx);
    auto it = g_cfg.find(key);
    if (it == g_cfg.end()) return def;
    const std::string& v = it->second;
    return v == "1" || v == "true" || v == "yes" || v == "on";
}
static float api_cfg_float(const char* key, float def) {
    std::lock_guard<std::mutex> lk(g_cfg_mx);
    auto it = g_cfg.find(key);
    return it == g_cfg.end() ? def : strtof(it->second.c_str(), nullptr);
}
// Persist one key. Re-reads config.ini first so edits made outside the game
// (adb push, a text editor) are never overwritten by an in-game change.
static void cfg_set_string(const char* key, const std::string& v) {
    std::lock_guard<std::mutex> lk(g_cfg_mx);
    cfg_load_locked();
    g_cfg[key] = v;
    bool replaced = false;
    for (auto& l : g_cfg_lines) {
        std::string t = trim(l);
        if (t.empty() || t[0] == '#' || t[0] == ';') continue;
        size_t eq = t.find('=');
        if (eq == std::string::npos || trim(t.substr(0, eq)) != key) continue;
        size_t hash = l.find('#', l.find('='));                       // keep trailing comments
        std::string comment = hash == std::string::npos ? "" : "   " + l.substr(hash);
        l = std::string(key) + " = " + v + comment;
        replaced = true;
    }
    if (!replaced) g_cfg_lines.push_back(std::string(key) + " = " + v);
    FILE* f = fopen(cfg_path().c_str(), "w");
    if (!f) {   // adb-pushed file isn't writable by us; replace it with our own copy
        unlink(cfg_path().c_str());
        f = fopen(cfg_path().c_str(), "w");
    }
    if (!f) { LOG("config.ini not writable; change kept for this session only"); return; }
    for (auto& l : g_cfg_lines) fprintf(f, "%s\n", l.c_str());
    fclose(f);
    struct stat st{};
    if (stat(cfg_path().c_str(), &st) == 0) g_cfg_mtime = mtime_ns(st);
}
static void api_cfg_set_bool(const char* key, bool value) { cfg_set_string(key, value ? "true" : "false"); }
static void api_cfg_set_float(const char* key, float value) {
    char b[32]; snprintf(b, sizeof b, "%g", value); cfg_set_string(key, b);
}

// ------------------------------------------------------ frame + input -------
static std::vector<H3FrameCallback> g_frame_cbs;
static void* g_input = nullptr;     // Footlong.Input instance (valid in frame cbs)
static bool (*p_GetButtonRaw)(void*, int, int, const MethodInfo*) = nullptr;
static bool (*p_GetButtonDownRaw)(void*, int, int, const MethodInfo*) = nullptr;
static const MethodInfo* m_GetButtonRaw = nullptr;
static const MethodInfo* m_GetButtonDownRaw = nullptr;

static void* g_hands[2] = {nullptr, nullptr};  // InteractionHand by XRHand
static int g_hand_xr_off = -1;
static void (*p_PlayHapticBuzz)(void*, float, float, const MethodInfo*) = nullptr;
static const MethodInfo* m_PlayHapticBuzz = nullptr;

static void api_on_frame(H3FrameCallback cb) { if (cb) g_frame_cbs.push_back(cb); }
static bool api_button(int key, int hand) {
    return g_input && p_GetButtonRaw && p_GetButtonRaw(g_input, key, hand, m_GetButtonRaw);
}
static bool api_button_down(int key, int hand) {
    return g_input && p_GetButtonDownRaw && p_GetButtonDownRaw(g_input, key, hand, m_GetButtonDownRaw);
}
// A status line under the version text on the main menu and wrist menu (version_tag.inc), set with notify(2, msg):
// e.g. "preparing mods" on the first start of a game version. "" clears it.
// notify(3, msg): the plugin line under that ("N Plugins loaded.  A, B (RT)", from H3Mod.Host's Startup).
static std::mutex g_status_mu;
static std::string g_status, g_plugins;
static void api_notify(int hand, const char* msg) {
    if (hand == 3) {
        std::lock_guard<std::mutex> lock(g_status_mu);
        g_plugins = msg ? msg : "";
        LOG("plugin line: %s", g_plugins.c_str());
        return;
    }
    if (hand == 2) {
        std::lock_guard<std::mutex> lock(g_status_mu);
        g_status = msg ? msg : "";
        LOG("status line: %s", g_status.empty() ? "(cleared)" : g_status.c_str());
        return;
    }
    LOG(">> %s", msg);
    if (hand >= 0 && hand < 2 && g_hands[hand] && p_PlayHapticBuzz)
        p_PlayHapticBuzz(g_hands[hand], 0.6f, 0.12f, m_PlayHapticBuzz);
}

static std::atomic<int> g_main_tid{0};
static std::atomic<int64_t> g_last_frame_ms{0};
static int64_t now_ms() {
    timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static void (*o_Input_Update)(void*, const MethodInfo*) = nullptr;
static void h_Input_Update(void* self, const MethodInfo* mi) {
    g_main_tid = gettid();
    g_last_frame_ms = now_ms();
    o_Input_Update(self, mi);
    static unsigned frame = 0;
    if ((++frame % 90) == 0) cfg_maybe_reload();
    g_input = self;
    for (auto cb : g_frame_cbs) cb();
}

static void (*o_Hand_Update)(void*, const MethodInfo*) = nullptr;
static void h_Hand_Update(void* self, const MethodInfo* mi) {
    if (g_hand_xr_off >= 0) {
        int xr = *(int*)((char*)self + g_hand_xr_off);
        if (xr == 0 || xr == 1) g_hands[xr] = self;
    }
    o_Hand_Update(self, mi);
}

static void setup_input() {
    Il2CppClass* input = api_find_class("Footlong", "Footlong", "Input");
    m_GetButtonRaw = api_find_method(input, "GetButtonRaw", 2);
    m_GetButtonDownRaw = api_find_method(input, "GetButtonDownRaw", 2);
    p_GetButtonRaw = (decltype(p_GetButtonRaw))api_method_ptr(m_GetButtonRaw);
    p_GetButtonDownRaw = (decltype(p_GetButtonDownRaw))api_method_ptr(m_GetButtonDownRaw);
    if (!api_hook(api_method_ptr(api_find_method(input, "Update", 0)), (void*)h_Input_Update, (void**)&o_Input_Update))
        LOG("WARNING: per-frame hook failed; hotkeys and live config will not work");

    Il2CppClass* hand = api_find_class("Footlong", "Footlong", "InteractionHand");
    g_hand_xr_off = api_field_offset(hand, "xrHand");
    m_PlayHapticBuzz = api_find_method(hand, "PlayHapticBuzz", 2);
    p_PlayHapticBuzz = (decltype(p_PlayHapticBuzz))api_method_ptr(m_PlayHapticBuzz);
    api_hook(api_method_ptr(api_find_method(hand, "Update", 0)), (void*)h_Hand_Update, (void**)&o_Hand_Update);
}

// ------------------------------------------------- leaderboard safety -------
// While modded, never upload scores. The completion callback still runs so
// the game's UI doesn't wait forever.
static void (*p_Action_Invoke)(void*, const MethodInfo*) = nullptr;
static const MethodInfo* m_Action_Invoke = nullptr;
static void run_action(void* action) {
    if (action && p_Action_Invoke) p_Action_Invoke(action, m_Action_Invoke);
}
static void* o_SendScore = nullptr;
static void h_SendScore(void* id, int64_t score, void* onComplete, const MethodInfo*) {
    LOG("blocked leaderboard upload (score %lld)", (long long)score);
    run_action(onComplete);
}
static void* o_SendDynScore = nullptr;
static void h_SendDynScore(void* cfg, void* id, int64_t score, void* onComplete, const MethodInfo*) {
    LOG("blocked dynamic leaderboard upload (score %lld)", (long long)score);
    run_action(onComplete);
}
// ---------------------------------------------------- startup quit check ---
// Settings.ExitRequested() is not a settings function: StartupOptions.Continue
// calls it before loading a save, and it calls Application.Quit() when the app
// fails an integrity/entitlement test. A re-signed APK always fails it, so
// "Continue" hangs while the game shuts itself down. Its only effect is to quit,
// so it is replaced with an empty function.
static void setup_quit_check_bypass() {
    Il2CppClass* k = api_find_class("Footlong", "Footlong", "Settings");
    void* p = api_method_ptr(api_find_method(k, "ExitRequested", 0));
    bool ok = p && api_patch_return(p, 0);
    LOG("startup quit check disabled: %s", ok ? "yes" : "NO (saves may not load)");
}

static bool setup_leaderboard_block() {
    Il2CppClass* action = api_find_class("mscorlib", "System", "Action");
    m_Action_Invoke = api_find_method(action, "Invoke", 0);
    p_Action_Invoke = (decltype(p_Action_Invoke))api_method_ptr(m_Action_Invoke);
    Il2CppClass* os = api_find_class("Footlong", "Footlong", "OnlineServices");
    bool a = api_hook(api_method_ptr(api_find_method(os, "SendLeaderboardScore", 3)), (void*)h_SendScore, &o_SendScore);
    bool b = api_hook(api_method_ptr(api_find_method(os, "SendDynamicLeaderboardScore", 4)), (void*)h_SendDynScore, &o_SendDynScore);
    LOG("leaderboard uploads blocked: %s / %s", a ? "yes" : "NO", b ? "yes" : "NO");
    return a && b;
}

// --------------------------------------------------------------- watchdog ---
// Debug aid: if the main thread stops producing frames for loader.watchdog_seconds
// (0 = off, the default; Quest pauses the game when the headset is off), sample
// where it is 8 times (pc and lr, as libil2cpp offsets),
// then abort it so Android also writes a full backtrace.
#include <ucontext.h>
static uintptr_t g_il2cpp_base = 0;
static volatile int g_sample_no = 0;

static void fmt_addr(char* out, size_t n, uintptr_t a) {
    Dl_info di{};
    if (g_il2cpp_base && dladdr((void*)a, &di) && di.dli_fbase == (void*)g_il2cpp_base)
        snprintf(out, n, "il2cpp+%lx", (unsigned long)(a - g_il2cpp_base));
    else if (dladdr((void*)a, &di) && di.dli_fname)
        snprintf(out, n, "%s+%lx", strrchr(di.dli_fname, '/') ? strrchr(di.dli_fname, '/') + 1 : di.dli_fname,
                 (unsigned long)(a - (uintptr_t)di.dli_fbase));
    else snprintf(out, n, "%lx", (unsigned long)a);
}

static void sample_handler(int, siginfo_t*, void* ucv) {
    auto* uc = (ucontext_t*)ucv;
    uintptr_t pc = uc->uc_mcontext.pc, lr = uc->uc_mcontext.regs[30];
    char line[1024]; int len = 0; char a[96];
    fmt_addr(a, sizeof a, pc); len += snprintf(line + len, sizeof line - len, "pc=%s", a);
    fmt_addr(a, sizeof a, lr); len += snprintf(line + len, sizeof line - len, " lr=%s", a);
    __android_log_print(ANDROID_LOG_INFO, TAG, "SAMPLE %d: %s", g_sample_no, line);
}

static void* watchdog(void*) {
    struct sigaction sa{};
    sa.sa_sigaction = sample_handler; sa.sa_flags = SA_SIGINFO | SA_RESTART;
    sigaction(SIGUSR2, &sa, nullptr);
    Dl_info di{};
    if (dladdr((void*)p_il2cpp_init, &di)) g_il2cpp_base = (uintptr_t)di.dli_fbase;
    for (;;) {
        sleep(1);
        float secs = api_cfg_float("loader.watchdog_seconds", 0);
        int64_t last = g_last_frame_ms;
        if (secs <= 0 || last == 0) continue;
        int64_t stalled = now_ms() - last;
        if (stalled < (int64_t)(secs * 1000)) continue;
        int tid = g_main_tid;
        LOG("WATCHDOG: main thread %d stalled %lld ms; sampling it", tid, (long long)stalled);
        for (int i = 0; i < 8; i++) {
            g_sample_no = i;
            syscall(SYS_tgkill, getpid(), tid, SIGUSR2);
            usleep(150000);
        }
        LOG("WATCHDOG: aborting main thread for a full backtrace");
        usleep(200000);
        syscall(SYS_tgkill, getpid(), tid, SIGABRT);
        return nullptr;
    }
}

// ------------------------------------------------------------ mod loading ---
#include "menu.inc"
#include "version_tag.inc"

static void* api_hand(int h) { return h >= 0 && h < 2 ? g_hands[h] : nullptr; }

static const H3ModAPI g_api = {
    H3MOD_API_VERSION, LOG, api_hook, api_patch_return, api_patch_return_float, api_unpatch,
    api_find_class, api_find_method, api_method_ptr, api_field_offset, api_object_new,
    api_string_new, api_static_get, api_static_set,
    api_cfg_bool, api_cfg_float, api_cfg_set_bool,
    api_on_frame, api_button, api_button_down, api_notify,
    // v2
    api_cfg_set_float, api_menu_toggle, api_menu_slider, api_menu_choice, api_menu_button,
    // v3
    api_hand,
};

static bool copy_file(const std::string& from, const std::string& to) {
    int in = open(from.c_str(), O_RDONLY);
    if (in < 0) return false;
    int out = open(to.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0700);
    if (out < 0) { close(in); return false; }
    char buf[65536]; ssize_t r; bool ok = true;
    while ((r = read(in, buf, sizeof buf)) > 0) if (write(out, buf, r) != r) { ok = false; break; }
    close(in); close(out);
    return ok && r >= 0;
}

static void load_mods() {
    // Android won't dlopen from /sdcard (noexec), so copy mods into the app's
    // private storage first.
    std::string cache = "/data/data/" + g_pkg + "/cache/h3mods";
    mkdir(cache.c_str(), 0700);
    DIR* d = opendir(cache.c_str());
    if (d) { while (dirent* e = readdir(d)) if (e->d_name[0] != '.') unlink((cache + "/" + e->d_name).c_str()); closedir(d); }

    d = opendir(g_ext_dir.c_str());
    if (!d) { LOG("no mods folder at %s", g_ext_dir.c_str()); return; }
    std::vector<std::string> names;
    while (dirent* e = readdir(d)) {
        std::string n = e->d_name;
        if (n.size() > 3 && n.compare(n.size() - 3, 3, ".so") == 0) names.push_back(n);
    }
    closedir(d);
    std::sort(names.begin(), names.end());

    int loaded = 0;
    for (auto& n : names) {
        std::string base = n.substr(0, n.size() - 3);
        if (!api_cfg_bool((base + ".load").c_str(), true)) { LOG("skip %s (load = false)", n.c_str()); continue; }
        std::string dst = cache + "/" + n;
        if (!copy_file(g_ext_dir + "/" + n, dst)) { LOG("copy failed: %s", n.c_str()); continue; }
        void* h = dlopen(dst.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!h) { LOG("dlopen %s: %s", n.c_str(), dlerror()); continue; }
        auto init = (h3mod_init_fn)dlsym(h, "h3mod_init");
        if (!init) { LOG("%s has no h3mod_init", n.c_str()); continue; }
        LOG("loading %s", n.c_str());
        init(&g_api);
        loaded++;
    }
    LOG("%d mod(s) loaded", loaded);
}

namespace bridge { extern bool safe; void stage(const char*); }   // bridge.inc

static std::atomic<bool> g_started{false};
static void start_modding(const char* where) {
    if (g_started.exchange(true)) return;
    LOG("il2cpp ready (%s), starting mods", where);
    p_il2cpp_thread_attach(p_il2cpp_domain_get());
    cfg_load();
    { pthread_t w; pthread_create(&w, nullptr, watchdog, nullptr); pthread_detach(w); }
    setup_quit_check_bypass();
    setup_menu();
    bool safe = setup_leaderboard_block();
    setup_input();
    if (!safe) {
        LOG("Could not block leaderboard uploads (game update?). Mods NOT loaded so modded scores can't be posted.");
        return;
    }
    vtag::setup();
    bridge::stage("loading");
    if (bridge::safe) { LOG("safe mode: no mods loaded"); bridge::stage("mods_loaded"); return; }
    load_mods();
    bridge::stage("mods_loaded");
}

static void* (*o_il2cpp_init)(const char*) = nullptr;
static void* h_il2cpp_init(const char* domain) {
    void* r = o_il2cpp_init(domain);
    start_modding("il2cpp_init");
    return r;
}

static void* watcher(void*) {
    void* h = nullptr;
    for (int i = 0; i < 600000 && !h; i++) {   // up to ~2 minutes
        h = dlopen("libil2cpp.so", RTLD_NOLOAD | RTLD_NOW);
        if (!h) usleep(200);
    }
    if (!h) { LOG("libil2cpp.so never loaded"); return nullptr; }
    if (!resolve_il2cpp(h)) { LOG("il2cpp API incomplete, mods disabled"); return nullptr; }
    A64HookFunction((void*)p_il2cpp_init, (void*)h_il2cpp_init, (void**)&o_il2cpp_init);
    LOG("hooked il2cpp_init");
    // If init already ran before we got here, fall back to starting from this thread.
    usleep(1000);
    if (p_il2cpp_get_corlib() && !g_started) {
        for (int i = 0; i < 100 && !g_started; i++) usleep(10000);
        if (!g_started) start_modding("late");
    }
    return nullptr;
}

// ------------------------------------------------------------ save import ---
// adb-created folders under Android/data aren't readable by the app, so saves
// are restored by pushing them flat into mods/ as
//   import__Profile0__footlong.base__Economy.json.gz     ("__" = "/")
// The loader (running as the app) rebuilds them under files/SaveData, but only
// when files/SaveData doesn't exist yet, so it can never overwrite progress.
static void mkdirs(const std::string& path) {
    for (size_t i = 1; i < path.size(); i++)
        if (path[i] == '/') mkdir(path.substr(0, i).c_str(), 0770);
    mkdir(path.c_str(), 0770);
}
static void import_saves(const std::string& files) {
    std::string saves = files + "/SaveData";
    DIR* d = opendir(g_ext_dir.c_str());
    if (!d) return;
    std::vector<std::string> todo;
    while (dirent* e = readdir(d)) if (strncmp(e->d_name, "import__", 8) == 0) todo.push_back(e->d_name);
    closedir(d);
    if (todo.empty()) return;
    struct stat st{};
    if (stat(saves.c_str(), &st) == 0) { LOG("save import skipped: SaveData already exists"); return; }
    int n = 0;
    for (auto& name : todo) {
        std::string rel = name.substr(8);
        for (size_t p; (p = rel.find("__")) != std::string::npos;) rel.replace(p, 2, "/");
        std::string dst = saves + "/" + rel;
        mkdirs(dst.substr(0, dst.rfind('/')));
        if (copy_file(g_ext_dir + "/" + name, dst)) { n++; unlink((g_ext_dir + "/" + name).c_str()); }
        else LOG("save import failed: %s", rel.c_str());
    }
    LOG("imported %d save file(s)", n);
}

#include "payload.inc"
#include "bridge.inc"

// ----------------------------------------------------------- entry point ---
// Android/data/<pkg> and Android/obb/<pkg> are made by Android when the app first asks for them: an app can't make
// them itself. Right after the game is installed (the patcher starts it at once) they don't exist yet when the
// loader runs, so every file of the payload would fail. Asking for them here makes them.
static void ensure_app_dirs(JavaVM* vm) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK || !env) return;
    jclass at = env->FindClass("android/app/ActivityThread");
    jmethodID cur = at ? env->GetStaticMethodID(at, "currentApplication", "()Landroid/app/Application;") : nullptr;
    jobject app = cur ? env->CallStaticObjectMethod(at, cur) : nullptr;
    if (app) {
        jclass ctx = env->FindClass("android/content/Context");
        jobject ext = env->CallObjectMethod(app, env->GetMethodID(ctx, "getExternalFilesDir", "(Ljava/lang/String;)Ljava/io/File;"), (jstring) nullptr);
        if (env->ExceptionCheck()) env->ExceptionClear();
        jobject obb = env->CallObjectMethod(app, env->GetMethodID(ctx, "getObbDir", "()Ljava/io/File;"));
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (ext) env->DeleteLocalRef(ext);
        if (obb) env->DeleteLocalRef(obb);
        env->DeleteLocalRef(app);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* reserved) {
    FILE* f = fopen("/proc/self/cmdline", "r");
    if (f) { char b[256] = {}; fread(b, 1, sizeof b - 1, f); fclose(f); if (b[0]) g_pkg = b; }
    ensure_app_dirs(vm);
    std::string files = "/sdcard/Android/data/" + g_pkg + "/files";
    g_ext_dir = files + "/mods";
    mkdir(files.c_str(), 0770);
    mkdir(g_ext_dir.c_str(), 0770);
    g_logfile = fopen((g_ext_dir + "/loader.log").c_str(), "w");
    LOG("Condiment Standalone " CONDIMENT_VERSION " in %s", g_pkg.c_str());
    payload::install(files);   // patcher-made APKs carry the mods inside
    import_saves(files);
    bridge::start(g_pkg, files);   // the patcher's tools: logs, settings, safe mode, mods kept out

    jint ver = JNI_VERSION_1_6;
    void* orig = dlopen("libmain_orig.so", RTLD_NOW | RTLD_GLOBAL);
    if (!orig) {
        LOG("FATAL: cannot load libmain_orig.so: %s", dlerror());
    } else if (auto fn = (jint(*)(JavaVM*, void*))dlsym(orig, "JNI_OnLoad")) {
        ver = fn(vm, reserved);
    }

    pthread_t t;
    pthread_create(&t, nullptr, watcher, nullptr);
    pthread_detach(t);
    return ver;
}
