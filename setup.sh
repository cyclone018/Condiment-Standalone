#!/usr/bin/env bash
# Downloads the build tools into tools/ (about 2.5 GB unpacked). Linux x64. Run once.
# Everything comes from its official source:
#   Android NDK r27c, build-tools 34, platform 34          dl.google.com
#   .NET 8 SDK 8.0.416                                     builds.dotnet.microsoft.com
#   .NET 8 Mono runtime for Android arm64 (8.0.34)         api.nuget.org (Microsoft.NETCore.App.Runtime.Mono.android-arm64)
#   BepInEx 6 IL2CPP bleeding edge build 794               builds.bepinex.dev
# Also needs: java (JDK 17+, for keytool and the patcher app), python3, unzip, zip, adb, openssl.
set -euo pipefail
cd "$(dirname "$0")"
T=tools; D=$T/dl
mkdir -p "$D"
get() {   # url file
    [ -s "$D/$2" ] && return
    echo "download $2"
    curl -fL --retry 3 -o "$D/$2.part" "$1" && mv "$D/$2.part" "$D/$2"
}
get https://dl.google.com/android/repository/android-ndk-r27c-linux.zip ndk.zip
get https://dl.google.com/android/repository/build-tools_r34-linux.zip build-tools.zip
get https://dl.google.com/android/repository/platform-34-ext7_r03.zip platform34.zip
get https://builds.dotnet.microsoft.com/dotnet/Sdk/8.0.416/dotnet-sdk-8.0.416-linux-x64.tar.gz dotnet-sdk.tar.gz
get https://api.nuget.org/v3-flatcontainer/microsoft.netcore.app.runtime.mono.android-arm64/8.0.34/microsoft.netcore.app.runtime.mono.android-arm64.8.0.34.nupkg mono-android-arm64.nupkg
get "https://builds.bepinex.dev/projects/bepinex_be/794/BepInEx-Unity.IL2CPP-linux-x64-6.0.0-be.794%2B54792c7.zip" bepinex.zip

[ -d $T/android-ndk-r27c ] || { echo "unpack NDK"; unzip -q $D/ndk.zip -d $T; }
[ -d $T/android-14 ] || { echo "unpack build-tools"; unzip -q $D/build-tools.zip -d $T; }
[ -d $D/platform34 ] || { mkdir -p $D/platform34 && unzip -q $D/platform34.zip -d $D/platform34; }
[ -x $T/dotnet/dotnet ] || { mkdir -p $T/dotnet && tar -xzf $D/dotnet-sdk.tar.gz -C $T/dotnet; }
[ -d $D/dotnet_rt ] || { mkdir -p $D/dotnet_rt && unzip -q $D/mono-android-arm64.nupkg -d $D/dotnet_rt; }
[ -d $D/bepinex ] || { mkdir -p $D/bepinex && unzip -q $D/bepinex.zip -d $D/bepinex; }
for f in $T/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin/clang++ $T/android-14/apksigner \
         $D/platform34/android-34/android.jar $T/dotnet/dotnet $D/dotnet_rt/runtimes/android-arm64/native/libmonosgen-2.0.so \
         $D/bepinex/BepInEx/core/BepInEx.Unity.IL2CPP.dll; do
    [ -e "$f" ] || { echo "setup incomplete: $f missing"; exit 1; }
done
echo "tools ready. Next: put the game's APK at original/base.apk and run ./gen_interop.sh"
