/* Low-latency KTV vocal monitor chain for the live ear-return path.
   Pure C11, fixed buffers only: no heap allocation in audio callbacks.
   Dry bypasses DSP. Effects: 90 Hz HPF -> soft gate -> compressor -> presence/air EQ
   -> pre-delayed stereo Freeverb-lite + subtle stereo KTV echo. */
#ifndef LX_KARAOKE_KTV_DSP_INC
#define LX_KARAOKE_KTV_DSP_INC
#include <math.h>
#include <string.h>

#define LX_MON_PRESET_DRY 0
#define LX_MON_PRESET_KTV 1
#define LX_MON_PRESET_STUDIO 2
#define LX_MON_PRESET_HALL 3

#define LX_KTV_PREDELAY 529
#define LX_KTV_COMBS 4
#define LX_KTV_COMB_MAX 1379
#define LX_KTV_AP_MAX 579
#define LX_KTV_ECHO_L 6395
#define LX_KTV_ECHO_R 7056

typedef struct lx_ktv_biquad {
    float b0, b1, b2, a1, a2;
    float z1, z2;
} lx_ktv_biquad;

typedef struct lx_ktv_dsp {
    /* 90 Hz 1st-order HPF */
    float hp_x, hp_y, hp_coef;
    float enhance, rumble_lp;
    /* Gate + preamp compressor envelopes */
    float gate_env, gate_gain;
    float comp_env;
    /* Presence bell + air high-shelf (44.1 kHz coefficients) */
    lx_ktv_biquad eq_presence;
    lx_ktv_biquad eq_air;
    /* 12 ms pre-delay into the stereo Freeverb-lite */
    float pre[LX_KTV_PREDELAY];
    int pre_idx;
    /* 4 damped combs L + 4 damped combs R */
    float comb[LX_KTV_COMBS * 2][LX_KTV_COMB_MAX];
    int comb_idx[LX_KTV_COMBS * 2];
    float comb_store[LX_KTV_COMBS * 2];
    /* 2 series allpasses per channel: L (556, 441), R (579, 464) */
    float ap[4][LX_KTV_AP_MAX];
    int ap_idx[4];
    /* Stereo KTV echo: 145 ms L, 160 ms R, low-pass damped feedback */
    float echo_l[LX_KTV_ECHO_L];
    float echo_r[LX_KTV_ECHO_R];
    int echo_l_idx, echo_r_idx;
    float echo_lp_l, echo_lp_r;
} lx_ktv_dsp;

static const int lx_ktv_comb_len[8] = {
    1116, 1188, 1277, 1356, 1139, 1211, 1300, 1379
};
static const int lx_ktv_ap_len[4] = { 556, 441, 579, 464 };

static float lx_ktv_biquad_run(lx_ktv_biquad* f, float x) {
    const float y = f->b0 * x + f->z1;
    f->z1 = f->b1 * x - f->a1 * y + f->z2;
    f->z2 = f->b2 * x - f->a2 * y;
    return y;
}

/* 44.1 kHz RBJ coefficients: presence bell 3200 Hz Q=1 +3 dB, air shelf 8500 Hz S=0.7 +2 dB. */
static void lx_ktv_dsp_coeffs(lx_ktv_dsp* d) {
    const float twopi = 6.28318530717958647692f;
    float A = powf(10.0f, 3.0f / 40.0f);
    float w0 = twopi * 3200.0f / 44100.0f;
    float alpha = sinf(w0) / 2.0f;
    float c = cosf(w0);
    float a0 = 1.0f + alpha / A;
    d->eq_presence.b0 = (1.0f + alpha * A) / a0;
    d->eq_presence.b1 = (-2.0f * c) / a0;
    d->eq_presence.b2 = (1.0f - alpha * A) / a0;
    d->eq_presence.a1 = (-2.0f * c) / a0;
    d->eq_presence.a2 = (1.0f - alpha / A) / a0;

    A = powf(10.0f, 2.0f / 40.0f);
    w0 = twopi * 8500.0f / 44100.0f;
    c = cosf(w0);
    alpha = sinf(w0) / 2.0f * sqrtf((A + 1.0f / A) * (1.0f / 0.7f - 1.0f) + 2.0f);
    const float sq = 2.0f * sqrtf(A) * alpha;
    a0 = (A + 1.0f) - (A - 1.0f) * c + sq;
    d->eq_air.b0 = (A * ((A + 1.0f) + (A - 1.0f) * c + sq)) / a0;
    d->eq_air.b1 = (-2.0f * A * ((A - 1.0f) + (A + 1.0f) * c)) / a0;
    d->eq_air.b2 = (A * ((A + 1.0f) + (A - 1.0f) * c - sq)) / a0;
    d->eq_air.a1 = (2.0f * ((A - 1.0f) - (A + 1.0f) * c)) / a0;
    d->eq_air.a2 = ((A + 1.0f) - (A - 1.0f) * c - sq) / a0;

    d->hp_coef = 1.0f / (1.0f + twopi * 90.0f / 44100.0f);
}

