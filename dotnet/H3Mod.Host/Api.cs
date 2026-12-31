// The modloader's services for BepInEx plugins: config.ini (live-edited, shared with the in-game
// Mods menu), the Mods tab of the settings app, controller buttons/hotkeys and buzz feedback.
// Plugins reference H3Mod.Host.dll (already loaded by the time plugins are).
using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using BepInEx.Logging;
using BepInEx.Unity.IL2CPP;
using HarmonyLib;

namespace H3Mod {
    public static partial class Native {
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool CfgBool(string key, bool def);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern float CfgFloat(string key, float def);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void CfgSetBool(string key, bool v);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void CfgSetFloat(string key, float v);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool Button(int key, int hand);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool ButtonDown(int key, int hand);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void Notify(int hand, string msg);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern IntPtr Hand(int hand);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void MenuToggle(string label, string key, bool def);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void MenuSlider(string label, string key, float min, float max, float def);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern unsafe void MenuChoice(string label, string key, float* values, string labels, int n, float def);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void MenuButton(string label, string text, IntPtr fn);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool PatchReturn(IntPtr code, int value);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool PatchReturnFloat(IntPtr code, float value);
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool Unpatch(IntPtr code);
        /// <summary>First start of a game version: hold the game on its first screen with this step shown (loader api v4;
        /// false on an older loader).</summary>
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern bool FirstStart(string step);
        /// <summary>Ends FirstStart: ok = "Done!" and the game restarts; otherwise the message, then the game runs unmodded.</summary>
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void FirstStartDone(bool ok, string message);
    }

    public enum Key { Primary = 0, Secondary = 1, Stick = 3, Trigger = 4, Grip = 5, Menu = 6 }   // A/X = Primary, B/Y = Secondary
    public enum Hand { Left = 0, Right = 1 }

    /// <summary>config.ini on the headset (files/mods/config.ini). Reads are cheap and always current.</summary>
    public static class Cfg {
        public static bool Bool(string key, bool def = false) => Native.CfgBool(key, def);
        public static float Float(string key, float def = 0) => Native.CfgFloat(key, def);
        public static int Int(string key, int def = 0) => (int)Native.CfgFloat(key, def);
        public static void Set(string key, bool v) => Native.CfgSetBool(key, v);
        public static void Set(string key, float v) => Native.CfgSetFloat(key, v);
    }

    public static class Controls {
        /// <summary>Held this frame. Only valid inside Game.OnFrame callbacks.</summary>
        public static bool Held(Key k, Hand h) => Native.Button((int)k, (int)h);
        /// <summary>Pressed this frame. Only valid inside Game.OnFrame callbacks.</summary>
        public static bool Pressed(Key k, Hand h) => Native.ButtonDown((int)k, (int)h);
        /// <summary>The loader's hotkey rule: hold the modifier (hotkeys.modifier_hand: 0 = left stick
        /// click, 1 = right, -1 = none) and press the key.</summary>
        public static bool Hotkey(Key k, Hand h) {
            int mod = Cfg.Int("hotkeys.modifier_hand", 0);
            if (mod >= 0 && !Held(Key.Stick, (Hand)mod)) return false;
            return Pressed(k, h);
        }
        /// <summary>Log a message and buzz the controller.</summary>
        public static void Notify(Hand h, string msg) => Native.Notify((int)h, msg);
        /// <summary>Flip a bool config key, buzz, return the new value.</summary>
        public static bool Toggle(string key, Hand h, string label, bool def = false) {
            bool v = !Cfg.Bool(key, def);
            Cfg.Set(key, v);
            Notify(h, $"{label}: {(v ? "ON" : "OFF")}");
            return v;
        }
    }

