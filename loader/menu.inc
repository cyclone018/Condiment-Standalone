// ------------------------------------------------------------ mods menu ---
// Adds a "Mods" tab to the game's own settings app (VendOS ConfiguR), using the
// game's native toggles / sliders / buttons. Entries are registered by mods via
// H3ModAPI::menu_* and are bound directly to config.ini keys.
//
// How it plugs in:
//  * ConfiguR.Opened() builds one tab button per Settings.settingsCatogories
//    entry (first open only). We add a "Mods" category for the duration of that
//    call and remove it right after, so nothing else in the game ever sees it.
//  * Opened() then fills _inputs (tab key -> List<InputData>) and calls
//    DoInitialize(), which creates the widgets. We add _inputs["h3mods"] there.
//  * Each widget's Func<float>/Action<float> is a real delegate whose method
//    descriptor is a copy of a game lambda's, pointing at our C callbacks; the
//    copy is per entry, so the callback knows which entry fired.

enum MenuKind { MK_TOGGLE, MK_SLIDER, MK_CHOICE, MK_BUTTON };
struct MenuEntry {
    unsigned char mi_get[0x58];    // fake MethodInfo for Func<float>   (must be first)
    unsigned char mi_set[0x58];    // fake MethodInfo for Action<float>
    MenuKind kind;
    std::string label, key, button_text;
    float def = 0, min = 0, max = 1;
    std::vector<float> values;
    std::vector<std::string> labels;
    void (*cb)() = nullptr;
};
static std::vector<MenuEntry*> g_menu;
static const char* MENU_TAB_KEY = "h3mods";
static const char* MENU_TAB_NAME = "Mods";

static MenuEntry* entry_from_get(const MethodInfo* mi) { return (MenuEntry*)((char*)mi - offsetof(MenuEntry, mi_get)); }
static MenuEntry* entry_from_set(const MethodInfo* mi) { return (MenuEntry*)((char*)mi - offsetof(MenuEntry, mi_set)); }

static float menu_get(void*, const MethodInfo* mi) {
    MenuEntry* e = entry_from_get(mi);
    switch (e->kind) {
    case MK_TOGGLE: return api_cfg_bool(e->key.c_str(), e->def != 0) ? 1.f : 0.f;
    case MK_SLIDER: return api_cfg_float(e->key.c_str(), e->def);
    case MK_CHOICE: {
        float v = api_cfg_float(e->key.c_str(), e->def);
        int best = 0;
        for (int i = 1; i < (int)e->values.size(); i++)
            if (fabsf(e->values[i] - v) < fabsf(e->values[best] - v)) best = i;
        return (float)best;
    }
    default: return e->def;   // buttons: last toggled state
    }
}
static void menu_set(void*, float v, const MethodInfo* mi) {
    MenuEntry* e = entry_from_set(mi);
    switch (e->kind) {
    case MK_TOGGLE: api_cfg_set_bool(e->key.c_str(), v > 0.5f); LOG("menu: %s = %s", e->key.c_str(), v > 0.5f ? "true" : "false"); break;
    case MK_SLIDER: {
        float r = roundf(v * 100.f) / 100.f;
        api_cfg_set_float(e->key.c_str(), r); break;
    }
    case MK_CHOICE: {
        int i = (int)lroundf(v);
        if (i < 0) i = 0;
        if (i >= (int)e->values.size()) i = (int)e->values.size() - 1;
        api_cfg_set_float(e->key.c_str(), e->values[i]);
        LOG("menu: %s = %g", e->key.c_str(), e->values[i]); break;
    }
    case MK_BUTTON: e->def = v; LOG("menu: button %s", e->label.c_str()); if (e->cb) e->cb(); break;
    }
}

static MenuEntry* menu_add(MenuKind k, const char* label) {
    auto* e = new MenuEntry();
    e->kind = k; e->label = label ? label : "?";
    g_menu.push_back(e);
    return e;
}
static void api_menu_toggle(const char* label, const char* key, bool def) {
    auto* e = menu_add(MK_TOGGLE, label); e->key = key; e->def = def ? 1.f : 0.f;
}
static void api_menu_slider(const char* label, const char* key, float min, float max, float def) {
    auto* e = menu_add(MK_SLIDER, label); e->key = key; e->min = min; e->max = max; e->def = def;
}
static void api_menu_choice(const char* label, const char* key, const float* values,
                            const char* const* labels, int n, float def) {
    auto* e = menu_add(MK_CHOICE, label); e->key = key; e->def = def;
    for (int i = 0; i < n; i++) {
        e->values.push_back(values[i]);
        char b[32]; snprintf(b, sizeof b, "%g", values[i]);
        e->labels.push_back(labels && labels[i] ? labels[i] : b);
    }
}
static void api_menu_button(const char* label, const char* button_text, void (*cb)()) {
    auto* e = menu_add(MK_BUTTON, label); e->button_text = button_text ? button_text : "Go"; e->cb = cb;
}

