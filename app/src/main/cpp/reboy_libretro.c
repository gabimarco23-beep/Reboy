/*
 * ReBoy : petit « frontal » libretro.
 *
 * Les vrais moteurs (mGBA, SameBoy, melonDS) sont des cœurs libretro compilés en
 * bibliothèques .so. Ce fichier les charge avec dlopen, leur fournit ce dont ils ont besoin
 * (dossiers, options, image, son, touches) et expose le tout à Kotlin via JNI
 * (classe com.reboy.emulator.LibretroBridge).
 *
 * Un seul jeu tourne à la fois : l'état est global. Kotlin protège les appels par un verrou.
 */
#include <jni.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "libretro.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "ReBoyCore"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#define LOGI(...) fprintf(stderr, __VA_ARGS__)
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

/* ------------------------------------------------------------------ */
/* Fonctions du cœur                                                   */
/* ------------------------------------------------------------------ */

typedef struct {
    void *handle;
    char path[1024];
    void (*init)(void);
    void (*deinit)(void);
    unsigned (*api_version)(void);
    void (*get_system_info)(struct retro_system_info *);
    void (*get_system_av_info)(struct retro_system_av_info *);
    void (*set_environment)(retro_environment_t);
    void (*set_video_refresh)(retro_video_refresh_t);
    void (*set_audio_sample)(retro_audio_sample_t);
    void (*set_audio_sample_batch)(retro_audio_sample_batch_t);
    void (*set_input_poll)(retro_input_poll_t);
    void (*set_input_state)(retro_input_state_t);
    void (*set_controller_port_device)(unsigned, unsigned);
    void (*reset)(void);
    void (*run)(void);
    size_t (*serialize_size)(void);
    bool (*serialize)(void *, size_t);
    bool (*unserialize)(const void *, size_t);
    bool (*load_game)(const struct retro_game_info *);
    void (*unload_game)(void);
    void *(*get_memory_data)(unsigned);
    size_t (*get_memory_size)(unsigned);
} Core;

static Core core;
static bool core_initialized = false;
static bool game_loaded = false;

/* ------------------------------------------------------------------ */
/* Options déclarées par le cœur et valeurs choisies par ReBoy         */
/* ------------------------------------------------------------------ */

#define MAX_OPTIONS 256
typedef struct {
    char *key;
    char *default_value;
    char *values; /* valeurs séparées par '|' */
    char *chosen; /* valeur imposée par ReBoy, ou NULL */
} Option;

static Option options[MAX_OPTIONS];
static int option_count = 0;
static bool options_dirty = false;

static char system_dir[1024] = "";
static char save_dir[1024] = "";
static enum retro_pixel_format pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;

static char *dup_str(const char *s) { return s ? strdup(s) : NULL; }

static void clear_options(void) {
    for (int i = 0; i < option_count; i++) {
        free(options[i].key);
        free(options[i].default_value);
        free(options[i].values);
        free(options[i].chosen);
    }
    memset(options, 0, sizeof(options));
    option_count = 0;
}

static Option *find_option(const char *key) {
    for (int i = 0; i < option_count; i++)
        if (strcmp(options[i].key, key) == 0) return &options[i];
    return NULL;
}

static Option *add_option(const char *key) {
    Option *o = find_option(key);
    if (o) return o;
    if (option_count >= MAX_OPTIONS) return NULL;
    o = &options[option_count++];
    o->key = strdup(key);
    return o;
}

/* Ancienne forme : "Description; val1|val2|val3" (la première valeur est celle par défaut). */
static void declare_variables(const struct retro_variable *vars) {
    for (; vars && vars->key; vars++) {
        Option *o = add_option(vars->key);
        if (!o || !vars->value) continue;
        const char *list = strchr(vars->value, ';');
        list = list ? list + 1 : vars->value;
        while (*list == ' ') list++;
        free(o->values);
        o->values = strdup(list);
        free(o->default_value);
        const char *bar = strchr(list, '|');
        size_t n = bar ? (size_t)(bar - list) : strlen(list);
        o->default_value = strndup(list, n);
    }
}

