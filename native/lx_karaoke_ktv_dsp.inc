/* Studio-grade low-latency vocal DSP chain for desktop ear-return & review parity.
   Pure C11, fixed buffers only: zero heap allocations, zero locks in audio callbacks.
   Dry bypasses DSP bit-for-bit.
   Effects chain:
     1. 2nd-order 85 Hz Butterworth HPF (+ sub-rumble filter above 8x gain)
     2. Smooth soft-knee downward expander / noise floor gate
     3. dB-domain soft-knee RMS/Peak hybrid vocal compressor
     4. Dynamic surgical De-Esser (6.5 kHz sidechain bandpass)
     5. Musical 4-band studio vocal EQ (185 Hz warmth, 330 Hz mud cut, 3.2 kHz presence, 10.5 kHz air)
     6. Dattorro Figure-8 modulated Plate Reverb (4 input allpasses + LFO-modulated tank + 7-tap stereo)
     7. Optional warm stereo slapback echo (KTV / Hall) */
#ifndef LX_KARAOKE_KTV_DSP_INC
#define LX_KARAOKE_KTV_DSP_INC
#include <math.h>
#include <string.h>

#define LX_MON_PRESET_DRY 0
#define LX_MON_PRESET_KTV 1
#define LX_MON_PRESET_STUDIO 2
#define LX_MON_PRESET_HALL 3

/* Pre-delay up to ~28 ms at 44.1 kHz */
#define LX_KTV_PREDELAY_MAX 1240

/* Dattorro Figure-8 Plate Reverb prime delay lengths at 44.1 kHz */
#define LX_DAT_IN_AP1 210
#define LX_DAT_IN_AP2 158
#define LX_DAT_IN_AP3 561
#define LX_DAT_IN_AP4 410

#define LX_DAT_MOD_AP_A_BASE 995
#define LX_DAT_MOD_AP_A_BUF  1024 /* >= base + 16 */
#define LX_DAT_DEL_A1        6590
#define LX_DAT_AP_A2         2664
#define LX_DAT_DEL_A2        5505

#define LX_DAT_MOD_AP_B_BASE 1343
#define LX_DAT_MOD_AP_B_BUF  1376 /* >= base + 16 */
#define LX_DAT_DEL_B1        6241
#define LX_DAT_AP_B2         3931
#define LX_DAT_DEL_B2        4681

/* Warm stereo slapback echo: 145 ms L, 160 ms R */
#define LX_KTV_ECHO_L 6395
#define LX_KTV_ECHO_R 7056

typedef struct lx_ktv_biquad {
    float b0, b1, b2, a1, a2;
    float z1, z2;
} lx_ktv_biquad;

