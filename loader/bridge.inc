// The bridge: a folder the game and the patcher app can both reach, Android/obb/<pkg>/condiment. The patcher
// can't read the game's own files (Android/data/<pkg>), but apps that may install packages can use Android/obb,
// and the game can always use its own obb folder. Included by loader.cpp (uses LOG, mkdirs, copy_file).
//
//   game -> patcher
//     status.json            loader version, when this run started, how far it got (stage), and a heartbeat
//                            ("updated", every few seconds), so the patcher can tell a start that died early
//     logs/                  loader.log and BepInEx's LogOutput.log, copied while they change
//     logs/previous/         the same from the run before
//     config/<path>          the settings files (BepInEx/config/*.cfg, mods/config.ini), copied while they change
//     installed.txt          every mod file in the game at this start, "path<TAB>size<TAB>on|off" (off = kept out),
//                            so the patcher can show the ones it didn't put there
//   patcher -> game
//     safe_mode              start once without any mod (the file is removed when it's used)
//     off.txt                files to keep out of the game, one path under files/ per line (BepInEx/plugins/...,
//                            mods/x.so): moved to files/condiment_off/ before the mods load, and back when unlisted
//     game_off.txt           the same, written by the game itself (Condiment's settings page on the main menu)
//     edits/<path>           a settings file the player changed in the patcher, put in place before the mods load
//     remove.txt             mod files to delete from the game, one path per line (removed when it's used)
//
// Nothing here can reach outside files/BepInEx/plugins, files/BepInEx/config and files/mods.
namespace bridge {

static std::string g_dir, g_files;
static time_t g_started_at = 0;
static std::atomic<const char*> g_stage{"starting"};
bool safe = false;
static int g_off = 0;

static bool exists(const std::string& p) { struct stat s{}; return stat(p.c_str(), &s) == 0; }

// Android/obb/<pkg> keeps owners and modes as they are: the game's files are its own, the patcher's are the patcher's,
// and the app umask (077) would shut the other app out. Everything in the bridge is opened up to both.
static void share(const std::string& p) {
    struct stat s{};
    if (stat(p.c_str(), &s) == 0) chmod(p.c_str(), S_ISDIR(s.st_mode) ? 0777 : 0666);
}
static void share_dirs(const std::string& path) {   // every folder from the bridge down to path
    for (size_t i = g_dir.size(); i <= path.size(); i++)
        if (i == path.size() || path[i] == '/') share(path.substr(0, i));
}

/** a path under files/ that the bridge may touch */
static bool allowed(const std::string& p) {
    if (p.empty() || p[0] == '/' || p.find("..") != std::string::npos || p.find('\\') != std::string::npos) return false;
    return p.compare(0, 16, "BepInEx/plugins/") == 0 || p.compare(0, 15, "BepInEx/config/") == 0 || p.compare(0, 5, "mods/") == 0;
}

static void write_status() {
    if (g_dir.empty()) return;
    std::string tmp = g_dir + "/status.json.part";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) return;
    time_t now = time(nullptr);
    fprintf(f, "{\"loader\":\"%s\",\"started\":%lld,\"updated\":%lld,\"alive\":%lld,\"stage\":\"%s\",\"safe_mode\":%s,\"off\":%d}\n",
            CONDIMENT_VERSION, (long long)g_started_at, (long long)now, (long long)(now - g_started_at), g_stage.load(),
            safe ? "true" : "false", g_off);
    fclose(f);
    share(tmp);
    rename(tmp.c_str(), (g_dir + "/status.json").c_str());
}

void stage(const char* s) { g_stage = s; write_status(); LOG("bridge: %s", s); }

/** moves one file, making its folder; falls back to copy + delete across folders that refuse rename */
static bool move(const std::string& from, const std::string& to) {
    mkdirs(to.substr(0, to.rfind('/')));
    if (rename(from.c_str(), to.c_str()) == 0) return true;
    if (copy_file(from, to)) { unlink(from.c_str()); return true; }
    return false;
}

