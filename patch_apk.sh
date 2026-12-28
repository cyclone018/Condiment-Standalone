#!/usr/bin/env bash
# Builds out/h3vr2_modded.apk: the game with the loader baked in, signed with your own key.
# usage: ./patch_apk.sh [store base.apk]   (default original/base.apk)
# The key (keystore/condiment.jks) is made on first use. Keep it: an APK signed with any other key can only be
# installed after uninstalling the game, which deletes its data.
set -euo pipefail
cd "$(dirname "$0")"
SRC=${1:-original/base.apk}
BT=tools/android-14
KS=${KS:-keystore/condiment.jks}
PASS=${KS_PASS:-condiment}

./build.sh >/dev/null
mkdir -p keystore
if [ ! -f "$KS" ]; then
    echo "[sign] creating your signing key $KS"
    keytool -genkeypair -keystore "$KS" -alias condiment -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$PASS" -keypass "$PASS" -dname "CN=Condiment Standalone (local)" >/dev/null
fi
python3 -I scripts/patch_apk.py "$SRC" out/libmain.so out/unsigned.apk
"$BT/zipalign" -f -p 4 out/unsigned.apk out/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --out out/h3vr2_modded.apk out/aligned.apk
"$BT/apksigner" verify out/h3vr2_modded.apk && echo "[sign] ok"
rm -f out/unsigned.apk out/aligned.apk out/h3vr2_modded.apk.idsig
ls -la out/h3vr2_modded.apk
