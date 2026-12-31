// ------------------------------------------------------- bundled payload ---
// An APK made by the on-headset patcher carries every mod file as one stored (uncompressed) zip,
//   assets/h3mod/payload.zip   (entries are paths under files/, e.g. BepInEx/core/BepInEx.Core.dll)
// plus h3mod_payload.txt inside it naming the payload version. On start the loader unpacks it into
// /sdcard/Android/data/<pkg>/files when that version differs from files/mods/.payload. It never
// replaces an existing mods/config.ini or anything under SaveData.
// files/mods/.payload_files lists what the last payload wrote: plugins and native mods it had that the new one
// doesn't (a mod removed in the patcher's mod installer) are deleted. Configs and anything else stay.
// Included by loader.cpp (uses LOG, mkdirs).
#include <zlib.h>
#include <algorithm>

namespace payload {

static uint16_t U16(const uint8_t* p) { return p[0] | p[1] << 8; }
static uint32_t U32(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

struct Entry { std::string name; uint16_t method; uint32_t csize, usize, local; };

// central directory of the zip that lives at [base, base+size) inside fd
static bool list(int fd, off_t base, off_t size, std::vector<Entry>& out) {
    off_t tail = std::min<off_t>(size, 65557);
    std::vector<uint8_t> t(tail);
    if (pread(fd, t.data(), tail, base + size - tail) != tail) return false;
    off_t eocd = -1;
    for (off_t i = tail - 22; i >= 0; i--) if (U32(&t[i]) == 0x06054b50) { eocd = i; break; }
    if (eocd < 0) return false;
    uint32_t n = U16(&t[eocd + 10]), cdsize = U32(&t[eocd + 12]), cdoff = U32(&t[eocd + 16]);
    std::vector<uint8_t> cd(cdsize);
    if (pread(fd, cd.data(), cdsize, base + cdoff) != (ssize_t)cdsize) return false;
    size_t p = 0;
    for (uint32_t i = 0; i < n && p + 46 <= cd.size(); i++) {
        if (U32(&cd[p]) != 0x02014b50) return false;
        Entry e;
        e.method = U16(&cd[p + 10]); e.csize = U32(&cd[p + 20]); e.usize = U32(&cd[p + 24]);
        uint16_t nl = U16(&cd[p + 28]), xl = U16(&cd[p + 30]), cl = U16(&cd[p + 32]);
        e.local = U32(&cd[p + 42]);
        e.name.assign((const char*)&cd[p + 46], nl);
        out.push_back(e);
        p += 46 + nl + xl + cl;
    }
    return true;
}
// offset of an entry's data (after its local header)
static off_t data_at(int fd, off_t base, const Entry& e) {
    uint8_t h[30];
    if (pread(fd, h, 30, base + e.local) != 30 || U32(h) != 0x04034b50) return -1;
    return base + e.local + 30 + U16(h + 26) + U16(h + 28);
}
static bool read_entry(int fd, off_t base, const Entry& e, std::vector<uint8_t>& out) {
    off_t at = data_at(fd, base, e); if (at < 0) return false;
    std::vector<uint8_t> c(e.csize);
    if (e.csize && pread(fd, c.data(), e.csize, at) != (ssize_t)e.csize) return false;
    if (e.method == 0) { out.swap(c); return true; }
    if (e.method != 8) return false;
    out.resize(e.usize);
    z_stream z{}; if (inflateInit2(&z, -MAX_WBITS) != Z_OK) return false;
    z.next_in = c.data(); z.avail_in = c.size(); z.next_out = out.data(); z.avail_out = out.size();
    int r = inflate(&z, Z_FINISH); inflateEnd(&z);
    return r == Z_STREAM_END;
}
static bool write_file(const std::string& path, const std::vector<uint8_t>& d) {
    std::string tmp = path + ".part";
    FILE* f = fopen(tmp.c_str(), "wb"); if (!f) return false;
    bool ok = d.empty() || fwrite(d.data(), 1, d.size(), f) == d.size();
    ok = fclose(f) == 0 && ok;
    if (ok) ok = rename(tmp.c_str(), path.c_str()) == 0; else unlink(tmp.c_str());
    return ok;
}
static std::string own_apk() {
    FILE* f = fopen("/proc/self/maps", "r"); if (!f) return "";
    char line[1024]; std::string apk;
    while (fgets(line, sizeof line, f)) {
        char* s = strstr(line, "/data/app/"); if (!s) continue;
        char* e = strstr(s, "/base.apk"); if (!e) continue;
        apk.assign(s, e + 9 - s); break;
    }
    fclose(f);
    return apk;
}

static void install(const std::string& files) {
    std::string apk = own_apk();
    if (apk.empty()) { LOG("payload: own APK not found"); return; }
    int fd = open(apk.c_str(), O_RDONLY); if (fd < 0) { LOG("payload: can't open %s", apk.c_str()); return; }
    struct stat st{}; fstat(fd, &st);
    std::vector<Entry> outer;
    const Entry* pz = nullptr;
    if (list(fd, 0, st.st_size, outer))
        for (auto& e : outer) if (e.name == "assets/h3mod/payload.zip") { pz = &e; break; }
    if (!pz) { close(fd); return; }   // a PC-built APK: mods come from adb
    if (pz->method != 0) { LOG("payload: payload.zip must be stored, not compressed"); close(fd); return; }
    off_t base = data_at(fd, 0, *pz);
    std::vector<Entry> inner;
    if (base < 0 || !list(fd, base, pz->csize, inner)) { LOG("payload: unreadable payload.zip"); close(fd); return; }

    std::string version;
    for (auto& e : inner) if (e.name == "h3mod_payload.txt") { std::vector<uint8_t> v; if (read_entry(fd, base, e, v)) version.assign(v.begin(), v.end()); }
    while (!version.empty() && (version.back() == '\n' || version.back() == '\r' || version.back() == ' ')) version.pop_back();
    std::string marker = files + "/mods/.payload", have;
    if (FILE* f = fopen(marker.c_str(), "r")) { char b[256] = {}; fgets(b, sizeof b, f); fclose(f); have = b; }
    while (!have.empty() && (have.back() == '\n' || have.back() == '\r')) have.pop_back();
    if (!version.empty() && version == have) { close(fd); return; }

    LOG("payload: unpacking %s (%zu files, had '%s')", version.c_str(), inner.size(), have.c_str());
    int n = 0, failed = 0;
    std::vector<uint8_t> d;
    std::vector<std::string> now;   // what this payload installs
    for (auto& e : inner) {
        if (e.name.empty() || e.name.back() == '/' || e.name == "h3mod_payload.txt") continue;
        if (e.name.find("..") != std::string::npos || e.name[0] == '/') continue;
        if (e.name.compare(0, 9, "SaveData/") == 0) continue;
        std::string dst = files + "/" + e.name;
        struct stat s2{};
        if (e.name == "mods/config.ini" && stat(dst.c_str(), &s2) == 0) continue;   // keep the player's settings
        mkdirs(dst.substr(0, dst.rfind('/')));
        if (read_entry(fd, base, e, d) && write_file(dst, d)) n++; else { failed++; LOG("payload: failed %s", e.name.c_str()); }
    }
    for (auto& e : inner) if (!e.name.empty() && e.name.back() != '/') now.push_back(e.name);
    close(fd);
    // mods the previous payload installed and this one doesn't
    std::string listing = files + "/mods/.payload_files";
    int removed = 0;
    if (FILE* f = fopen(listing.c_str(), "r")) {
        char line[1024];
        while (fgets(line, sizeof line, f)) {
            std::string p = line;
            while (!p.empty() && (p.back() == '\n' || p.back() == '\r')) p.pop_back();
            bool removable = p.find("..") == std::string::npos && p != "mods/config.ini" &&
                (p.compare(0, 16, "BepInEx/plugins/") == 0 || (p.compare(0, 5, "mods/") == 0 && p.size() > 3 && p.compare(p.size() - 3, 3, ".so") == 0));
            if (!removable || std::find(now.begin(), now.end(), p) != now.end()) continue;
            if (unlink((files + "/" + p).c_str()) == 0) { removed++; LOG("payload: removed %s", p.c_str()); }
            // turned off when it was removed: its kept-out copy goes too (or the bridge would put it back)
            if (unlink((files + "/condiment_off/" + p).c_str()) == 0) { removed++; LOG("payload: removed %s (it was off)", p.c_str()); }
        }
        fclose(f);
    }
    if (FILE* f = fopen(listing.c_str(), "w")) { for (auto& p : now) { fputs(p.c_str(), f); fputc('\n', f); } fclose(f); }
    unlink((files + "/BepInEx/interop/assembly-hash.txt").c_str());   // BepInEx recomputes it (as push_dotnet.sh does)
    if (failed == 0) { if (FILE* f = fopen(marker.c_str(), "w")) { fputs(version.c_str(), f); fclose(f); } }
    LOG("payload: %d file(s) written, %d removed, %d failed", n, removed, failed);
}

}  // namespace payload
