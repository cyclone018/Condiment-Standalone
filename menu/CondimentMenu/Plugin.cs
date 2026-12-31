// Condiment's own part of the main menu, built into the loader (every patch has it):
//   the Condiment logo under the game's logo (MenuLogo), and the settings button and page beside the trash button
//   (MenuSettings). Built against the game's wrappers like any plugin; menu/prebuilt/CondimentMenu.dll is the copy
//   official builds pack, where there are no wrappers to build it with (build.sh refreshes it when it can).
using System;
using BepInEx;
using BepInEx.Logging;
using BepInEx.Unity.IL2CPP;
using UnityEngine;

namespace CondimentMenu
{
    [BepInPlugin(Guid, "Condiment", "1.0.0")]
    public class Plugin : BasePlugin
    {
        public const string Guid = "condiment.menu";
        internal static ManualLogSource L;

        public override void Load()
        {
            L = Log;
            AddComponent<MenuTicker>();
        }
    }

    public class MenuTicker : MonoBehaviour
    {
        public MenuTicker(IntPtr p) : base(p) { }
        float next;

        void Update()
        {
            float now = Time.unscaledTime;
            if (now < next) return;
            next = now + 1f;
            try { MenuLogo.Tick(); } catch (Exception e) { Plugin.L.LogWarning("menu logo: " + e.Message); }
            try { MenuSettings.Tick(); } catch (Exception e) { Plugin.L.LogWarning("settings: " + e.Message); }
        }
    }
}
