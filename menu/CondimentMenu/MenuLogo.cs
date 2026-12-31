// The Condiment logo under the game's own logo on the main menu.
using System;
using System.IO;
using Il2CppFootlong;
using UnityEngine;

namespace CondimentMenu
{
    static class MenuLogo
    {
        static GameObject placed;
        static Sprite sprite;

        internal static Sprite Load()
        {
            if (sprite != null) return sprite;
            using var s = typeof(MenuLogo).Assembly.GetManifestResourceStream("condiment-menu-logo.png");
            if (s == null) { Plugin.L.LogWarning("menu logo: picture missing"); return null; }
            var ms = new MemoryStream(); s.CopyTo(ms);
            var tex = new Texture2D(2, 2, TextureFormat.RGBA32, true);
            if (!ImageConversion.LoadImage(tex, ms.ToArray())) return null;
            tex.wrapMode = TextureWrapMode.Clamp; tex.filterMode = FilterMode.Trilinear; tex.anisoLevel = 4;
            tex.hideFlags = HideFlags.DontUnloadUnusedAsset;
            sprite = Sprite.Create(tex, new Rect(0, 0, tex.width, tex.height), new Vector2(0.5f, 0.5f), tex.width);   // 1 unit wide
            sprite.hideFlags = HideFlags.DontUnloadUnusedAsset;
            return sprite;
        }

        public static void Tick()
        {
            if (placed != null) return;
            if (!MenuSettings.MenuLogoOn) return;
            var menu = UnityEngine.Object.FindObjectOfType<MainMenuController>();
            if (menu == null) return;
            var logo = menu.logo;
            if (logo == null || !logo.activeInHierarchy) logo = menu.logo2;
            if (logo == null || !logo.activeInHierarchy) return;
            var lrt = logo.GetComponent<RectTransform>();
            var sp = Load(); if (sp == null || lrt == null) { placed = new GameObject("none"); return; }
            var r = lrt.rect;
            if (r.width <= 0 || r.height <= 0) return;

            // a picture of our own on the game's logo (it scales in with it), under it
            var go = new GameObject("Condiment logo");
            var rt = go.AddComponent<RectTransform>();
            go.transform.SetParent(logo.transform, false);
            go.layer = logo.layer;
            var img = go.AddComponent<UnityEngine.UI.Image>();
            img.sprite = sp; img.preserveAspect = true; img.raycastTarget = false;
            float w = r.width * 0.38f, h = w * sp.rect.height / sp.rect.width;
            rt.anchorMin = rt.anchorMax = rt.pivot = new Vector2(0.5f, 0.5f);
            rt.sizeDelta = new Vector2(w, h);
            // the game's picture has empty space at its bottom: ours goes in the gap above the save slots
            rt.anchoredPosition = new Vector2(r.center.x, r.yMin + r.height * 0.016f - h / 2);   // its top just under "Hand Grenades"
            placed = go;
            Plugin.L.LogInfo($"menu logo: placed under {logo.name} ({r.width:0}x{r.height:0}), {w:0}x{h:0}");
        }
    }
}
