// Audio for mods (included by dotnet_host.cpp): microphone capture and up to 8 positioned voice streams through AAudio.
// Android AAudio, loaded at run time (no link dependency): the mic in at 48 kHz mono, brought down to 16 kHz for
// the network; voices out at 48 kHz stereo. Each voice has its own jitter buffer, loudness (distance), side
// (stereo pan), muffle (a low-pass for walls) and reverb send; one shared reverb (a small Freeverb).
#include <atomic>
#include <cmath>
#include <deque>

namespace voice {
typedef int32_t aresult;
typedef void AStream; typedef void ABuilder;
typedef int32_t (*DataCb)(AStream*, void*, void*, int32_t);
static aresult (*createBuilder)(ABuilder**);
static void (*bDirection)(ABuilder*, int32_t), (*bRate)(ABuilder*, int32_t), (*bChannels)(ABuilder*, int32_t),
    (*bFormat)(ABuilder*, int32_t), (*bPerf)(ABuilder*, int32_t), (*bPreset)(ABuilder*, int32_t), (*bCallback)(ABuilder*, DataCb, void*);
static aresult (*bOpen)(ABuilder*, AStream**), (*bDelete)(ABuilder*);
static aresult (*sStart)(AStream*), (*sStop)(AStream*), (*sClose)(AStream*);
static int32_t (*sRate)(AStream*);
static bool loaded;

static bool Load() {
    if (loaded) return true;
    void* h = dlopen("libaaudio.so", RTLD_NOW);
    if (!h) { A->log("voice: no libaaudio"); return false; }
#define S(var, name) *(void**)&var = dlsym(h, name); if (!var && strcmp(name, "AAudioStreamBuilder_setInputPreset")) { A->log("voice: missing %s", name); return false; }
    S(createBuilder, "AAudio_createStreamBuilder"); S(bDirection, "AAudioStreamBuilder_setDirection");
    S(bRate, "AAudioStreamBuilder_setSampleRate"); S(bChannels, "AAudioStreamBuilder_setChannelCount");
    S(bFormat, "AAudioStreamBuilder_setFormat"); S(bPerf, "AAudioStreamBuilder_setPerformanceMode");
    S(bPreset, "AAudioStreamBuilder_setInputPreset"); S(bCallback, "AAudioStreamBuilder_setDataCallback");
    S(bOpen, "AAudioStreamBuilder_openStream"); S(bDelete, "AAudioStreamBuilder_delete");
    S(sStart, "AAudioStream_requestStart"); S(sStop, "AAudioStream_requestStop"); S(sClose, "AAudioStream_close");
    S(sRate, "AAudioStream_getSampleRate");
#undef S
    loaded = true; return true;
}

static std::mutex mu;
// ---- mic: 48k float in -> 16k int16 out (simple 3-tap average, then decimate)
static AStream* in; static int inRate = 48000;
static std::deque<int16_t> cap;          // captured 16 kHz samples, read by the plugin
static float decAcc; static int decN;
static int32_t InCb(AStream*, void*, void* data, int32_t n) {
    const float* f = (const float*)data;
    int step = inRate / 16000; if (step < 1) step = 1;
    std::lock_guard<std::mutex> g(mu);
    for (int i = 0; i < n; i++) {
        decAcc += f[i];
        if (++decN >= step) { float v = decAcc / decN; decAcc = 0; decN = 0;
            int s = (int)lrintf(v * 32767.f); cap.push_back((int16_t)(s > 32767 ? 32767 : s < -32768 ? -32768 : s)); }
    }
    while (cap.size() > 16000) cap.pop_front();   // nobody reading: keep 1 s at most
    return 0;
}

// ---- voices out
struct Voice {
    std::deque<int16_t> q; bool playing = false;
    float gain = 0, pan = 0, muffle = 0, verb = 0;           // targets, set by the plugin each frame
    float g = 0, pl = 0, pr = 0, lp = 1, rv = 0;             // smoothed
    float lpState = 0, prev = 0, frac = 0, cur = 0, nxt = 0; // low-pass, 16k -> 48k interpolation
};
static const int MAXV = 8;
static Voice voices[MAXV];
static AStream* out; static int outRate = 48000;
static uint64_t pushed, played, dropped, callbacks, outFrames;

// small Freeverb: 4 combs + 2 allpasses per side (lengths for 48 kHz)
struct Comb { std::vector<float> b; size_t i = 0; float fs = 0; float Run(float x, float fb, float damp) {
    float y = b[i]; fs = y * (1 - damp) + fs * damp; b[i] = x + fs * fb; if (++i >= b.size()) i = 0; return y; } };
struct AP { std::vector<float> b; size_t i = 0; float Run(float x) { float y = b[i]; b[i] = x + y * 0.5f; if (++i >= b.size()) i = 0; return y - x; } };
static Comb combL[4], combR[4]; static AP apL[2], apR[2];
static void VerbInit() {
    const int cl[4] = {1557, 1617, 1491, 1422}, al[2] = {556, 441};
    for (int k = 0; k < 4; k++) { combL[k].b.assign(cl[k] * 48 / 44, 0); combR[k].b.assign((cl[k] + 23) * 48 / 44, 0); }
    for (int k = 0; k < 2; k++) { apL[k].b.assign(al[k] * 48 / 44, 0); apR[k].b.assign((al[k] + 23) * 48 / 44, 0); }
}

static int32_t OutCb(AStream*, void*, void* data, int32_t n) {
    float* o = (float*)data;
    std::lock_guard<std::mutex> g(mu);
    callbacks++; outFrames += n;
    float step = 16000.f / outRate;
    for (int i = 0; i < n; i++) {
        float L = 0, R = 0, send = 0;
        for (auto& v : voices) {
            if (!v.playing) { if (v.q.size() >= 1600) { v.playing = true; v.frac = 1; } else continue; }   // 100 ms buffered
            // a long queue (bursty delivery): play a little faster until it's back to ~150 ms, never drop it
            size_t qs = v.q.size();
            v.frac += qs > 4800 ? step * 1.06f : qs > 2400 ? step * 1.02f : step;
            while (v.frac >= 1) {
                v.frac -= 1; v.cur = v.nxt;
                if (v.q.empty()) { v.playing = false; v.nxt = 0; break; }
                v.nxt = v.q.front() / 32768.f; v.q.pop_front(); played++;
            }
            if (v.q.size() > 48000) { dropped += v.q.size() - 16000; v.q.erase(v.q.begin(), v.q.begin() + (v.q.size() - 16000)); }   // 3 s behind: give up on the backlog
            float x = v.cur + (v.nxt - v.cur) * v.frac;
            // smoothing toward the targets (~20 ms)
            const float k = 0.001f;
            float th = (v.pan + 1) * 0.25f * 3.14159265f;
            v.g += (v.gain - v.g) * k; v.pl += (cosf(th) - v.pl) * k; v.pr += (sinf(th) - v.pr) * k;
            v.lp += ((1 - v.muffle * 0.93f) - v.lp) * k; v.rv += (v.verb - v.rv) * k;
            v.lpState += (x - v.lpState) * v.lp * v.lp;    // one-pole low-pass: muffle 1 ~ 300 Hz
            float y = v.lpState * v.g;
            L += y * v.pl; R += y * v.pr; send += y * v.rv;
        }
        // reverb
        float wl = 0, wr = 0, in_ = send * 0.015f;
        for (int k = 0; k < 4; k++) { wl += combL[k].Run(in_, 0.84f, 0.2f); wr += combR[k].Run(in_, 0.84f, 0.2f); }
        for (int k = 0; k < 2; k++) { wl = apL[k].Run(wl); wr = apR[k].Run(wr); }
        L += wl; R += wr;
        o[2 * i] = L > 1 ? 1 : L < -1 ? -1 : L; o[2 * i + 1] = R > 1 ? 1 : R < -1 ? -1 : R;
    }
    return 0;
}

static AStream* Open(int dir, int ch, DataCb cb, int preset) {
    ABuilder* b = nullptr;
    if (createBuilder(&b) != 0 || !b) return nullptr;
    bDirection(b, dir); bRate(b, 48000); bChannels(b, ch); bFormat(b, 2 /*float*/); bPerf(b, 12 /*low latency*/);
    if (preset && bPreset) bPreset(b, preset);
    bCallback(b, cb, nullptr);
    AStream* s = nullptr; aresult r = bOpen(b, &s); bDelete(b);
    if (r != 0) { A->log("voice: open %s failed (%d)", dir ? "mic" : "output", r); return nullptr; }
    if (sStart(s) != 0) { A->log("voice: start %s failed", dir ? "mic" : "output"); sClose(s); return nullptr; }
    return s;
}
}  // namespace voice