// --- il2cpp plumbing -------------------------------------------------------
static Il2CppClass* k_ConfiguR = nullptr;
static Il2CppClass* k_InputData = nullptr;
static Il2CppClass* k_Category = nullptr;
static Il2CppClass* k_FuncFloat = nullptr;
static Il2CppClass* k_ActionFloat = nullptr;
static const MethodInfo* mi_lambda_get = nullptr;   // ConfiguR.<>c.<Opened>b__30_2 : float()
static const MethodInfo* mi_lambda_set = nullptr;   // ConfiguR.<>c.<Opened>b__30_3 : void(float)
static int off_inputs = -1, off_initstate = -1;
static int off_settings_cats = -1;                  // Settings.settingsCatogories
static int off_list_items = -1, off_list_size = -1;
static void* g_settings = nullptr;                  // Footlong.Settings instance

static void wb(void* obj, int off, void* val) {
    p_il2cpp_gc_wbarrier_set_field(obj, (void**)((char*)obj + off), val);
}
static void* call0(void* obj, const char* name) {   // obj.name() via its own class
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(p_il2cpp_object_get_class(obj), name, 0);
    if (!m || !api_method_ptr(m)) return nullptr;
    return ((void* (*)(void*, const MethodInfo*))api_method_ptr(m))(obj, m);
}
static bool call1(void* obj, const char* name, void* arg) {
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(p_il2cpp_object_get_class(obj), name, 1);
    if (!m || !api_method_ptr(m)) return false;
    ((void (*)(void*, void*, const MethodInfo*))api_method_ptr(m))(obj, arg, m);
    return true;
}
static void* dict_try_get(void* dict, void* key) {
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(p_il2cpp_object_get_class(dict), "TryGetValue", 2);
    if (!m || !api_method_ptr(m)) return nullptr;
    void* out = nullptr;
    bool ok = ((bool (*)(void*, void*, void**, const MethodInfo*))api_method_ptr(m))(dict, key, &out, m);
    return ok ? out : nullptr;
}
static bool dict_add(void* dict, void* key, void* val) {
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(p_il2cpp_object_get_class(dict), "Add", 2);
    if (!m || !api_method_ptr(m)) return false;
    ((void (*)(void*, void*, void*, const MethodInfo*))api_method_ptr(m))(dict, key, val, m);
    return true;
}
static bool list_offsets(void* any_list) {   // List<T> layout, read from a real instance
    if (off_list_items >= 0) return true;
    Il2CppClass* k = p_il2cpp_object_get_class(any_list);
    off_list_items = api_field_offset(k, "_items");
    off_list_size = api_field_offset(k, "_size");
    if (off_list_items < 0 || off_list_size < 0) { off_list_items = -1; LOG("menu: List layout unknown"); return false; }
    return true;
}
static int list_size(void* list) { return *(int*)((char*)list + off_list_size); }
static void* list_get(void* list, int i) {   // reference-type lists only
    char* items = *(char**)((char*)list + off_list_items);
    return items ? *(void**)(items + 0x20 + i * 8) : nullptr;
}
static void* new_obj_ctor(Il2CppClass* k) {
    void* o = p_il2cpp_object_new(k);
    const MethodInfo* m = p_il2cpp_class_get_method_from_name(k, ".ctor", 0);
    if (o && m && api_method_ptr(m)) ((void (*)(void*, const MethodInfo*))api_method_ptr(m))(o, m);
    return o;
}
static void* make_delegate(Il2CppClass* k, void* target, void* fake_mi) {
    const MethodInfo* ctor = p_il2cpp_class_get_method_from_name(k, ".ctor", 2);
    if (!ctor || !api_method_ptr(ctor)) return nullptr;
    void* d = p_il2cpp_object_new(k);
    ((void (*)(void*, void*, void*, const MethodInfo*))api_method_ptr(ctor))(d, target, fake_mi, ctor);
    return d;
}
static void* string_array(const std::vector<std::string>& v) {
    void* s0 = p_il2cpp_string_new("");
    void* arr = p_il2cpp_array_new(p_il2cpp_object_get_class(s0), v.size());
    for (size_t i = 0; i < v.size(); i++)
        p_il2cpp_gc_wbarrier_set_field(arr, (void**)((char*)arr + 0x20 + i * 8), p_il2cpp_string_new(v[i].c_str()));
    return arr;
}