static void declare_values(Option *o, const struct retro_core_option_value *values, const char *def) {
    size_t len = 1;
    for (int i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; i++) len += strlen(values[i].value) + 1;
    char *list = calloc(1, len);
    for (int i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; i++) {
        if (i) strcat(list, "|");
        strcat(list, values[i].value);
    }
    free(o->values);
    o->values = list;
    free(o->default_value);
    o->default_value = dup_str(def ? def : values[0].value);
}

static void declare_v1(const struct retro_core_option_definition *defs) {
    for (; defs && defs->key; defs++) {
        Option *o = add_option(defs->key);
        if (o) declare_values(o, defs->values, defs->default_value);
    }
}

static void declare_v2(const struct retro_core_options_v2 *opts) {
    if (!opts) return;
    for (const struct retro_core_option_v2_definition *d = opts->definitions; d && d->key; d++) {
        Option *o = add_option(d->key);
        if (o) declare_values(o, d->values, d->default_value);
    }
}

/* ------------------------------------------------------------------ */
/* Image                                                               */
/* ------------------------------------------------------------------ */

static uint32_t *frame = NULL; /* ARGB 8888 */
static unsigned frame_w = 0, frame_h = 0;
static size_t frame_cap = 0;

static void video_refresh(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (!data || data == RETRO_HW_FRAME_BUFFER_VALID) return; /* image identique à la précédente */
    size_t need = (size_t)width * height;
    if (need > frame_cap) {
        uint32_t *bigger = realloc(frame, need * sizeof(uint32_t));
        if (!bigger) return;
        frame = bigger;
        frame_cap = need;
    }
    frame_w = width;
    frame_h = height;
    const uint8_t *src = data;
    for (unsigned y = 0; y < height; y++) {
        uint32_t *dst = frame + (size_t)y * width;
        const uint8_t *line = src + (size_t)y * pitch;
        switch (pixel_format) {
        case RETRO_PIXEL_FORMAT_XRGB8888: {
            const uint32_t *p = (const uint32_t *)line;
            for (unsigned x = 0; x < width; x++) dst[x] = 0xFF000000u | (p[x] & 0x00FFFFFFu);
            break;
        }
        case RETRO_PIXEL_FORMAT_RGB565: {
            const uint16_t *p = (const uint16_t *)line;
            for (unsigned x = 0; x < width; x++) {
                uint16_t c = p[x];
                uint32_t r = (c >> 11) & 0x1F, g = (c >> 5) & 0x3F, b = c & 0x1F;
                r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
                dst[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
            break;
        }
        default: { /* 0RGB1555 */
            const uint16_t *p = (const uint16_t *)line;
            for (unsigned x = 0; x < width; x++) {
                uint16_t c = p[x];
                uint32_t r = (c >> 10) & 0x1F, g = (c >> 5) & 0x1F, b = c & 0x1F;
                r = (r << 3) | (r >> 2); g = (g << 3) | (g >> 2); b = (b << 3) | (b >> 2);
                dst[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
            break;
        }
        }
    }
}

/* ------------------------------------------------------------------ */
/* Son : on accumule ce que produit le cœur, puis on le convertit en 48 kHz */
/* ------------------------------------------------------------------ */

#define OUT_RATE 48000.0
static int16_t *audio_in = NULL; /* stéréo entrelacé */
static size_t audio_in_frames = 0, audio_in_cap = 0;
static double audio_rate = 32768.0;
static double resample_pos = 0.0;

static void audio_push(const int16_t *data, size_t frames) {
    if (audio_in_frames + frames > audio_in_cap) {
        size_t cap = (audio_in_frames + frames) * 2;
        if (cap > 1 << 20) { audio_in_frames = 0; return; } /* sécurité : on jette */
        int16_t *bigger = realloc(audio_in, cap * 2 * sizeof(int16_t));
        if (!bigger) return;
        audio_in = bigger;
        audio_in_cap = cap;
    }
    memcpy(audio_in + audio_in_frames * 2, data, frames * 2 * sizeof(int16_t));
    audio_in_frames += frames;
}

static void audio_sample(int16_t left, int16_t right) {
    int16_t s[2] = {left, right};
    audio_push(s, 1);
}

static size_t audio_sample_batch(const int16_t *data, size_t frames) {
    audio_push(data, frames);
    return frames;
}

/* ------------------------------------------------------------------ */
/* Touches et écran tactile                                            */
/* ------------------------------------------------------------------ */

static volatile uint32_t buttons = 0; /* bits RETRO_DEVICE_ID_JOYPAD_* */
static volatile int touch_x = 0, touch_y = 0, touch_down = 0;

static void input_poll(void) {}

static int16_t input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port != 0) return 0;
    switch (device) {
    case RETRO_DEVICE_JOYPAD:
        if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return (int16_t)buttons;
        return (buttons >> id) & 1;
    case RETRO_DEVICE_POINTER:
        if (index != 0) return 0;
        switch (id) {
        case RETRO_DEVICE_ID_POINTER_PRESSED: return touch_down;
        case RETRO_DEVICE_ID_POINTER_COUNT: return touch_down ? 1 : 0;
        case RETRO_DEVICE_ID_POINTER_X:
            return frame_w ? (int16_t)((touch_x * 2 + 1) * 0x7FFF / (int)frame_w - 0x7FFF) : 0;
        case RETRO_DEVICE_ID_POINTER_Y:
            return frame_h ? (int16_t)((touch_y * 2 + 1) * 0x7FFF / (int)frame_h - 0x7FFF) : 0;
        }
        return 0;
    case RETRO_DEVICE_MOUSE:
        if (id == RETRO_DEVICE_ID_MOUSE_LEFT) return touch_down;
        return 0;
    }
    return 0;
}

/* ------------------------------------------------------------------ */
/* Environnement : les questions que le cœur pose au frontal           */
/* ------------------------------------------------------------------ */

static void core_log(enum retro_log_level level, const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
#ifdef __ANDROID__
    int prio = level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_vprint(prio, LOG_TAG, fmt, ap);
#else
    (void)level;
    vfprintf(stderr, fmt, ap);
#endif
    va_end(ap);
}

static bool environment(unsigned cmd, void *data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:
        *(bool *)data = true;
        return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        pixel_format = *(const enum retro_pixel_format *)data;
        return pixel_format <= RETRO_PIXEL_FORMAT_RGB565;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        *(const char **)data = system_dir;
        return true;
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
        *(const char **)data = save_dir;
        return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        ((struct retro_log_callback *)data)->log = core_log;
        return true;
    case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
        return true;
    case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
        *(unsigned *)data = 2;
        return true;
    case RETRO_ENVIRONMENT_SET_VARIABLES:
        declare_variables(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        declare_v1(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL:
        declare_v1(((const struct retro_core_options_intl *)data)->us);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        declare_v2(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL:
        declare_v2(((const struct retro_core_options_v2_intl *)data)->us);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_UPDATE_DISPLAY_CALLBACK:
        return true;
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
        struct retro_variable *var = data;
        Option *o = var->key ? find_option(var->key) : NULL;
        if (!o) return false;
        var->value = o->chosen ? o->chosen : o->default_value;
        return var->value != NULL;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
        *(bool *)data = options_dirty;
        options_dirty = false;
        return true;
    case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
    case RETRO_ENVIRONMENT_SET_GEOMETRY:
    case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:
    case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
    case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
    case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
    case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
    case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
        return true;
    case RETRO_ENVIRONMENT_GET_LANGUAGE:
        *(unsigned *)data = RETRO_LANGUAGE_ENGLISH;
        return true;
    case RETRO_ENVIRONMENT_SET_HW_RENDER:
    case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
        return false; /* rendu logiciel uniquement : ReBoy affiche l'image avec ses propres shaders */
    default:
        return false;
    }
}

/* ------------------------------------------------------------------ */
/* Chargement du cœur                                                  */
/* ------------------------------------------------------------------ */

#define LOAD_SYM(field, name)                                         \
    do {                                                              \
        *(void **)&core.field = dlsym(core.handle, name);             \
        if (!core.field) { LOGE("Symbole manquant : %s", name); return false; } \
    } while (0)

static bool open_core(const char *path) {
    if (core.handle && strcmp(core.path, path) == 0) return true;
    /* On ne ferme jamais un cœur déjà ouvert : beaucoup de cœurs supportent mal dlclose. */
    void *h = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!h) { LOGE("dlopen %s : %s", path, dlerror()); return false; }
    memset(&core, 0, sizeof(core));
    core.handle = h;
    strncpy(core.path, path, sizeof(core.path) - 1);
    LOAD_SYM(init, "retro_init");
    LOAD_SYM(deinit, "retro_deinit");
    LOAD_SYM(api_version, "retro_api_version");
    LOAD_SYM(get_system_info, "retro_get_system_info");
    LOAD_SYM(get_system_av_info, "retro_get_system_av_info");
    LOAD_SYM(set_environment, "retro_set_environment");
    LOAD_SYM(set_video_refresh, "retro_set_video_refresh");
    LOAD_SYM(set_audio_sample, "retro_set_audio_sample");
    LOAD_SYM(set_audio_sample_batch, "retro_set_audio_sample_batch");
    LOAD_SYM(set_input_poll, "retro_set_input_poll");
    LOAD_SYM(set_input_state, "retro_set_input_state");
    LOAD_SYM(set_controller_port_device, "retro_set_controller_port_device");
    LOAD_SYM(reset, "retro_reset");
    LOAD_SYM(run, "retro_run");
    LOAD_SYM(serialize_size, "retro_serialize_size");
    LOAD_SYM(serialize, "retro_serialize");
    LOAD_SYM(unserialize, "retro_unserialize");
    LOAD_SYM(load_game, "retro_load_game");
    LOAD_SYM(unload_game, "retro_unload_game");
    LOAD_SYM(get_memory_data, "retro_get_memory_data");
    LOAD_SYM(get_memory_size, "retro_get_memory_size");
    return true;
}

static void shutdown_core(void) {
    if (game_loaded) { core.unload_game(); game_loaded = false; }
    if (core_initialized) { core.deinit(); core_initialized = false; }
    clear_options();
    audio_in_frames = 0;
    resample_pos = 0;
    buttons = 0;
    touch_down = 0;
    frame_w = frame_h = 0;
}

/* ------------------------------------------------------------------ */
/* JNI                                                                 */
/* ------------------------------------------------------------------ */

#define JNI(name) Java_com_reboy_emulator_LibretroBridge_##name

static void copy_jstring(JNIEnv *env, jstring s, char *out, size_t cap) {
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    strncpy(out, c, cap - 1);
    out[cap - 1] = 0;
    (*env)->ReleaseStringUTFChars(env, s, c);
}

JNIEXPORT jboolean JNICALL JNI(nativeInit)(JNIEnv *env, jclass cls, jstring jpath, jstring jsystem, jstring jsave) {
    (void)cls;
    char path[1024];
    copy_jstring(env, jpath, path, sizeof(path));
    copy_jstring(env, jsystem, system_dir, sizeof(system_dir));
    copy_jstring(env, jsave, save_dir, sizeof(save_dir));
    shutdown_core();
    if (!open_core(path)) return JNI_FALSE;
    if (core.api_version() != RETRO_API_VERSION) { LOGE("Version d'API libretro inattendue"); return JNI_FALSE; }
    pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;
    core.set_environment(environment);
    core.set_video_refresh(video_refresh);
    core.set_audio_sample(audio_sample);
    core.set_audio_sample_batch(audio_sample_batch);
    core.set_input_poll(input_poll);
    core.set_input_state(input_state);
    core.init();
    core_initialized = true;
    return JNI_TRUE;
}

/** { nom, version, extensions, "1" si le cœur veut le chemin du fichier plutôt que son contenu } */
JNIEXPORT jobjectArray JNICALL JNI(nativeSystemInfo)(JNIEnv *env, jclass cls) {
    (void)cls;
    struct retro_system_info info;
    memset(&info, 0, sizeof(info));
    core.get_system_info(&info);
    jobjectArray arr = (*env)->NewObjectArray(env, 4, (*env)->FindClass(env, "java/lang/String"), NULL);
    (*env)->SetObjectArrayElement(env, arr, 0, (*env)->NewStringUTF(env, info.library_name ? info.library_name : ""));
    (*env)->SetObjectArrayElement(env, arr, 1, (*env)->NewStringUTF(env, info.library_version ? info.library_version : ""));
    (*env)->SetObjectArrayElement(env, arr, 2, (*env)->NewStringUTF(env, info.valid_extensions ? info.valid_extensions : ""));
    (*env)->SetObjectArrayElement(env, arr, 3, (*env)->NewStringUTF(env, info.need_fullpath ? "1" : "0"));
    return arr;
}

/** Une entrée par option : "clé \t valeur par défaut \t val1|val2|…" */
JNIEXPORT jobjectArray JNICALL JNI(nativeOptions)(JNIEnv *env, jclass cls) {
    (void)cls;
    jobjectArray arr = (*env)->NewObjectArray(env, option_count, (*env)->FindClass(env, "java/lang/String"), NULL);
    for (int i = 0; i < option_count; i++) {
        const Option *o = &options[i];
        size_t len = strlen(o->key) + (o->default_value ? strlen(o->default_value) : 0) + (o->values ? strlen(o->values) : 0) + 3;
        char *line = malloc(len);
        snprintf(line, len, "%s\t%s\t%s", o->key, o->default_value ? o->default_value : "", o->values ? o->values : "");
        (*env)->SetObjectArrayElement(env, arr, i, (*env)->NewStringUTF(env, line));
        free(line);
    }
    return arr;
}

JNIEXPORT void JNICALL JNI(nativeSetOption)(JNIEnv *env, jclass cls, jstring jkey, jstring jvalue) {
    (void)cls;
    char key[256], value[256];
    copy_jstring(env, jkey, key, sizeof(key));
    copy_jstring(env, jvalue, value, sizeof(value));
    Option *o = add_option(key);
    if (!o) return;
    if (o->chosen && strcmp(o->chosen, value) == 0) return;
    free(o->chosen);
    o->chosen = strdup(value);
    options_dirty = true;
}

static uint8_t *read_file(const char *path, size_t *size) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t *buf = n > 0 ? malloc((size_t)n) : NULL;
    if (buf && fread(buf, 1, (size_t)n, f) != (size_t)n) { free(buf); buf = NULL; }
    fclose(f);
    *size = buf ? (size_t)n : 0;
    return buf;
}

static uint8_t *rom_data = NULL;

/** Charge le jeu. Renvoie { images par seconde, fréquence du son, largeur, hauteur } ou null. */
JNIEXPORT jdoubleArray JNICALL JNI(nativeLoadGame)(JNIEnv *env, jclass cls, jstring jrom) {
    (void)cls;
    if (!core_initialized) return NULL;
    char rom[1024];
    copy_jstring(env, jrom, rom, sizeof(rom));

    struct retro_system_info sys;
    memset(&sys, 0, sizeof(sys));
    core.get_system_info(&sys);

    struct retro_game_info game;
    memset(&game, 0, sizeof(game));
    game.path = rom;
    free(rom_data);
    rom_data = NULL;
    if (!sys.need_fullpath) {
        size_t size = 0;
        rom_data = read_file(rom, &size);
        if (!rom_data) { LOGE("Lecture impossible : %s", rom); return NULL; }
        game.data = rom_data;
        game.size = size;
    }
    if (!core.load_game(&game)) { LOGE("Le cœur refuse le jeu"); return NULL; }
    game_loaded = true;
    core.set_controller_port_device(0, RETRO_DEVICE_JOYPAD);

    struct retro_system_av_info av;
    memset(&av, 0, sizeof(av));
    core.get_system_av_info(&av);
    audio_rate = av.timing.sample_rate > 0 ? av.timing.sample_rate : 32768.0;
    resample_pos = 0;
    audio_in_frames = 0;

    jdouble out[4] = {av.timing.fps > 0 ? av.timing.fps : 60.0, audio_rate, av.geometry.base_width, av.geometry.base_height};
    jdoubleArray arr = (*env)->NewDoubleArray(env, 4);
    (*env)->SetDoubleArrayRegion(env, arr, 0, 4, out);
    return arr;
}

/** Fait avancer le jeu d'une image et copie le résultat (ARGB) dans [pixels] (largeur w, hauteur h). */
JNIEXPORT void JNICALL JNI(nativeRunFrame)(JNIEnv *env, jclass cls, jintArray jpixels, jint w, jint h, jboolean copy) {
    (void)cls;
    if (!game_loaded) return;
    core.run();
    if (!copy || !frame || frame_w == 0) return;
    jint *dst = (*env)->GetPrimitiveArrayCritical(env, jpixels, NULL);
    if (!dst) return;
    unsigned cw = frame_w < (unsigned)w ? frame_w : (unsigned)w;
    unsigned ch = frame_h < (unsigned)h ? frame_h : (unsigned)h;
    for (unsigned y = 0; y < ch; y++) memcpy(dst + (size_t)y * w, frame + (size_t)y * frame_w, cw * sizeof(uint32_t));
    (*env)->ReleasePrimitiveArrayCritical(env, jpixels, dst, 0);
}

/** Son produit depuis le dernier appel, converti en stéréo 48 kHz. */
JNIEXPORT jshortArray JNICALL JNI(nativeDrainAudio)(JNIEnv *env, jclass cls) {
    (void)cls;
    if (audio_in_frames < 2) return NULL;
    double ratio = audio_rate / OUT_RATE;
    size_t max_out = (size_t)((audio_in_frames - resample_pos) / ratio) + 2;
    int16_t *out = malloc(max_out * 2 * sizeof(int16_t));
    if (!out) return NULL;
    size_t n = 0;
    while (resample_pos + 1 < (double)audio_in_frames && n < max_out) {
        size_t i = (size_t)resample_pos;
        double f = resample_pos - (double)i;
        const int16_t *a = audio_in + i * 2, *b = a + 2;
        out[n * 2] = (int16_t)(a[0] + (b[0] - a[0]) * f);
        out[n * 2 + 1] = (int16_t)(a[1] + (b[1] - a[1]) * f);
        n++;
        resample_pos += ratio;
    }
    size_t consumed = (size_t)resample_pos;
    if (consumed > audio_in_frames) consumed = audio_in_frames;
    memmove(audio_in, audio_in + consumed * 2, (audio_in_frames - consumed) * 2 * sizeof(int16_t));
    audio_in_frames -= consumed;
    resample_pos -= (double)consumed;

    jshortArray arr = (*env)->NewShortArray(env, (jsize)(n * 2));
    (*env)->SetShortArrayRegion(env, arr, 0, (jsize)(n * 2), out);
    free(out);
    return arr;
}

JNIEXPORT void JNICALL JNI(nativeSetButtons)(JNIEnv *env, jclass cls, jint mask) {
    (void)env; (void)cls;
    buttons = (uint32_t)mask;
}

/** Position du stylet, en pixels de l'image complète du cœur (NDS : 256 × 384, écran du bas en dessous). */
JNIEXPORT void JNICALL JNI(nativeSetTouch)(JNIEnv *env, jclass cls, jint x, jint y, jboolean pressed) {
    (void)env; (void)cls;
    touch_x = x;
    touch_y = y;
    touch_down = pressed ? 1 : 0;
}

JNIEXPORT jbyteArray JNICALL JNI(nativeGetMemory)(JNIEnv *env, jclass cls, jint type) {
    (void)cls;
    if (!game_loaded) return NULL;
    size_t size = core.get_memory_size((unsigned)type);
    void *data = core.get_memory_data((unsigned)type);
    if (!size || !data) return NULL;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)size);
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, data);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI(nativeSetMemory)(JNIEnv *env, jclass cls, jint type, jbyteArray jdata) {
    (void)cls;
    if (!game_loaded) return JNI_FALSE;
    size_t size = core.get_memory_size((unsigned)type);
    void *data = core.get_memory_data((unsigned)type);
    if (!size || !data) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, jdata);
    (*env)->GetByteArrayRegion(env, jdata, 0, (jsize)((size_t)len < size ? (size_t)len : size), data);
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL JNI(nativeSerialize)(JNIEnv *env, jclass cls) {
    (void)cls;
    if (!game_loaded) return NULL;
    size_t size = core.serialize_size();
    if (!size) return NULL;
    void *buf = malloc(size);
    if (!buf) return NULL;
    jbyteArray arr = NULL;
    if (core.serialize(buf, size)) {
        arr = (*env)->NewByteArray(env, (jsize)size);
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, buf);
    }
    free(buf);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI(nativeUnserialize)(JNIEnv *env, jclass cls, jbyteArray jdata) {
    (void)cls;
    if (!game_loaded) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, jdata);
    void *buf = malloc((size_t)len);
    if (!buf) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, jdata, 0, len, buf);
    bool ok = core.unserialize(buf, (size_t)len);
    free(buf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI(nativeReset)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (game_loaded) core.reset();
}

JNIEXPORT void JNICALL JNI(nativeShutdown)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    shutdown_core();
    free(rom_data);
    rom_data = NULL;
}
