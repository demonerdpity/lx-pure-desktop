/* Render-route event keeps the next OS output silent until the session pauses.
   Never stop a miniaudio device from its own notification/render callback. */
typedef struct {
    MA_ATOMIC(4, ma_uint32) muted;
} lx_output_guard;
static void lx_output_guard_reroute(lx_output_guard* guard) {ma_atomic_store_32(&guard->muted,1);}
static void lx_output_guard_resume(lx_output_guard* guard) {ma_atomic_store_32(&guard->muted,0);}
static ma_bool32 lx_output_guard_is_muted(const lx_output_guard* guard) {return ma_atomic_load_32(&guard->muted)!=0;}
static void lx_output_guard_apply(const lx_output_guard* guard,float* output,ma_uint64 frames,ma_uint32 channels) {
    if(!lx_output_guard_is_muted(guard) || !output || !channels || frames>((size_t)-1)/sizeof(float)/channels)return;
    MA_ZERO_MEMORY(output,(size_t)frames*channels*sizeof(float));
}