static void list_files(const std::string& root, const std::string& rel, std::vector<std::string>& out) {
    DIR* d = opendir((root + (rel.empty() ? "" : "/" + rel)).c_str());
    if (!d) return;
    while (dirent* e = readdir(d)) {
        if (e->d_name[0] == '.') continue;
        std::string r = rel.empty() ? e->d_name : rel + "/" + e->d_name;
        struct stat s{};
        if (stat((root + "/" + r).c_str(), &s) != 0) continue;
        if (S_ISDIR(s.st_mode)) list_files(root, r, out); else out.push_back(r);
    }
    closedir(d);
}

/** off.txt: listed files out of the game, the ones no longer listed back in */
static void apply_off() {
    std::vector<std::string> want;
    // off.txt is the patcher's; game_off.txt the game's own (Condiment's settings page on the main menu)
    for (const char* list : {"/off.txt", "/game_off.txt"})
    if (FILE* f = fopen((g_dir + list).c_str(), "r")) {
        char line[1024];
        while (fgets(line, sizeof line, f)) {
            std::string p = line;
            while (!p.empty() && (p.back() == '\n' || p.back() == '\r' || p.back() == ' ')) p.pop_back();
            if (allowed(p) && p.compare(0, 15, "BepInEx/config/") != 0) want.push_back(p);
        }
        fclose(f);
    }
    std::string off = g_files + "/condiment_off";
    int out = 0, back = 0;
    for (auto& p : want) {
        if (exists(g_files + "/" + p)) { if (move(g_files + "/" + p, off + "/" + p)) out++; }
    }
    std::vector<std::string> kept;
    list_files(off, "", kept);
    for (auto& p : kept) {
        if (std::find(want.begin(), want.end(), p) != want.end()) continue;
        if (!allowed(p)) continue;
        if (exists(g_files + "/" + p)) unlink((off + "/" + p).c_str());   // a newer copy came with the payload
        else if (move(off + "/" + p, g_files + "/" + p)) back++;
    }
    g_off = 0;
    for (auto& p : want) if (exists(off + "/" + p)) g_off++;
    if (out || back || g_off) LOG("bridge: %d file(s) kept out of the game (%d taken out now, %d put back)", g_off, out, back);
}

/** remove.txt: mod files the player removed in the patcher (ones it didn't add itself) */
static void apply_remove() {
    std::string list = g_dir + "/remove.txt";
    FILE* f = fopen(list.c_str(), "r");
    if (!f) return;
    char line[1024]; int n = 0;
    while (fgets(line, sizeof line, f)) {
        std::string p = line;
        while (!p.empty() && (p.back() == '\n' || p.back() == '\r' || p.back() == ' ')) p.pop_back();
        if (!allowed(p) || p.compare(0, 15, "BepInEx/config/") == 0) continue;
        for (const std::string& at : {g_files + "/" + p, g_files + "/condiment_off/" + p})
            if (exists(at) && unlink(at.c_str()) == 0) { n++; LOG("bridge: removed %s (asked for in the patcher)", p.c_str()); }
    }
    fclose(f);
    unlink(list.c_str());
    if (n) LOG("bridge: %d file(s) removed", n);
}

/** installed.txt: the mod files in the game now (plugins, native mods), and the ones kept out */
static void write_installed() {
    std::string tmp = g_dir + "/installed.txt.part";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) return;
    auto put = [&](const std::string& root, const char* state) {
        std::vector<std::string> l;
        list_files(root, "BepInEx/plugins", l);
        list_files(root, "mods", l);
        std::sort(l.begin(), l.end());
        for (auto& p : l) {
            bool so = p.size() > 3 && p.compare(p.size() - 3, 3, ".so") == 0;
            bool dll = p.size() > 4 && p.compare(p.size() - 4, 4, ".dll") == 0;
            if (p.compare(0, 5, "mods/") == 0 ? !so || p.find('/', 5) != std::string::npos : !dll) continue;
            struct stat st{};
            if (stat((root + "/" + p).c_str(), &st) != 0) continue;
            fprintf(f, "%s\t%lld\t%s\n", p.c_str(), (long long)st.st_size, state);
        }
    };
    put(g_files, "on");
    put(g_files + "/condiment_off", "off");
    fclose(f);
    share(tmp);
    rename(tmp.c_str(), (g_dir + "/installed.txt").c_str());
}