typedef struct lx_ktv_dsp {
    int initialized;
    float enhance;

    /* 1. 2nd-order 85 Hz Butterworth HPF + sub-rumble tracker */
    lx_ktv_biquad hpf;
    float rumble_lp;

    /* 2. Soft downward expander / gate */
    float gate_env;
    float gate_gain;

    /* 3. Vocal compressor (RMS/Peak hybrid) */
    float comp_env;
    float comp_gain;

    /* 4. Dynamic De-Esser (6.5 kHz sidechain bandpass) */
    lx_ktv_biquad deess_sc;
    float deess_sib_env;
    float deess_body_env;
    float deess_amt;

    /* 5. Musical 4-band studio vocal EQ */
    lx_ktv_biquad eq_warm;     /* 185 Hz +1.4 dB */
    lx_ktv_biquad eq_mud;      /* 330 Hz -1.8 dB */
    lx_ktv_biquad eq_presence; /* 3200 Hz +2.2 dB */
    lx_ktv_biquad eq_air;      /* 10500 Hz +1.8 dB */

    /* 6. Dattorro Figure-8 Plate Reverb */
    float pre[LX_KTV_PREDELAY_MAX];
    int pre_idx;
    float rev_bw_lp;
    float rev_in_hp_x, rev_in_hp_y;

    float in_ap1[LX_DAT_IN_AP1];
    float in_ap2[LX_DAT_IN_AP2];
    float in_ap3[LX_DAT_IN_AP3];
    float in_ap4[LX_DAT_IN_AP4];
    int in_ap1_i, in_ap2_i, in_ap3_i, in_ap4_i;

    float mod_ap_a[LX_DAT_MOD_AP_A_BUF];
    float del_a1[LX_DAT_DEL_A1];
    float ap_a2[LX_DAT_AP_A2];
    float del_a2[LX_DAT_DEL_A2];
    int mod_ap_a_i, del_a1_i, ap_a2_i, del_a2_i;
    float damp_a;

    float mod_ap_b[LX_DAT_MOD_AP_B_BUF];
    float del_b1[LX_DAT_DEL_B1];
    float ap_b2[LX_DAT_AP_B2];
    float del_b2[LX_DAT_DEL_B2];
    int mod_ap_b_i, del_b1_i, ap_b2_i, del_b2_i;
    float damp_b;

    float tank_out_a;
    float tank_out_b;

    /* Quadrature LFO phasor (~0.68 Hz) for zero-trig tank modulation */
    float lfo_x, lfo_y;
    float lfo_cos, lfo_sin;
    int lfo_renorm_cnt;

    /* 7. Warm stereo slapback echo */
    float echo_l[LX_KTV_ECHO_L];
    float echo_r[LX_KTV_ECHO_R];
    int echo_l_idx, echo_r_idx;
    float echo_lp_l, echo_lp_r;
} lx_ktv_dsp;

static inline float lx_ktv_flush_denormal(float v) {
    return fabsf(v) < 1e-20f ? 0.0f : v;
}

static inline float lx_ktv_biquad_run(lx_ktv_biquad* f, float x) {
    const float y = f->b0 * x + f->z1;
    f->z1 = f->b1 * x - f->a1 * y + f->z2;
    f->z2 = f->b2 * x - f->a2 * y;
    return y;
}

static void lx_ktv_biquad_hpf(lx_ktv_biquad* f, float freq, float q) {
    const float twopi = 6.28318530717958647692f;
    const float w0 = twopi * freq / 44100.0f;
    const float c = cosf(w0);
    const float alpha = sinf(w0) / (2.0f * q);
    const float a0 = 1.0f + alpha;
    f->b0 = ((1.0f + c) * 0.5f) / a0;
    f->b1 = (-(1.0f + c)) / a0;
    f->b2 = ((1.0f + c) * 0.5f) / a0;
    f->a1 = (-2.0f * c) / a0;
    f->a2 = (1.0f - alpha) / a0;
}

static void lx_ktv_biquad_bpf(lx_ktv_biquad* f, float freq, float q) {
    const float twopi = 6.28318530717958647692f;
    const float w0 = twopi * freq / 44100.0f;
    const float c = cosf(w0);
    const float alpha = sinf(w0) / (2.0f * q);
    const float a0 = 1.0f + alpha;
    f->b0 = alpha / a0;
    f->b1 = 0.0f;
    f->b2 = -alpha / a0;
    f->a1 = (-2.0f * c) / a0;
    f->a2 = (1.0f - alpha) / a0;
}

static void lx_ktv_biquad_peak(lx_ktv_biquad* f, float freq, float q, float db) {
    const float twopi = 6.28318530717958647692f;
    const float A = powf(10.0f, db / 40.0f);
    const float w0 = twopi * freq / 44100.0f;
    const float c = cosf(w0);
    const float alpha = sinf(w0) / (2.0f * q);
    const float a0 = 1.0f + alpha / A;
    f->b0 = (1.0f + alpha * A) / a0;
    f->b1 = (-2.0f * c) / a0;
    f->b2 = (1.0f - alpha * A) / a0;
    f->a1 = (-2.0f * c) / a0;
    f->a2 = (1.0f - alpha / A) / a0;
}

