// The startup panel under the game's loading screen logos (every start but a game version's first, which has its
// own screen: InteropBuilder), and the plugin line under the version text on the main menu and wrist menu.
//   - "Loading plugins..." while BepInEx loads them
//   - a mod loader's own steps, e.g. the RETUBED compat layer's (Startup.Say, found by reflection so it needs no
//     reference: H3Mod.Startup.Say(string step, bool dark) and Finished())
//   - "Done! N plugins loaded" when all of that is over
// The plugin lines under the version text: "N Plugins Loaded" and "N RETUBED Mods Loaded" (counts); the "Done!"
// screen lists the names. RETUBED mods = AppDomain data "condiment.rt.mods" (string[]), set by the compat layer.
// The panel is drawn by dotnet_host.so (firstrun.inc), from the loading screen's own per-frame update.
using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.CompilerServices;
using System.Text;

namespace H3Mod {
    public static partial class Native {
        /// <summary>The startup panel's text ("" = none); dark = the logos hidden, the panel in their place.</summary>
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void StartupPanel(string text, bool dark);
        /// <summary>Starts the game again (a new process: mods turned on or off apply).</summary>
        [MethodImpl(MethodImplOptions.InternalCall)] public static extern void RestartGame();
    }

    public static class Startup {
        static readonly object Gate = new();
        static bool _on, _chainDone, _busy, _dark, _failed;
        static string _step, _shown, _line;

        /// <summary>A step of a mod loader's start-up, shown on the panel until the next one (or Finished).
        /// dark: step is the whole text, shown in place of the logos (e.g. mods being converted).</summary>
        public static void Say(string step, bool dark) {
            lock (Gate) { _busy = true; _step = step; _dark |= dark; }
            Update();
        }
        public static void Say(string step) => Say(step, false);
        /// <summary>Starts the game again, so mod and setting changes apply. config.ini startup.panel = false hides the
        /// panel (not the first start's, nor mods being converted); startup.counts = false hides the plugin lines.</summary>
        public static void Restart() => Native.RestartGame();
        /// <summary>The mod loader's start-up is over.</summary>
        public static void Finished() {
            lock (Gate) { _busy = false; _step = null; }
            Update();
        }

        internal static void Begin() {
            lock (Gate) _on = true;
            Update();
        }
        // BepInEx's log says when its chainloader is done (LogcatListener)
        internal static void OnLog(string source, string data) {
            if (source == "BepInEx" && data == "Chainloader startup complete") { lock (Gate) _chainDone = true; Update(); }
        }

        static void Update() {
            string text; bool dark;
            lock (Gate) {
                if (!_on || _failed) return;
                dark = _dark;
                if (_busy && _dark) text = _step ?? "";
                else if (!Cfg.Bool("startup.panel", true)) text = "";
                else {
                    if (_busy || !_chainDone)
                        text = $"<size=110%>Condiment</size>\n<size=80%>{Esc(_busy ? _step : "Loading plugins...")}</size>";
                    else
                        text = "<size=130%>Done!</size>\n<size=70%>" + string.Join("\n", Lines().Select(Esc)) + "</size>";
                }
                if (text == _shown) return;
                _shown = text;
            }
            try { Native.StartupPanel(text, dark); }
            catch (Exception e) { _failed = true; Native.Log("startup panel: " + e.Message); }   // an older dotnet_host.so
            if (_chainDone) PluginLine();
        }

        // BepInEx's plugins by name
        static List<string> Plugins() {
            try {
                var cl = BepInEx.Unity.IL2CPP.IL2CPPChainloader.Instance;
                if (cl != null) return cl.Plugins.Values.Where(p => p.Metadata?.GUID != "condiment.menu")   // Condiment's own menu, not a mod
                    .Select(p => p.Metadata?.Name ?? p.ToString()).OrderBy(n => n, StringComparer.OrdinalIgnoreCase).ToList();
            } catch (Exception e) { Native.Log("plugin list: " + e.Message); }
            return new List<string>();
        }
        // the mods running through the RETUBED compat layer
        static List<string> Retubed() =>
            AppDomain.CurrentDomain.GetData("condiment.rt.mods") is string[] rt ? rt.OrderBy(n => n, StringComparer.OrdinalIgnoreCase).ToList() : new List<string>();

        // "2 Plugins Loaded: A, B" and, with the compat layer's mods, "2 RETUBED Mods Loaded: C, D"
        static List<string> Lines() {
            var p = Plugins(); var r = Retubed();
            var lines = new List<string> { $"{p.Count} Plugin{(p.Count == 1 ? "" : "s")} Loaded" + (p.Count > 0 ? ": " + string.Join(", ", p) : "") };
            if (r.Count > 0) lines.Add($"{r.Count} RETUBED Mod{(r.Count == 1 ? "" : "s")} Loaded: " + string.Join(", ", r));
            return lines;
        }

        // under the version text, counts only (the loader's notify(3, ...); ASCII only there):
        // "2 Plugins Loaded" and, with the compat layer's mods, "2 RETUBED Mods Loaded"
        static void PluginLine() {
            int p = Plugins().Count, rt = Retubed().Count;
            string line = !Cfg.Bool("startup.counts", true) ? "" : $"{p} Plugin{(p == 1 ? "" : "s")} Loaded" + (rt > 0 ? $"\n{rt} RETUBED Mod{(rt == 1 ? "" : "s")} Loaded" : "");
            if (line == _line) return;
            _line = line;
            Native.Notify(3, line);
        }
        /// <summary>The plugin line again (the compat layer calls it once its mods are up).</summary>
        public static void Refresh() { if (_chainDone) PluginLine(); }

        static string Esc(string s) => (s ?? "").Replace("<", "<\u200B");   // no rich text from mod names
        static string Ascii(string s) {
            var b = new StringBuilder(s.Length);
            foreach (char c in s) if (c >= 0x20 && c < 0x7F && c != '<' && c != '>') b.Append(c);
            return b.ToString();
        }
    }
}
