/* Real synthetic WAV decode at the precise track boundary without a system audio device. */
#define MA_NO_DEVICE_IO
#define MA_NO_ENGINE
#define MA_NO_ENCODING
#define MINIAUDIO_IMPLEMENTATION
#include "miniaudio.h"
#include "../lx_gapless.inc"
#include "../lx_output_guard.inc"
#include <assert.h>
#include <stdio.h>

static void le16(ma_uint8* p,ma_uint32 v){p[0]=(ma_uint8)v;p[1]=(ma_uint8)(v>>8);}
static void le32(ma_uint8* p,ma_uint32 v){le16(p,v);le16(p+2,v>>16);}
static void wav(ma_uint8* out,ma_uint32 frames,ma_uint32 rate,ma_int16 value) {
    memcpy(out,"RIFF",4);le32(out+4,36+frames*2);
    memcpy(out+8,"WAVEfmt ",8);le32(out+16,16);
    le16(out+20,1);le16(out+22,1);le32(out+24,rate);
    le32(out+28,rate*2);le16(out+32,2);le16(out+34,16);
    memcpy(out+36,"data",4);le32(out+40,frames*2);
    for(ma_uint32 i=0;i<frames;i++)le16(out+44+i*2,(ma_uint16)value);
}
int main(void) {
    ma_uint8 first[44+500*2],next[44+750*2];
    ma_int16 pcm[1250];
    ma_decoder a,b;
    ma_decoder_config cfg=ma_decoder_config_init(ma_format_s16,0,0);
    wav(first,500,48000,1200);wav(next,750,48000,-2500);
    assert(ma_decoder_init_memory(first,sizeof(first),&cfg,&a)==MA_SUCCESS);
    assert(ma_decoder_init_memory(next,sizeof(next),&cfg,&b)==MA_SUCCESS);
    lx_gapless mix;
    assert(lx_gapless_init(&mix,&a,&b)==MA_SUCCESS);
    assert(lx_gapless_arm(&mix,1)==MA_SUCCESS);
    ma_uint64 count=0;
    assert(ma_data_source_read_pcm_frames(&mix,pcm,200,&count)==MA_SUCCESS && count==200);
    assert(lx_gapless_active(&mix)==0);
    assert(ma_data_source_read_pcm_frames(&mix,pcm+200,500,&count)==MA_SUCCESS && count==500);
    assert(lx_gapless_active(&mix)==1); /* sampled 300 old frames then 200 new in one callback */
    assert(ma_data_source_read_pcm_frames(&mix,pcm+700,550,&count)==MA_SUCCESS && count==550);
    for(int i=0;i<1250;i++)assert(pcm[i]==(i<500?1200:-2500)); /* no silence, overlap or sample loss */
    assert(ma_data_source_read_pcm_frames(&mix,pcm,24,&count)==MA_AT_END && count==0);
    ma_data_source_uninit(&mix);ma_decoder_uninit(&b);ma_decoder_uninit(&a);

    assert(ma_decoder_init_memory(first,sizeof(first),&cfg,&a)==MA_SUCCESS);
    assert(ma_decoder_init_memory(next,sizeof(next),&cfg,&b)==MA_SUCCESS);
    assert(lx_gapless_init(&mix,&a,&b)==MA_SUCCESS);
    assert(lx_gapless_arm(&mix,1)==MA_SUCCESS && lx_gapless_cancel(&mix));
    assert(ma_data_source_read_pcm_frames(&mix,pcm,600,&count)==MA_SUCCESS && count==500);
    assert(lx_gapless_active(&mix)==0);assert(pcm[499]==1200);
    ma_uint64 untouched=7;assert(ma_data_source_get_cursor_in_pcm_frames(&b,&untouched)==MA_SUCCESS && untouched==0);
    assert(ma_data_source_read_pcm_frames(&mix,pcm,24,&count)==MA_AT_END && count==0);
    ma_data_source_uninit(&mix);ma_decoder_uninit(&b);ma_decoder_uninit(&a);

    wav(next,750,44100,-2500);
    assert(ma_decoder_init_memory(first,sizeof(first),&cfg,&a)==MA_SUCCESS);
    assert(ma_decoder_init_memory(next,sizeof(next),&cfg,&b)==MA_SUCCESS);
    assert(lx_gapless_init(&mix,&a,&b)==MA_SUCCESS);
    assert(lx_gapless_arm(&mix,1)==MA_FORMAT_NOT_SUPPORTED);
    ma_data_source_uninit(&mix);ma_decoder_uninit(&b);ma_decoder_uninit(&a);
    lx_output_guard output_guard={0};
    float pcm_out[4]={0.2f,-0.3f,0.1f,0.6f};
    lx_output_guard_apply(&output_guard,pcm_out,2,2);
    assert(pcm_out[0]==0.2f && pcm_out[3]==0.6f);
    lx_output_guard_reroute(&output_guard);
    lx_output_guard_apply(&output_guard,pcm_out,2,2);
    assert(lx_output_guard_is_muted(&output_guard));
    for(int i=0;i<4;i++)assert(pcm_out[i]==0.0f);
    lx_output_guard_resume(&output_guard);
    pcm_out[0]=0.7f;
    lx_output_guard_apply(&output_guard,pcm_out,2,2);
    assert(pcm_out[0]==0.7f && !lx_output_guard_is_muted(&output_guard));
    puts("PASS native route change mutes rendered samples until explicit play; fixture only, no physical device");
    puts("PASS gapless transport: exact sample boundary, cancelled decoder never read, incompatible PCM safely rejected");
    return 0;
}
