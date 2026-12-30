# Publishing

## Packaging

A mod is one file:

| File | Goes to | Use for |
|---|---|---|
| `MyMod.dll` | `BepInEx/plugins/MyMod.dll` | A plugin that's just one DLL |
| `mymod.so` | `mods/mymod.so` | A [native mod](../NATIVE_MODS.md) |
| `MyMod.zip` | by the folders inside it | Anything with more than one file: extra DLLs, assets, default settings |

Inside a `.zip`:
```
BepInEx/plugins/MyMod/MyMod.dll        -> BepInEx/plugins/MyMod/...   (put your files in a folder of their own)
BepInEx/plugins/MyMod/SomeLibrary.dll
BepInEx/plugins/MyMod/assets/...
BepInEx/config/yourname.mymod.cfg      -> BepInEx/config/  (default settings)
mods/mymod.so                          -> mods/
```
- `plugins/...` and `config/...` at the top level work as short forms of `BepInEx/plugins/...` and
  `BepInEx/config/...`.
- Files outside those folders go to `BepInEx/plugins/<zip name>/` (a loose `.so` goes to `mods/`).
- Nothing else under `BepInEx/` is installed (core, interop: never ship those), and `mods/config.ini` is
  never overwritten: it holds the player's settings.
- Paths with `..` or starting with `/` are refused.

### Before you release

- **Build without debug paths:** `-p:DebugType=none` (or delete the `.pdb`). A PDB, and a DLL built with
  `DebugType=portable` or `full`, carries the full path of your source folder, which usually includes your
  user name.
- **No game files** in your package: no wrappers from `work/interop`, nothing extracted from the game's content.
- Raise the version in `[BepInPlugin]`, and set `game` (below) to the build you tested on.
- Start the game once with only your mod and Condiment's own files, and once with other popular mods, and read
  the log for your warnings.

## The Condiment-Mods list

[Condiment-Mods](https://github.com/cyclone018/Condiment-Mods) is the list the patcher shows under **MODR >
Browse**. To add your mod, open a pull request that adds one folder:

```
mods/my-mod/
  mod.json
  MyMod.dll          (exactly one mod file: .dll, .so or .zip, under 95 MB)
  icon.png           (optional: icon.png or icon.jpg, at most 512 KB)
```
```json
{
  "name": "My Mod",
  "author": "your name",
  "version": "1.0.0",
  "description": "One or two sentences on what it does.",
  "game": "20261221A",
  "needs": ["tubekit"],
  "conflicts": ["some-other-mod"],
  "changes": "What's new in this version.",
  "tags": ["gameplay"],
  "home": "https://github.com/you/my-mod",
  "license": "MIT"
}
```
Only `name`, `author`, `version` and `description` are required.

| Field | Does |
|---|---|
| folder name | The mod's id: letters, digits, `.`, `_`, `-`. Never change it: it's how the patcher knows your mod |
| `game` | The game build you made it for; the patcher warns players on another build |
| `needs` | Ids of mods yours needs; installed with it. `"<list>:<id>"` for a mod in another list |
| `conflicts` | Ids of mods yours doesn't work with; the patcher warns |
| `changes` | Shown before an update and on your mod's page. Always list everything since the last version |
| `tags`, `home`, `license` | Shown on your mod's page |

File names must be unique across the whole list. Don't edit `index.json`: a GitHub Action rebuilds it with each
file's size and SHA-256 (the patcher checks the hash after downloading). To check your entry locally:
`python3 scripts/build_index.py`.

### Updates

Replace the file, raise `version` and write `changes`. Keep the folder name **and the file name** the same.
Players who installed from Browse get the update automatically the next time they open the patcher, unless
`game` names a build other than theirs.

If you publish releases on GitHub, the list can follow them for you: see "Mods that follow their own releases"
in the Condiment-Mods README.

### Quest ratings

Mods in the list get a **Functional**, **Borked** or **Not Tested** badge from `quest-ratings.json`, with the
reason on their page. A rating belongs to the version that was tested, so a new version shows Not Tested until
someone tries it.

## Your own list

You don't need anyone's permission to publish mods: make a GitHub repository laid out like Condiment-Mods
(`mods/<id>/` folders and an `index.json` at the top, built with its `scripts/build_index.py`). Players add it
with **MODR > Browse > Repositories...**. Mods from lists other than Condiment-Mods are marked as not reviewed,
and the patcher warns before installing them.

## Licence and credit

Say what licence your mod is under, in `license` and in your package. If you build on someone else's mod, follow
their licence and credit them. Don't publish other people's mods without permission.