/** edits/: settings files changed in the patcher go in place */
static void apply_edits() {
    std::vector<std::string> edits;
    list_files(g_dir + "/edits", "", edits);
    for (auto& p : edits) {
        std::string from = g_dir + "/edits/" + p;
        bool settings = p == "mods/config.ini" || (p.compare(0, 15, "BepInEx/config/") == 0 && p.find('/', 15) == std::string::npos);
        if (!settings) { LOG("bridge: ignored edit %s", p.c_str()); unlink(from.c_str()); continue; }
        std::string to = g_files + "/" + p;
        mkdirs(to.substr(0, to.rfind('/')));
        if (copy_file(from, to)) { LOG("bridge: settings %s changed in the patcher", p.c_str()); unlink(from.c_str()); }
        else LOG("bridge: couldn't put %s in place", p.c_str());
    }
}

// ------------------------------------------------------------------ copies while the game runs
struct Seen { off_t size; int64_t mtime; };
static std::map<std::string, Seen> g_seen;

static void mirror(const std::string& from, const std::string& to) {
    struct stat s{};
    if (stat(from.c_str(), &s) != 0) return;
    Seen now{s.st_size, (int64_t)s.st_mtim.tv_sec * 1000000000LL + s.st_mtim.tv_nsec};
    auto it = g_seen.find(from);
    if (it != g_seen.end() && it->second.size == now.size && it->second.mtime == now.mtime) return;
    g_seen[from] = now;
    mkdirs(to.substr(0, to.rfind('/')));
    share_dirs(to.substr(0, to.rfind('/')));
    std::string tmp = to + ".part";
    if (copy_file(from, tmp)) { share(tmp); rename(tmp.c_str(), to.c_str()); }
}

static void mirror_all() {
    mirror(g_files + "/mods/loader.log", g_dir + "/logs/loader.log");
    mirror(g_files + "/BepInEx/LogOutput.log", g_dir + "/logs/LogOutput.log");
    mirror(g_files + "/mods/config.ini", g_dir + "/config/mods/config.ini");
    if (DIR* d = opendir((g_files + "/BepInEx/config").c_str())) {
        while (dirent* e = readdir(d)) {
            std::string n = e->d_name;
            if (n.size() > 4 && n.compare(n.size() - 4, 4, ".cfg") == 0)
                mirror(g_files + "/BepInEx/config/" + n, g_dir + "/config/BepInEx/config/" + n);
        }
        closedir(d);
    }
}

static void* heartbeat(void*) {
    for (;;) {
        mirror_all();
        if (strcmp(g_stage.load(), "mods_loaded") == 0 && time(nullptr) - g_started_at >= 45) g_stage = "running";
        write_status();
        sleep(3);
    }
    return nullptr;
}

/** From JNI_OnLoad, after the payload is unpacked and before any mod loads. */
void start(const std::string& pkg, const std::string& files) {
    g_files = files;
    std::string obb = "/sdcard/Android/obb/" + pkg;
    g_dir = obb + "/condiment";
    mkdirs(g_dir);
    share(g_dir);
    if (access(g_dir.c_str(), W_OK) != 0) {   // made by the patcher, before it opened it up: use a folder of our own
        LOG("bridge: %s isn't writable (made by an older patcher?)", g_dir.c_str());
    }
    if (!exists(g_dir)) { LOG("bridge: can't make %s, the patcher's tools won't see this run", g_dir.c_str()); g_dir.clear(); return; }
    g_started_at = time(nullptr);
    // last run's logs -> logs/previous
    for (const char* n : {"loader.log", "LogOutput.log"}) {
        std::string cur = g_dir + "/logs/" + n;
        if (exists(cur)) { mkdirs(g_dir + "/logs/previous"); share_dirs(g_dir + "/logs/previous"); move(cur, g_dir + "/logs/previous/" + n); share(g_dir + "/logs/previous/" + n); }
    }
    std::string flag = g_dir + "/safe_mode";
    if (exists(flag)) { safe = true; unlink(flag.c_str()); LOG("bridge: SAFE MODE, this start loads no mods (asked for in the patcher)"); }
    apply_remove();
    apply_off();
    apply_edits();
    write_installed();
    write_status();
    pthread_t t;
    pthread_create(&t, nullptr, heartbeat, nullptr);
    pthread_detach(t);
}

}  // namespace bridge
