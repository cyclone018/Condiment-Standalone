// Android entry for BepInEx 6 (IL2CPP) inside H3VR2. mods/dotnet_host.cpp starts .NET and calls Start().
// It does what BepInEx's doorstop + Linux launcher do on PC, then runs BepInEx's own preloader:
//   - BepInEx folder at files/BepInEx (core, interop, plugins, patchers, config, LogOutput.log)
//   - "GameAssembly" -> libil2cpp.so, "dobby" -> dotnet_host.so's Dobby-compatible exports
//   - interop assemblies are made by InteropBuilder on the first start per game version (or pushed from a PC)
using System;
using System.IO;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;
using System.Collections.Generic;
using System.Reflection.Emit;
using HarmonyLib;
using BepInEx;
using BepInEx.Logging;

namespace H3Mod {
    // Calls implemented by mods/dotnet_host.cpp
    public static partial class Native {
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void Log(string msg);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern IntPtr FindClass(string assembly, string ns, string name);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern IntPtr Hook(IntPtr target, IntPtr detour);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void OnFrame(IntPtr callback);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern string UnityVersion();
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern IntPtr ModuleBase(IntPtr address);
    }

    // BepInEx log -> adb logcat -s H3Mod (LogOutput.log is written by BepInEx itself)
    sealed class LogcatListener : ILogListener {
        public LogLevel LogLevelFilter => LogLevel.Info | LogLevel.Message | LogLevel.Warning | LogLevel.Error | LogLevel.Fatal;
        public void LogEvent(object sender, LogEventArgs e) {
            if ((e.Level & LogLevelFilter) != 0) Native.Log($"[BepInEx {e.Level,-7}:{e.Source.SourceName}] {e.Data}");
            if (e.Level == LogLevel.Message) Startup.OnLog(e.Source.SourceName, e.Data as string ?? e.Data?.ToString());
        }
        public void Dispose() { }
    }

    public static class Entry {
        static IntPtr _il2cpp;
        // Prefix for NativeLibrary.Load/TryLoad(string, Assembly, DllImportSearchPath?).
        static bool TryLoadPrefix(string libraryName, ref IntPtr handle, ref bool __result) {
            if (libraryName != "GameAssembly" || _il2cpp == IntPtr.Zero) return true;
            handle = _il2cpp; __result = true; return false;
        }
        static bool LoadPrefix(string libraryName, ref IntPtr __result) {
            if (libraryName != "GameAssembly" || _il2cpp == IntPtr.Zero) return true;
            __result = _il2cpp; return false;
        }
        static readonly Action FrameFn = Game.RunFrame;   // kept alive: native code calls it every frame
        // The wrappers aren't BepInEx's own, so tell BepInEx they match this game build (silences its
        // "possibly out of date" warning). Updated whenever the game binary changes.
        static void WriteInteropHash(string root) {
            string file = Path.Combine(root, "interop", "assembly-hash.txt");
            if (File.Exists(file)) return;
            try {
                var m = typeof(BepInEx.Unity.IL2CPP.BasePlugin).Assembly.GetType("BepInEx.Unity.IL2CPP.Il2CppInteropManager")
                    .GetMethod("ComputeHash", BindingFlags.NonPublic | BindingFlags.Static);
                File.WriteAllText(file, (string)m.Invoke(null, null));
            } catch (Exception e) { Native.Log("couldn't write interop hash: " + e.Message); }
        }

