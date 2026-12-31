#!/usr/bin/env bash
# Builds out/Condiment_Standalone_CMOD_<version>.apk: a headset app that patches the installed game in one tap, with
# everything this repo builds (loader, .NET runtime, BepInEx, your plugins and native mods,
# config.ini or config.example.ini). After installing it, no PC is needed.
#
# usage: ./build_patcher.sh [game version]     the version it's tested with (default: TESTED_GAME_VERSION);
#        the patcher warns, but still patches, when the installed game differs.
# Output name: out/Condiment_Standalone_CMOD_<version>.apk (version.sh: VERSION, or the next one with -T<n> locally).
#   EMBED_KEY=1  put your keystore/condiment.jks key inside the app, so games patched on the headset and
#                games from ./patch_apk.sh update each other in place. Only for your own headset: anyone with the
#                APK has the key. Without it, each headset makes its own key in its Android Keystore.
#   HOOKS=1      adds adb test hooks (am start ... --ez auto true [--ez build_only true] [--ez probe_obb true]).
set -euo pipefail
cd "$(dirname "$0")"
GAME=${1:-$(tr -d ' \n' < TESTED_GAME_VERSION)}
source ./version.sh
IFS=. read -r V1 V2 V3 <<< "${VERSION%%-*}"; VCODE=$((V1 * 10000 + V2 * 100 + V3))
BT=tools/android-14
JAR=tools/dl/platform34/android-34/android.jar
KS=${KS:-keystore/condiment.jks}; PASS=${KS_PASS:-condiment}
APPKS=keystore/patcher_app.jks   # signs the patcher app itself
EMBED_KEY=${EMBED_KEY:-0}; HOOKS=${HOOKS:-0}
W=out/patcher_build; OUT=out/Condiment_Standalone_CMOD_$VERSION.apk; PKG=${PKG:-com.h3mod.patcher}
command -v javac >/dev/null || { echo "javac missing: install a JDK (17 or newer)"; exit 1; }
[ -f "$JAR" ] || { echo "missing $JAR: run ./setup.sh"; exit 1; }

echo "[1/6] build"
./build.sh >/dev/null
[ -f out/dotnet/H3Mod.Host.dll ] || { echo "C# build failed"; exit 1; }
rm -rf "$W"; mkdir -p "$W/assets" "$W/classes" "$W/dex" "$W/apksig" keystore
echo "[2/6] payload"
python3 -I scripts/make_payload.py "$GAME" "$W/assets/payload.zip"
cp out/libmain.so "$W/assets/libmain.so"
mkdir -p "$W/assets/fonts" && cp patcher/fonts/*.ttf "$W/assets/fonts/"   # the title font (SIL OFL, patcher/fonts)
cp patcher/images/brand.png "$W/assets/brand.png"                         # the logo at the top
if [ "$EMBED_KEY" = 1 ]; then
    [ -f "$KS" ] || { echo "no $KS yet: run ./patch_apk.sh once, or drop EMBED_KEY"; exit 1; }
    P12="$W/key.p12"; ALIAS=$(keytool -list -keystore "$KS" -storepass "$PASS" | awk -F, '/PrivateKeyEntry/{print $1; exit}')
    keytool -importkeystore -srckeystore "$KS" -srcstorepass "$PASS" -srcalias "$ALIAS" -destkeystore "$P12" \
        -deststoretype PKCS12 -deststorepass "$PASS" -destkeypass "$PASS" >/dev/null 2>&1
    openssl pkcs12 -in "$P12" -passin "pass:$PASS" -nocerts -nodes 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER -out "$W/assets/key.pk8"
    keytool -exportcert -keystore "$KS" -storepass "$PASS" -alias "$ALIAS" -file "$W/assets/cert.der" >/dev/null 2>&1
    rm -f "$P12"
fi
[ -f "$APPKS" ] || keytool -genkeypair -keystore "$APPKS" -alias patcher -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PASS" -keypass "$PASS" -dname "CN=Condiment Standalone Patcher" >/dev/null 2>&1
mkdir -p "$W/gen/com/h3mod/patcher"
printf 'package com.h3mod.patcher;\nfinal class BuildConfig { static final boolean TEST_HOOKS = %s; }\n' "$([ "$HOOKS" = 1 ] && echo true || echo false)" \
    > "$W/gen/com/h3mod/patcher/BuildConfig.java"

echo "[3/6] java"
(cd "$W/apksig" && unzip -q "$OLDPWD/$BT/lib/apksigner.jar" 'com/android/apksig/*' && zip -qr ../apksig.jar com)
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -classpath "$W/apksig.jar" \
    -d "$W/classes" $(find patcher/src "$W/gen" -name '*.java')
echo "[4/6] dex"
"$BT/d8" --release --min-api 29 --lib "$JAR" --output "$W/dex" $(find "$W/classes" -name '*.class') "$W/apksig.jar"
echo "[5/6] package"
"$BT/aapt2" compile --dir patcher/res -o "$W/res.zip"   # the app icon and the title logo (patcher/art/icon.svg)
"$BT/aapt2" link -o "$W/unsigned.apk" "$W/res.zip" --manifest patcher/AndroidManifest.xml --rename-manifest-package "$PKG" --version-name "$VERSION" --version-code "$VCODE" -I "$JAR" -A "$W/assets" -0 zip -0 so
(cd "$W/dex" && zip -q ../unsigned.apk classes*.dex)
"$BT/zipalign" -f -p 4 "$W/unsigned.apk" "$W/aligned.apk"
echo "[6/6] sign"
"$BT/apksigner" sign --ks "$APPKS" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --out "$OUT" "$W/aligned.apk"
rm -f "$OUT.idsig"
"$BT/apksigner" verify "$OUT" && ls -la "$OUT"
