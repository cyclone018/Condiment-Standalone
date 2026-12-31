// Il2CppInterop finds six internal IL2CPP functions (for class injection) by disassembling x86
// code. On arm64 that can't work, so this file walks the same call chains in arm64 code, from
// the exported il2cpp_* functions, and hands the results to Il2CppInterop via Harmony.
// Every step is checked: a missing match is logged and Il2CppInterop then reports the method
// as not found, instead of hooking a wrong address.
using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.InteropServices;
using HarmonyLib;

namespace H3Mod {
    static unsafe class Arm64Il2Cpp {
        static IntPtr _lib;
        static readonly Dictionary<string, IntPtr> Found = new();

        // ---- minimal arm64 decoding: only what's needed to follow calls ----
        static uint Ins(IntPtr p) => *(uint*)p;
        static bool IsB(uint i) => (i & 0xfc000000u) == 0x14000000u;
        static bool IsBl(uint i) => (i & 0xfc000000u) == 0x94000000u;
        static bool IsRet(uint i) => i == 0xd65f03c0u;
        static IntPtr Target(IntPtr p) => p + (int)(((int)(Ins(p) << 6)) >> 6) * 4;

        // A thunk is "b X", possibly after a few register moves ("mov w1,#1; b X").
        static IntPtr FollowThunk(IntPtr p) {
            for (int hops = 0; hops < 8; hops++) {
                IntPtr q = p; bool moved = false;
                for (int k = 0; k < 3; k++, q += 4) {
                    uint i = Ins(q);
                    if (IsB(i)) { p = Target(q); moved = true; break; }
                    if (IsBl(i) || IsRet(i) || !IsMov(i)) break;
                }
                if (!moved) return p;
            }
            return p;
        }
        static bool IsMov(uint i) =>
            (i & 0x7f800000u) == 0x52800000u ||   // movz
            (i & 0x7fe0ffe0u) == 0x2a0003e0u;     // mov reg (orr xzr)

        // Calls (bl) and tail calls (b leaving the function) in order, up to the first ret.
        static List<(IntPtr at, IntPtr to, bool tail)> Calls(IntPtr f, int max = 400, bool pastRet = false, bool stopAtTail = false) {
            var r = new List<(IntPtr, IntPtr, bool)>();
            for (int n = 0; n < max; n++) {
                IntPtr p = f + n * 4; uint i = Ins(p);
                if (IsBl(i)) r.Add((p, Target(p), false));
                else if (IsB(i)) {
                    IntPtr t = Target(p);
                    if ((long)t < (long)f || (long)t >= (long)f + max * 4) { r.Add((p, t, true)); if (stopAtTail) break; }
                }
                else if (IsRet(i) && !pastRet) break;
            }
            return r;
        }

        static IntPtr Export(string name) => FollowThunk(NativeLibrary.GetExport(_lib, name));
        static string Off(IntPtr p) => p == IntPtr.Zero ? "not found" : "+0x" + ((long)p - BaseOf(p)).ToString("x");
        static long BaseOf(IntPtr p) { return Native.ModuleBase(p).ToInt64(); }

        static void Find(string name, Func<IntPtr> f) {
            IntPtr p = IntPtr.Zero;
            try { p = f(); } catch (Exception e) { Native.Log($"il2cpp arm64: {name}: {e.Message}"); }
            Found[name] = p;
            Native.Log($"il2cpp arm64: {name} {Off(p)}");
        }

        public static void Locate(IntPtr il2cpp) {
            _lib = il2cpp;
            Find("Class::FromIl2CppType", () => Export("il2cpp_class_from_il2cpp_type"));
            Find("Class::FromName", () => Export("il2cpp_class_from_name"));
            // Class::HasReferences(klass) starts with Class::Init(klass)
            Find("Class::Init", () => Calls(Export("il2cpp_class_has_references")).First(c => !c.tail).to);
            // Field::StaticGetValue: the literal-field path tail-calls Field::GetDefaultFieldValue,
            // whose first call is Class::GetDefaultFieldValue(field, &type)
            Find("Class::GetDefaultFieldValue", () => {
                var fieldDefault = Calls(Export("il2cpp_field_static_get_value"), 64, pastRet: true).First(c => c.tail).to;
                return Calls(fieldDefault, 32).First(c => !c.tail).to;
            });
            // Image::GetType ends by tail-calling GetTypeInfoFromHandle (through a thunk), which turns
            // the handle into an index and tail-calls GetTypeInfoFromTypeDefinitionIndex
            Find("MetadataCache::GetTypeInfoFromTypeDefinitionIndex", () => {
                var fromHandle = FollowThunk(Calls(Export("il2cpp_image_get_class"), 16, stopAtTail: true).Last(c => c.tail).to);
                var t = Calls(fromHandle, 32, stopAtTail: true).Single(c => c.tail).to;
                if (Ins(t + 0x18) != 0x3100041fu) throw new Exception("index check (cmn w0,#1) not where expected");
                return t;
            });
            // Object::GetVirtualMethod tail-calls Object::GetGenericVirtualMethod for generic methods;
            // that calls GenericMethod::GetMethod(const Il2CppGenericMethod*); right after it (past its
            // ret) is the 3-argument wrapper GetMethod(methodDef, classInst, methodInst) that Il2CppInterop hooks
            Find("GenericMethod::GetMethod", () => {
                var genericVirtual = Calls(Export("il2cpp_object_get_virtual_method"), 64).Last(c => c.tail).to;
                var getMethod = Calls(genericVirtual, 32).First(c => !c.tail).to;
                IntPtr p = genericVirtual; while (!IsRet(Ins(p))) p += 4;
                IntPtr wrapper = p + 4;
                if (!Calls(wrapper, 8).Any(c => !c.tail && c.to == getMethod)) throw new Exception("3-argument wrapper not found");
                return wrapper;
            });
        }