        /// <summary>BepInEx hashes the game library on every start (~0.8 s on the Quest) only to decide whether to
        /// rebuild the wrappers, which it's told not to do (UpdateInteropAssemblies = false): InteropBuilder.Ready has
        /// already checked them against the game. The check answers "not needed" without the hash.</summary>
        static void SkipHashCheck() {
            try {
                var m = typeof(BepInEx.Unity.IL2CPP.BasePlugin).Assembly.GetType("BepInEx.Unity.IL2CPP.Il2CppInteropManager")
                    ?.GetMethod("CheckIfGenerationRequired", BindingFlags.NonPublic | BindingFlags.Static);
                if (m == null || m.ReturnType != typeof(bool)) { Native.Log("BepInEx's wrapper check not found: it hashes the game as usual"); return; }
                new HarmonyLib.Harmony("h3mod.hashcheck").Patch(m, prefix: new HarmonyLib.HarmonyMethod(typeof(Entry).GetMethod(nameof(NotNeeded), BindingFlags.NonPublic | BindingFlags.Static)));
            } catch (Exception e) { Native.Log("couldn't skip BepInEx's wrapper check: " + e.Message); }
        }
        static bool NotNeeded(ref bool __result) { __result = false; return false; }

        // ---- the parallel start (dotnet_host.cpp): the host watches for the first scene change, not BepInEx ----
        static bool _noHook;
        /// <summary>IL2CPPChainloader.Initialize hooks il2cpp_runtime_invoke to start the plugins at the first scene
        /// change. The host already watches it (the game goes on starting while this runs, and could otherwise get there
        /// first): the hook is skipped, and the host calls RunChainloader at that moment.</summary>
        static void NoRuntimeInvokeHook() {
            try {
                var init = AccessTools.Method(typeof(BepInEx.Unity.IL2CPP.IL2CPPChainloader), "Initialize");
                new HarmonyLib.Harmony("h3mod.parallel").Patch(init, transpiler: new HarmonyLib.HarmonyMethod(typeof(Entry), nameof(NoDetourTranspiler)));
                if (!_noHook) Native.Log("parallel start: BepInEx's runtime_invoke hook not found to skip");
            } catch (Exception e) { Native.Log("parallel start: " + e.Message); }
        }
        static IEnumerable<CodeInstruction> NoDetourTranspiler(IEnumerable<CodeInstruction> ins) {
            foreach (var i in ins) {
                if ((i.opcode == OpCodes.Call || i.opcode == OpCodes.Callvirt) && i.operand is MethodInfo m && m.Name == "CreateAndApply") {
                    _noHook = true;
                    yield return new CodeInstruction(OpCodes.Call, typeof(Entry).GetMethod(nameof(NoDetour), BindingFlags.NonPublic | BindingFlags.Static)) { labels = i.labels, blocks = i.blocks };
                } else yield return i;
            }
        }
        // stands in for INativeDetour.CreateAndApply(target, detour, out original): no detour (RuntimeInvokeDetour stays null)
        static object NoDetour(IntPtr target, Delegate detour, IntPtr original) => null;

        /// <summary>Called by the host on the game's thread at its first scene change, once Start is done: what
        /// IL2CPPChainloader.OnInvokeMethod does there (Unity logging, the wrappers preloaded, the plugins started).</summary>
        public static void RunChainloader() {
            try {
                var cl = BepInEx.Unity.IL2CPP.IL2CPPChainloader.Instance;
                if (cl == null) return;                                                       // BepInEx didn't start (first start)
                if (AccessTools.Property(typeof(BepInEx.Unity.IL2CPP.IL2CPPChainloader), "RuntimeInvokeDetour")?.GetValue(null) != null) return;   // its own hook is there: it starts itself
                AccessTools.Method(typeof(BepInEx.Unity.IL2CPP.IL2CPPChainloader), "SetupUnityLogging")?.Invoke(null, null);
                AccessTools.Method(typeof(BepInEx.Unity.IL2CPP.BasePlugin).Assembly.GetType("BepInEx.Unity.IL2CPP.Il2CppInteropManager"), "PreloadInteropAssemblies")?.Invoke(null, null);
                cl.Execute();
            } catch (Exception e) {
                Native.Log("Unable to execute IL2CPP chainloader, no plugins will be loaded: " + e);
            }
        }

        const string DefaultConfig =
@"## Written by Condiment Standalone on first run. BepInEx adds the remaining settings itself.

[IL2CPP]
## Condiment makes the wrappers in BepInEx/interop itself (or they're pushed from a PC): BepInEx mustn't.
UpdateInteropAssemblies = false

[Detours]
## Dobby here is the loader's arm64 hook engine behind a Dobby-compatible API.
DetourProviderType = Dobby

[Logging.Console]
Enabled = false
";

