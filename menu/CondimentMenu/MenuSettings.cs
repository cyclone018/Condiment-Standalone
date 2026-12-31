// Condiment's settings on the main menu: a button beside the game's trash button (a copy of it, with the white "C")
// that opens a page made from copies of the game's own prompt and buttons.
//   Mods     each mod on or off (applied at the next start: the loader keeps an off mod's files out, game_off.txt)
//   Startup  the startup panel, the plugin counts under the version, the "C" on the loading screen
//   Loader   the hotkey modifier, safe mode for the next start, the menu logo
//   About    versions and counts
// and Restart game / Close at the bottom.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using BepInEx;
using BepInEx.Unity.IL2CPP;
using Il2CppFootlong;
using Il2CppFootlong.SharedUI;
using Il2CppTMPro;
using UnityEngine;
using UnityEngine.Events;

namespace CondimentMenu
{
    static class MenuSettings
    {
        static GameObject button, page, rows, buttonTemplate, labelTemplate;
        static MainMenuController menu;
        static string tab = "Mods";
        static readonly List<GameObject> hiddenWhileOpen = new List<GameObject>();
        static Sprite white;

        // ------------------------------------------------------------------------------------------- the button

        public static void Tick()
        {
            if (button != null) return;
            var m = UnityEngine.Object.FindObjectOfType<MainMenuController>();
            if (m == null) return;
            var trash = m._deleteEverythingButtonObj;
            if (trash == null || !trash.activeInHierarchy) return;
            menu = m;
            try { MakeButton(trash); }
            catch (Exception e) { Plugin.L.LogWarning("settings: " + e); button = new GameObject("Condiment settings (failed)"); }
        }

        static void MakeButton(GameObject trash)
        {
            button = UnityEngine.Object.Instantiate(trash, trash.transform.parent, false);
            button.name = "Condiment settings button";
            Unlocalize(button);
            Wire(button, Open);
            var trt = trash.GetComponent<RectTransform>();
            var rt = button.GetComponent<RectTransform>();
            rt.anchoredPosition3D = trt.anchoredPosition3D + new Vector3(-trt.rect.width * 1.1f, 0, 0);
            var sp = White();
            foreach (var img in button.GetComponentsInChildren<UnityEngine.UI.Image>(true))
            {
                if (img.sprite == null || sp == null) continue;
                if (img.sprite.name == "delete") { img.enabled = false; continue; }   // the trash icon: gone, the "C" is the button
                img.sprite = sp; img.preserveAspect = true;
            }
            Plugin.L.LogInfo($"settings: button beside the trash button at {rt.anchoredPosition}");
        }

        static Sprite White() => white ??= Embedded("condiment-mark-white.png");
        static Sprite about;
        static Sprite AboutLogo() => about ??= Embedded("condiment-about.png");

        static Sprite Embedded(string name)
        {
            using var s = typeof(MenuSettings).Assembly.GetManifestResourceStream(name);
            if (s == null) return null;
            var ms = new MemoryStream(); s.CopyTo(ms);
            var tex = new Texture2D(2, 2, TextureFormat.RGBA32, true);
            if (!ImageConversion.LoadImage(tex, ms.ToArray())) return null;
            tex.wrapMode = TextureWrapMode.Clamp; tex.filterMode = FilterMode.Trilinear;
            tex.hideFlags = HideFlags.DontUnloadUnusedAsset;
            var sp = Sprite.Create(tex, new Rect(0, 0, tex.width, tex.height), new Vector2(0.5f, 0.5f), 100);
            sp.hideFlags = HideFlags.DontUnloadUnusedAsset;
            return sp;
        }

        // ------------------------------------------------------------------------------------------- the page

        static void Open()
        {
            if (page == null) MakePage();
            if (page == null) return;
            hiddenWhileOpen.Clear();
            try
            {
                if (menu._buttons != null)
                    for (int i = 0; i < menu._buttons.Count; i++)
                    {
                        var g = menu._buttons[i]?.gameObject;
                        if (g != null && g.activeSelf) { g.SetActive(false); hiddenWhileOpen.Add(g); }
                    }
            }
            catch (Exception e) { Plugin.L.LogWarning("settings: " + e.Message); }
            page.SetActive(true);
            Show(tab);
        }