static void lx_ktv_dsp_init(lx_ktv_dsp* d) {
    memset(d, 0, sizeof(*d));
    lx_ktv_dsp_coeffs(d);
}

static void lx_ktv_dsp_reset(lx_ktv_dsp* d) {
    d->hp_x = 0.0f;
    d->hp_y = 0.0f;
    d->enhance = d->rumble_lp = 0.0f;
    d->gate_env = 0.0f;
    d->gate_gain = 0.0f;
    d->comp_env = 0.0f;
    d->eq_presence.z1 = d->eq_presence.z2 = 0.0f;
    d->eq_air.z1 = d->eq_air.z2 = 0.0f;
    memset(d->pre, 0, sizeof(d->pre));
    d->pre_idx = 0;
    memset(d->comb, 0, sizeof(d->comb));
    memset(d->comb_idx, 0, sizeof(d->comb_idx));
    memset(d->comb_store, 0, sizeof(d->comb_store));
    memset(d->ap, 0, sizeof(d->ap));
    memset(d->ap_idx, 0, sizeof(d->ap_idx));
    memset(d->echo_l, 0, sizeof(d->echo_l));
    memset(d->echo_r, 0, sizeof(d->echo_r));
    d->echo_l_idx = d->echo_r_idx = 0;
    d->echo_lp_l = d->echo_lp_r = 0.0f;
}

static float lx_ktv_comb_run(lx_ktv_dsp* d, int i, int len, float input, float room, float damp) {
    float* buf = d->comb[i];
    const int idx = d->comb_idx[i];
    const float y = buf[idx];
    d->comb_store[i] = y * (1.0f - damp) + d->comb_store[i] * damp;
    buf[idx] = input + d->comb_store[i] * room;
    d->comb_idx[i] = idx + 1 >= len ? 0 : idx + 1;
    return y;
}

static float lx_ktv_ap_run(lx_ktv_dsp* d, int i, int len, float input) {
    float* buf = d->ap[i];
    const int idx = d->ap_idx[i];
    const float bufout = buf[idx];
    buf[idx] = input + bufout * 0.5f;
    d->ap_idx[i] = idx + 1 >= len ? 0 : idx + 1;
    return bufout - input;
}

