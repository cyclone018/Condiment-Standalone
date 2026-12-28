# How it works

## Start-up

1. **The APK.** In the modded game, `lib/arm64-v8a/libmain.so` is the Condiment loader; Unity's own `libmain.so`
   is kept as `libmain_orig.so`. The manifest gains the `RECORD_AUDIO` permission (for mods that use the
   microphone) and the APK is re-signed.
2. **The loader** (`loader/loader.cpp`). Java loads `libmain.so` as usual. In `JNI_OnLoad` the loader unpacks the
   bundled payload if the APK carries a newer one (below) and imports `import__*` save files (only when there's no
   `SaveData` yet). Then it loads `libmain_orig.so`, forwards `JNI_OnLoad` to it, waits for `libil2cpp.so` and
   hooks `il2cpp_init`. Once the IL2CPP runtime is up it:
   - **blocks leaderboard uploads** (`SendLeaderboardScore`, `SendDynamicLeaderboardScore`). If it can't, it loads
     no mods at all, so modded scores can never be posted;
   - hooks the main menu's and wrist menu's `Update` to append `_CMOD_<version>` to the game's version text
     (`loader/version_tag.inc`);
   - loads every `.so` in `files/mods/` (unless `<name>.load = false`) and calls its `h3mod_init`.
   It also owns `config.ini` (reloaded when it changes), the frame callback and controller state, and the Mods tab.
3. **The .NET host** (`host/dotnet_host.cpp`, loaded as a mod). Starts the .NET 8 Mono runtime from
   `files/dotnet/`, registers the internal calls behind `H3Mod.Native`, and runs `H3Mod.Entry.Start` in
   `H3Mod.Host.dll`.
4. **The wrappers.** BepInEx needs C# wrappers for the game's code in `BepInEx/interop`. If they're missing, or were
   made for another game build (`condiment-source.txt` records libil2cpp.so's size and date), `InteropBuilder.cs`
   makes them in a background thread: it reads `libil2cpp.so` and the `global-metadata.dat` inside the game's APK
   with Cpp2IL, and runs Il2CppInterop's generator, the same steps `gen_interop.sh` runs on a PC (~3 minutes).
   BepInEx doesn't start that time; the controllers buzz when the wrappers are ready, and the next start uses them.
   Wrappers pushed from a PC are used as they are.
5. **BepInEx** (`dotnet/H3Mod.Host/Entry.cs`) does on Android what BepInEx's doorstop and Linux launcher do on PC,
   then runs BepInEx's own preloader: `GameAssembly` resolves to `libil2cpp.so`, the BepInEx folder is
   `files/BepInEx`, and the interop assemblies are the ones generated on the PC (never regenerated on the
   headset by BepInEx itself). The IL2CPP chainloader loads plugins when the first scene starts.

## Android-specific pieces

- **Il2CppInterop on arm64.** Il2CppInterop finds a few IL2CPP internals by disassembling x86 code. On the Quest
  `dotnet/H3Mod.Host/Arm64Il2Cpp.cs` finds the same functions by walking arm64 code instead.
- **Detours.** BepInEx's native detours use Dobby. `dotnet_host.so` exports Dobby's API (`DobbyPrepare`,
  `DobbyCommit`, `DobbyDestroy`, `DobbyHook`), backed by the loader's arm64 hook engine (And64InlineHook).
- **Hashing** for BepInEx's assembly cache is native (`host/dotnet_hash.inc`), since Android's .NET has no platform
  crypto here.
- **The Mods tab** (`loader/menu.inc`) adds a category to the game's settings app (VendOS ConfiguR) only while it
  builds its tab buttons, then fills it with the game's own toggle, slider and button widgets, bound to config.ini.

## Files on the headset

```
/sdcard/Android/data/com.rustltd.h3vr2/files/
  mods/          native mods (*.so), dotnet_host.so, config.ini, loader.log, .payload
  dotnet/        native/ (Mono runtime), lib/ (.NET libraries), managed/ (H3Mod.Host.dll)
  BepInEx/       core/, interop/ (game wrappers), plugins/, config/, LogOutput.log
  SaveData/      the game's saves
/sdcard/Android/obb/com.rustltd.h3vr2/     the game's content (*.hdog), downloaded by the store
```

## The payload and the patcher app

`build_patcher.sh` zips everything above (except saves, content and the game wrappers) into `payload.zip`, with
`h3mod_payload.txt` naming `<game version>-<content hash>`. The patcher app (`patcher/`):

1. copies the installed game's APK, leaving compressed entries as they are (`RawZip`);
2. swaps in the loader, adds the payload **stored** (uncompressed) as `assets/h3mod/payload.zip`, and adds
   `RECORD_AUDIO` to the binary manifest (`ManifestPerm`);
3. signs it (APK signature v2, `apksig`) with its key: the Android Keystore key of the headset, or an embedded one;
4. installs it with `PackageInstaller`. Over the store game it first moves the content in `Android/obb` into its own
   folder (apps that may install packages can do that), has Android uninstall the store version, installs, and moves
   the content back.

`payload.zip` holds nothing from the game, which is why the APK can be built on a server and shared.

On start, the loader finds its own `base.apk` through `/proc/self/maps`, reads the payload version, and unpacks it
into `files/` when it differs from `mods/.payload`. It never replaces an existing `mods/config.ini` or anything in
`SaveData`.
