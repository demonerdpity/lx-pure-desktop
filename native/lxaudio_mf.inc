/* Optional, local AAC-in-M4A decoder using Windows Media Foundation.
 * Each active/prepared decoder is opened by its own resource worker, not the mix callback.
 * MSDN: processing-media-data-with-the-source-reader, supported-media-formats-in-media-foundation.
 */
#ifdef _WIN32
#define COBJMACROS
#include <windows.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <propidl.h>
#include <wchar.h>
#include <string.h>

typedef HRESULT (WINAPI *lx_mf_start_fn)(ULONG,DWORD);
typedef HRESULT (WINAPI *lx_mf_shutdown_fn)(void);
typedef HRESULT (WINAPI *lx_mf_type_fn)(IMFMediaType**);
typedef HRESULT (WINAPI *lx_mf_reader_fn)(LPCWSTR,IMFAttributes*,IMFSourceReader**);

typedef struct lx_mf_decoder {
    ma_data_source_base base;
    HMODULE platform;
    HMODULE readwrite;
    lx_mf_shutdown_fn stop_mf;
    int com_started;
    int platform_started;
    IMFSourceReader *reader;
    IMFMediaBuffer *chunk;
    BYTE *chunk_data;
    DWORD chunk_size;
    DWORD chunk_pos;
    ma_uint32 frame_size;
    ma_uint32 channels;
    ma_uint32 rate;
    ma_uint64 position;
    ma_uint64 length;
    ma_uint64 seek_frame;
    int pending_seek;
    int end_after_chunk;
    int base_init;
} lx_mf_decoder;

static ma_uint64 lx_mf_time_to_frames(LONGLONG time,ma_uint32 rate) {
    return time > 0 ? (ma_uint64)time*(ma_uint64)rate/10000000ULL : 0;
}

static void lx_mf_drop_chunk(lx_mf_decoder *d) {
    if(d->chunk) {
        if(d->chunk_data) IMFMediaBuffer_Unlock(d->chunk);
        IMFMediaBuffer_Release(d->chunk);
    }
    d->chunk=NULL;
    d->chunk_data=NULL;
    d->chunk_size=0;
    d->chunk_pos=0;
}

static ma_result lx_mf_next(lx_mf_decoder *d) {
    const LONGLONG duration_limit=216000000000LL; /* 6 hours in 100 ns units */
    lx_mf_drop_chunk(d);
    if(d->end_after_chunk) return MA_AT_END;
    for(int attempts=0;attempts<192;attempts++) {
        DWORD actual=0, flags=0;
        LONGLONG time=0;
        IMFSample *sample=NULL;
        const HRESULT s=IMFSourceReader_ReadSample(d->reader,MF_SOURCE_READER_FIRST_AUDIO_STREAM,0,
            &actual,&flags,&time,&sample);
        if(FAILED(s) || (flags & (MF_SOURCE_READERF_ERROR|MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED))) {
            if(sample) IMFSample_Release(sample);
            return MA_IO_ERROR;
        }
        if(flags & MF_SOURCE_READERF_ENDOFSTREAM) d->end_after_chunk=1;
        if(!sample) { if(d->end_after_chunk)return MA_AT_END; continue; }
        const HRESULT flat=IMFSample_ConvertToContiguousBuffer(sample,&d->chunk);
        IMFSample_Release(sample);
        if(FAILED(flat) || !d->chunk) return MA_IO_ERROR;
        if(FAILED(IMFMediaBuffer_Lock(d->chunk,&d->chunk_data,NULL,&d->chunk_size)) ||
           !d->chunk_data || d->chunk_size>1048576U || d->chunk_size%d->frame_size) {
            lx_mf_drop_chunk(d);
            return MA_IO_ERROR;
        }
        if(d->chunk_size==0) {
            lx_mf_drop_chunk(d);
            if(d->end_after_chunk)return MA_AT_END;
            continue;
        }
        if(d->pending_seek) {
            if(time>duration_limit){lx_mf_drop_chunk(d);return MA_IO_ERROR;}
            const ma_uint64 start=lx_mf_time_to_frames(time,d->rate);
            const ma_uint64 avail=d->chunk_size/d->frame_size;
            if(d->seek_frame>=start+avail) {
                lx_mf_drop_chunk(d);
                if(d->end_after_chunk)return MA_AT_END;
                continue;
            }
            if(d->seek_frame>start)d->chunk_pos=(DWORD)((d->seek_frame-start)*d->frame_size);
            d->pending_seek=0;
        }
        return MA_SUCCESS;
    }
    return MA_IO_ERROR;
}

