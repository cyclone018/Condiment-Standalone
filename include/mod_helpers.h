// Helpers for native mods (C++): #include "mod_helpers.h". build.sh passes -Iinclude.
#pragma once
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "h3mod.h"

static const H3ModAPI* A = nullptr;

#define FIND(cls, name, argc) A->find_method(cls, name, argc)
#define PTR(cls, name, argc) A->method_ptr(FIND(cls, name, argc))
#define CLS(ns, name) A->find_class("Footlong", ns, name)

template <class T> static inline T& field(void* obj, int off) { return *(T*)((char*)obj + off); }

// Hotkeys: hold the modifier (default: click-and-hold LEFT thumbstick) and press a button.
//   hotkeys.modifier_hand = 0 (left stick click), 1 (right stick click), -1 (no modifier)
// The in-game "Mods" menu needs loader API v2.
static inline bool has_menu() { return A && A->version >= 2; }

static inline bool hotkey(int key, int hand) {
    static int mod_hand = -2;
    if (mod_hand == -2 || (rand() & 255) == 0) {   // re-read occasionally (config is live)
        float m = A->cfg_float("hotkeys.modifier_hand", 0);  // 0 = left, 1 = right, -1 = none
        mod_hand = (int)m;
    }
    if (mod_hand >= 0 && !A->button(H3_STICK_BUTTON, mod_hand)) return false;
    return A->button_down(key, hand);
}

// Toggle a bool config key and buzz the controller.
static inline bool toggle(const char* key, int hand, const char* label) {
    bool v = !A->cfg_bool(key, false);
    A->cfg_set_bool(key, v);
    char msg[128];
    snprintf(msg, sizeof msg, "%s: %s", label, v ? "ON" : "OFF");
    A->notify(hand, msg);
    return v;
}
