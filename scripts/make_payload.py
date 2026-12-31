#!/usr/bin/env python3
"""Pack everything the game needs into one zip for the on-headset patcher (build_patcher.sh runs this).
Entries are paths under Android/data/com.rustltd.h3vr2/files/, the layout push.sh creates. The loader unpacks it
on the game's first start after patching, and never overwrites an existing mods/config.ini.
h3mod_payload.txt holds "<game version>-<content hash>": the game version it was tested with.
It contains nothing from the game: the headset makes the game's C# wrappers itself on its first start.
usage: make_payload.py <game version> <out.zip>"""
import sys, os, glob, zipfile, hashlib

game, out = sys.argv[1], sys.argv[2]
RT = "tools/dl/dotnet_rt/runtimes/android-arm64"
BX = "tools/dl/bepinex"
files = []   # (source, destination)
def add(pattern, dest_dir, name=None):
    hits = sorted(glob.glob(pattern))
    if not hits: sys.exit(f"missing: {pattern}")
    for f in hits:
        if os.path.isfile(f): files.append((f, f"{dest_dir}/{name or os.path.basename(f)}"))
add(f"{RT}/native/*.so", "dotnet/native")
add(f"{RT}/native/System.Private.CoreLib.dll", "dotnet/native")
add(f"{RT}/lib/net8.0/*", "dotnet/lib")
add("out/dotnet/H3Mod.Host.dll", "dotnet/managed")
add(f"{BX}/BepInEx/core/*.dll", "BepInEx/core")
add(f"{BX}/dotnet/Microsoft.Extensions.*.dll", "BepInEx/core")
if os.environ.get("INCLUDE_INTEROP") == "1":   # your own wrappers (game-derived: never for sharing). Without
    add("work/interop/*.dll", "BepInEx/interop")  # them each headset makes its own on its first start.
    add("work/interop/*.db", "BepInEx/interop")
add("host/BepInEx.cfg", "BepInEx/config")
add("out/mods/*.so", "mods")
add("config.ini" if os.path.exists("config.ini") else "config.example.ini", "mods", name="config.ini")
# Condiment's main menu parts: the fresh build, else the prebuilt copy (official builds have no game wrappers)
add("out/menu/CondimentMenu.dll" if os.path.exists("out/menu/CondimentMenu.dll") else "menu/prebuilt/CondimentMenu.dll", "BepInEx/plugins")
for p in sorted(glob.glob("plugins/*/")):
    add(f"out/plugins/{os.path.basename(p.rstrip('/'))}.dll", "BepInEx/plugins")

h = hashlib.sha256()
for src, dst in files:
    h.update(dst.encode()); h.update(open(src, "rb").read())
version = f"{game}-{h.hexdigest()[:12]}"
os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    z.writestr("h3mod_payload.txt", version + "\n")
    for src, dst in files:
        z.write(src, dst)
print(f"payload {version}: {len(files)} files, {os.path.getsize(out) / 1e6:.1f} MB -> {out}")
