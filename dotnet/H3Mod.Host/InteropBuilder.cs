// Makes the Il2CppInterop wrapper assemblies (BepInEx/interop) on the headset, from the installed game, the
// same way dotnet/InteropGen does on a PC (and BepInEx does on PC games' first launch):
//   1. Cpp2IL reads libil2cpp.so + global-metadata.dat (read out of the game's APK) and builds stand-in assemblies
//   2. Il2CppInterop.Generator turns those into the wrappers that plugins run against
// So no game files ship with Condiment: each headset makes its own, once per game version, in the background
// while the game waits on its first screen with a panel saying how far it got (loader firstrun.inc). Then the game
// restarts by itself, and that start loads BepInEx and the plugins. (With an older loader the game runs unmodded
// meanwhile and the controllers buzz when it's done.)
// Wrappers pushed from a PC (./push.sh) are used as they are.
using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Threading;
using AssetRipper.Primitives;
using Cpp2IL.Core;
using Cpp2IL.Core.Api;
using Cpp2IL.Core.OutputFormats;
using Cpp2IL.Core.ProcessingLayers;
using Il2CppInterop.Common;
using Il2CppInterop.Generator;
using Il2CppInterop.Generator.Runners;
using Microsoft.Extensions.Logging;

namespace H3Mod {
    static class InteropBuilder {
        const string Marker = "Il2CppFootlong.dll";
        const string Stamp = "condiment-source.txt";

        /// <summary>True when BepInEx/interop matches this game build. Otherwise starts building it in the
        /// background and returns false (BepInEx must not start this time).</summary>
        public static bool Ready(string root, string il2cpp, string unityVersion) {
            string dir = Path.Combine(root, "interop");
            string want = Source(il2cpp, unityVersion);
            string stamp = Path.Combine(dir, Stamp);
            if (File.Exists(Path.Combine(dir, Marker))) {
                if (!File.Exists(stamp)) { TryWrite(stamp, want); return true; }      // pushed from a PC
                if (File.ReadAllText(stamp).Trim() == want) return true;
                Native.Log("interop: the game changed since the wrappers were made: rebuilding them");
            }
            var t = new Thread(() => Build(root, il2cpp, unityVersion, want)) { IsBackground = true, Name = "condiment-interop" };
            t.Start();
            return false;
        }

        // libil2cpp.so's size and time identify the game build (it changes with every game update).
        static string Source(string il2cpp, string unity) {
            var fi = new FileInfo(il2cpp);
            return $"{fi.Length}:{fi.LastWriteTimeUtc.Ticks}:{unity}";
        }

        static void Build(string root, string il2cpp, string unity, string stamp) {
            var sw = System.Diagnostics.Stopwatch.StartNew();
            string dir = Path.Combine(root, "interop"), tmp = dir + ".new", cache = Path.Combine(root, "cache");
            try {
                Native.Log("interop: first start for this game version: making the C# wrappers (a few minutes; the game runs without mods meanwhile)");
                _held = Step("Reading the game");
                if (!_held) {
                    Say("Condiment: preparing mods...", 1);
                    Native.Notify(2, "FIRST START: Condiment is preparing mods (2-3 minutes).\nMods are off until then. Keep the game open.");
                }
                Directory.CreateDirectory(cache);
                string meta = Path.Combine(cache, "global-metadata.dat");
                ExtractMetadata(il2cpp, meta);
                Step("Reading the game's code");

                Cpp2IlApi.Init();
                Cpp2IlApi.ConfigureLib(false);
                Cpp2IlApi.InitializeLibCpp2Il(il2cpp, meta, UnityVersion.Parse(unity), false);
                var layers = new List<Cpp2IlProcessingLayer> { new AttributeInjectorProcessingLayer() };
                foreach (var l in layers) l.PreProcess(Cpp2IlApi.CurrentAppContext, layers);
                foreach (var l in layers) l.Process(Cpp2IlApi.CurrentAppContext, null);
                Step("Building the game's assemblies");
                var source = new AsmResolverDllOutputFormatDefault().BuildAssemblies(Cpp2IlApi.CurrentAppContext);
                Native.Log($"interop: Cpp2IL made {source.Count} assemblies in {sw.Elapsed.TotalSeconds:F0} s");

                Step("Making the C# wrappers");
                if (Directory.Exists(tmp)) Directory.Delete(tmp, true);
                Directory.CreateDirectory(tmp);
                var opts = new GeneratorOptions {
                    GameAssemblyPath = null,   // its xref scan is x86-only
                    Source = source, OutputDir = tmp, UnityBaseLibsDir = null, Parallel = true,
                    Il2CppPrefixMode = GeneratorOptions.PrefixMode.OptOut,
                };
                Il2CppInteropGenerator.Create(opts).AddLogger(new GenLog()).AddInteropAssemblyGenerator().Run();
                if (!File.Exists(Path.Combine(tmp, Marker))) throw new Exception("the generator made no " + Marker);
                Step("Saving the wrappers");
                File.WriteAllText(Path.Combine(tmp, Stamp), stamp);
                File.Delete(meta);

                if (Directory.Exists(dir)) Directory.Delete(dir, true);
                Directory.Move(tmp, dir);
                Native.Log($"interop: {Directory.GetFiles(dir, "*.dll").Length} wrappers ready in {sw.Elapsed.TotalSeconds:F0} s. Restart the game to load the mods.");
                if (_held) Done(true, null);
                else {
                    Say("Condiment: mods ready. Restart the game.", 3);
                    Native.Notify(2, "MODS READY: close the game and start it again.");
                }
            } catch (Exception e) {
                Native.Log("interop: building the wrappers failed: " + e);
                if (_held) Done(false, "Condiment couldn't read this version of the game (see the log in the patcher).");
                Say("Condiment: preparing mods failed (see log)", 2);
                Native.Notify(2, "Condiment couldn't prepare the mods (see the log). Mods stay off.");
            }
        }