// ConfiguR.InputData layout (struct, 0x38 bytes)
struct InputDataRaw {
    void* name;        // 0x00 string
    int type;          // 0x08 InputType: 0 Toggle, 1 Slider, 2 SliderFixed, 3 Button
    float min, max;    // 0x0C, 0x10
    int _pad;
    void* onChange;    // 0x18 Action<float>
    void* getValue;    // 0x20 Func<float>
    void* labels;      // 0x28 string[]
    void* buttonMsg;   // 0x30 string
};
static_assert(sizeof(InputDataRaw) == 0x38, "InputData layout");

// Find the class of List<InputData> from one of the game's own tabs.
static Il2CppClass* inputs_list_class(void* inputs) {
    if (!g_settings) return nullptr;
    void* cats = *(void**)((char*)g_settings + off_settings_cats);
    if (!cats || !list_offsets(cats)) return nullptr;
    for (int i = 0; i < list_size(cats); i++) {
        void* cat = list_get(cats, i);
        void* key = cat ? *(void**)((char*)cat + 0x18) : nullptr;
        void* l = key ? dict_try_get(inputs, key) : nullptr;
        if (l) return p_il2cpp_object_get_class(l);
    }
    return nullptr;
}

static void build_mods_tab(void* configur) {
    void* inputs = *(void**)((char*)configur + off_inputs);
    if (!inputs || g_menu.empty()) return;
    void* tabkey = p_il2cpp_string_new(MENU_TAB_KEY);
    if (dict_try_get(inputs, tabkey)) return;                      // already there
    Il2CppClass* lk = inputs_list_class(inputs);
    if (!lk) { LOG("menu: could not find the settings list type"); return; }
    void* list = new_obj_ctor(lk);
    void* arr = p_il2cpp_array_new(k_InputData, g_menu.size());
    for (size_t i = 0; i < g_menu.size(); i++) {
        MenuEntry* e = g_menu[i];
        memcpy(e->mi_get, mi_lambda_get, sizeof e->mi_get);
        memcpy(e->mi_set, mi_lambda_set, sizeof e->mi_set);
        ((void**)e->mi_get)[0] = ((void**)e->mi_get)[1] = (void*)menu_get;
        ((void**)e->mi_set)[0] = ((void**)e->mi_set)[1] = (void*)menu_set;
        char* slot = (char*)arr + 0x20 + i * sizeof(InputDataRaw);
        auto* d = (InputDataRaw*)slot;
        // ConfiguR buttons don't call a delegate: they SendMessage(ButtonMessage)
        // to a method by name. So a "button" is a toggle with the same label on
        // both sides; every tap flips it and runs the callback.
        static const int type_of[] = {0, 1, 2, 0};
        d->type = type_of[e->kind];
        d->min = e->kind == MK_CHOICE ? 0 : e->min;
        d->max = e->kind == MK_CHOICE ? (float)(e->values.size() - 1) : e->max;
        p_il2cpp_gc_wbarrier_set_field(arr, &d->name, p_il2cpp_string_new(e->label.c_str()));
        p_il2cpp_gc_wbarrier_set_field(arr, &d->getValue, make_delegate(k_FuncFloat, configur, e->mi_get));
        p_il2cpp_gc_wbarrier_set_field(arr, &d->onChange, make_delegate(k_ActionFloat, configur, e->mi_set));
        // Every type except Button reads Labels: toggles show Labels[0]/[1] for
        // off/on (a null array here crashes the whole settings app).
        if (e->kind == MK_CHOICE) p_il2cpp_gc_wbarrier_set_field(arr, &d->labels, string_array(e->labels));
        if (e->kind == MK_TOGGLE) p_il2cpp_gc_wbarrier_set_field(arr, &d->labels, string_array({"Off", "On"}));
        if (e->kind == MK_BUTTON) p_il2cpp_gc_wbarrier_set_field(arr, &d->labels, string_array({e->button_text, e->button_text}));
        if (e->kind == MK_BUTTON) p_il2cpp_gc_wbarrier_set_field(arr, &d->buttonMsg, p_il2cpp_string_new(e->button_text.c_str()));
    }
    wb(list, off_list_items, arr);
    *(int*)((char*)list + off_list_size) = (int)g_menu.size();
    dict_add(inputs, tabkey, list);
    LOG("menu: Mods tab added (%zu entries)", g_menu.size());
}

static void (*o_Settings_Start)(void*, const MethodInfo*) = nullptr;
static void (*o_Settings_Load)(void*, const MethodInfo*) = nullptr;
static void (*o_Settings_Gen)(void*, const MethodInfo*) = nullptr;
static void h_Settings_Start(void* self, const MethodInfo* mi) { g_settings = self; o_Settings_Start(self, mi); }
static void h_Settings_Load(void* self, const MethodInfo* mi) { g_settings = self; o_Settings_Load(self, mi); }
static void h_Settings_Gen(void* self, const MethodInfo* mi) { g_settings = self; o_Settings_Gen(self, mi); }

