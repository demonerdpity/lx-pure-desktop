/* Thin, local-file-only bridge around miniaudio. The desktop network policy owns any downloads. */
#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_RESOURCE_MANAGER_EXPERIMENTAL
#define MINIAUDIO_IMPLEMENTATION
#include "vendor/miniaudio.h"
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#ifdef _WIN32
#define LX_EXPORT __declspec(dllexport)
#else
#define LX_EXPORT __attribute__((visibility("default")))
#endif

typedef struct lx_audio {
    ma_engine engine;
    ma_context context;
    ma_resource_manager resources;
    ma_sound song;
    int use_context;
    int has_song;
    float volume;
} lx_audio;

LX_EXPORT int lx_audio_abi(void) { return 1; }
LX_EXPORT lx_audio* lx_audio_new(int silent) {
    lx_audio *p = (lx_audio*)calloc(1, sizeof(*p));
    if (!p) return NULL;
    p->volume = 1.0f;
    ma_engine_config cfg = ma_engine_config_init();
    cfg.noAutoStart = MA_TRUE;
    cfg.periodSizeInMilliseconds = 25;
    if (silent) {
        ma_backend target = ma_backend_null;
        if (ma_context_init(&target, 1, NULL, &p->context) != MA_SUCCESS) { free(p); return NULL; }
        p->use_context = 1;
        cfg.pContext = &p->context;
    }
    ma_resource_manager_config resources = ma_resource_manager_config_init();
    resources.decodedFormat = ma_format_f32;
    resources.decodedSampleRate = 0;
    resources.decodedChannels = 0;
    resources.jobThreadCount = 1;
    if (ma_resource_manager_init(&resources,&p->resources) != MA_SUCCESS) {
        if (p->use_context) ma_context_uninit(&p->context);
        free(p);
        return NULL;
    }
    cfg.pResourceManager = &p->resources;
    if (ma_engine_init(&cfg, &p->engine) != MA_SUCCESS) {
        ma_resource_manager_uninit(&p->resources);
        if (p->use_context) ma_context_uninit(&p->context);
        free(p);
        return NULL;
    }
    return p;
}
LX_EXPORT int lx_audio_pause(lx_audio *p) {
    if (!p || !p->has_song) return -1;
    int result = ma_sound_stop(&p->song);
    ma_engine_stop(&p->engine);
    return result;
}
LX_EXPORT void lx_audio_free(lx_audio *p) {
    if (!p) return;
    ma_engine_stop(&p->engine);
    if (p->has_song) ma_sound_uninit(&p->song);
    ma_engine_uninit(&p->engine);
    ma_resource_manager_uninit(&p->resources);
    if (p->use_context) ma_context_uninit(&p->context);
    free(p);
}
LX_EXPORT void lx_audio_unload(lx_audio *p) {
    if (!p) return;
    ma_engine_stop(&p->engine);
    if (p->has_song) { ma_sound_uninit(&p->song); p->has_song = 0; }
}
#ifdef _WIN32
LX_EXPORT int lx_audio_open_w(lx_audio *p, const wchar_t *path) {
    if (!p || !path || !path[0]) return -1;
    lx_audio_unload(p);
    ma_result result = ma_sound_init_from_file_w(&p->engine, path,
        MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION, NULL, NULL, &p->song);
    p->has_song = (result == MA_SUCCESS);
    if (p->has_song) ma_sound_set_volume(&p->song,p->volume);
    return result;
}
#endif
LX_EXPORT int lx_audio_open(lx_audio *p, const char *path) {
    if (!p || !path || !path[0]) return -1;
    lx_audio_unload(p);
    ma_result result = ma_sound_init_from_file(&p->engine, path,
        MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION, NULL, NULL, &p->song);
    p->has_song = (result == MA_SUCCESS);
    if (p->has_song) ma_sound_set_volume(&p->song,p->volume);
    return result;
}
LX_EXPORT int lx_audio_play(lx_audio *p) {
    if (!p || !p->has_song) return -1;
    ma_result r = ma_sound_start(&p->song);
    if (r != MA_SUCCESS) return r;
    r = ma_engine_start(&p->engine);
    if (r != MA_SUCCESS) ma_sound_stop(&p->song);
    return r;
}
static int rate(lx_audio *p, ma_uint32 *sample, ma_uint32 *channels) {
    return !p || !p->has_song ? -1 : ma_sound_get_data_format(&p->song,NULL,channels,sample,NULL,0);
}
LX_EXPORT int lx_audio_rate(lx_audio *p) {
    ma_uint32 sr = 0; return rate(p,&sr,NULL) == 0 ? (int)sr : 0;
}
LX_EXPORT int lx_audio_channels(lx_audio *p) {
    ma_uint32 n = 0; return rate(p,NULL,&n) == 0 ? (int)n : 0;
}
static int64_t convert_ms(ma_uint64 frames, int sr) {
    return sr > 0 && frames < (UINT64_MAX / 1000) ? (int64_t)(frames*1000/(ma_uint64)sr) : 0;
}
LX_EXPORT int64_t lx_audio_length(lx_audio *p) {
    ma_uint64 n = 0;
    if (!p || !p->has_song || ma_sound_get_length_in_pcm_frames(&p->song,&n) != MA_SUCCESS) return 0;
    return convert_ms(n,lx_audio_rate(p));
}
LX_EXPORT int64_t lx_audio_position(lx_audio *p) {
    ma_uint64 n = 0;
    if (!p || !p->has_song || ma_sound_get_cursor_in_pcm_frames(&p->song,&n) != MA_SUCCESS) return 0;
    return convert_ms(n,lx_audio_rate(p));
}
LX_EXPORT int lx_audio_seek(lx_audio *p, int64_t ms) {
    const int sr = lx_audio_rate(p);
    if (sr <= 0 || ms < 0 || ms > INT64_MAX / sr) return -1;
    return ma_sound_seek_to_pcm_frame(&p->song,(ma_uint64)(ms*sr/1000));
}
LX_EXPORT int lx_audio_ended(lx_audio *p) { return p && p->has_song && ma_sound_at_end(&p->song); }
LX_EXPORT void lx_audio_volume(lx_audio *p, float v) {
    if (!p || !isfinite(v)) return;
    p->volume = v < 0.0f ? 0.0f : v > 1.0f ? 1.0f : v;
    if (p->has_song) ma_sound_set_volume(&p->song,p->volume);
}
