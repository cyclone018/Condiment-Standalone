# Getting started

By the end of this page you'll have built a plugin, put it on your headset and seen its log lines.

## What you need

- A Quest with H3VR2 already modded by the Condiment Standalone Patcher, and started once after
  patching (so Condiment has set itself up).
- A **Linux x64** PC (the build scripts are bash and download Linux toolchains), with `adb` and a USB cable or
  wireless adb. You also need a JDK 17+, `python3`, `unzip`, `zip`, `curl` (see [Building](../BUILDING.md)).
- Developer mode on the headset, so `adb devices` lists it.

## 1. Get the repository and the tools

```bash
git clone https://github.com/cyclone018/Condiment-Standalone
cd Condiment-Standalone
./setup.sh                 # downloads the NDK, .NET 8 SDK, BepInEx 6 etc. into tools/ (~2.5 GB, once)
```
Nothing is installed system-wide; delete `tools/` to undo it.

## 2. Make the game's wrappers

Plugins compile against C# wrappers generated from **your own copy** of the game. They're made from the APK
on your headset and stay on your PC (`work/` is in `.gitignore`: never commit or share it).
```bash
adb shell pm path com.rustltd.h3vr2        # prints package:/data/app/~~.../base.apk
adb pull /data/app/<that path>/base.apk original/base.apk
./gen_interop.sh                           # -> work/interop/*.dll, about 30 seconds
```
Pull the APK of the **modded** game you're running: the wrappers are the same either way, but this keeps your
build matched to the game build on the headset. Redo this step after every game update.

## 3. Build the sample

```bash
cp -r examples/SamplePlugin plugins/MyMod
mv plugins/MyMod/SamplePlugin.csproj plugins/MyMod/MyMod.csproj
./build.sh                                 # -> out/plugins/MyMod.dll
```
`build.sh` builds every `plugins/<Name>/<Name>.csproj`. The project folder name and the `.csproj` name must
match. Before you change anything else, open `plugins/MyMod/Plugin.cs` and give it its own identity:

```csharp
namespace MyMod;

[BepInPlugin("yourname.mymod", "My Mod", "1.0.0")]   // unique id, display name, version
public class Plugin : H3Plugin {
    protected override string Key => "mymod";          // prefix of your config.ini keys
```
The id must be unique across all mods: `yourname.modname` works well. The version is the one your mod's
page and update checks show, so raise it on every release.

## 4. Put it on the headset

```bash
./push.sh                                  # builds, then pushes what changed over adb
adb shell am force-stop com.rustltd.h3vr2  # then start the game from the headset
adb logcat -s H3Mod                        # live log; your lines show as [C#] [BepInEx Info :My Mod] ...
```
`push.sh` pushes your plugin DLLs to `files/BepInEx/plugins/` and only copies files that changed. It also pushes
Condiment's own runtime files, so the headset stays matched to the repository you built.

Plugins load when the game's first scene starts. Look for `Loading [My Mod 1.0.0]` in the log, then your own
lines.

**Without adb:** copy the DLL to the headset (for example into `Download/`), open the patcher, **MODR > Add
mods...**, pick the file, then **Update game**. That's how players install a file that isn't in a mod list.

## 5. The loop

1. Edit your code.
2. `./push.sh`
3. Restart the game: `adb shell am force-stop com.rustltd.h3vr2`, then start it on the headset (or from the
   Quest's app switcher).
4. Watch `adb logcat -s H3Mod`.

Settings in `config.ini` apply live without a restart (see [the API](api.md#cfg-configini)), which is handy
for tuning numbers: give your mod a setting, then change it while you play.

## Project file

The sample's `.csproj` is the template for every plugin:

```xml
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>disable</Nullable>
    <ImplicitUsings>disable</ImplicitUsings>
    <Root>$(MSBuildThisFileDirectory)../../</Root>
    <Core>$(Root)tools/dl/bepinex/BepInEx/core/</Core>
    <Interop>$(Root)work/interop/</Interop>
  </PropertyGroup>
  <ItemGroup>
    <Reference Include="$(Core)BepInEx.Core.dll" Private="false" />
    <Reference Include="$(Core)BepInEx.Unity.IL2CPP.dll" Private="false" />
    <Reference Include="$(Core)0Harmony.dll" Private="false" />
    <Reference Include="$(Core)Il2CppInterop.Runtime.dll" Private="false" />
    <Reference Include="$(Root)out/dotnet/H3Mod.Host.dll" Private="false" />
    <Compile Include="$(Root)dotnet/PluginHelpers/*.cs" />
    <Reference Include="$(Interop)Il2Cppmscorlib.dll" Private="false" />
    <Reference Include="$(Interop)UnityEngine.CoreModule.dll" Private="false" />
    <Reference Include="$(Interop)Il2CppFootlong.dll" Private="false" />
  </ItemGroup>
</Project>
```

- `Private="false"` keeps the references out of your output: they're already on the headset. Only your own DLL
  ships.
- Add more wrapper assemblies from `work/interop/` as you need them, the same way: for example
  `UnityEngine.PhysicsModule.dll` (raycasts, rigidbodies), `UnityEngine.AudioModule.dll`,
  `Il2CppSystem.Core.dll`, `Unity.TextMeshPro.dll` (TextMeshPro text, namespace `Il2CppTMPro`), `Il2CppFMODUnity.dll` (game audio). The
  compiler tells you which one a type lives in.
- A NuGet package that's pure .NET and works on Android can be referenced normally, but then its DLL must ship
  next to yours (package your mod as a `.zip`, see [Publishing](publishing.md)).

Next: [Finding and patching game code](game-code.md).