static ma_result lx_mf_read(ma_data_source *data,void *out,ma_uint64 requested,ma_uint64 *count) {
    lx_mf_decoder *d=(lx_mf_decoder*)data;
    ma_uint64 done=0;
    if(count)*count=0;
    if(!d->frame_size || requested>SIZE_MAX/d->frame_size)return MA_INVALID_ARGS;
    while(done<requested) {
        if(!d->chunk || d->chunk_pos>=d->chunk_size) {
            ma_result status=lx_mf_next(d);
            if(status!=MA_SUCCESS) {
                if(count)*count=done;
                return status;
            }
        }
        ma_uint64 take=(d->chunk_size-d->chunk_pos)/d->frame_size;
        if(take>requested-done)take=requested-done;
        if(take==0)break;
        if(out)memcpy((BYTE*)out+(size_t)done*d->frame_size,d->chunk_data+d->chunk_pos,(size_t)take*d->frame_size);
        d->chunk_pos+=(DWORD)(take*d->frame_size);
        d->position+=take;
        done+=take;
    }
    if(count)*count=done;
    return done==requested?MA_SUCCESS:MA_AT_END;
}

static ma_result lx_mf_seek(ma_data_source *data,ma_uint64 frame) {
    lx_mf_decoder *d=(lx_mf_decoder*)data;
    if(frame>d->length)return MA_INVALID_ARGS;
    PROPVARIANT pos;
    memset(&pos,0,sizeof(pos));
    const GUID time_format={0};
    pos.vt=VT_I8;
    pos.hVal.QuadPart=(LONGLONG)(frame*10000000ULL/d->rate);
    if(FAILED(IMFSourceReader_SetCurrentPosition(d->reader,&time_format,&pos)))return MA_BAD_SEEK;
    lx_mf_drop_chunk(d);
    d->end_after_chunk=0;
    d->position=frame;
    d->seek_frame=frame;
    d->pending_seek=(frame!=0);
    return MA_SUCCESS;
}
static ma_result lx_mf_format(ma_data_source *data,ma_format *format,ma_uint32 *channels,ma_uint32 *rate,ma_channel *map,size_t capacity) {
    lx_mf_decoder *d=(lx_mf_decoder*)data;
    if(format)*format=ma_format_s16;
    if(channels)*channels=d->channels;
    if(rate)*rate=d->rate;
    if(map)ma_channel_map_init_standard(ma_standard_channel_map_microsoft,map,capacity,d->channels);
    return MA_SUCCESS;
}
static ma_result lx_mf_cursor(ma_data_source *data,ma_uint64 *out) {
    if(!out)return MA_INVALID_ARGS;
    *out=((lx_mf_decoder*)data)->position;
    return MA_SUCCESS;
}
static ma_result lx_mf_length(ma_data_source *data,ma_uint64 *out) {
    if(!out)return MA_INVALID_ARGS;
    *out=((lx_mf_decoder*)data)->length;
    return MA_SUCCESS;
}
static ma_data_source_vtable lx_mf_ds={lx_mf_read,lx_mf_seek,lx_mf_format,lx_mf_cursor,lx_mf_length,NULL,0};