        static void Close()
        {
            if (page != null) page.SetActive(false);
            foreach (var g in hiddenWhileOpen) if (g != null) g.SetActive(true);
            hiddenWhileOpen.Clear();
        }

        static void MakePage()
        {
            var parent = menu._deleteEverythingButtonObj.transform.parent;
            var prompt = parent.Find("Delete Everything Prompt");
            if (prompt == null) { Plugin.L.LogWarning("settings: the game's prompt isn't there"); return; }
            page = UnityEngine.Object.Instantiate(prompt.gameObject, parent, false);
            page.name = "Condiment settings";
            Unlocalize(page);
            var prt = parent.GetComponent<RectTransform>();
            var rt = page.GetComponent<RectTransform>();
            var r = prt != null ? prt.rect : new Rect(0, 0, 1600, 900);
            float z = rt.anchoredPosition3D.z;
            rt.anchorMin = rt.anchorMax = rt.pivot = new Vector2(0.5f, 0.5f);
            rt.sizeDelta = new Vector2(r.width * 0.5f, r.height * 0.56f);
            rt.anchoredPosition3D = new Vector3(0, -r.height * 0.19f, z);
            Plugin.L.LogInfo($"settings: page {rt.sizeDelta} on {parent.name} ({r.width:0}x{r.height:0})");

            var bg = page.transform.Find("shadow (1)");
            if (bg != null) Fill(bg.GetComponent<RectTransform>(), 0, 0, 1, 1);
            var yes = page.transform.Find("Yes");
            if (yes != null) UnityEngine.Object.Destroy(yes.gameObject);
            buttonTemplate = page.transform.Find("No")?.gameObject;
            labelTemplate = page.transform.Find("title")?.gameObject;
            if (buttonTemplate == null || labelTemplate == null) { Plugin.L.LogWarning("settings: the prompt's parts aren't there"); return; }
            buttonTemplate.SetActive(false);
            labelTemplate.SetActive(false);

            string[] tabs = { "Mods", "Startup", "Loader", "About" };
            for (int i = 0; i < tabs.Length; i++)
            {
                string t = tabs[i];
                var b = Button(page.transform, t, 0.03f + i * 0.2375f, 0.02f, 0.03f + i * 0.2375f + 0.2225f, 0.12f, () => Show(t));
                b.name = "Condiment tab " + t;
            }
            rows = new GameObject("rows");
            var rrt = rows.AddComponent<RectTransform>();
            rows.transform.SetParent(page.transform, false);
            Fill(rrt, 0, 0, 1, 1);
            Button(page.transform, "Restart game", 0.03f, 0.88f, 0.485f, 0.97f, () =>
            {
                Plugin.L.LogInfo("settings: restarting the game");
                var restart = Type.GetType("H3Mod.Startup, H3Mod.Host")?.GetMethod("Restart", BindingFlags.Public | BindingFlags.Static);
                if (restart != null) restart.Invoke(null, null); else Application.Quit();
            });
            Button(page.transform, "Close", 0.515f, 0.88f, 0.97f, 0.97f, Close);
        }

        static void Show(string which)
        {
            tab = which;
            if (rows == null) return;
            for (int i = rows.transform.childCount - 1; i >= 0; i--) UnityEngine.Object.Destroy(rows.transform.GetChild(i).gameObject);
            foreach (var t in page.GetComponentsInChildren<TMP_Text>(true))
            {
                var holder = t.transform.parent;
                if (holder != null && holder.name.StartsWith("Condiment tab "))
                {
                    string n = holder.name.Substring(14);
                    t.text = n == tab ? $"<color=#f6c531>{n}</color>" : n;
                }
            }
            try
            {
                switch (tab)
                {
                    case "Mods": ModsPage(); break;
                    case "Startup": StartupPage(); break;
                    case "Loader": LoaderPage(); break;
                    default: AboutPage(); break;
                }
            }
            catch (Exception e) { Plugin.L.LogWarning("settings: " + e); Label(rows.transform, "Something went wrong: " + e.Message, 0.05f, 0.3f, 0.95f, 0.5f, 0.6f); }
        }