static void (*o_Opened)(void*, const MethodInfo*) = nullptr;
static void h_Opened(void* self, const MethodInfo* mi) {
    void* cats = g_settings ? *(void**)((char*)g_settings + off_settings_cats) : nullptr;
    bool first = *(int*)((char*)self + off_initstate) == 0;
    void* cat = nullptr;
    if (first && cats && !g_menu.empty() && list_offsets(cats) && list_size(cats) > 0) {
        cat = p_il2cpp_object_new(k_Category);
        wb(cat, 0x10, p_il2cpp_string_new(MENU_TAB_NAME));        // name
        wb(cat, 0x18, p_il2cpp_string_new(MENU_TAB_KEY));         // key
        wb(cat, 0x20, p_il2cpp_string_new("H3VR2 mods"));         // description
        void* other = list_get(cats, 0);
        void* other_settings = other ? *(void**)((char*)other + 0x30) : nullptr;
        if (other_settings) wb(cat, 0x30, new_obj_ctor(p_il2cpp_object_get_class(other_settings)));
        if (!call1(cats, "Add", cat)) cat = nullptr;
    }
    o_Opened(self, mi);
    if (cat) call1(cats, "Remove", cat);
}

static void* (*o_DoInitialize)(void*, void*, const MethodInfo*) = nullptr;
static void* h_DoInitialize(void* self, void* cb, const MethodInfo* mi) {
    build_mods_tab(self);
    return o_DoInitialize(self, cb, mi);
}

static bool field_class(Il2CppClass* k, const char* field, Il2CppClass** out) {
    FieldInfo* f = p_il2cpp_class_get_field_from_name(k, field);
    if (!f) return false;
    *out = p_il2cpp_class_from_type(p_il2cpp_field_get_type(f));
    return *out != nullptr;
}

static void setup_menu() {
    k_ConfiguR = api_find_class("Footlong", "Footlong.VendOS.ConfiguR", "ConfiguR");
    k_InputData = api_find_class("Footlong", "Footlong.VendOS.ConfiguR", "ConfiguR/InputData");
    Il2CppClass* lambdas = api_find_class("Footlong", "Footlong.VendOS.ConfiguR", "ConfiguR/<>c");
    k_Category = api_find_class("Footlong", "", "SettingsSO/SettingsCategory");
    Il2CppClass* settings = api_find_class("Footlong", "Footlong", "Settings");
    if (!k_ConfiguR || !k_InputData || !lambdas || !k_Category || !settings) { LOG("menu: classes missing, menu disabled"); return; }
    mi_lambda_get = api_find_method(lambdas, "<Opened>b__30_2", 0);
    mi_lambda_set = api_find_method(lambdas, "<Opened>b__30_3", 1);
    bool ok = mi_lambda_get && mi_lambda_set
        && field_class(lambdas, "<>9__30_2", &k_FuncFloat) && field_class(lambdas, "<>9__30_3", &k_ActionFloat);
    off_inputs = api_field_offset(k_ConfiguR, "_inputs");
    off_initstate = api_field_offset(k_ConfiguR, "_initializationState");
    off_settings_cats = api_field_offset(settings, "settingsCatogories");
    if (!ok || off_inputs < 0 || off_initstate < 0 || off_settings_cats < 0
        || p_il2cpp_class_value_size(k_InputData, nullptr) != (int)sizeof(InputDataRaw)) {
        LOG("menu: game layout changed (value size %d), menu disabled", p_il2cpp_class_value_size(k_InputData, nullptr));
        return;
    }
    int cap = api_hook(api_method_ptr(api_find_method(settings, "Start", 0)), (void*)h_Settings_Start, (void**)&o_Settings_Start);
    cap += api_hook(api_method_ptr(api_find_method(settings, "LoadSettings", 0)), (void*)h_Settings_Load, (void**)&o_Settings_Load);
    cap += api_hook(api_method_ptr(api_find_method(settings, "GenerateSettingsDictionary", 0)), (void*)h_Settings_Gen, (void**)&o_Settings_Gen);
    int n = cap > 0;
    n += api_hook(api_method_ptr(api_find_method(k_ConfiguR, "Opened", 0)), (void*)h_Opened, (void**)&o_Opened);
    n += api_hook(api_method_ptr(api_find_method(k_ConfiguR, "DoInitialize", 1)), (void*)h_DoInitialize, (void**)&o_DoInitialize);
    LOG("menu: %d/3 hooks installed", n);
}
