/* Xiph libvorbisfile reference decoder. It sees only the app's existing seek/read
   callbacks; this component doesn't open URLs, files or devices itself. */
#ifdef LX_ENABLE_VORBIS
#include <vorbis/vorbisfile.h>
#include <limits.h>
typedef struct {
    ma_data_source_base base;
    OggVorbis_File decoder;
    ma_read_proc read;
    ma_seek_proc seek;
    ma_tell_proc tell;
    void* input;
    ma_uint32 channels,rate;
    ma_uint64 frames;
    ma_bool32 opened;
} lx_vorbis;

static size_t lx_vorbis_input(void* out,size_t size,size_t count,void* user) {
    lx_vorbis* f=(lx_vorbis*)user;
    size_t actual=0;
    if(!size || !count || count>((size_t)-1)/size)return 0;
    ma_result status=f->read(f->input,out,size*count,&actual);
    if(status!=MA_SUCCESS && status!=MA_AT_END)return 0;
    return actual<=size*count?actual/size:0;
}
static int lx_vorbis_seek_input(void* user,ogg_int64_t offset,int origin) {
    lx_vorbis* f=(lx_vorbis*)user;
    ma_seek_origin anchor;
    if(origin==SEEK_SET)anchor=ma_seek_origin_start;
    else if(origin==SEEK_CUR)anchor=ma_seek_origin_current;
    else if(origin==SEEK_END)anchor=ma_seek_origin_end;
    else return -1;
    return f->seek(f->input,(ma_int64)offset,anchor)==MA_SUCCESS?0:-1;
}
static long lx_vorbis_tell_input(void* user) {
    lx_vorbis* f=(lx_vorbis*)user;ma_int64 result=0;
    return f->tell(f->input,&result)==MA_SUCCESS && result>=0 && result<=LONG_MAX?(long)result:-1L;
}
static ma_result lx_vorbis_ds_seek(ma_data_source* base,ma_uint64 target) {
    lx_vorbis* f=(lx_vorbis*)base;
    if(target>f->frames)return MA_BAD_SEEK;
    return ov_pcm_seek(&f->decoder,(ogg_int64_t)target)==0?MA_SUCCESS:MA_BAD_SEEK;
}
static ma_result lx_vorbis_ds_read(ma_data_source* base,void* out,ma_uint64 asked,ma_uint64* actual) {
    lx_vorbis* f=(lx_vorbis*)base;*actual=0;
    if(!out) {
        const ogg_int64_t at=ov_pcm_tell(&f->decoder);
        if(at<0 || (ma_uint64)at>f->frames)return MA_BAD_SEEK;
        const ma_uint64 rest=f->frames-(ma_uint64)at;
        const ma_uint64 count=asked<rest?asked:rest;
        if(!count)return MA_AT_END;
        if(lx_vorbis_ds_seek(base,(ma_uint64)at+count)!=MA_SUCCESS)return MA_BAD_SEEK;
        *actual=count;return MA_SUCCESS;
    }
    float* pcm=(float*)out;
    while(*actual<asked) {
        float** planar=NULL;
        int link=-1;
        const ma_uint64 rest=asked-*actual;
        const long n=ov_read_float(&f->decoder,&planar,(int)(rest<8192?rest:8192),&link);
        if(n==0)return *actual?MA_SUCCESS:MA_AT_END;
        if(n<0 || !planar || link!=0)return MA_IO_ERROR;
        for(long i=0;i<n;i++)
            for(ma_uint32 c=0;c<f->channels;c++)
                pcm[(*actual+(ma_uint64)i)*f->channels+c]=planar[c][i];
        *actual+=(ma_uint64)n;
    }
    return MA_SUCCESS;
}
static ma_result lx_vorbis_ds_format(ma_data_source* base,ma_format* format,ma_uint32* channels,
        ma_uint32* rate,ma_channel* map,size_t cap) {
    lx_vorbis* f=(lx_vorbis*)base;
    if(format)*format=ma_format_f32;
    if(channels)*channels=f->channels;
    if(rate)*rate=f->rate;
    if(map)ma_channel_map_init_standard(ma_standard_channel_map_vorbis,map,cap,f->channels);
    return MA_SUCCESS;
}
static ma_result lx_vorbis_ds_position(ma_data_source* base,ma_uint64* out) {
    lx_vorbis* f=(lx_vorbis*)base;
    const ogg_int64_t seek=ov_pcm_tell(&f->decoder);
    if(seek<0)return MA_BAD_SEEK;
    *out=(ma_uint64)seek;return MA_SUCCESS;
}
static ma_result lx_vorbis_ds_length(ma_data_source* base,ma_uint64* out) {
    *out=((lx_vorbis*)base)->frames;return MA_SUCCESS;
}
static const ma_data_source_vtable lx_vorbis_data={
    lx_vorbis_ds_read,lx_vorbis_ds_seek,lx_vorbis_ds_format,lx_vorbis_ds_position,lx_vorbis_ds_length,NULL,0
};
static void lx_vorbis_uninit(void* user,ma_data_source* base,const ma_allocation_callbacks* alloc) {
    (void)user;lx_vorbis* f=(lx_vorbis*)base;
    if(!f)return;
    if(f->opened)ov_clear(&f->decoder);
    ma_data_source_uninit(&f->base);
    ma_free(f,alloc);
}
static ma_result lx_vorbis_init(void* user,ma_read_proc read,ma_seek_proc seek,ma_tell_proc tell,void* input,
        const ma_decoding_backend_config* config,const ma_allocation_callbacks* alloc,ma_data_source** out) {
    (void)user;(void)config;*out=NULL;
    if(!read || !seek || !tell)return MA_FORMAT_NOT_SUPPORTED;
    unsigned char header[28];size_t got=0;
    ma_result status=read(input,header,sizeof(header),&got);
    if(seek(input,0,ma_seek_origin_start)!=MA_SUCCESS || status!=MA_SUCCESS ||
        got!=sizeof(header) || memcmp(header,"OggS",4) || header[4]!=0 || !(header[5]&2) || !header[26])
        return MA_FORMAT_NOT_SUPPORTED;
    lx_vorbis* f=(lx_vorbis*)ma_malloc(sizeof(*f),alloc);
    if(!f)return MA_OUT_OF_MEMORY;
    MA_ZERO_OBJECT(f);
    ma_data_source_config ds=ma_data_source_config_init();
    ds.vtable=&lx_vorbis_data;
    if(ma_data_source_init(&ds,&f->base)!=MA_SUCCESS){ma_free(f,alloc);return MA_FORMAT_NOT_SUPPORTED;}
    f->read=read;f->seek=seek;f->tell=tell;f->input=input;
    const ov_callbacks cb={lx_vorbis_input,lx_vorbis_seek_input,NULL,lx_vorbis_tell_input};
    if(ov_open_callbacks(f,&f->decoder,NULL,0,cb)!=0)goto invalid;
    f->opened=MA_TRUE;
    if(ov_streams(&f->decoder)!=1)goto invalid; /* app handles a single consistent audio track */
    const vorbis_info* info=ov_info(&f->decoder,0);
    const ogg_int64_t frames=ov_pcm_total(&f->decoder,0);
    if(!info || info->channels<1 || info->channels>8 || info->rate<8000 || info->rate>192000 || frames<=0 ||
        (ma_uint64)frames>(ma_uint64)info->rate*86400ULL)goto invalid;
    f->channels=(ma_uint32)info->channels;f->rate=(ma_uint32)info->rate;f->frames=(ma_uint64)frames;
    if(ov_pcm_seek(&f->decoder,0)!=0)goto invalid;
    *out=(ma_data_source*)f;
    return MA_SUCCESS;
invalid:
    lx_vorbis_uninit(NULL,(ma_data_source*)f,alloc);
    return MA_FORMAT_NOT_SUPPORTED;
}
static ma_decoding_backend_vtable lx_vorbis_backend={lx_vorbis_init,NULL,NULL,NULL,lx_vorbis_uninit};
#endif