        // the content area: rows of 0.085 between 0.25 and 0.80, one or two columns
        static void Row(int i, int count, string text, Action press)
        {
            bool two = count > 6;
            int col = two ? i / 6 : 0, row = two ? i % 6 : i;
            float x0 = two ? (col == 0 ? 0.03f : 0.515f) : 0.15f, x1 = two ? (col == 0 ? 0.485f : 0.97f) : 0.85f;
            float y0 = 0.17f + row * 0.1f;
            Button(rows.transform, text, x0, y0, x1, y0 + 0.088f, press);
        }
        static void Note(string text) => Label(rows.transform, text, 0.04f, 0.79f, 0.96f, 0.86f, 0.6f);
        static string OnOff(bool on) => on ? "<color=#8f8>On</color>" : "<color=#f88>Off</color>";

        // ------------------------------------------------------------------------------------------- Mods

        sealed class Mod { public string Name, Entry; public bool Off, PatcherOff; }

        static string Files => Directory.GetParent(Paths.BepInExRootPath).FullName;
        static string OffRoot => Path.Combine(Files, "condiment_off");
        static string Bridge => "/sdcard/Android/obb/" + Application.identifier + "/condiment";
        static string GameOff => Path.Combine(Bridge, "game_off.txt");

        static HashSet<string> ReadList(string path)
        {
            var s = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            try { if (File.Exists(path)) foreach (var l in File.ReadAllLines(path)) if (l.Trim().Length > 0) s.Add(l.Trim()); } catch { }
            return s;
        }

        // a top-level entry of BepInEx/plugins ("TubeKit" or "x.dll"), from a path under files/
        static string EntryOf(string rel)
        {
            const string P = "BepInEx/plugins/";
            if (!rel.StartsWith(P, StringComparison.OrdinalIgnoreCase)) return null;
            var rest = rel.Substring(P.Length);
            int slash = rest.IndexOf('/');
            return slash < 0 ? rest : rest.Substring(0, slash);
        }

        static List<Mod> Mods()
        {
            var gameOff = ReadList(GameOff);
            var patcherOff = ReadList(Path.Combine(Bridge, "off.txt"));
            var offEntries = new HashSet<string>(gameOff.Select(EntryOf).Where(e => e != null), StringComparer.OrdinalIgnoreCase);
            var patcherEntries = new HashSet<string>(patcherOff.Select(EntryOf).Where(e => e != null), StringComparer.OrdinalIgnoreCase);
            var entries = new SortedSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var root in new[] { Paths.PluginPath, Path.Combine(OffRoot, "BepInEx", "plugins") })
            {
                if (!Directory.Exists(root)) continue;
                foreach (var d in Directory.GetDirectories(root)) entries.Add(Path.GetFileName(d));
                foreach (var f in Directory.GetFiles(root, "*.dll")) entries.Add(Path.GetFileName(f));
            }
            string mine = Path.GetFileName(typeof(MenuSettings).Assembly.Location);
            entries.Remove(mine);

            // names: the plugins' own, the RETUBED mods' own, else the folder's
            var names = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            try
            {
                foreach (var p in IL2CPPChainloader.Instance.Plugins.Values)
                {
                    var rel = Rel(p.Location); var e = rel == null ? null : EntryOf(rel);
                    if (e != null && !names.ContainsKey(e)) names[e] = p.Metadata.Name;
                }
            }
            catch { }
            if (AppDomain.CurrentDomain.GetData("condiment.rt.files") is string[] rt)
                foreach (var line in rt)
                {
                    var parts = line.Split('\t'); if (parts.Length < 2) continue;
                    var rel = Rel(parts[1]); var e = rel == null ? null : EntryOf(rel);
                    if (e != null) names[e] = parts[0];
                }
            var list = new List<Mod>();
            foreach (var e in entries)
            {
                string n = names.TryGetValue(e, out var v) ? v : Path.GetFileNameWithoutExtension(e).Replace('_', ' ');
                list.Add(new Mod { Name = n, Entry = e, Off = offEntries.Contains(e), PatcherOff = patcherEntries.Contains(e) });
            }
            return list;
        }