    /// <summary>Entries in the Mods tab of the in-game settings app (and the wrist menu). Register them from Load().
    /// Menu.Section("Player") puts the entries that follow under that heading; an H3Plugin starts in a section named
    /// after itself. Entries go to the settings tab on the first frame, grouped by section.</summary>
    public static class Menu {
        public enum Kind { Toggle, Slider, Choice, Button }
        public class Entry {
            public string Section, Label, Key, ButtonText; public Kind Kind; public float Min, Max, Def;
            public (float value, string name)[] Options = Array.Empty<(float, string)>(); public Action OnPress;
        }
        static readonly List<Delegate> Alive = new();   // native code holds these
        static readonly List<Entry> _entries = new();
        public static IReadOnlyList<Entry> Entries => _entries;
        /// <summary>Section order (others follow in the order they first appear).</summary>
        public static readonly string[] Order = { "Player", "Guns", "Spawner", "World", "Multiplayer", "GunKit", "Tools" };
        public static IEnumerable<string> Sections =>
            Order.Where(o => _entries.Any(e => e.Section == o)).Concat(_entries.Select(e => e.Section).Distinct().Where(x => !Order.Contains(x)));
        static string _section = "Mods";
        static bool _flushed;
        public static void Section(string name) => _section = string.IsNullOrWhiteSpace(name) ? "Mods" : name;

        public static void Toggle(string label, string key, bool def) => Add(new Entry { Kind = Kind.Toggle, Label = label, Key = key, Def = def ? 1 : 0 });
        public static void Slider(string label, string key, float min, float max, float def) => Add(new Entry { Kind = Kind.Slider, Label = label, Key = key, Min = min, Max = max, Def = def });
        public static void Choice(string label, string key, float def, params (float value, string name)[] options) => Add(new Entry { Kind = Kind.Choice, Label = label, Key = key, Def = def, Options = options });
        public static void Button(string label, string buttonText, Action onPress) {
            Action safe = () => { try { onPress(); } catch (Exception e) { Native.Log($"menu '{label}': {e}"); } };
            Add(new Entry { Kind = Kind.Button, Label = label, ButtonText = buttonText, OnPress = safe });
        }
        static void Add(Entry e) { e.Section = _section; _entries.Add(e); if (_flushed) ToNative(e); }

        static unsafe void ToNative(Entry e) {
            switch (e.Kind) {
                case Kind.Toggle: Native.MenuToggle(e.Label, e.Key, e.Def != 0); break;
                case Kind.Slider: Native.MenuSlider(e.Label, e.Key, e.Min, e.Max, e.Def); break;
                case Kind.Choice: {
                    var v = e.Options.Select(o => o.value).ToArray();
                    fixed (float* p = v) Native.MenuChoice(e.Label, e.Key, p, string.Join("\n", e.Options.Select(o => o.name)), v.Length, e.Def);
                    break;
                }
                case Kind.Button: Alive.Add(e.OnPress); Native.MenuButton(e.Label, e.ButtonText, Marshal.GetFunctionPointerForDelegate(e.OnPress)); break;
            }
        }
        static readonly Action Noop = () => { };
        /// <summary>First frame: hand everything to the settings tab, a heading row per section.</summary>
        internal static void Flush() {
            if (_flushed) return;
            _flushed = true;
            Alive.Add(Noop);
            foreach (var sec in Sections.ToList()) {
                Native.MenuButton($"=== {sec.ToUpperInvariant()} ===", " ", Marshal.GetFunctionPointerForDelegate(Noop));
                foreach (var e in _entries.Where(x => x.Section == sec)) ToNative(e);
            }
        }
    }

    public static class Game {
        static readonly List<(string who, Action fn)> Frame = new();
        /// <summary>Run every frame on the main thread (before the game reads input).</summary>
        public static void OnFrame(Action fn, string who = null) => Frame.Add((who ?? fn.Method.DeclaringType?.Name, fn));
        internal static void RunFrame() {
            Menu.Flush();
            for (int i = 0; i < Frame.Count; i++) {
                try { Frame[i].fn(); }
                catch (Exception e) { Native.Log($"{Frame[i].who} frame callback failed, removed: {e}"); Frame.RemoveAt(i--); }
            }
        }