        // ---- Harmony: give Il2CppInterop these addresses ----
        public static void Patch(Harmony h) {
            var sw = System.Diagnostics.Stopwatch.StartNew();
            var asm = typeof(Il2CppInterop.Runtime.IL2CPP).Assembly;
            var helpers = asm.GetType("Il2CppInterop.Runtime.Injection.InjectorHelpers", true);

            // it looks for GameAssembly.dll/.so/.dylib among the process modules
            var lambda = helpers.GetNestedTypes(BindingFlags.NonPublic).SelectMany(t => t.GetMethods(BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public))
                .First(m => HasString(m, "GameAssembly.so"));
            Native.Log($"[timing] arm64 patch: lambda found in {sw.ElapsedMilliseconds} ms"); sw.Restart();
            h.Patch(lambda, transpiler: new HarmonyMethod(typeof(Arm64Il2Cpp), nameof(ModuleNameTranspiler)));
            Native.Log($"[timing] arm64 patch: first patch (Harmony warms up) {sw.ElapsedMilliseconds} ms"); sw.Restart();

            var map = new Dictionary<string, string> {
                ["Class_FromIl2CppType_Hook"] = "Class::FromIl2CppType",
                ["Class_FromName_Hook"] = "Class::FromName",
                ["Class_GetFieldDefaultValue_Hook"] = "Class::GetDefaultFieldValue",
                ["MetadataCache_GetTypeInfoFromTypeDefinitionIndex_Hook"] = "MetadataCache::GetTypeInfoFromTypeDefinitionIndex",
                ["GenericMethod_GetMethod_Unity6_Hook"] = "GenericMethod::GetMethod",
            };
            foreach (var (type, name) in map) {
                var m = asm.GetType("Il2CppInterop.Runtime.Injection.Hooks." + type, true).GetMethod("FindTargetMethod");
                h.Patch(m, prefix: new HarmonyMethod(typeof(Arm64Il2Cpp).GetMethod(nameof(FindTargetPrefix), BindingFlags.NonPublic | BindingFlags.Static)));
                Targets[m.DeclaringType] = name;
            }
            Native.Log($"[timing] arm64 patch: 5 hook finders {sw.ElapsedMilliseconds} ms"); sw.Restart();
            h.Patch(AccessTools.Method(helpers, "FindClassInit"),
                    prefix: new HarmonyMethod(typeof(Arm64Il2Cpp).GetMethod(nameof(FindClassInitPrefix), BindingFlags.NonPublic | BindingFlags.Static)));
        }
        static readonly Dictionary<Type, string> Targets = new();
        // Does the method load this string (ldstr)? Reads the raw IL: decoding every method with Harmony took ~100 ms.
        static bool HasString(MethodInfo m, string s) {
            byte[] il;
            try { il = m.GetMethodBody()?.GetILAsByteArray(); } catch { return false; }
            if (il == null) return false;
            for (int i = 0; i + 4 < il.Length; i++) {
                if (il[i] != 0x72 || il[i + 4] != 0x70) continue;          // ldstr <user-string token 0x70xxxxxx>
                try { if (m.Module.ResolveString(BitConverter.ToInt32(il, i + 1)) == s) return true; } catch { }
            }
            return false;
        }

        static IEnumerable<CodeInstruction> ModuleNameTranspiler(IEnumerable<CodeInstruction> ins) {
            foreach (var i in ins) {
                if (i.opcode == OpCodes.Ldstr && i.operand as string == "GameAssembly.so") i.operand = "libil2cpp.so";
                yield return i;
            }
        }
        static bool FindTargetPrefix(object __instance, ref IntPtr __result) {
            __result = Found.TryGetValue(Targets[__instance.GetType()], out var p) ? p : IntPtr.Zero;
            return false;
        }
        static bool FindClassInitPrefix(MethodBase __originalMethod, ref object __result) {
            var p = Found.GetValueOrDefault("Class::Init");
            if (p == IntPtr.Zero) return true;
            __result = Marshal.GetDelegateForFunctionPointer(p, ((MethodInfo)__originalMethod).ReturnType);
            return false;
        }
    }
}