static void lx_ktv_biquad_highshelf(lx_ktv_biquad* f, float freq, float slope, float db) {
    const float twopi = 6.28318530717958647692f;
    const float A = powf(10.0f, db / 40.0f);
    const float w0 = twopi * freq / 44100.0f;
    const float c = cosf(w0);
    const float alpha = sinf(w0) * 0.5f * sqrtf((A + 1.0f / A) * (1.0f / slope - 1.0f) + 2.0f);
    const float sq = 2.0f * sqrtf(A) * alpha;
    const float a0 = (A + 1.0f) - (A - 1.0f) * c + sq;
    f->b0 = (A * ((A + 1.0f) + (A - 1.0f) * c + sq)) / a0;
    f->b1 = (-2.0f * A * ((A - 1.0f) + (A + 1.0f) * c)) / a0;
    f->b2 = (A * ((A + 1.0f) + (A - 1.0f) * c - sq)) / a0;
    f->a1 = (2.0f * ((A - 1.0f) - (A + 1.0f) * c)) / a0;
    f->a2 = ((A + 1.0f) - (A - 1.0f) * c - sq) / a0;
}

static void lx_ktv_dsp_coeffs(lx_ktv_dsp* d) {
    lx_ktv_biquad_hpf(&d->hpf, 85.0f, 0.70710678f);
    lx_ktv_biquad_bpf(&d->deess_sc, 6500.0f, 1.4f);
    lx_ktv_biquad_peak(&d->eq_warm, 185.0f, 0.9f, 1.4f);
    lx_ktv_biquad_peak(&d->eq_mud, 330.0f, 1.2f, -1.8f);
    lx_ktv_biquad_peak(&d->eq_presence, 3200.0f, 1.1f, 2.2f);
    lx_ktv_biquad_highshelf(&d->eq_air, 10500.0f, 0.7f, 1.8f);

    const float lfo_w = 6.28318530717958647692f * 0.68f / 44100.0f;
    d->lfo_cos = cosf(lfo_w);
    d->lfo_sin = sinf(lfo_w);
    d->lfo_x = 1.0f;
    d->lfo_y = 0.0f;
    d->lfo_renorm_cnt = 0;
    d->initialized = 1;
}

static void lx_ktv_dsp_init(lx_ktv_dsp* d) {
    memset(d, 0, sizeof(*d));
    lx_ktv_dsp_coeffs(d);
    d->comp_gain = 1.0f;
}

static void lx_ktv_dsp_reset(lx_ktv_dsp* d) {
    if (!d->initialized) {
        lx_ktv_dsp_init(d);
        return;
    }
    d->enhance = 0.0f;
    d->hpf.z1 = d->hpf.z2 = 0.0f;
    d->rumble_lp = 0.0f;
    d->gate_env = 0.0f;
    d->gate_gain = 0.0f;
    d->comp_env = 0.0f;
    d->comp_gain = 1.0f;
    d->deess_sc.z1 = d->deess_sc.z2 = 0.0f;
    d->deess_sib_env = 0.0f;
    d->deess_body_env = 0.0f;
    d->deess_amt = 0.0f;
    d->eq_warm.z1 = d->eq_warm.z2 = 0.0f;
    d->eq_mud.z1 = d->eq_mud.z2 = 0.0f;
    d->eq_presence.z1 = d->eq_presence.z2 = 0.0f;
    d->eq_air.z1 = d->eq_air.z2 = 0.0f;

    memset(d->pre, 0, sizeof(d->pre));
    d->pre_idx = 0;
    d->rev_bw_lp = 0.0f;
    d->rev_in_hp_x = d->rev_in_hp_y = 0.0f;

    memset(d->in_ap1, 0, sizeof(d->in_ap1));
    memset(d->in_ap2, 0, sizeof(d->in_ap2));
    memset(d->in_ap3, 0, sizeof(d->in_ap3));
    memset(d->in_ap4, 0, sizeof(d->in_ap4));
    d->in_ap1_i = d->in_ap2_i = d->in_ap3_i = d->in_ap4_i = 0;

    memset(d->mod_ap_a, 0, sizeof(d->mod_ap_a));
    memset(d->del_a1, 0, sizeof(d->del_a1));
    memset(d->ap_a2, 0, sizeof(d->ap_a2));
    memset(d->del_a2, 0, sizeof(d->del_a2));
    d->mod_ap_a_i = d->del_a1_i = d->ap_a2_i = d->del_a2_i = 0;
    d->damp_a = 0.0f;

    memset(d->mod_ap_b, 0, sizeof(d->mod_ap_b));
    memset(d->del_b1, 0, sizeof(d->del_b1));
    memset(d->ap_b2, 0, sizeof(d->ap_b2));
    memset(d->del_b2, 0, sizeof(d->del_b2));
    d->mod_ap_b_i = d->del_b1_i = d->ap_b2_i = d->del_b2_i = 0;
    d->damp_b = 0.0f;

    d->tank_out_a = 0.0f;
    d->tank_out_b = 0.0f;
    d->lfo_x = 1.0f;
    d->lfo_y = 0.0f;
    d->lfo_renorm_cnt = 0;

    memset(d->echo_l, 0, sizeof(d->echo_l));
    memset(d->echo_r, 0, sizeof(d->echo_r));
    d->echo_l_idx = d->echo_r_idx = 0;
    d->echo_lp_l = d->echo_lp_r = 0.0f;
}

