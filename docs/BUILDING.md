# Building

Everything builds on **Linux x64** with downloaded toolchains; nothing is installed system-wide.
You also need: a JDK 17+ (`javac`, `keytool`), `python3`, `unzip`, `zip`, `openssl`, `curl` and `adb`
(Android platform-tools).

## 1. Toolchain (once)

```bash
./setup.sh
```
Downloads into `tools/` (about 2.5 GB unpacked), each from its official source:

| What | Used for |
|---|---|
| Android NDK r27c | building the loader, the .NET host and native mods |
| Android build-tools 34, platform 34 | zipalign, apksigner, aapt2, d8, android.jar (APK patching, the patcher app) |
| .NET 8 SDK 8.0.416 | building C# (host, plugins, wrapper generator) |
| .NET 8 Mono runtime for android-arm64 8.0.34 | the runtime that runs inside the game |
| BepInEx 6 IL2CPP, build be.794 | BepInEx, Il2CppInterop, HarmonyX |

## 2. Game wrappers (once per game version)

Plugins compile against C# wrappers generated from the game's own code. Get the game's APK from the headset and
generate them:
```bash
adb shell pm path com.rustltd.h3vr2           # package:/data/app/~~.../com.rustltd.h3vr2-.../base.apk
adb pull /data/app/<...>/base.apk original/base.apk
./gen_interop.sh                              # -> work/interop/  (~30 s)
```
`gen_interop.sh [apk] [unity version]` takes another APK or Unity version (default 6000.3.3f1). The wrappers are
made from the game, so they (like the APK) are never committed.

## 3. Build

```bash
./build.sh
```
| Output | From |
|---|---|
| `out/libmain.so` | `loader/` (+ `third_party/And64InlineHook`) |
| `out/mods/dotnet_host.so` | `host/` |
| `out/mods/<name>.so` | each `mods/<name>.cpp` |
| `out/dotnet/H3Mod.Host.dll` | `dotnet/H3Mod.Host` |
| `out/plugins/<Name>.dll` | each `plugins/<Name>/<Name>.csproj` |

The C# part is skipped until the wrappers exist. Set `NDK=/path/to/ndk` to use another NDK.

## 4. Get it onto a headset

| Script | Does |
|---|---|
| `./push.sh` | builds, then pushes native mods, the .NET runtime, BepInEx, wrappers and plugins over adb (skips unchanged files). Pushes `config.ini` only if the headset has none; `./push.sh --config` overwrites it. Needs a game that's already modded. |
| `./patch_apk.sh [base.apk]` | builds `out/h3vr2_modded.apk`: the game with the loader inside, signed with `keystore/condiment.jks` (made on first run). |
| `./build_patcher.sh <game version>` | builds `out/Condiment_Standalone_Patcher.apk`, the headset app with everything inside (see below). |

### The patcher app

```bash
./build_patcher.sh 20261221A
```
It packs everything `push.sh` would push into the app as `payload.zip`, together with the loader. Your plugins
(`plugins/*`) and native mods (`mods/*.cpp`) are included, and `config.ini` if you have one (else
`config.example.ini`). The game version you pass is checked against the installed game on the headset, so
build it for the version your wrappers come from.

Options (environment variables):
- `EMBED_KEY=1`: embed `keystore/condiment.jks` so patched games and `patch_apk.sh` builds share a key. Your own
  headset only: anyone with the APK has the key.
- `HOOKS=1`: adb test hooks, e.g.
  `adb shell am start -S -n com.h3mod.patcher/com.h3mod.patcher.MainActivity --ez auto true --ez build_only true`, with progress in
  `adb logcat -s H3Patcher`.
- `PKG=...`: another app id, to install two patchers side by side.
- `KS=... KS_PASS=...`: another keystore and password (default password `condiment`).

The app is plain Java 8 with no AndroidX; it's compiled with `javac` and `d8` directly, so Android Studio and Gradle
aren't needed. It signs the modded game with `apksig` (from build-tools), APK signature scheme v2.

## Updating to a new game version

1. Pull the new `base.apk` into `original/` and run `./gen_interop.sh`.
2. `./build.sh`: compile errors show which game types or members your plugins use that changed.
3. Rebuild the patcher (`./build_patcher.sh <new version>`) or the APK, and install as in [Installing](INSTALL.md).
4. Check the log for `FAILED` hooks and `not found (game changed?)` warnings.