        static string Rel(string full)
        {
            if (string.IsNullOrEmpty(full)) return null;
            var f = Files.TrimEnd('/') + "/";
            if (full.StartsWith(f)) return full.Substring(f.Length).Replace('\\', '/');
            var o = OffRoot.TrimEnd('/') + "/";
            if (full.StartsWith(o)) return full.Substring(o.Length).Replace('\\', '/');
            return null;
        }

        // every file of an entry, as paths under files/, wherever it is now (in the game or kept out)
        static IEnumerable<string> FilesOf(string entry)
        {
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var root in new[] { Files, OffRoot })
            {
                var p = Path.Combine(root, "BepInEx", "plugins", entry);
                if (File.Exists(p)) seen.Add("BepInEx/plugins/" + entry);
                else if (Directory.Exists(p))
                    foreach (var f in Directory.GetFiles(p, "*", SearchOption.AllDirectories))
                        seen.Add(f.Substring(root.TrimEnd('/').Length + 1).Replace('\\', '/'));
            }
            return seen;
        }

        static void SetOff(Mod mod, bool off)
        {
            var list = ReadList(GameOff);
            foreach (var f in FilesOf(mod.Entry)) { if (off) list.Add(f); else list.Remove(f); }
            Directory.CreateDirectory(Bridge);
            File.WriteAllLines(GameOff, list.OrderBy(x => x));
            Plugin.L.LogInfo($"settings: {mod.Name} {(off ? "off" : "on")} from the next start ({list.Count} file(s) on the game's off list)");
        }

        static void ModsPage()
        {
            var mods = Mods();
            if (mods.Count == 0) { Label(rows.transform, "No mods installed.", 0.05f, 0.4f, 0.95f, 0.5f, 0.8f); return; }
            int shown = System.Math.Min(mods.Count, 12);
            for (int i = 0; i < shown; i++)
            {
                var m = mods[i];
                string state = m.PatcherOff ? "<color=#f88>Off</color> <size=70%>(patcher)</size>" : OnOff(!m.Off);
                Row(i, shown, $"{m.Name}: {state}", m.PatcherOff ? (Action)null : () => { SetOff(m, !m.Off); Show("Mods"); });
            }
            Note(mods.Count > 12 ? $"{mods.Count - 12} more in the patcher. Changes apply when the game restarts."
                                 : "Changes apply when the game restarts.");
        }

        // ------------------------------------------------------------------------------------------- Startup / Loader

        static Type cfg;
        static bool Bool(string key, bool def)
        {
            cfg ??= Type.GetType("H3Mod.Cfg, H3Mod.Host");
            var m = cfg?.GetMethod("Bool", new[] { typeof(string), typeof(bool) });
            return m != null ? (bool)m.Invoke(null, new object[] { key, def }) : def;
        }
        static int Int(string key, int def)
        {
            cfg ??= Type.GetType("H3Mod.Cfg, H3Mod.Host");
            var m = cfg?.GetMethod("Int", new[] { typeof(string), typeof(int) });
            return m != null ? (int)m.Invoke(null, new object[] { key, def }) : def;
        }
        static void Set(string key, bool v) { cfg ??= Type.GetType("H3Mod.Cfg, H3Mod.Host"); cfg?.GetMethod("Set", new[] { typeof(string), typeof(bool) })?.Invoke(null, new object[] { key, v }); }
        static void Set(string key, float v) { cfg ??= Type.GetType("H3Mod.Cfg, H3Mod.Host"); cfg?.GetMethod("Set", new[] { typeof(string), typeof(float) })?.Invoke(null, new object[] { key, v }); }

        static void Toggle(int i, int count, string label, string key, bool def, string page)
        {
            bool v = Bool(key, def);
            Row(i, count, $"{label}: {OnOff(v)}", () => { Set(key, !v); Show(page); });
        }

        static void StartupPage()
        {
            Toggle(0, 3, "Startup panel", "startup.panel", true, "Startup");
            Toggle(1, 3, "Plugin counts on the menu", "startup.counts", true, "Startup");
            Toggle(2, 3, "Condiment logo at startup", "startup.logo", true, "Startup");
            Note("These apply the next time the game starts.");
        }

        public static bool MenuLogoOn => Bool("menu.logo", true);

        static void LoaderPage()
        {
            int hand = Int("hotkeys.modifier_hand", 0);
            string hn = hand == 0 ? "Left stick" : hand == 1 ? "Right stick" : "None";
            Row(0, 3, $"Hotkey modifier: <color=#f6c531>{hn}</color>", () => { Set("hotkeys.modifier_hand", hand == 0 ? 1f : hand == 1 ? -1f : 0f); Show("Loader"); });
            string safe = Path.Combine(Bridge, "safe_mode");
            bool s = File.Exists(safe);
            Row(1, 3, $"Safe mode next start: {OnOff(s)}", () =>
            {
                try { if (s) File.Delete(safe); else { Directory.CreateDirectory(Bridge); File.WriteAllText(safe, "from the main menu\n"); } } catch (Exception e) { Plugin.L.LogWarning("settings: " + e.Message); }
                Show("Loader");
            });
            Toggle(2, 3, "Condiment logo on this menu", "menu.logo", true, "Loader");
            Note("Safe mode starts the game once with no mods. The rest apply at the next start.");
        }

        // ------------------------------------------------------------------------------------------- About

        static void AboutPage()
        {
            string ver = "?";
            try { ver = Type.GetType("H3Mod.Game, H3Mod.Host")?.GetProperty("Version")?.GetValue(null) as string ?? "?"; } catch { }
            int plugins = 0; try { plugins = IL2CPPChainloader.Instance.Plugins.Count; } catch { }
            int rt = (AppDomain.CurrentDomain.GetData("condiment.rt.mods") as string[])?.Length ?? 0;
            string bep = typeof(Paths).Assembly.GetName().Version?.ToString(3) ?? "?";

            // the logo, the version under it
            var logo = AboutLogo();
            if (logo != null) Picture(rows.transform, logo, 0.2f, 0.135f, 0.8f, 0.355f, Color.white);
            else Label(rows.transform, "<b>CONDIMENT</b>", 0.2f, 0.135f, 0.8f, 0.355f, 1.2f);
            Label(rows.transform, $"v{ver}", 0.2f, 0.36f, 0.8f, 0.41f, 0.55f);
            Picture(rows.transform, null, 0.12f, 0.425f, 0.88f, 0.43f, new Color(1, 1, 1, 0.25f));   // a line

            // the details: names on the left, values on the right
            (string, string)[] info =
            {
                ("Game", Application.version),
                ("Unity", Application.unityVersion),
                ("BepInEx", bep),
                ("Plugins loaded", plugins.ToString()),
                ("RETUBED mods", rt.ToString()),
            };
            for (int i = 0; i < info.Length; i++)
            {
                float y0 = 0.45f + i * 0.06f;
                var k = Label(rows.transform, $"<color=#9a9ab0>{info[i].Item1}</color>", 0.14f, y0, 0.5f, y0 + 0.055f, 0.5f);
                var v = Label(rows.transform, info[i].Item2, 0.52f, y0, 0.86f, y0 + 0.055f, 0.5f);
                k.GetComponent<TMP_Text>().alignment = TextAlignmentOptions.Right;
                v.GetComponent<TMP_Text>().alignment = TextAlignmentOptions.Left;
            }
            Picture(rows.transform, null, 0.12f, 0.765f, 0.88f, 0.77f, new Color(1, 1, 1, 0.25f));
            Label(rows.transform, "A modloader for H3VR2 on Quest\n<color=#f6c531>github.com/cyclone018/Condiment-Standalone</color>", 0.05f, 0.78f, 0.95f, 0.87f, 0.45f);
        }

        static GameObject Picture(Transform parent, Sprite sp, float x0, float y0, float x1, float y1, Color color)
        {
            var go = new GameObject("Condiment picture");
            go.layer = parent.gameObject.layer;
            var rt = go.AddComponent<RectTransform>();
            go.transform.SetParent(parent, false);
            var img = go.AddComponent<UnityEngine.UI.Image>();
            img.sprite = sp; img.color = color; img.raycastTarget = false; img.preserveAspect = sp != null;
            Fill(rt, x0, y0, x1, y1);
            return go;
        }

        // ------------------------------------------------------------------------------------------- parts

        static GameObject Button(Transform parent, string text, float x0, float y0, float x1, float y1, Action press)
        {
            var go = UnityEngine.Object.Instantiate(buttonTemplate, parent, false);
            go.name = "Condiment button";
            Wire(go, press);
            var t = go.GetComponentInChildren<TMP_Text>(true);
            if (t != null)
            {
                foreach (var f in t.GetComponents<UnityEngine.UI.ContentSizeFitter>()) UnityEngine.Object.DestroyImmediate(f);
                Fill(t.rectTransform, 0.04f, 0.05f, 0.96f, 0.95f);
                t.text = text; t.richText = true; t.enableWordWrapping = false;
                float max = t.fontSize > 0 ? t.fontSize : 36;
                t.enableAutoSizing = true; t.fontSizeMin = 6; t.fontSizeMax = max;
            }
            foreach (var g in go.GetComponentsInChildren<UnityEngine.UI.LayoutGroup>(true)) g.enabled = false;
            Fill(go.GetComponent<RectTransform>(), x0, y0, x1, y1);
            go.SetActive(true);
            if (press == null) foreach (var rb in go.GetComponentsInChildren<ReactiveButton>(true)) rb.enabled = false;
            return go;
        }

        static GameObject Label(Transform parent, string text, float x0, float y0, float x1, float y1, float scale)
        {
            var go = UnityEngine.Object.Instantiate(labelTemplate, parent, false);
            go.name = "Condiment label";
            var t = go.GetComponent<TMP_Text>() ?? go.GetComponentInChildren<TMP_Text>(true);
            foreach (var f in go.GetComponents<UnityEngine.UI.ContentSizeFitter>()) UnityEngine.Object.DestroyImmediate(f);
            Fill(go.GetComponent<RectTransform>(), x0, y0, x1, y1);
            if (t != null)
            {
                t.text = text; t.richText = true; t.enableWordWrapping = true;
                t.alignment = TextAlignmentOptions.Center;
                t.enableAutoSizing = true; t.fontSizeMin = 10; t.fontSizeMax = 44 * scale;
            }
            go.SetActive(true);
            return go;
        }

        static void Wire(GameObject go, Action press)
        {
            foreach (var b in go.GetComponentsInChildren<UnityEngine.UI.Button>(true)) b.onClick = new UnityEngine.UI.Button.ButtonClickedEvent();
            foreach (var rb in go.GetComponentsInChildren<ReactiveButton>(true))
            {
                rb.OnClick = new UnityEvent();
                if (press != null)
                    rb.OnClick.AddListener((UnityAction)(Action)(() =>
                    {
                        try { press(); } catch (Exception e) { Plugin.L.LogWarning("settings: " + e); }
                    }));
            }
        }

        static void Unlocalize(GameObject go)
        {
            foreach (var c in go.GetComponentsInChildren<Component>(true))
            {
                if (c == null) continue;
                string n = c.GetIl2CppType().Name;
                if (n.IndexOf("Locali", StringComparison.OrdinalIgnoreCase) >= 0 || n == "TranslatedText" || n == "LongPressButton" || n == "UIButtonSquishHelper")
                    UnityEngine.Object.DestroyImmediate(c);
            }
        }

        static void Fill(RectTransform rt, float x0, float y0, float x1, float y1)
        {
            if (rt == null) return;
            rt.anchorMin = new Vector2(x0, 1 - y1);
            rt.anchorMax = new Vector2(x1, 1 - y0);
            rt.pivot = new Vector2(0.5f, 0.5f);
            rt.offsetMin = Vector2.zero;
            rt.offsetMax = Vector2.zero;
            rt.localRotation = Quaternion.identity;
            rt.localScale = Vector3.one;
            var p = rt.anchoredPosition3D; rt.anchoredPosition3D = new Vector3(p.x, p.y, 0);
        }
    }
}
