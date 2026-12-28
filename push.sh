#!/usr/bin/env bash
# Builds and pushes everything to the headset over adb: native mods, config.ini (only if the headset has none),
# the .NET runtime, BepInEx, the game wrappers and your plugins. Unchanged files are skipped.
# Restart the game afterwards (config.ini edits apply live).
#
# Headset layout, under /sdcard/Android/data/com.rustltd.h3vr2/files/:
#   mods/              native mods (*.so), dotnet_host.so, config.ini, loader.log
#   dotnet/native/     Mono runtime        dotnet/lib/  .NET class libraries     dotnet/managed/  H3Mod.Host.dll
#   BepInEx/core/      BepInEx, Il2CppInterop, HarmonyX
#   BepInEx/interop/   the game wrappers (made on the headset, or pushed from ./gen_interop.sh)
#   BepInEx/plugins/   plugin DLLs        BepInEx/config/  BepInEx.cfg + plugin configs      BepInEx/LogOutput.log
#
# usage: ./push.sh [--config]     --config: overwrite the headset's config.ini with config.ini from here
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
RT=tools/dl/dotnet_rt/runtimes/android-arm64
BX=tools/dl/bepinex
F=/sdcard/Android/data/com.rustltd.h3vr2/files
M=$F/mods; D=$F/dotnet; B=$F/BepInEx
push() { adb push --sync "$@" 2>&1 | tail -1; }

adb shell mkdir -p $M $D/native $D/lib $D/managed $B/core $B/interop $B/plugins $B/config
push out/mods/*.so $M/
for f in $(adb shell "ls $M/*.so 2>/dev/null" | tr -d '\r'); do   # native mods deleted here
    [ -e "out/mods/$(basename "$f")" ] || { echo "removing $(basename "$f") from the headset"; adb shell rm "$f"; }
done
[ -f config.ini ] || cp config.example.ini config.ini
if [ "${1:-}" = --config ] || ! adb shell "[ -f $M/config.ini ]"; then push config.ini $M/config.ini; fi
push $RT/native/*.so $RT/native/System.Private.CoreLib.dll $D/native/
push $RT/lib/net8.0/. $D/lib/
push out/dotnet/H3Mod.Host.dll $D/managed/
# BepInEx's libdobby.so is a Linux PC build and isn't used: dotnet_host.so provides Dobby's API.
push $BX/BepInEx/core/*.dll $BX/dotnet/Microsoft.Extensions.*.dll $B/core/
if [ -f work/interop/Il2CppFootlong.dll ]; then   # optional: else the headset makes its own on the next start
    push work/interop/*.dll work/interop/*.db $B/interop/
    adb shell rm -f $B/interop/assembly-hash.txt $B/interop/condiment-source.txt   # recomputed on the next start
fi
adb shell "[ -f $B/config/BepInEx.cfg ]" || push host/BepInEx.cfg $B/config/
for p in plugins/*/; do
    [ -d "$p" ] || continue
    n=$(basename "$p"); [ -f "out/plugins/$n.dll" ] && push "out/plugins/$n.dll" $B/plugins/
done
adb shell chmod -R a+rwX $M $D $B
echo "pushed. Restart the game. Log:  adb logcat -s H3Mod"
