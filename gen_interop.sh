#!/usr/bin/env bash
# Makes the IL2CPP wrapper assemblies (work/interop/) from the game's APK: the C# view of the game's code that
# plugins compile against and BepInEx loads on the headset. Run once per game version (~30 s).
# usage: ./gen_interop.sh [base.apk] [unity version]    (default original/base.apk, Unity 6000.3.3f1)
set -euo pipefail
cd "$(dirname "$0")"
APK=${1:-original/base.apk}
UNITY=${2:-6000.3.3f1}
[ -f "$APK" ] || { echo "no APK at $APK (pull it: see docs/INSTALL.md)"; exit 1; }
export DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1
echo "game: $APK (Unity $UNITY)"
mkdir -p work/il2cpp_in
unzip -o -j -q "$APK" lib/arm64-v8a/libil2cpp.so assets/bin/Data/Managed/Metadata/global-metadata.dat -d work/il2cpp_in
tools/dotnet/dotnet build -c Release -o out/InteropGen dotnet/InteropGen 2>&1 | grep -E " error |Build succeeded" | sort -u
rm -rf work/interop
tools/dotnet/dotnet out/InteropGen/InteropGen.dll work/il2cpp_in/libil2cpp.so work/il2cpp_in/global-metadata.dat "$UNITY" work/interop \
  | grep -E "^\[|^done|Warning|Error"
