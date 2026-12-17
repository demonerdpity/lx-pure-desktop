/* Thin miniaudio bridge; the desktop app owns and authorizes all remote byte access. */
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

#include "lxaudio_range.inc"
#include "lxaudio_mf.inc"
#include "lx_gapless.inc"

typedef struct lx_audio {
    lx_r_vfs vfs;
    ma_engine engine;
    ma_context context;
    ma_resource_manager resources;
    ma_sound song;
    lx_gapless join;
    ma_resource_manager_data_source decks[2];
    int has_deck[2];
    int has_join;
    int use_context;
    int has_song;
    float volume;
#ifdef _WIN32
    wchar_t *mf_file;
#endif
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
#ifdef _WIN32
    resources.ppCustomDecodingBackendVTables = lx_mf_backends;
    resources.customDecodingBackendCount = 1;
    resources.pCustomDecodingBackendUserData = &p->mf_file;
#endif
    if (lx_range_vfs_init(&p->vfs)!=MA_SUCCESS) {
        if (p->use_context)ma_context_uninit(&p->context);
        free(p);return NULL;
    }
    resources.pVFS = (ma_vfs*)&p->vfs;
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
static void lx_audio_drop_deck(lx_audio* p,int deck) {
    if(p->has_deck[deck]) {ma_resource_manager_data_source_uninit(&p->decks[deck]);p->has_deck[deck]=0;}
}
static void lx_audio_clear_sound(lx_audio* p) {
    if(p->has_song) {ma_sound_uninit(&p->song);p->has_song=0;}
    if(p->has_join) {ma_data_source_uninit(&p->join);p->has_join=0;}
    lx_audio_drop_deck(p,0);lx_audio_drop_deck(p,1);
}
LX_EXPORT void lx_audio_free(lx_audio *p) {
    if (!p) return;
    ma_engine_stop(&p->engine);
    lx_audio_clear_sound(p);
    ma_engine_uninit(&p->engine);
    ma_resource_manager_uninit(&p->resources);
#ifdef _WIN32
    free(p->mf_file);
#endif
    if (p->use_context) ma_context_uninit(&p->context);
    free(p);
}
LX_EXPORT void lx_audio_unload(lx_audio *p) {
    if (!p) return;
    ma_engine_stop(&p->engine);
    lx_audio_clear_sound(p);
    p->vfs.read=NULL;p->vfs.opaque=NULL;p->vfs.length=0;
#ifdef _WIN32
    free(p->mf_file);p->mf_file=NULL;
#endif
}
static ma_result lx_audio_deck(lx_audio* p,int index,const char* path,const wchar_t* wide) {
    ma_result r=MA_INVALID_ARGS;
#ifdef _WIN32
    if(wide)r=ma_resource_manager_data_source_init_w(&p->resources,wide,MA_RESOURCE_MANAGER_DATA_SOURCE_FLAG_STREAM,NULL,&p->decks[index]);
#endif
    if(path)r=ma_resource_manager_data_source_init(&p->resources,path,MA_RESOURCE_MANAGER_DATA_SOURCE_FLAG_STREAM,NULL,&p->decks[index]);
    p->has_deck[index]=(r==MA_SUCCESS);
    return r;
}
static ma_result lx_audio_open_join(lx_audio* p,const char* path,const wchar_t* wide) {
    ma_result r=lx_audio_deck(p,0,path,wide);
    if(r!=MA_SUCCESS)return r;
    r=lx_gapless_init(&p->join,&p->decks[0],&p->decks[1]);
    if(r==MA_SUCCESS) {
        p->has_join=1;
        r=ma_sound_init_from_data_source(&p->engine,&p->join,MA_SOUND_FLAG_NO_SPATIALIZATION,NULL,&p->song);
        if(r==MA_SUCCESS)return r;
    }
    lx_audio_clear_sound(p);
    return r;
}
#ifdef _WIN32
LX_EXPORT int lx_audio_open_w(lx_audio *p, const wchar_t *path) {
    if (!p || !path || !path[0]) return -1;
    lx_audio_unload(p);
    const wchar_t *extension=wcsrchr(path,L'.');
    int mf=extension && _wcsicmp(extension,L".m4a")==0;
    if(mf)p->mf_file=_wcsdup(path);
    ma_result result=mf?MA_FORMAT_NOT_SUPPORTED:lx_audio_open_join(p,NULL,path);
    if(result!=MA_SUCCESS)result=ma_sound_init_from_file_w(&p->engine,path,
        MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION,NULL,NULL,&p->song);
    p->has_song = (result == MA_SUCCESS);
    if (p->has_song) ma_sound_set_volume(&p->song,p->volume);
    return result;
}
#endif
LX_EXPORT int lx_audio_open(lx_audio *p, const char *path) {
    if (!p || !path || !path[0]) return -1;
    lx_audio_unload(p);
    ma_result result=lx_audio_open_join(p,path,NULL);
    if(result!=MA_SUCCESS)result=ma_sound_init_from_file(&p->engine,path,
        MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION,NULL,NULL,&p->song);
    p->has_song = (result == MA_SUCCESS);
    if (p->has_song) ma_sound_set_volume(&p->song,p->volume);
    return result;
}
LX_EXPORT int lx_audio_open_range(lx_audio *p,int format,uint64_t length,lx_read_at read,void* opaque) {
    const char* pseudo=lx_range_path(format);
    if(!p || !pseudo || !read || !length || length>180000000ULL)return MA_INVALID_ARGS;
    lx_audio_unload(p);
    p->vfs.read=read;p->vfs.opaque=opaque;p->vfs.length=length;
    ma_result r=ma_sound_init_from_file(&p->engine,pseudo,
        MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION,NULL,NULL,&p->song);
    p->has_song=(r==MA_SUCCESS);
    if(p->has_song)ma_sound_set_volume(&p->song,p->volume);
    else { p->vfs.read=NULL;p->vfs.opaque=NULL;p->vfs.length=0; }
    return r;
}
/* The app approves the local file and the queue position before calling. Live HTTP
   and the current Windows AAC decoder are deliberately not routed through this deck. */
static int lx_audio_queue_local(lx_audio* p,const char* path,const wchar_t* wide,int64_t* duration) {
    if(!p || !p->has_song || !p->has_join || !duration || (!path && !wide))return -1;
    ma_uint32 state=ma_atomic_load_32(&p->join.state);
    if(state&2U)return -1;
    int target=(int)((state^1U)&1U);
    lx_audio_drop_deck(p,target);
    if(lx_audio_deck(p,target,path,wide)!=MA_SUCCESS)return -1;
    ma_uint64 frames=0;ma_uint32 rate=0;
    if(ma_data_source_get_length_in_pcm_frames(&p->decks[target],&frames)!=MA_SUCCESS ||
        ma_data_source_get_data_format(&p->decks[target],NULL,NULL,&rate,NULL,0)!=MA_SUCCESS ||
        !rate || !frames || frames>=UINT64_MAX/1000 ||
        lx_gapless_arm(&p->join,(ma_uint32)target)!=MA_SUCCESS) {
        lx_audio_drop_deck(p,target);return -1;
    }
    *duration=(int64_t)(frames*1000/(ma_uint64)rate);
    return target;
}
LX_EXPORT int lx_audio_queue_path(lx_audio* p,const char* path,int64_t* duration) {
    return lx_audio_queue_local(p,path,NULL,duration);
}
#ifdef _WIN32
LX_EXPORT int lx_audio_queue_path_w(lx_audio* p,const wchar_t* path,int64_t* duration) {
    const wchar_t* extension=path?wcsrchr(path,L'.'):NULL;
    if(extension && _wcsicmp(extension,L".m4a")==0)return -1;
    return lx_audio_queue_local(p,NULL,path,duration);
}
#endif
LX_EXPORT int lx_audio_active_lane(lx_audio* p) {
    return p && p->has_join ? (int)lx_gapless_active(&p->join):-1;
}
LX_EXPORT int lx_audio_cancel_queue(lx_audio* p) {
    if(!p || !p->has_join)return 0;
    if(!lx_gapless_cancel(&p->join))return 0;
    lx_audio_drop_deck(p,(int)(lx_gapless_active(&p->join)^1U));
    return 1;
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