        // the panel on the game's first screen (an older loader hasn't got it: false)
        static bool _held;
        static bool Step(string step) {
            Native.Log("interop: " + step);
            try { return Native.FirstStart(step); } catch (Exception) { return false; }
        }
        static void Done(bool ok, string message) {
            try { Native.FirstStartDone(ok, message); } catch (Exception) { }
        }

        // The metadata isn't unpacked on install: read it out of the game's APK. On a Quest that's base.apk in the
        // app folder (libil2cpp.so is in <app>/lib/arm64/); elsewhere (emulators) any mapped APK that has it.
        const string MetaEntry = "assets/bin/Data/Managed/Metadata/global-metadata.dat";
        static void ExtractMetadata(string il2cpp, string dst) {
            string app = Directory.GetParent(il2cpp)?.Parent?.Parent?.FullName ?? "";
            var candidates = new List<string> { Path.Combine(app, "base.apk") };
            candidates.AddRange(File.ReadAllLines("/proc/self/maps")
                .Select(l => l.Split(' ', StringSplitOptions.RemoveEmptyEntries).LastOrDefault())
                .Where(f => f != null && f.EndsWith(".apk")).Distinct());
            foreach (var apk in candidates) {
                if (!File.Exists(apk)) continue;
                try {
                    using var z = ZipFile.OpenRead(apk);
                    var e = z.GetEntry(MetaEntry);
                    if (e == null) continue;
                    e.ExtractToFile(dst, true);
                    Native.Log($"interop: metadata from {apk}");
                    return;
                } catch (InvalidDataException) { }
            }
            throw new FileNotFoundException("no APK with " + MetaEntry + " (looked in " + string.Join(", ", candidates) + ")");
        }

        // The buzz calls game code: hand it to the main thread (Tick runs every frame).
        static string _say; static int _times; static float _next;
        static void Say(string msg, int times) { _times = times; _say = msg; }
        internal static void Tick() {
            if (_say == null || UnityTime() < _next) return;
            Native.Notify(0, _say); Native.Notify(1, _say);
            _next = UnityTime() + 2f;
            if (--_times <= 0) _say = null;
        }
        static float UnityTime() => Environment.TickCount64 / 1000f;

        static void TryWrite(string f, string s) { try { File.WriteAllText(f, s); } catch { } }

        sealed class GenLog : ILogger {
            public IDisposable BeginScope<T>(T s) => null;
            public bool IsEnabled(LogLevel l) => l >= LogLevel.Information;   // information only goes to the panel
            public void Log<T>(LogLevel l, EventId id, T s, Exception e, Func<T, Exception, string> f) {
                if (l >= LogLevel.Warning) Native.Log($"interop: [{l}] {f(s, e)}{(e != null ? " " + e.Message : "")}");
                // the generator's own steps, on the panel
                else if (_held && l == LogLevel.Information) {
                    string m = f(s, e);
                    if (!string.IsNullOrEmpty(m) && m.Length < 70 && !m.Contains('\n')
                        && !m.StartsWith("Done") && !m.Contains("total potentially")) Step("Making the C# wrappers: " + m.TrimEnd('.'));
                }
            }
        }
    }
}
