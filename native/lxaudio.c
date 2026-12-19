/* Thin miniaudio bridge; the desktop app owns and authorizes all remote byte access. */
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
#include "lxaudio_vorbis.inc"
#include "lxaudio_opus.inc"
#if defined(_WIN32) || defined(LX_ENABLE_VORBIS) || defined(LX_ENABLE_OPUS)
static ma_decoding_backend_vtable* lx_codec_backends[]={
#ifdef _WIN32
    &lx_mf_backend,
#endif
#ifdef LX_ENABLE_VORBIS
    &lx_vorbis_backend,
#endif
#ifdef LX_ENABLE_OPUS
    &lx_opus_backend,
#endif
};
#endif
#include "lx_gapless.inc"
#include "lx_output_guard.inc"
#include "lxkaraoke.inc"

typedef struct lx_audio {
    lx_r_vfs vfs;
    ma_engine engine;
    ma_context context;
    ma_resource_manager resources;
    ma_resource_manager alternate[2];
    ma_resource_manager_config resource_config;
    int has_alternate[2];
    ma_sound song;
    lx_output_guard output_guard;
    lx_gapless join;
    ma_resource_manager_data_source decks[2];
    int has_deck[2];
    int has_join;
    int prepared_lane;
    int use_context;
    int has_song;
    float volume;
#ifdef _WIN32
    wchar_t *mf_file;
    wchar_t *mf_deck_file[2];
#endif
} lx_audio;