        /// <summary>Mods turned off on Condiment's main menu page (game_off.txt in the bridge folder): their files go to
        /// files/condiment_off before the plugins load. The loader does this itself from 0.2.3 on; it puts back, every start,
        /// whatever its own list (the patcher's) doesn't name, so this runs after it each time.</summary>
        static void KeepOut(string pkg, string files) {
            try {
                string list = $"/sdcard/Android/obb/{pkg}/condiment/game_off.txt";
                if (!File.Exists(list)) return;
                int moved = 0;
                foreach (string raw in File.ReadAllLines(list)) {
                    string p = raw.Trim().Replace('\\', '/');
                    if (!p.StartsWith("BepInEx/plugins/") || p.Contains("..")) continue;
                    string from = Path.Combine(files, p), to = Path.Combine(files, "condiment_off", p);
                    if (!File.Exists(from)) continue;
                    Directory.CreateDirectory(Path.GetDirectoryName(to)!);
                    if (File.Exists(to)) File.Delete(to);
                    File.Move(from, to);
                    moved++;
                }
                if (moved > 0) Native.Log($"mods turned off on the main menu: {moved} file(s) kept out of the game");
            } catch (Exception e) { Native.Log("game_off.txt: " + e.Message); }
        }

        public static void Start() {
            try {
                string pkg = File.ReadAllText("/proc/self/cmdline").TrimEnd('\0');
                string files = $"/sdcard/Android/data/{pkg}/files";
                string root = Path.Combine(files, "BepInEx");
                Native.Log($"BepInEx host: .NET {Environment.Version}, BepInEx folder {root}");
                var T = System.Diagnostics.Stopwatch.StartNew(); long t0 = 0;
                void Mark(string what) { long n = T.ElapsedMilliseconds; Native.Log($"[timing] {what}: {n - t0} ms"); t0 = n; }

                foreach (var d in new[] { "config", "plugins", "patchers", "cache" })
                    Directory.CreateDirectory(Path.Combine(root, d));
                string cfg = Path.Combine(root, "config", "BepInEx.cfg");
                if (!File.Exists(cfg)) File.WriteAllText(cfg, DefaultConfig);

                // BepInEx reads the Unity version from <Game>_Data/globalgamemanagers; Android has none.
                string data = Path.Combine(files, "H3VR2_Data");
                Directory.CreateDirectory(data);
                string ggm = Path.Combine(data, "globalgamemanagers");
                string unity = Native.UnityVersion() ?? throw new InvalidOperationException("can't read the Unity version");
                var buf = new byte[0x40];
                Encoding.ASCII.GetBytes(unity).CopyTo(buf, 0x14);
                File.WriteAllBytes(ggm, buf);

                // Native libraries BepInEx asks for by their PC names.
                Mark("folders, config, version file");
                IntPtr il2cpp = NativeLibrary.Load(Environment.GetEnvironmentVariable("BEPINEX_GAME_ASSEMBLY_PATH") ?? "libil2cpp.so");
                IntPtr host = NativeLibrary.Load(Environment.GetEnvironmentVariable("H3MOD_HOST_LIB"));
                NativeLibrary.SetDllImportResolver(typeof(BepInEx.Unity.IL2CPP.BasePlugin).Assembly, (name, asm, path) =>
                    name == "GameAssembly" ? il2cpp : name == "dobby" ? host : IntPtr.Zero);
                // Il2CppInterop loads "GameAssembly" itself (InjectorHelpers) with NativeLibrary.Load,
                // which on Mono skips resolvers. On the Quest the cache/libGameAssembly.so symlink
                // answers it; emulators may refuse symlinks, so answer it here too.
                _il2cpp = il2cpp;
                // The symlink (dotnet_host.cpp) answers it on the Quest: Harmony is only needed without one.
                bool linked = File.Exists($"/data/data/{pkg}/cache/h3dotnet/libGameAssembly.so");
                if (!linked) try {
                    var h = new HarmonyLib.Harmony("h3mod.gameassembly");
                    var pre = new HarmonyLib.HarmonyMethod(typeof(Entry).GetMethod(nameof(LoadPrefix), BindingFlags.NonPublic | BindingFlags.Static));
                    var preTry = new HarmonyLib.HarmonyMethod(typeof(Entry).GetMethod(nameof(TryLoadPrefix), BindingFlags.NonPublic | BindingFlags.Static));
                    foreach (var m in typeof(NativeLibrary).GetMethods(BindingFlags.Public | BindingFlags.Static)) {
                        var ps = m.GetParameters();
                        if (ps.Length == 0 || ps[0].ParameterType != typeof(string)) continue;
                        if (m.Name == "Load" && ps.Length == 3) h.Patch(m, prefix: pre);
                        if (m.Name == "TryLoad" && ps.Length == 4) h.Patch(m, prefix: preTry);   // IL2CPPChainloader.Initialize
                    }
                } catch (Exception e) { Native.Log("GameAssembly redirect failed: " + e.Message); }
                Mark("native libraries and the GameAssembly redirect (Harmony)");
                // NativeLibrary.TryLoad(name, assembly, ...) skips per-assembly resolvers: this catches the rest.
                System.Runtime.Loader.AssemblyLoadContext.Default.ResolvingUnmanagedDll += (asm, name) =>
                    name == "GameAssembly" ? il2cpp : name == "dobby" ? host : IntPtr.Zero;
                // .NET's Android crypto library needs the .NET Android SDK's Java classes: hashing
                // (all BepInEx needs) is served by dotnet_host.so instead.
                NativeLibrary.SetDllImportResolver(typeof(System.Security.Cryptography.MD5).Assembly, (name, asm, path) =>
                    name.Contains("System.Security.Cryptography.Native") ? host : IntPtr.Zero);

                Paths.SetExecutablePath(Path.Combine(files, "H3VR2"), root);
                Logger.Listeners.Add(new LogcatListener());

                Mark("resolvers, BepInEx paths, logging");
                Native.OnFrame(Marshal.GetFunctionPointerForDelegate(FrameFn));
                Game.OnFrame(InteropBuilder.Tick, "Condiment");
                string gamePath = Environment.GetEnvironmentVariable("BEPINEX_GAME_ASSEMBLY_PATH");
                if (gamePath == null || !InteropBuilder.Ready(root, gamePath, unity)) {
                    Native.Log(gamePath == null ? "BepInEx not started: libil2cpp.so's path is unknown"
                                                : "BepInEx starts on the next game start, once the wrappers are made");
                    return;
                }
                Mark("wrapper check");
                WriteInteropHash(root);
                Mark("wrapper hash");
                Arm64Il2Cpp.Locate(il2cpp);
                Mark("arm64 locate");
                Arm64Il2Cpp.Patch(new HarmonyLib.Harmony("h3mod.arm64"));
                Mark("arm64 patch");
                SkipHashCheck();
                if (Environment.GetEnvironmentVariable("H3MOD_PARALLEL_START") == "1") NoRuntimeInvokeHook();
                Native.Log("Harmony works: Il2CppInterop patched for arm64");
                var sw = System.Diagnostics.Stopwatch.StartNew();
                if (Cfg.Bool("debug.timing")) Timing.Install(new HarmonyLib.Harmony("h3mod.timing"));
                Mark("hash check skipped, timing");
                KeepOut(pkg, files);
                Mark("keep-out list");
                Startup.Begin();
                Mark("startup panel");
                BepInEx.Unity.IL2CPP.Preloader.Run();
                Native.Log($"BepInEx preloader finished in {sw.ElapsedMilliseconds} ms; plugins load when the first scene starts");
            } catch (Exception e) {
                Native.Log("BepInEx start failed: " + e);
            }
        }
    }
}
