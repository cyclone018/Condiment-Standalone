#!/usr/bin/env bash
# Builds everything that doesn't need the game:
#   out/libmain.so            the loader
#   out/mods/dotnet_host.so   the .NET host that starts BepInEx
#   out/mods/<name>.so        every native mod in mods/*.cpp
# and, once ./gen_interop.sh has made the game's wrappers:
#   out/dotnet/H3Mod.Host.dll and out/plugins/<Name>.dll for every plugins/<Name>/ project
set -euo pipefail
cd "$(dirname "$0")"
NDK=${NDK:-tools/android-ndk-r27c}/toolchains/llvm/prebuilt/linux-x86_64/bin
CXX="$NDK/aarch64-linux-android32-clang++"
STRIP="$NDK/llvm-strip"
FLAGS=(-std=c++17 -O2 -fPIC -shared -fvisibility=hidden -static-libstdc++ -Wall -Wno-unused-function -Iinclude
       -llog -ldl -lz -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
[ -x "$CXX" ] || { echo "no NDK at $NDK: run ./setup.sh"; exit 1; }

mkdir -p out/mods
echo "[build] loader"
"$CXX" "${FLAGS[@]}" -Ithird_party/And64InlineHook loader/loader.cpp third_party/And64InlineHook/And64InlineHook.cpp -o out/libmain.so
"$STRIP" --strip-unneeded out/libmain.so
echo "[build] dotnet_host"
"$CXX" "${FLAGS[@]}" host/dotnet_host.cpp -o out/mods/dotnet_host.so
"$STRIP" --strip-unneeded out/mods/dotnet_host.so
for so in out/mods/*.so; do   # drop builds whose source is gone (push.sh then removes them from the headset)
    n=$(basename "$so" .so); [ "$n" = dotnet_host ] || [ -e "mods/$n.cpp" ] || rm -f "$so"
done
for src in mods/*.cpp; do
    [ -e "$src" ] || continue
    name=$(basename "$src" .cpp)
    echo "[build] mod $name"
    "$CXX" "${FLAGS[@]}" "$src" -o "out/mods/$name.so"
    "$STRIP" --strip-unneeded "out/mods/$name.so"
done

if [ ! -f work/interop/Il2CppFootlong.dll ]; then
    echo "[build] C# skipped: no game wrappers yet (./gen_interop.sh)"; exit 0
fi
export DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1
cs() { tools/dotnet/dotnet build -c Release "$@" 2>&1 | grep -E " error |warning CS8" | sort -u || true; }
echo "[build] H3Mod.Host"
rm -f out/dotnet/H3Mod.Host.dll
cs -o out/dotnet dotnet/H3Mod.Host
[ -f out/dotnet/H3Mod.Host.dll ] || { echo "H3Mod.Host build failed"; exit 1; }
for p in plugins/*/; do
    [ -d "$p" ] || continue
    n=$(basename "$p"); echo "[build] plugin $n"
    rm -f "out/plugins/$n.dll"
    cs -o out/plugins "$p"
    [ -f "out/plugins/$n.dll" ] || { echo "plugin $n failed (the .csproj must be named $n.csproj)"; exit 1; }
done
echo "[build] done"