static void lx_ktv_dsp_process(lx_ktv_dsp* d, float in_sample, float mon_gain, int preset,
        float* out_l, float* out_r) {
    if (preset < 0) preset = 0;
    if (preset > 3) preset = 3;
    float x = isfinite(in_sample) ? in_sample : 0.0f;
    if (!isfinite(mon_gain) || mon_gain < 0.0f) mon_gain = 0.0f;
    if (preset == LX_MON_PRESET_DRY) {
        *out_l = *out_r = x * mon_gain;
        return;
    }

    /* 1. 90 Hz 1st-order HPF */
    const float hp = d->hp_coef * (d->hp_y + x - d->hp_x);
    d->hp_x = x;
    d->hp_y = hp;

    /* Fade in a second low cut (~65 Hz). Track the filter even below 8x. */
    const float mix = d->enhance;
    d->rumble_lp += 0.0092f * (hp - d->rumble_lp);
    const float voice = hp - mix * d->rumble_lp;

    /* 2. Ease into silence; slow closure (~125 ms at 24x) preserves phrase ends. */
    const float abs_hp = fabsf(voice);
    d->gate_env += (abs_hp - d->gate_env) * (abs_hp > d->gate_env ? 0.01f : 0.0005f);
    const float open = fminf(1.0f, fmaxf(0.0f, (d->gate_env - 0.001f) / 0.004f));
    const float gate_target = open * (1.0f - mix * (1.0f - open));
    const float close_rate = 0.002f / (1.0f + 10.0f * mix);
    d->gate_gain += (gate_target - d->gate_gain) * (gate_target > d->gate_gain ? 0.02f : close_rate);
    float g = voice * d->gate_gain;

    /* 3. Compress the envelope, not individual waveform peaks. */
    const float abs_pre = fabsf(g);
    d->comp_env += (abs_pre - d->comp_env) * (abs_pre > d->comp_env ? 0.0045f : 0.00025f);
    const float threshold = 0.35f / (1.0f + 13.0f * mix);
    if (d->comp_env > threshold) g *= powf(d->comp_env / threshold, -0.5f - 0.3f * mix);

    /* 4. Presence + air EQ */
    const float presence = lx_ktv_biquad_run(&d->eq_presence, g);
    g = presence + 0.35f * mix * (presence - g);
    g = lx_ktv_biquad_run(&d->eq_air, g);
    const float dry = g * mon_gain;

    /* 5. Stereo Freeverb-lite fed through the 12 ms pre-delay */
    float room, damp, wet, echo_mix;
    if (preset == LX_MON_PRESET_KTV) {
        room = 0.78f; damp = 0.25f; wet = 0.34f; echo_mix = 0.03f;
    } else if (preset == LX_MON_PRESET_STUDIO) {
        room = 0.62f; damp = 0.35f; wet = 0.22f; echo_mix = 0.0f;
    } else if (preset == LX_MON_PRESET_HALL) {
        room = 0.88f; damp = 0.20f; wet = 0.45f; echo_mix = 0.12f;
    } else {
        room = 0.0f; damp = 0.0f; wet = 0.0f; echo_mix = 0.0f;
    }
    const float rev_in = d->pre[d->pre_idx] * 0.015f;
    d->pre[d->pre_idx] = dry;
    if (++d->pre_idx >= LX_KTV_PREDELAY) d->pre_idx = 0;
    float sum_l = 0.0f;
    float sum_r = 0.0f;
    for (int i = 0; i < LX_KTV_COMBS; i++) {
        sum_l += lx_ktv_comb_run(d, i, lx_ktv_comb_len[i], rev_in, room, damp);
        sum_r += lx_ktv_comb_run(d, i + LX_KTV_COMBS, lx_ktv_comb_len[i + LX_KTV_COMBS], rev_in, room, damp);
    }
    sum_l = lx_ktv_ap_run(d, 0, lx_ktv_ap_len[0], sum_l);
    sum_l = lx_ktv_ap_run(d, 1, lx_ktv_ap_len[1], sum_l);
    sum_r = lx_ktv_ap_run(d, 2, lx_ktv_ap_len[2], sum_r);
    sum_r = lx_ktv_ap_run(d, 3, lx_ktv_ap_len[3], sum_r);
    float out_l_val = dry + sum_l * wet * 3.0f;
    float out_r_val = dry + sum_r * wet * 3.0f;

    /* 6. Subtle KTV stereo echo, low-pass damped 0.22 feedback */
    const float el = d->echo_l[d->echo_l_idx];
    d->echo_lp_l += (el - d->echo_lp_l) * 0.35f;
    d->echo_l[d->echo_l_idx] = dry + d->echo_lp_l * 0.22f;
    if (++d->echo_l_idx >= LX_KTV_ECHO_L) d->echo_l_idx = 0;
    const float er = d->echo_r[d->echo_r_idx];
    d->echo_lp_r += (er - d->echo_lp_r) * 0.35f;
    d->echo_r[d->echo_r_idx] = dry + d->echo_lp_r * 0.22f;
    if (++d->echo_r_idx >= LX_KTV_ECHO_R) d->echo_r_idx = 0;
    out_l_val += el * echo_mix;
    out_r_val += er * echo_mix;

    *out_l = isfinite(out_l_val) ? out_l_val : 0.0f;
    *out_r = isfinite(out_r_val) ? out_r_val : 0.0f;
}

#endif
