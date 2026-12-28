// Hashing backend for .NET's System.Security.Cryptography on Android. The real native library
// (libSystem.Security.Cryptography.Native.Android) needs Java classes from the .NET Android SDK
// that a Unity game doesn't have, so the crypto assembly's DllImports are pointed here instead.
// Only message digests are provided (MD5, SHA-1, SHA-256): what BepInEx and Il2CppInterop use.
// Anything else (TLS, ciphers, RSA) fails with EntryPointNotFoundException.
#include <stdint.h>
#include <string.h>
#include <stdlib.h>

namespace h3hash {
enum Kind { MD5 = 1, SHA1 = 2, SHA256 = 3 };
struct Md { Kind kind; int size; };
static Md g_md5{MD5, 16}, g_sha1{SHA1, 20}, g_sha256{SHA256, 32};
struct Ctx { const Md* md; uint64_t len; uint8_t buf[64]; uint32_t n; uint32_t h[8]; };

static inline uint32_t rol(uint32_t x, int c) { return (x << c) | (x >> (32 - c)); }
static inline uint32_t ror(uint32_t x, int c) { return (x >> c) | (x << (32 - c)); }

static void md5_block(uint32_t* h, const uint8_t* p) {
    static const uint32_t K[64] = {
        0xd76aa478,0xe8c7b756,0x242070db,0xc1bdceee,0xf57c0faf,0x4787c62a,0xa8304613,0xfd469501,0x698098d8,0x8b44f7af,0xffff5bb1,0x895cd7be,0x6b901122,0xfd987193,0xa679438e,0x49b40821,
        0xf61e2562,0xc040b340,0x265e5a51,0xe9b6c7aa,0xd62f105d,0x02441453,0xd8a1e681,0xe7d3fbc8,0x21e1cde6,0xc33707d6,0xf4d50d87,0x455a14ed,0xa9e3e905,0xfcefa3f8,0x676f02d9,0x8d2a4c8a,
        0xfffa3942,0x8771f681,0x6d9d6122,0xfde5380c,0xa4beea44,0x4bdecfa9,0xf6bb4b60,0xbebfbc70,0x289b7ec6,0xeaa127fa,0xd4ef3085,0x04881d05,0xd9d4d039,0xe6db99e5,0x1fa27cf8,0xc4ac5665,
        0xf4292244,0x432aff97,0xab9423a7,0xfc93a039,0x655b59c3,0x8f0ccc92,0xffeff47d,0x85845dd1,0x6fa87e4f,0xfe2ce6e0,0xa3014314,0x4e0811a1,0xf7537e82,0xbd3af235,0x2ad7d2bb,0xeb86d391};
    static const int R[64] = {7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22,5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20,
                              4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23,6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21};
    uint32_t w[16]; for (int i = 0; i < 16; i++) w[i] = p[i*4] | p[i*4+1] << 8 | p[i*4+2] << 16 | (uint32_t)p[i*4+3] << 24;
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3];
    for (int i = 0; i < 64; i++) {
        uint32_t f; int g;
        if (i < 16) { f = (b & c) | (~b & d); g = i; } else if (i < 32) { f = (d & b) | (~d & c); g = (5*i + 1) % 16; }
        else if (i < 48) { f = b ^ c ^ d; g = (3*i + 5) % 16; } else { f = c ^ (b | ~d); g = (7*i) % 16; }
        uint32_t t = d; d = c; c = b; b = b + rol(a + f + K[i] + w[g], R[i]); a = t;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d;
}
static void sha1_block(uint32_t* h, const uint8_t* p) {
    uint32_t w[80]; for (int i = 0; i < 16; i++) w[i] = (uint32_t)p[i*4] << 24 | p[i*4+1] << 16 | p[i*4+2] << 8 | p[i*4+3];
    for (int i = 16; i < 80; i++) w[i] = rol(w[i-3] ^ w[i-8] ^ w[i-14] ^ w[i-16], 1);
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4];
    for (int i = 0; i < 80; i++) {
        uint32_t f, k;
        if (i < 20) { f = (b & c) | (~b & d); k = 0x5a827999; } else if (i < 40) { f = b ^ c ^ d; k = 0x6ed9eba1; }
        else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8f1bbcdc; } else { f = b ^ c ^ d; k = 0xca62c1d6; }
        uint32_t t = rol(a, 5) + f + e + k + w[i]; e = d; d = c; c = rol(b, 30); b = a; a = t;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e;
}
static void sha256_block(uint32_t* h, const uint8_t* p) {
    static const uint32_t K[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2};
    uint32_t w[64]; for (int i = 0; i < 16; i++) w[i] = (uint32_t)p[i*4] << 24 | p[i*4+1] << 16 | p[i*4+2] << 8 | p[i*4+3];
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = ror(w[i-15], 7) ^ ror(w[i-15], 18) ^ (w[i-15] >> 3), s1 = ror(w[i-2], 17) ^ ror(w[i-2], 19) ^ (w[i-2] >> 10);
        w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t t1 = hh + (ror(e, 6) ^ ror(e, 11) ^ ror(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i];
        uint32_t t2 = (ror(a, 2) ^ ror(a, 13) ^ ror(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
        hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
}
static void block(Ctx* c, const uint8_t* p) {
    if (c->md->kind == MD5) md5_block(c->h, p); else if (c->md->kind == SHA1) sha1_block(c->h, p); else sha256_block(c->h, p);
}
static void reset(Ctx* c, const Md* md) {
    static const uint32_t i5[4] = {0x67452301,0xefcdab89,0x98badcfe,0x10325476};
    static const uint32_t i1[5] = {0x67452301,0xefcdab89,0x98badcfe,0x10325476,0xc3d2e1f0};
    static const uint32_t i256[8] = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    c->md = md; c->len = 0; c->n = 0;
    memcpy(c->h, md->kind == MD5 ? i5 : md->kind == SHA1 ? i1 : i256, sizeof(uint32_t) * (md->kind == MD5 ? 4 : md->kind == SHA1 ? 5 : 8));
}
static void update(Ctx* c, const uint8_t* p, size_t n) {
    c->len += n;
    while (n) {
        size_t take = 64 - c->n < n ? 64 - c->n : n;
        memcpy(c->buf + c->n, p, take); c->n += take; p += take; n -= take;
        if (c->n == 64) { block(c, c->buf); c->n = 0; }
    }
}
static void final(Ctx c, uint8_t* out) {   // by value: callers may keep using the context
    uint64_t bits = c.len * 8; uint8_t pad = 0x80, z = 0;
    update(&c, &pad, 1);
    while (c.n != 56) update(&c, &z, 1);
    uint8_t L[8];
    for (int i = 0; i < 8; i++) L[i] = c.md->kind == MD5 ? (uint8_t)(bits >> (8 * i)) : (uint8_t)(bits >> (56 - 8 * i));
    update(&c, L, 8);
    int words = c.md->size / 4;
    for (int i = 0; i < words; i++)
        for (int j = 0; j < 4; j++) out[i*4 + j] = c.md->kind == MD5 ? (uint8_t)(c.h[i] >> (8 * j)) : (uint8_t)(c.h[i] >> (24 - 8 * j));
}
}  // namespace h3hash

#define CN extern "C" __attribute__((visibility("default")))
CN int32_t CryptoNative_EnsureOpenSslInitialized() { return 0; }   // the crypto assembly's static init: 0 = ok
CN void* CryptoNative_EvpMd5() { return &h3hash::g_md5; }
CN void* CryptoNative_EvpSha1() { return &h3hash::g_sha1; }
CN void* CryptoNative_EvpSha256() { return &h3hash::g_sha256; }
CN int32_t CryptoNative_EvpMdSize(const void* md) { return md ? ((const h3hash::Md*)md)->size : 0; }
CN int32_t CryptoNative_GetMaxMdSize() { return 64; }
CN void* CryptoNative_EvpMdCtxCreate(const void* md) {
    if (!md) return nullptr;
    auto* c = (h3hash::Ctx*)calloc(1, sizeof(h3hash::Ctx)); h3hash::reset(c, (const h3hash::Md*)md); return c;
}
CN void CryptoNative_EvpMdCtxDestroy(void* c) { free(c); }
CN void* CryptoNative_EvpMdCtxCopyEx(const void* c) {
    auto* n = (h3hash::Ctx*)malloc(sizeof(h3hash::Ctx)); memcpy(n, c, sizeof(h3hash::Ctx)); return n;
}
CN int32_t CryptoNative_EvpDigestReset(void* c, const void* md) { h3hash::reset((h3hash::Ctx*)c, (const h3hash::Md*)md); return 1; }
CN int32_t CryptoNative_EvpDigestUpdate(void* c, const void* d, int32_t n) { h3hash::update((h3hash::Ctx*)c, (const uint8_t*)d, n); return 1; }
CN int32_t CryptoNative_EvpDigestFinalEx(void* c, uint8_t* out, uint32_t* size) {
    auto* x = (h3hash::Ctx*)c; h3hash::final(*x, out); if (size) *size = x->md->size; return 1;
}
CN int32_t CryptoNative_EvpDigestCurrent(void* c, uint8_t* out, uint32_t* size) { return CryptoNative_EvpDigestFinalEx(c, out, size); }
CN int32_t CryptoNative_EvpDigestOneShot(const void* md, const void* src, int32_t n, uint8_t* out, uint32_t* size) {
    h3hash::Ctx c; h3hash::reset(&c, (const h3hash::Md*)md); h3hash::update(&c, (const uint8_t*)src, n);
    h3hash::final(c, out); if (size) *size = c.md->size; return 1;
}
#undef CN