#ifdef _WIN32
static void lx_audio_device_notification(const ma_device_notification* event) {
    if(!event || !event->pDevice || event->type!=ma_device_notification_type_rerouted)return;
    ma_engine* engine=(ma_engine*)event->pDevice->pUserData;
    lx_audio* audio=engine?(lx_audio*)engine->pProcessUserData:NULL;
    if(audio)lx_output_guard_reroute(&audio->output_guard);
}
static void lx_audio_guard_output(void* user,float* buffer,ma_uint64 frames) {
    lx_audio* audio=(lx_audio*)user;
    if(audio)lx_output_guard_apply(&audio->output_guard,buffer,frames,ma_engine_get_channels(&audio->engine));
}
#endif
LX_EXPORT int lx_audio_abi(void) { return 1; }
LX_EXPORT int lx_audio_supports_vorbis(void) {
#ifdef LX_ENABLE_VORBIS
    return 1;
#else
    return 0;
#endif
}
LX_EXPORT int lx_audio_supports_opus(void) {
#ifdef LX_ENABLE_OPUS
    return 1;
#else
    return 0;
#endif
}
LX_EXPORT int lx_audio_output_rerouted(lx_audio* p) {return p && lx_output_guard_is_muted(&p->output_guard);}
LX_EXPORT lx_audio* lx_audio_new(int silent) {
    lx_audio *p = (lx_audio*)calloc(1, sizeof(*p));
    if (!p) return NULL;
    p->volume = 1.0f;
    ma_engine_config cfg = ma_engine_config_init();
    cfg.noAutoStart = MA_TRUE;
    cfg.periodSizeInMilliseconds = 25;
#ifdef _WIN32
    if(!silent) {
        cfg.notificationCallback=lx_audio_device_notification;
        cfg.onProcess=lx_audio_guard_output;
        cfg.pProcessUserData=p;
    }
#endif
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
#if defined(_WIN32) || defined(LX_ENABLE_VORBIS) || defined(LX_ENABLE_OPUS)
    resources.ppCustomDecodingBackendVTables=lx_codec_backends;
    resources.customDecodingBackendCount=(ma_uint32)(sizeof(lx_codec_backends)/sizeof(lx_codec_backends[0]));
#endif
#ifdef _WIN32
    resources.pCustomDecodingBackendUserData=&p->mf_file;
#endif
    if (lx_range_vfs_init(&p->vfs)!=MA_SUCCESS) {
        if (p->use_context)ma_context_uninit(&p->context);
        free(p);return NULL;
    }
    resources.pVFS = (ma_vfs*)&p->vfs;
    p->resource_config=resources;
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
    MA_ZERO_OBJECT(&p->vfs.slot[deck]);
#ifdef _WIN32
    free(p->mf_deck_file[deck]);p->mf_deck_file[deck]=NULL;
#endif
    if(p->prepared_lane==deck+1)p->prepared_lane=0;
}
static void lx_audio_clear_sound(lx_audio* p) {
    if(p->has_song) {ma_sound_uninit(&p->song);p->has_song=0;}
    if(p->has_join) {ma_data_source_uninit(&p->join);p->has_join=0;}
    lx_audio_drop_deck(p,0);lx_audio_drop_deck(p,1);
    for(int i=0;i<2;i++)if(p->has_alternate[i]) {
        ma_resource_manager_uninit(&p->alternate[i]);p->has_alternate[i]=0;
    }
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
#ifdef _WIN32
    free(p->mf_file);p->mf_file=NULL;
#endif
}
static ma_result lx_audio_deck(lx_audio* p,int index,const char* path,const wchar_t* wide) {
    ma_result r=MA_INVALID_ARGS;
    ma_resource_manager* resource=&p->resources;
    if(p->has_join) {
        if(!p->has_alternate[index]) {
            ma_resource_manager_config continuity=p->resource_config;
            // Keep the playback graph at its current sample rate; preserve the next
            // item's channel layout. A layout change still uses the safe ordinary cut.
            continuity.decodedSampleRate=p->join.rate;
#ifdef _WIN32
            continuity.pCustomDecodingBackendUserData=&p->mf_deck_file[index];
#endif
            r=ma_resource_manager_init(&continuity,&p->alternate[index]);
            if(r!=MA_SUCCESS)return r;
            p->has_alternate[index]=1;
        }
        resource=&p->alternate[index];
    }
#ifdef _WIN32
    if(wide) {
        const wchar_t* suffix=wcsrchr(wide,L'.');
        if(p->has_join && suffix && _wcsicmp(suffix,L".m4a")==0) {
            p->mf_deck_file[index]=_wcsdup(wide);
            if(!p->mf_deck_file[index])return MA_OUT_OF_MEMORY;
        }
        r=ma_resource_manager_data_source_init_w(resource,wide,MA_RESOURCE_MANAGER_DATA_SOURCE_FLAG_STREAM,NULL,&p->decks[index]);
        if(r!=MA_SUCCESS && p->has_join) {
            free(p->mf_deck_file[index]);p->mf_deck_file[index]=NULL;
        }
    }
#endif
    if(path)r=ma_resource_manager_data_source_init(resource,path,MA_RESOURCE_MANAGER_DATA_SOURCE_FLAG_STREAM,NULL,&p->decks[index]);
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
    ma_result result=lx_audio_open_join(p,NULL,path);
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
    const char* pseudo=lx_range_path(format,0);
    if(!p || !pseudo || !read || !length || length>180000000ULL)return MA_INVALID_ARGS;
    lx_audio_unload(p);
    lx_r_slot origin={read,opaque,length};
    p->vfs.slot[0]=origin;
    ma_result r=lx_audio_open_join(p,pseudo,NULL);
    if(r!=MA_SUCCESS) {
        p->vfs.slot[0]=origin;
        r=ma_sound_init_from_file(&p->engine,pseudo,MA_SOUND_FLAG_STREAM | MA_SOUND_FLAG_NO_SPATIALIZATION,NULL,NULL,&p->song);
    }
    p->has_song=(r==MA_SUCCESS);
    if(p->has_song)ma_sound_set_volume(&p->song,p->volume);
    else MA_ZERO_OBJECT(&p->vfs.slot[0]);
    return r;
}
static int lx_audio_reserve_deck(lx_audio* p) {
    if(!p || !p->has_song || !p->has_join)return -1;
    const ma_uint32 state=ma_atomic_load_32(&p->join.state);
    if(state&2U)return -1;
    const int target=(int)((state^1U)&1U);
    lx_audio_drop_deck(p,target);
    return target;
}
static int lx_audio_prepare_deck(lx_audio* p,int target,const char* path,const wchar_t* wide,int64_t* duration) {
    if(target<0 || target>1 || !duration || (!path && !wide))return -1;
    if(lx_audio_deck(p,target,path,wide)!=MA_SUCCESS)return -1;
    ma_uint64 frames=0;ma_uint32 rate=0;
    if(ma_data_source_get_length_in_pcm_frames(&p->decks[target],&frames)!=MA_SUCCESS ||
        ma_data_source_get_data_format(&p->decks[target],NULL,NULL,&rate,NULL,0)!=MA_SUCCESS ||
        !rate || !frames || frames>=UINT64_MAX/1000) {
        lx_audio_drop_deck(p,target);return -1;
    }
    p->prepared_lane=target+1;
    *duration=(int64_t)(frames*1000/(ma_uint64)rate);
    return target;
}
static int lx_audio_commit_deck(lx_audio* p,int target) {
    if(!p || !p->has_join || target<0 || target>1 || p->prepared_lane!=target+1)return -1;
    if(lx_gapless_arm(&p->join,(ma_uint32)target)!=MA_SUCCESS)return -1;
    p->prepared_lane=0;
    return target;
}
static int lx_audio_queue_local(lx_audio* p,const char* path,const wchar_t* wide,int64_t* duration) {
    const int target=lx_audio_reserve_deck(p);
    if(lx_audio_prepare_deck(p,target,path,wide,duration)<0)return -1;
    const int result=lx_audio_commit_deck(p,target);
    if(result<0)lx_audio_drop_deck(p,target);
    return result;
}
LX_EXPORT int lx_audio_queue_path(lx_audio* p,const char* path,int64_t* duration) {
    return lx_audio_queue_local(p,path,NULL,duration);
}
#ifdef _WIN32
LX_EXPORT int lx_audio_queue_path_w(lx_audio* p,const wchar_t* path,int64_t* duration) {
    return lx_audio_queue_local(p,NULL,path,duration);
}
#endif
LX_EXPORT int lx_audio_prepare_next_range(lx_audio* p,int format,uint64_t length,lx_read_at read,void* opaque,int64_t* duration) {
    if(!read || !length || length>180000000ULL || !duration)return -1;
    const int target=lx_audio_reserve_deck(p);
    const char* pseudo=lx_range_path(format,target);
    if(!pseudo)return -1;
    lx_r_slot source={read,opaque,length};
    p->vfs.slot[target]=source;
    const int lane=lx_audio_prepare_deck(p,target,pseudo,NULL,duration);
    if(lane<0)lx_audio_drop_deck(p,target);
    return lane;
}
LX_EXPORT int lx_audio_commit_next_range(lx_audio* p,int lane) {
    return lx_audio_commit_deck(p,lane);
}
LX_EXPORT int lx_audio_drop_inactive_lane(lx_audio* p) {
    if(!p || !p->has_join)return -1;
    const ma_uint32 state=ma_atomic_load_32(&p->join.state);
    if(state&2U)return -1;
    const int inactive=(int)((state^1U)&1U);
    lx_audio_drop_deck(p,inactive);
    return inactive;
}
LX_EXPORT int lx_audio_active_lane(lx_audio* p) {
    return p && p->has_join ? (int)lx_gapless_active(&p->join):-1;
}
LX_EXPORT int lx_audio_cancel_queue(lx_audio* p) {
    return p && p->has_join && lx_gapless_cancel(&p->join) ? 1:0;
}
LX_EXPORT int lx_audio_play(lx_audio *p) {
    if (!p || !p->has_song) return -1;
    lx_output_guard_resume(&p->output_guard);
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
