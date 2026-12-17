/* Reference Ogg/Opus decoder, with file/range I/O supplied only by the app.
   The separately distributed HTTP component is not compiled or linked. */
#ifdef LX_ENABLE_OPUS
#include <opusfile.h>

typedef struct {
    ma_data_source_base base;
    OggOpusFile* decoder;
    ma_read_proc read;
    ma_seek_proc seek;
    ma_tell_proc tell;
    void* input;
    ma_uint32 channels;
    ma_uint64 frames;
} lx_opus;

static int lx_opus_input(void* user,unsigned char* out,int count) {
    lx_opus* f=(lx_opus*)user;
    size_t actual=0;
    if(count<0)return -1;
    if(!count)return 0;
    const ma_result r=f->read(f->input,out,(size_t)count,&actual);
    return (r==MA_SUCCESS || r==MA_AT_END) && actual<=(size_t)count ? (int)actual:-1;
}
static int lx_opus_seek_input(void* user,opus_int64 offset,int origin) {
    lx_opus* f=(lx_opus*)user;
    ma_seek_origin anchor;
    if(origin==SEEK_SET)anchor=ma_seek_origin_start;
    else if(origin==SEEK_CUR)anchor=ma_seek_origin_current;
    else if(origin==SEEK_END)anchor=ma_seek_origin_end;
    else return -1;
    return f->seek(f->input,(ma_int64)offset,anchor)==MA_SUCCESS?0:-1;
}
static opus_int64 lx_opus_tell_input(void* user) {
    lx_opus* f=(lx_opus*)user;ma_int64 position=0;
    return f->tell(f->input,&position)==MA_SUCCESS && position>=0?(opus_int64)position:-1;
}
static ma_result lx_opus_ds_seek(ma_data_source* base,ma_uint64 target) {
    lx_opus* f=(lx_opus*)base;
    if(target>f->frames)return MA_BAD_SEEK;
    return op_pcm_seek(f->decoder,(opus_int64)target)==0?MA_SUCCESS:MA_BAD_SEEK;
}
static ma_result lx_opus_ds_read(ma_data_source* base,void* out,ma_uint64 asked,ma_uint64* actual) {
    lx_opus* f=(lx_opus*)base;*actual=0;
    if(!out) {
        const opus_int64 pos=op_pcm_tell(f->decoder);
        if(pos<0 || (ma_uint64)pos>f->frames)return MA_BAD_SEEK;
        const ma_uint64 remaining=f->frames-(ma_uint64)pos;
        const ma_uint64 count=asked<remaining?asked:remaining;
        if(!count)return MA_AT_END;
        if(lx_opus_ds_seek(base,(ma_uint64)pos+count)!=MA_SUCCESS)return MA_BAD_SEEK;
        *actual=count;return MA_SUCCESS;
    }
    float* pcm=(float*)out;
    while(*actual<asked) {
        const ma_uint64 remaining=asked-*actual;
        const int frames=(int)(remaining<8192?remaining:8192);
        int link=-1;
        int got=op_read_float(f->decoder,pcm+*actual*f->channels,frames*(int)f->channels,&link);
        if(!got)return *actual?MA_SUCCESS:MA_AT_END;
        if(got<0 || got>frames || link!=0)return MA_IO_ERROR;
        *actual+=(ma_uint64)got;
    }
    return MA_SUCCESS;
}
static ma_result lx_opus_ds_format(ma_data_source* base,ma_format* format,ma_uint32* channels,
        ma_uint32* rate,ma_channel* map,size_t cap) {
    lx_opus* f=(lx_opus*)base;
    if(format)*format=ma_format_f32;
    if(channels)*channels=f->channels;
    if(rate)*rate=48000;
    if(map)ma_channel_map_init_standard(ma_standard_channel_map_vorbis,map,cap,f->channels);
    return MA_SUCCESS;
}
static ma_result lx_opus_ds_position(ma_data_source* base,ma_uint64* out) {
    const opus_int64 position=op_pcm_tell(((lx_opus*)base)->decoder);
    if(position<0)return MA_BAD_SEEK;
    *out=(ma_uint64)position;return MA_SUCCESS;
}
static ma_result lx_opus_ds_length(ma_data_source* base,ma_uint64* out) {
    *out=((lx_opus*)base)->frames;return MA_SUCCESS;
}
static const ma_data_source_vtable lx_opus_data={
    lx_opus_ds_read,lx_opus_ds_seek,lx_opus_ds_format,lx_opus_ds_position,lx_opus_ds_length,NULL,0
};
static void lx_opus_uninit(void* user,ma_data_source* base,const ma_allocation_callbacks* alloc) {
    (void)user; lx_opus* f=(lx_opus*)base;
    if(!f)return;
    if(f->decoder)op_free(f->decoder);
    ma_data_source_uninit(&f->base);
    ma_free(f,alloc);
}
static ma_result lx_opus_init(void* user,ma_read_proc read,ma_seek_proc seek,ma_tell_proc tell,void* input,
        const ma_decoding_backend_config* config,const ma_allocation_callbacks* alloc,ma_data_source** out) {
    (void)user;(void)config;*out=NULL;
    if(!read || !seek || !tell)return MA_FORMAT_NOT_SUPPORTED;
    unsigned char page[36];size_t used=0;
    ma_result status=read(input,page,sizeof(page),&used);
    if(seek(input,0,ma_seek_origin_start)!=MA_SUCCESS || status!=MA_SUCCESS || used!=sizeof(page) ||
        memcmp(page,"OggS",4) || page[4]!=0 || !(page[5]&2) || page[26]!=1 ||
        memcmp(page+28,"OpusHead",8))return MA_FORMAT_NOT_SUPPORTED;
    lx_opus* f=(lx_opus*)ma_malloc(sizeof(*f),alloc);
    if(!f)return MA_OUT_OF_MEMORY;
    MA_ZERO_OBJECT(f);
    ma_data_source_config ds=ma_data_source_config_init();
    ds.vtable=&lx_opus_data;
    if(ma_data_source_init(&ds,&f->base)!=MA_SUCCESS){ma_free(f,alloc);return MA_FORMAT_NOT_SUPPORTED;}
    f->read=read;f->seek=seek;f->tell=tell;f->input=input;
    const OpusFileCallbacks cb={lx_opus_input,lx_opus_seek_input,lx_opus_tell_input,NULL};
    int failure=0;
    f->decoder=op_open_callbacks(f,&cb,NULL,0,&failure);
    if(!f->decoder || !op_seekable(f->decoder) || op_link_count(f->decoder)!=1)goto invalid;
    const OpusHead* head=op_head(f->decoder,0);
    const opus_int64 frames=op_pcm_total(f->decoder,0);
    if(!head || head->channel_count<1 || head->channel_count>8 ||
        (head->mapping_family!=0 && head->mapping_family!=1) || frames<=0 || frames>48000LL*86400LL)goto invalid;
    f->channels=(ma_uint32)head->channel_count;f->frames=(ma_uint64)frames;
    *out=(ma_data_source*)f;
    return MA_SUCCESS;
invalid:
    lx_opus_uninit(NULL,(ma_data_source*)f,alloc);
    return MA_FORMAT_NOT_SUPPORTED;
}
static ma_decoding_backend_vtable lx_opus_backend={lx_opus_init,NULL,NULL,NULL,lx_opus_uninit};
#endif
