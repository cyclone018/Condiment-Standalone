// Helpers that need the game's wrappers, so they're compiled into each plugin rather than into H3Mod.Host.dll
// (which is built without any game files). The SamplePlugin .csproj includes this file.
//
// UnityX: component lookups through Unity's non-generic (System.Type) methods. The wrappers' generic
// versions (GetComponent<T>, Instantiate<T>, ...) fail on this game with "not a generic method
// definition", so plugins should use these instead.
using Il2CppInterop.Runtime;
using Il2CppInterop.Runtime.InteropTypes;
using UnityEngine;

namespace H3Mod {
    public static class UnityX {
        public static T Comp<T>(this GameObject go) where T : Il2CppObjectBase =>
            go.GetComponent(Il2CppType.Of<T>())?.TryCast<T>();
        public static T Comp<T>(this Component c) where T : Il2CppObjectBase => c.gameObject.Comp<T>();
        public static T CompInChildren<T>(this GameObject go, bool includeInactive = false) where T : Il2CppObjectBase =>
            go.GetComponentInChildren(Il2CppType.Of<T>(), includeInactive)?.TryCast<T>();
        // GetComponentsInternal(type, useSearchTypeAsArrayReturnType, recursive, includeInactive, reverse, resultList)
        public static T[] Comps<T>(this GameObject go) where T : Il2CppObjectBase =>
            Cast<T>(go.GetComponentsInternal(Il2CppType.Of<T>(), false, false, true, false, null));
        public static T[] CompsInChildren<T>(this GameObject go, bool includeInactive = false) where T : Il2CppObjectBase =>
            Cast<T>(go.GetComponentsInternal(Il2CppType.Of<T>(), false, true, includeInactive, false, null));
        public static T Clone<T>(T original, Transform parent, bool worldSpace = false) where T : Object =>
            Object.Instantiate(original.Cast<Object>(), parent, worldSpace).Cast<T>();

        static T[] Cast<T>(Il2CppSystem.Array arr) where T : Il2CppObjectBase {
            if (arr == null) return System.Array.Empty<T>();
            var a = new Il2CppInterop.Runtime.InteropTypes.Arrays.Il2CppReferenceArray<Component>(arr.Pointer);
            var r = new T[a.Length];
            for (int i = 0; i < a.Length; i++) r[i] = a[i]?.TryCast<T>();
            return r;
        }
    }

    public static class GameX {
        /// <summary>The game's InteractionHand for a hand (null until the hands exist).</summary>
        public static Il2CppFootlong.InteractionHand Hand(Hand h) {
            System.IntPtr p = Game.HandPtr(h);
            return p == System.IntPtr.Zero ? null : new Il2CppFootlong.InteractionHand(p);
        }
    }
}
