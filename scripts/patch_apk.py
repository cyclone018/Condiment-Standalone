#!/usr/bin/env python3
"""Build out/h3vr2_modded.apk from original/base.apk:
  lib/arm64-v8a/libmain.so  -> lib/arm64-v8a/libmain_orig.so
  out/libmain.so            -> lib/arm64-v8a/libmain.so   (the modloader)
add the RECORD_AUDIO permission to the manifest (manifest_perm.py), and strip the old signature. Then zipalign + sign (done by patch_apk.sh)."""
import sys, zipfile, os, tempfile, subprocess

src, loader, dst = sys.argv[1], sys.argv[2], sys.argv[3]
LIB = "lib/arm64-v8a/"
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
    for info in zin.infolist():
        name = info.filename
        if name.startswith("META-INF/") and (name.endswith((".SF", ".RSA", ".EC", ".DSA")) or name == "META-INF/MANIFEST.MF"):
            continue
        data = zin.read(name)
        if name == "AndroidManifest.xml":   # + microphone permission (voice chat)
            with tempfile.TemporaryDirectory() as td:
                a, b = os.path.join(td, "a.xml"), os.path.join(td, "b.xml")
                open(a, "wb").write(data)
                subprocess.run([sys.executable, "-I", os.path.join(os.path.dirname(os.path.abspath(__file__)), "manifest_perm.py"), a, b, "android.permission.RECORD_AUDIO"], check=True)
                data = open(b, "rb").read()
        if name == LIB + "libmain.so":
            name = LIB + "libmain_orig.so"
        out = zipfile.ZipInfo(name, date_time=info.date_time)
        out.compress_type = info.compress_type
        out.external_attr = info.external_attr
        zout.writestr(out, data)
    with open(loader, "rb") as f:
        out = zipfile.ZipInfo(LIB + "libmain.so", date_time=(2026, 1, 1, 0, 0, 0))
        out.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(out, f.read())
print("patched ->", dst)
