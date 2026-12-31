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

## 2. Game wrappers (for building plugins)

The loader, the host and the patcher app build without anything from the game. **Plugins** compile against C#
wrappers generated from the game's own code (on the headset, Condiment makes its own copy on the first start). To
build plugins, get the game's APK from the headset and generate them:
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
| `out/plugins/<Name>.dll` | each `plugins/<Name>/<Name>.csproj` (needs the wrappers) |

The version in `VERSION` goes into the loader (the `_CMOD_<version>` tag on the main menu), H3Mod.Host and the
patcher app. Set `NDK=/path/to/ndk` to use another NDK.

## 4. Get it onto a headset

| Script | Does |
|---|---|
| `./push.sh` | builds, then pushes native mods, the .NET runtime, BepInEx, wrappers and plugins over adb (skips unchanged files). Pushes `config.ini` only if the headset has none; `./push.sh --config` overwrites it. Needs a game that's already modded. |
| `./patch_apk.sh [base.apk]` | builds `out/h3vr2_modded.apk`: the game with the loader inside, signed with `keystore/condiment.jks` (made on first run). |
| `./build_patcher.sh [game version]` | builds `out/Condiment_Standalone_CMOD_<version>.apk`, the headset app with everything inside (see below). |

A build from source carries the commit it was built from after the version (`0.3.0-1a2b3c4`, with `-dirty` when it has
uncommitted changes), in the game's version text, the patcher and the app's name, so it's never mistaken for an
official build. Official builds (the release workflow, or `RELEASE=1 ./build_patcher.sh`) carry the plain version.

### The patcher app

```bash
./build_patcher.sh
```
It packs the loader, the .NET runtime, BepInEx and H3Mod.Host into the app as `payload.zip`, plus your plugins
(`plugins/*`), native mods (`mods/*.cpp`) and `config.ini` if you have one (else `config.example.ini`). The game
version (default `TESTED_GAME_VERSION`) is what the patcher reports as tested; it warns on other versions.
The game's wrappers are **not** included (each headset makes its own); `INCLUDE_INTEROP=1` adds yours from
`work/interop` for faster first starts on your own headsets. Don't share such a build: the wrappers come from the game.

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

## The weekly GitHub build

`.github/workflows/build.yml` builds the patcher on GitHub's servers every Monday (06:00 UTC), on every push to
`main` that changes code, and on demand (Actions → Build APK → Run workflow). It runs `./setup.sh` and
`./build_patcher.sh` and publishes `Condiment_Standalone_CMOD_<version>.apk` on the release `v<version>`; later
builds of the same version replace that file. Bump `VERSION` for a new release.

Signing: set the repository secrets `PATCHER_KEYSTORE_B64` (base64 of a JKS keystore) and `PATCHER_KEYSTORE_PASS`
so every build signs the patcher app with the same key and installs over the previous one. Without them each
build gets a throwaway key.

## Updating to a new game version

1. Pull the new `base.apk` into `original/` and run `./gen_interop.sh`.
2. `./build.sh`: compile errors show which game types or members your plugins use that changed.
3. Check the log on the headset for `FAILED` hooks and `not found (game changed?)` warnings.
4. Once it's good, put the new version in `TESTED_GAME_VERSION`.