static inline float lx_dat_ap_run(float* buf, int* idx_ptr, int len, float input, float g) {
    const int idx = *idx_ptr;
    const float delayed = buf[idx];
    const float v = lx_ktv_flush_denormal(input - g * delayed);
    buf[idx] = v;
    *idx_ptr = idx + 1 >= len ? 0 : idx + 1;
    return delayed + g * v;
}

static inline float lx_dat_mod_ap_run(float* buf, int* idx_ptr, int buf_len, float delay_samples,
        float input, float g) {
    const int w = *idx_ptr;
    float r = (float)w - delay_samples;
    if (r < 0.0f) r += (float)buf_len;
    int i0 = (int)r;
    if (i0 >= buf_len) i0 -= buf_len;
    int i1 = i0 + 1;
    if (i1 >= buf_len) i1 = 0;
    const float frac = r - (float)((int)r);
    const float delayed = buf[i0] + (buf[i1] - buf[i0]) * frac;
    const float v = lx_ktv_flush_denormal(input + g * delayed);
    buf[w] = v;
    *idx_ptr = w + 1 >= buf_len ? 0 : w + 1;
    return delayed - g * v;
}

static inline float lx_dat_delay_run(float* buf, int* idx_ptr, int len, float input) {
    const int idx = *idx_ptr;
    const float y = buf[idx];
    buf[idx] = lx_ktv_flush_denormal(input);
    *idx_ptr = idx + 1 >= len ? 0 : idx + 1;
    return y;
}

static inline float lx_dat_tap(const float* buf, int write_idx, int len, int offset) {
    int pos = write_idx - offset;
    if (pos < 0) pos += len;
    return buf[pos];
}

