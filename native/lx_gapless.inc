/* Native double-buffer transport for playlist handoff. Both slots use the same PCM
   format; nonmatching encodings/rates take the normal safe reopen path. The audio
   callback never acquires a lock, touches the network, or destroys a decoder. */
typedef struct {
    ma_data_source_base base;
    ma_data_source* slots[2];
    ma_format format;
    ma_uint32 channels,rate;
    ma_channel map[MA_MAX_CHANNELS];
    MA_ATOMIC(4, ma_uint32) state; /* bit0 active, bit1 armed, high bits generation */
} lx_gapless;

static ma_uint32 lx_gapless_active(const lx_gapless* p) {return ma_atomic_load_32(&p->state)&1U;}
static ma_data_source* lx_gapless_current(lx_gapless* p) {return p->slots[lx_gapless_active(p)];}
static ma_result lx_gapless_read(ma_data_source* base,void* out,ma_uint64 frames,ma_uint64* received) {
    lx_gapless* p=(lx_gapless*)base;ma_uint64 first=0,second=0;
    ma_uint32 state=ma_atomic_load_32(&p->state);
    ma_result r=ma_data_source_read_pcm_frames(p->slots[state&1U],out,frames,&first);
    *received=first;
    /* Only confirmed EOF can play the next song. An empty network buffer or read error never jumps. */
    if(first>=frames || (r!=MA_SUCCESS && r!=MA_AT_END))return r;
    state=ma_atomic_load_32(&p->state);
    if((state&2U)==0)return first?MA_SUCCESS:MA_AT_END;
    ma_uint32 published=((state+4U)&~3U)|((state^1U)&1U);
    if(!ma_atomic_compare_exchange_strong_32(&p->state,&state,published))return first?MA_SUCCESS:MA_AT_END;
    if(out)out=ma_offset_ptr(out,first*ma_get_bytes_per_frame(p->format,p->channels));
    r=ma_data_source_read_pcm_frames(p->slots[published&1U],out,frames-first,&second);
    *received+=second;
    return *received && (r==MA_AT_END || r==MA_SUCCESS)?MA_SUCCESS:r;
}
static ma_result lx_gapless_seek(ma_data_source* base,ma_uint64 frame) {
    return ma_data_source_seek_to_pcm_frame(lx_gapless_current((lx_gapless*)base),frame);
}
static ma_result lx_gapless_cursor(ma_data_source* base,ma_uint64* out) {
    return ma_data_source_get_cursor_in_pcm_frames(lx_gapless_current((lx_gapless*)base),out);
}
static ma_result lx_gapless_length(ma_data_source* base,ma_uint64* out) {
    return ma_data_source_get_length_in_pcm_frames(lx_gapless_current((lx_gapless*)base),out);
}
static ma_result lx_gapless_format(ma_data_source* base,ma_format* f,ma_uint32* c,ma_uint32* r,ma_channel* m,size_t n) {
    lx_gapless* p=(lx_gapless*)base;
    if(f)*f=p->format;
    if(c)*c=p->channels;
    if(r)*r=p->rate;
    if(m)for(size_t i=0;i<n;i++)m[i]=i<p->channels?p->map[i]:MA_CHANNEL_NONE;
    return MA_SUCCESS;
}
static const ma_data_source_vtable lx_gapless_vtable={
    lx_gapless_read,lx_gapless_seek,lx_gapless_format,lx_gapless_cursor,lx_gapless_length,NULL,0
};
static ma_result lx_gapless_init(lx_gapless* p,ma_data_source* one,ma_data_source* two) {
    if(!p || !one || !two || one==two)return MA_INVALID_ARGS;
    MA_ZERO_OBJECT(p);
    p->slots[0]=one;p->slots[1]=two;
    ma_result found=ma_data_source_get_data_format(one,&p->format,&p->channels,&p->rate,p->map,MA_MAX_CHANNELS);
    if(found!=MA_SUCCESS || p->format==ma_format_unknown || !p->channels || !p->rate)return MA_INVALID_OPERATION;
    ma_data_source_config c=ma_data_source_config_init();
    c.vtable=&lx_gapless_vtable;
    return ma_data_source_init(&c,&p->base);
}
static ma_result lx_gapless_arm(lx_gapless* p,ma_uint32 index) {
    ma_uint32 state=ma_atomic_load_32(&p->state),channels=0,rate=0;
    ma_format format=ma_format_unknown;
    ma_channel map[MA_MAX_CHANNELS];
    if(index>1 || (state&2U) || index==(state&1U))return MA_INVALID_OPERATION;
    ma_result ok=ma_data_source_get_data_format(p->slots[index],&format,&channels,&rate,map,MA_MAX_CHANNELS);
    if(ok!=MA_SUCCESS || format!=p->format || channels!=p->channels || rate!=p->rate ||
        memcmp(map,p->map,channels*sizeof(ma_channel))!=0)return MA_FORMAT_NOT_SUPPORTED;
    ma_uint64 pos=0, length=0;
    if(ma_data_source_get_cursor_in_pcm_frames(p->slots[index],&pos)!=MA_SUCCESS || pos!=0 ||
        ma_data_source_get_length_in_pcm_frames(p->slots[index],&length)!=MA_SUCCESS || !length)return MA_INVALID_OPERATION;
    return ma_atomic_compare_exchange_strong_32(&p->state,&state,(state+4U)|2U)?MA_SUCCESS:MA_BUSY;
}
/* If this returns true, the producer may dispose the unused deck; otherwise the
   audio callback might have already started it and the producer must reconcile. */
static ma_bool32 lx_gapless_cancel(lx_gapless* p) {
    ma_uint32 state=ma_atomic_load_32(&p->state);
    if((state&2U)==0)return MA_FALSE;
    return ma_atomic_compare_exchange_strong_32(&p->state,&state,(state+4U)&~2U);
}
