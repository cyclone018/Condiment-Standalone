// config.ini debug.timing = true: logs how long BepInEx's own start-up steps take ("[timing] ..."), for finding
// where a start's time goes. Off by default: nothing is patched.
using System;
using System.Diagnostics;
using System.Linq;
using System.Reflection;
using HarmonyLib;

namespace H3Mod {
    static class Timing {
        static readonly string[] Watch = {
            "BepInEx.Unity.IL2CPP.Preloader:Run",
            "BepInEx.Unity.IL2CPP.Il2CppInteropManager:CheckIfGenerationRequired",
            "BepInEx.Unity.IL2CPP.Il2CppInteropManager:ComputeHash",
            "BepInEx.Preloader.Core.Patching.AssemblyPatcher:.ctor",
            "BepInEx.Preloader.Core.Patching.AssemblyPatcher:LoadAssemblyDirectories",
            "BepInEx.Preloader.Core.Patching.AssemblyPatcher:AddPatchersFromDirectory",
            "BepInEx.Preloader.Core.Patching.AssemblyPatcher:PatchAndLoad",
            "BepInEx.Bootstrap.TypeLoader:FindPluginTypes",
            "BepInEx.Unity.IL2CPP.IL2CPPChainloader:Initialize",
            "BepInEx.Bootstrap.BaseChainloader`1:Execute",
            "BepInEx.Bootstrap.BaseChainloader`1:DiscoverPlugins",
            "BepInEx.Bootstrap.BaseChainloader`1:LoadPlugin",
            "BepInEx.Unity.IL2CPP.IL2CPPChainloader:LoadPlugin",
            "Il2CppInterop.Runtime.Startup.Il2CppInteropRuntime:Start",
        };

        public static void Install(Harmony h) {
            var asms = AppDomain.CurrentDomain.GetAssemblies();
            int n = 0;
            foreach (var w in Watch) {
                var (tn, mn) = (w.Split(':')[0], w.Split(':')[1]);
                var t = asms.Select(a => a.GetType(tn, false)).FirstOrDefault(x => x != null);
                if (t == null) continue;
                var ms = mn == ".ctor"
                    ? t.GetConstructors(BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic).Cast<MethodBase>()
                    : t.GetMethods(BindingFlags.Instance | BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly)
                       .Where(m => m.Name == mn && !m.IsAbstract && !m.ContainsGenericParameters).Cast<MethodBase>();
                foreach (var m in ms) {
                    try {
                        h.Patch(m, prefix: new HarmonyMethod(typeof(Timing), nameof(Pre)), finalizer: new HarmonyMethod(typeof(Timing), nameof(Post)));
                        n++;
                    } catch (Exception e) { Native.Log($"[timing] {w}: {e.Message}"); }
                }
            }
            Native.Log($"[timing] watching {n} BepInEx method(s)");
        }

        static void Pre(out Stopwatch __state) => __state = Stopwatch.StartNew();
        static Exception Post(Exception __exception, Stopwatch __state, MethodBase __originalMethod) {
            if (__state != null && __state.ElapsedMilliseconds >= 5)
                Native.Log($"[timing] {__originalMethod.DeclaringType?.Name}.{__originalMethod.Name}: {__state.ElapsedMilliseconds} ms");
            return __exception;
        }
    }
}