static void lx_ktv_dsp_process_ex(lx_ktv_dsp* d, float in_sample, float mon_gain, int preset,
        float wet_override, float* out_l, float* out_r) {
    if (!d->initialized) lx_ktv_dsp_init(d);
    if (preset < 0) preset = 0;
    if (preset > 3) preset = 3;
    const float x = isfinite(in_sample) ? in_sample : 0.0f;
    if (!isfinite(mon_gain) || mon_gain < 0.0f) mon_gain = 0.0f;
    if (preset == LX_MON_PRESET_DRY) {
        *out_l = *out_r = x * mon_gain;
        return;
    }

    /* 1. 2nd-order 85 Hz Butterworth HPF + subtle sub-rumble filter above 8x gain */
    const float hp = lx_ktv_biquad_run(&d->hpf, x);
    const float mix = d->enhance;
    d->rumble_lp += 0.0085f * (hp - d->rumble_lp);
    const float voice = hp - mix * 0.85f * d->rumble_lp;

    /* 2. Soft-knee downward expander / smooth noise floor gate */
    const float abs_hp = fabsf(voice);
    d->gate_env += (abs_hp - d->gate_env) * (abs_hp > d->gate_env ? 0.012f : 0.00045f);
    const float floor_lo = 0.0011f + 0.0005f * mix;
    const float floor_span = 0.0038f;
    const float open = fminf(1.0f, fmaxf(0.0f, (d->gate_env - floor_lo) / floor_span));
    /* Smooth cubic ease-in avoids hard chopping on vocal tails */
    const float smooth_open = open * open * (3.0f - 2.0f * open);
    const float gate_target = smooth_open * (1.0f - mix * (1.0f - smooth_open));
    const float close_rate = 0.0018f / (1.0f + 9.0f * mix);
    d->gate_gain += (gate_target - d->gate_gain) * (gate_target > d->gate_gain ? 0.025f : close_rate);
    float g = voice * d->gate_gain;

    /* 3. Studio soft-knee vocal compressor (keeps weak signals strictly linear, tames loud peaks) */
    const float abs_pre = fabsf(g);
    d->comp_env += (abs_pre - d->comp_env) * (abs_pre > d->comp_env ? 0.0032f : 0.00024f);
    const float comp_thresh = 0.22f / (1.0f + 5.0f * mix);
    float target_comp_gain = 1.0f;
    if (d->comp_env > comp_thresh) {
        const float ratio_exp = -0.62f - 0.14f * mix; /* ~2.6:1 to ~4.1:1 */
        target_comp_gain = powf(d->comp_env / comp_thresh, ratio_exp);
    }
    d->comp_gain += (target_comp_gain - d->comp_gain) * (target_comp_gain < d->comp_gain ? 0.015f : 0.0012f);
    g *= d->comp_gain;

    /* 4. Dynamic surgical De-Esser (sidechain 6.5 kHz bandpass) */
    const float sib = lx_ktv_biquad_run(&d->deess_sc, g);
    const float abs_sib = fabsf(sib);
    const float abs_body = fabsf(g);
    d->deess_sib_env += (abs_sib - d->deess_sib_env) * (abs_sib > d->deess_sib_env ? 0.018f : 0.0012f);
    d->deess_body_env += (abs_body - d->deess_body_env) * (abs_body > d->deess_body_env ? 0.008f : 0.0007f);
    const float sib_ratio = d->deess_sib_env / (d->deess_body_env + 0.006f);
    const float deess_target = fminf(0.55f, fmaxf(0.0f, (sib_ratio - 0.28f) * 1.45f));
    d->deess_amt += (deess_target - d->deess_amt) * (deess_target > d->deess_amt ? 0.025f : 0.002f);
    g -= sib * d->deess_amt;

    /* 5. Musical 4-band studio vocal EQ */
    g = lx_ktv_biquad_run(&d->eq_warm, g);
    g = lx_ktv_biquad_run(&d->eq_mud, g);
    const float presence = lx_ktv_biquad_run(&d->eq_presence, g);
    g = presence + 0.25f * mix * (presence - g);
    g = lx_ktv_biquad_run(&d->eq_air, g);
    const float dry = g * mon_gain;

    /* 6. Dattorro Figure-8 Modulated Plate Reverb */
    float decay, damp, wet, echo_mix;
    int pre_samples;
    if (preset == LX_MON_PRESET_KTV) {
        decay = 0.62f; damp = 0.36f; wet = 0.34f; echo_mix = 0.025f; pre_samples = 794;  /* 18 ms */
    } else if (preset == LX_MON_PRESET_STUDIO) {
        decay = 0.46f; damp = 0.48f; wet = 0.22f; echo_mix = 0.0f;   pre_samples = 441;  /* 10 ms */
    } else {
        decay = 0.75f; damp = 0.26f; wet = 0.45f; echo_mix = 0.07f;  pre_samples = 1146; /* 26 ms */
    }
    if (wet_override >= 0.0f) {
        wet = fminf(0.85f, fmaxf(0.0f, wet_override));
    }

    /* Pre-delay ring */
    int pre_read = d->pre_idx - pre_samples;
    if (pre_read < 0) pre_read += LX_KTV_PREDELAY_MAX;
    const float pre_out = d->pre[pre_read];
    d->pre[d->pre_idx] = dry;
    if (++d->pre_idx >= LX_KTV_PREDELAY_MAX) d->pre_idx = 0;

    /* Clean reverb input: 180 Hz HPF + warm bandwidth LPF */
    const float rev_hp = 0.9748f * (d->rev_in_hp_y + pre_out - d->rev_in_hp_x);
    d->rev_in_hp_x = pre_out;
    d->rev_in_hp_y = lx_ktv_flush_denormal(rev_hp);
    d->rev_bw_lp = lx_ktv_flush_denormal(d->rev_bw_lp + 0.68f * (rev_hp - d->rev_bw_lp));

    /* 4 cascaded input allpass diffusers */
    float diff = lx_dat_ap_run(d->in_ap1, &d->in_ap1_i, LX_DAT_IN_AP1, d->rev_bw_lp, 0.75f);
    diff = lx_dat_ap_run(d->in_ap2, &d->in_ap2_i, LX_DAT_IN_AP2, diff, 0.75f);
    diff = lx_dat_ap_run(d->in_ap3, &d->in_ap3_i, LX_DAT_IN_AP3, diff, 0.625f);
    diff = lx_dat_ap_run(d->in_ap4, &d->in_ap4_i, LX_DAT_IN_AP4, diff, 0.625f);

    /* Advance quadrature LFO phasor */
    const float nx = d->lfo_x * d->lfo_cos - d->lfo_y * d->lfo_sin;
    const float ny = d->lfo_x * d->lfo_sin + d->lfo_y * d->lfo_cos;
    d->lfo_x = nx;
    d->lfo_y = ny;
    if (++d->lfo_renorm_cnt >= 1024) {
        d->lfo_renorm_cnt = 0;
        const float inv = 1.0f / sqrtf(d->lfo_x * d->lfo_x + d->lfo_y * d->lfo_y + 1e-12f);
        d->lfo_x *= inv;
        d->lfo_y *= inv;
    }

    /* Modulated Figure-8 Tank Half A */
    float ta = diff + decay * d->tank_out_b;
    ta = lx_dat_mod_ap_run(d->mod_ap_a, &d->mod_ap_a_i, LX_DAT_MOD_AP_A_BUF,
        (float)LX_DAT_MOD_AP_A_BASE + 12.0f * d->lfo_x, ta, 0.70f);
    ta = lx_dat_delay_run(d->del_a1, &d->del_a1_i, LX_DAT_DEL_A1, ta);
    d->damp_a = lx_ktv_flush_denormal(ta * (1.0f - damp) + d->damp_a * damp);
    ta = lx_dat_ap_run(d->ap_a2, &d->ap_a2_i, LX_DAT_AP_A2, d->damp_a * decay, 0.50f);
    const float next_out_a = lx_dat_delay_run(d->del_a2, &d->del_a2_i, LX_DAT_DEL_A2, ta);

    /* Modulated Figure-8 Tank Half B */
    float tb = diff + decay * d->tank_out_a;
    tb = lx_dat_mod_ap_run(d->mod_ap_b, &d->mod_ap_b_i, LX_DAT_MOD_AP_B_BUF,
        (float)LX_DAT_MOD_AP_B_BASE + 12.0f * d->lfo_y, tb, 0.70f);
    tb = lx_dat_delay_run(d->del_b1, &d->del_b1_i, LX_DAT_DEL_B1, tb);
    d->damp_b = lx_ktv_flush_denormal(tb * (1.0f - damp) + d->damp_b * damp);
    tb = lx_dat_ap_run(d->ap_b2, &d->ap_b2_i, LX_DAT_AP_B2, d->damp_b * decay, 0.50f);
    const float next_out_b = lx_dat_delay_run(d->del_b2, &d->del_b2_i, LX_DAT_DEL_B2, tb);

    d->tank_out_a = lx_ktv_flush_denormal(next_out_a);
    d->tank_out_b = lx_ktv_flush_denormal(next_out_b);

    /* 7-tap decorrelated stereo plate output */
    float rev_l =
        + lx_dat_tap(d->del_b1, d->del_b1_i, LX_DAT_DEL_B1, 394)
        + lx_dat_tap(d->del_b1, d->del_b1_i, LX_DAT_DEL_B1, 4401)
        - lx_dat_tap(d->ap_b2,  d->ap_b2_i,  LX_DAT_AP_B2,  2831)
        + lx_dat_tap(d->del_b2, d->del_b2_i, LX_DAT_DEL_B2, 2954)
        - lx_dat_tap(d->del_a1, d->del_a1_i, LX_DAT_DEL_A1, 2945)
        - lx_dat_tap(d->ap_a2,  d->ap_a2_i,  LX_DAT_AP_A2,  277)
        - lx_dat_tap(d->del_a2, d->del_a2_i, LX_DAT_DEL_A2, 1578);

    float rev_r =
        + lx_dat_tap(d->del_a1, d->del_a1_i, LX_DAT_DEL_A1, 522)
        + lx_dat_tap(d->del_a1, d->del_a1_i, LX_DAT_DEL_A1, 5368)
        - lx_dat_tap(d->ap_a2,  d->ap_a2_i,  LX_DAT_AP_A2,  1817)
        + lx_dat_tap(d->del_a2, d->del_a2_i, LX_DAT_DEL_A2, 3956)
        - lx_dat_tap(d->del_b1, d->del_b1_i, LX_DAT_DEL_B1, 3124)
        - lx_dat_tap(d->ap_b2,  d->ap_b2_i,  LX_DAT_AP_B2,  496)
        - lx_dat_tap(d->del_b2, d->del_b2_i, LX_DAT_DEL_B2, 179);

    float out_l_val = dry + rev_l * (wet * 0.24f);
    float out_r_val = dry + rev_r * (wet * 0.24f);

    /* 7. Warm stereo slapback echo (damped 0.20 feedback) */
    const float el = d->echo_l[d->echo_l_idx];
    d->echo_lp_l = lx_ktv_flush_denormal(d->echo_lp_l + (el - d->echo_lp_l) * 0.30f);
    d->echo_l[d->echo_l_idx] = lx_ktv_flush_denormal(dry + d->echo_lp_l * 0.20f);
    if (++d->echo_l_idx >= LX_KTV_ECHO_L) d->echo_l_idx = 0;

    const float er = d->echo_r[d->echo_r_idx];
    d->echo_lp_r = lx_ktv_flush_denormal(d->echo_lp_r + (er - d->echo_lp_r) * 0.30f);
    d->echo_r[d->echo_r_idx] = lx_ktv_flush_denormal(dry + d->echo_lp_r * 0.20f);
    if (++d->echo_r_idx >= LX_KTV_ECHO_R) d->echo_r_idx = 0;

    out_l_val += el * echo_mix;
    out_r_val += er * echo_mix;

    *out_l = isfinite(out_l_val) ? out_l_val : 0.0f;
    *out_r = isfinite(out_r_val) ? out_r_val : 0.0f;
}

static void lx_ktv_dsp_process(lx_ktv_dsp* d, float in_sample, float mon_gain, int preset,
        float* out_l, float* out_r) {
    lx_ktv_dsp_process_ex(d, in_sample, mon_gain, preset, -1.0f, out_l, out_r);
}

#endif