        /// <summary>The game's InteractionHand object (IntPtr.Zero until the hands exist). Wrap it with
        /// GameX.Hand(h) from dotnet/PluginHelpers, or new Il2CppFootlong.InteractionHand(ptr).</summary>
        public static IntPtr HandPtr(Hand h) => Native.Hand((int)h);

        /// <summary>Condiment Standalone's version (the VERSION file), e.g. "0.1.0".</summary>
        public static string Version =>
            (typeof(Game).Assembly.GetCustomAttributes(typeof(System.Reflection.AssemblyInformationalVersionAttribute), false) is { Length: > 0 } a
                ? ((System.Reflection.AssemblyInformationalVersionAttribute)a[0]).InformationalVersion.Split('+')[0] : null)
            ?? (typeof(Game).Assembly.GetName().Version is { } v ? $"{v.Major}.{v.Minor}.{v.Build}" : "?");

        /// <summary>Native code address of a wrapped game method.</summary>
        public static unsafe IntPtr Code(MethodBase wrapped) {
            var f = Il2CppInterop.Common.Il2CppInteropUtils.GetIl2CppMethodInfoPointerFieldForGeneratedMethod(wrapped)
                    ?? throw new ArgumentException($"{wrapped} is not a wrapped IL2CPP method");
            IntPtr mi = (IntPtr)f.GetValue(null);
            return mi == IntPtr.Zero ? IntPtr.Zero : *(IntPtr*)mi;
        }
        /// <summary>Make a tiny game method just "return value" (for getters too short to hook). Undo with Unpatch.</summary>
        public static bool PatchReturn(MethodBase m, int value) => Native.PatchReturn(Code(m), value);
        public static bool PatchReturn(MethodBase m, float value) => Native.PatchReturnFloat(Code(m), value);
        public static bool Unpatch(MethodBase m) => Native.Unpatch(Code(m));
    }

    /// <summary>Base for the modloader's own plugins: honours "&lt;Key&gt;.load = false" in config.ini
    /// and offers a logged Harmony patch helper.</summary>
    public abstract class H3Plugin : BasePlugin {
        /// <summary>config.ini prefix, e.g. "my_mod".</summary>
        protected abstract string Key { get; }
        protected Harmony Harmony;
        protected abstract void Init();

        public override void Load() {
            if (!Cfg.Bool(Key + ".load", true)) { Log.LogInfo($"{Key}.load = false: not loaded"); return; }
            Harmony = new Harmony("h3mod." + Key);
            Menu.Section(GetType().GetCustomAttribute<BepInEx.BepInPlugin>()?.Name ?? Key);
            try { Init(); } catch (Exception e) { Log.LogError($"init failed: {e}"); }
        }

        /// <summary>Patch every overload of type.method (or those with argc parameters). Patch methods
        /// are static methods of this plugin class, by name. Returns how many overloads were patched.</summary>
        protected int Patch(Type type, string method, string prefix = null, string postfix = null, string finalizer = null, int argc = -1) {
            HarmonyMethod H(string n) => n == null ? null : new HarmonyMethod(AccessTools.Method(GetType(), n));
            var targets = AccessTools.GetDeclaredMethods(type).Where(m => m.Name == method && (argc < 0 || m.GetParameters().Length == argc)).ToList();
            if (targets.Count == 0) Log.LogWarning($"{type.Name}.{method} not found (game changed?)");
            int n = 0;
            foreach (var t in targets) {
                try { Harmony.Patch(t, prefix: H(prefix), postfix: H(postfix), finalizer: H(finalizer)); n++; }
                catch (Exception e) { Log.LogWarning($"can't patch {type.Name}.{method}({t.GetParameters().Length} args): {e.GetBaseException().Message}"); }
            }
            return n;
        }
    }
}
