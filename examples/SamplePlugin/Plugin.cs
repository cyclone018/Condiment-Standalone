// A small plugin showing the pieces most mods need:
//   - a Harmony patch on game code (every shot fired)
//   - the loader's config.ini + in-game Mods menu (H3Mod.Cfg / H3Mod.Menu)
//   - a per-frame callback with a controller hotkey (H3Mod.Game.OnFrame / H3Mod.Controls)
//   - an injected MonoBehaviour (a C# component living inside the IL2CPP game)
using System;
using BepInEx;
using BepInEx.Unity.IL2CPP;
using H3Mod;
using HarmonyLib;
using Il2CppFootlong;
using Il2CppFootlong.FirearmModules;

namespace SamplePlugin;

[BepInPlugin("example.sample", "Sample", "1.0.0")]
public class Plugin : H3Plugin {
    protected override string Key => "sample";   // config.ini keys start with "sample."; "sample.load = false" disables it
    internal static Plugin I;
    internal static int Shots;

    protected override void Init() {
        I = this;
        // Shown in the game's settings app, "Mods" tab, under a "Sample" heading. Values live in config.ini.
        Menu.Toggle("Log every shot", "sample.log_shots", true);
        Menu.Slider("Heartbeat seconds", "sample.heartbeat", 5, 120, 30);
        Menu.Button("Reset shot count", "Reset", () => Shots = 0);

        // Patch(type, method, prefix/postfix names): every overload, logged if the game renamed it.
        Patch(typeof(FirearmBase), nameof(FirearmBase.Fire), postfix: nameof(AfterFire));

        // Hold the hotkey modifier (left stick click by default) and press B on the right controller.
        Game.OnFrame(() => {
            if (Controls.Hotkey(H3Mod.Key.Secondary, Hand.Right)) Controls.Notify(Hand.Right, $"{Shots} shot(s)");
        });

        AddComponent<Heartbeat>();   // registers the type in IL2CPP and adds it to a persistent GameObject
        Log.LogInfo("loaded");
    }

    static void AfterFire(FirearmBase __instance) {
        Shots++;
        if (Cfg.Bool("sample.log_shots", true)) I.Log.LogInfo($"shot #{Shots} from {__instance.gameObject.name}");
    }
}

// Unity calls Update() every frame. IL2CPP-injected types need this IntPtr constructor.
public class Heartbeat : UnityEngine.MonoBehaviour {
    public Heartbeat(IntPtr ptr) : base(ptr) { }
    float _next = 10f;
    void Update() {
        float now = UnityEngine.Time.realtimeSinceStartup;
        if (now < _next) return;
        _next = now + Cfg.Float("sample.heartbeat", 30);
        Plugin.I.Log.LogInfo($"heartbeat: {now:F0} s, {Plugin.Shots} shot(s), scene {UnityEngine.SceneManagement.SceneManager.GetActiveScene().name}");
    }
}