static void lx_mf_uninit(void *opaque,ma_data_source *data,const ma_allocation_callbacks *alloc) {
    (void)opaque;
    lx_mf_decoder *d=(lx_mf_decoder*)data;
    if(!d)return;
    if(d->base_init)ma_data_source_uninit(&d->base);
    lx_mf_drop_chunk(d);
    if(d->reader)IMFSourceReader_Release(d->reader);
    if(d->platform_started)d->stop_mf();
    if(d->readwrite)FreeLibrary(d->readwrite);
    if(d->platform)FreeLibrary(d->platform);
    if(d->com_started)CoUninitialize();
    ma_free(d,alloc);
}

static ma_result lx_mf_init(void *opaque,ma_read_proc onread,ma_seek_proc onseek,ma_tell_proc ontell,
    void *file_io,const ma_decoding_backend_config *config,const ma_allocation_callbacks *alloc,ma_data_source **result) {
    (void)ontell;(void)config;
    *result=NULL;
    const wchar_t *path=opaque?*(const wchar_t* const*)opaque:NULL;
    if(!path || !onread || !onseek) return MA_FORMAT_NOT_SUPPORTED;
    /* Limit to ordinary drive paths chosen by the app. Do not interpret URLs/UNC/device paths. */
    if(!((path[0]>=L'A'&&path[0]<=L'Z')||(path[0]>=L'a'&&path[0]<=L'z')) || path[1]!=L':' || path[2]!=L'\\')
        return MA_FORMAT_NOT_SUPPORTED;
    const DWORD attributes=GetFileAttributesW(path);
    if(attributes==INVALID_FILE_ATTRIBUTES || (attributes&(FILE_ATTRIBUTE_DIRECTORY|FILE_ATTRIBUTE_REPARSE_POINT)))
        return MA_FORMAT_NOT_SUPPORTED;
    const wchar_t *suffix=wcsrchr(path,L'.');
    if(!suffix || _wcsicmp(suffix,L".m4a")!=0)return MA_FORMAT_NOT_SUPPORTED;
    unsigned char header[12]={0};
    size_t used=0;
    ma_result frame=onread(file_io,header,sizeof(header),&used);
    if(onseek(file_io,0,ma_seek_origin_start)!=MA_SUCCESS || frame!=MA_SUCCESS ||
       used!=sizeof(header) || memcmp(header+4,"ftyp",4)!=0) return MA_FORMAT_NOT_SUPPORTED;

    lx_mf_decoder *d=(lx_mf_decoder*)ma_malloc(sizeof(*d),alloc);
    if(!d)return MA_OUT_OF_MEMORY;
    memset(d,0,sizeof(*d));
    ma_data_source_config ds=ma_data_source_config_init();
    ds.vtable=&lx_mf_ds;
    if(ma_data_source_init(&ds,&d->base)!=MA_SUCCESS)goto unsupported;
    d->base_init=1;
    d->platform=LoadLibraryExW(L"mfplat.dll",NULL,LOAD_LIBRARY_SEARCH_SYSTEM32);
    d->readwrite=LoadLibraryExW(L"mfreadwrite.dll",NULL,LOAD_LIBRARY_SEARCH_SYSTEM32);
    if(!d->platform || !d->readwrite)goto unsupported;
    const lx_mf_start_fn start=(lx_mf_start_fn)GetProcAddress(d->platform,"MFStartup");
    d->stop_mf=(lx_mf_shutdown_fn)GetProcAddress(d->platform,"MFShutdown");
    const lx_mf_type_fn make_type=(lx_mf_type_fn)GetProcAddress(d->platform,"MFCreateMediaType");
    const lx_mf_reader_fn open_reader=(lx_mf_reader_fn)GetProcAddress(d->readwrite,"MFCreateSourceReaderFromURL");
    if(!start || !d->stop_mf || !make_type || !open_reader)goto unsupported;
    if(FAILED(CoInitializeEx(NULL,COINIT_MULTITHREADED)))goto unsupported;
    d->com_started=1;
    if(FAILED(start(MF_VERSION,MFSTARTUP_LITE)))goto unsupported;
    d->platform_started=1;
    if(FAILED(open_reader(path,NULL,&d->reader)) || !d->reader)goto unsupported;
    if(FAILED(IMFSourceReader_SetStreamSelection(d->reader,MF_SOURCE_READER_ALL_STREAMS,FALSE)) ||
       FAILED(IMFSourceReader_SetStreamSelection(d->reader,MF_SOURCE_READER_FIRST_AUDIO_STREAM,TRUE)))goto unsupported;

    IMFMediaType *media=NULL;
    if(FAILED(make_type(&media)) || !media)goto unsupported;
    HRESULT hr=IMFMediaType_SetGUID(media,&MF_MT_MAJOR_TYPE,&MFMediaType_Audio);
    if(SUCCEEDED(hr))hr=IMFMediaType_SetGUID(media,&MF_MT_SUBTYPE,&MFAudioFormat_PCM);
    if(SUCCEEDED(hr))hr=IMFMediaType_SetUINT32(media,&MF_MT_AUDIO_BITS_PER_SAMPLE,16);
    if(SUCCEEDED(hr))hr=IMFSourceReader_SetCurrentMediaType(d->reader,MF_SOURCE_READER_FIRST_AUDIO_STREAM,NULL,media);
    IMFMediaType_Release(media);
    if(FAILED(hr))goto unsupported;
    media=NULL;
    if(FAILED(IMFSourceReader_GetCurrentMediaType(d->reader,MF_SOURCE_READER_FIRST_AUDIO_STREAM,&media)) || !media)goto unsupported;
    UINT32 channels=0,rate=0,bits=0;
    GUID subtype;
    hr=IMFMediaType_GetGUID(media,&MF_MT_SUBTYPE,&subtype);
    if(SUCCEEDED(hr) && !IsEqualGUID(&subtype,&MFAudioFormat_PCM))hr=E_FAIL;
    if(SUCCEEDED(hr))hr=IMFMediaType_GetUINT32(media,&MF_MT_AUDIO_NUM_CHANNELS,&channels);
    if(SUCCEEDED(hr))hr=IMFMediaType_GetUINT32(media,&MF_MT_AUDIO_SAMPLES_PER_SECOND,&rate);
    if(SUCCEEDED(hr))hr=IMFMediaType_GetUINT32(media,&MF_MT_AUDIO_BITS_PER_SAMPLE,&bits);
    IMFMediaType_Release(media);
    if(FAILED(hr) || channels<1 || channels>8 || rate<8000 || rate>192000 || bits!=16)goto unsupported;
    d->channels=channels;d->rate=rate;d->frame_size=channels*2;
    PROPVARIANT duration;
    memset(&duration,0,sizeof(duration));
    hr=IMFSourceReader_GetPresentationAttribute(d->reader,MF_SOURCE_READER_MEDIASOURCE,&MF_PD_DURATION,&duration);
    if(SUCCEEDED(hr)) {
        LONGLONG time=0;
        if(duration.vt==VT_UI8 && duration.uhVal.QuadPart<=216000000000ULL)time=(LONGLONG)duration.uhVal.QuadPart;
        else if(duration.vt==VT_I8 && duration.hVal.QuadPart<=216000000000LL)time=duration.hVal.QuadPart;
        d->length=lx_mf_time_to_frames(time,d->rate);
    }
    PropVariantClear(&duration);
    if(d->length==0)goto unsupported;
    *result=(ma_data_source*)d;
    return MA_SUCCESS;

unsupported:
    lx_mf_uninit(NULL,(ma_data_source*)d,alloc);
    return MA_FORMAT_NOT_SUPPORTED;
}
static ma_decoding_backend_vtable lx_mf_backend={lx_mf_init,NULL,NULL,NULL,lx_mf_uninit};
static ma_decoding_backend_vtable *lx_mf_backends[]={&lx_mf_backend};
#endif