/// Start the voice output (returns 0 ok, 1 no AAudio, 2 output failed).
extern "C" __attribute__((visibility("default"))) int h3voice_start() {
    using namespace voice;
    if (!Load()) return 1;
    if (out) return 0;
    VerbInit();
    out = Open(0, 2, OutCb, 0);
    if (!out) return 2;
    outRate = sRate(out); A->log("voice: output at %d Hz", outRate);
    return 0;
}
/// Mic on/off (returns 0 ok, 1 no AAudio, 3 mic failed: no permission?).
extern "C" __attribute__((visibility("default"))) int h3voice_mic(int on) {
    using namespace voice;
    if (!Load()) return 1;
    if (on && !in) {
        in = Open(1, 1, InCb, 7 /*voice communication: echo cancelling*/);
        if (!in) return 3;
        inRate = sRate(in); A->log("voice: mic on at %d Hz", inRate);
    } else if (!on && in) {
        sStop(in); sClose(in); in = nullptr;
        std::lock_guard<std::mutex> g(mu); cap.clear(); A->log("voice: mic off");
    }
    return 0;
}
/// Take up to max captured 16 kHz samples.
extern "C" __attribute__((visibility("default"))) int h3voice_read(int16_t* buf, int max) {
    using namespace voice;
    std::lock_guard<std::mutex> g(mu);
    int n = 0; while (n < max && !cap.empty()) { buf[n++] = cap.front(); cap.pop_front(); }
    return n;
}
/// Queue 16 kHz samples for voice slot (0..7).
extern "C" __attribute__((visibility("default"))) void h3voice_push(int slot, const int16_t* pcm, int n) {
    using namespace voice;
    if (slot < 0 || slot >= MAXV) return;
    std::lock_guard<std::mutex> g(mu);
    voices[slot].q.insert(voices[slot].q.end(), pcm, pcm + n); pushed += n;
}
/// Where a voice is: loudness 0..1+, pan -1 (left)..1 (right), muffle 0..1, reverb send 0..1.
extern "C" __attribute__((visibility("default"))) void h3voice_params(int slot, float gain, float pan, float muffle, float verb) {
    using namespace voice;
    if (slot < 0 || slot >= MAXV) return;
    std::lock_guard<std::mutex> g(mu);
    auto& v = voices[slot]; v.gain = gain; v.pan = pan; v.muffle = muffle; v.verb = verb;
}
/// Counters: pushed/played/dropped 16 kHz samples, output callbacks and frames.
extern "C" __attribute__((visibility("default"))) void h3voice_stats(uint64_t* o) {
    using namespace voice;
    std::lock_guard<std::mutex> g(mu);
    o[0] = pushed; o[1] = played; o[2] = dropped; o[3] = callbacks; o[4] = outFrames; o[5] = (uint64_t)outRate;
}
