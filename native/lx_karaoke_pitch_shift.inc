/* Real-time stereo polyphonic pitch shifter (Laroche-Dolson Peak Identity Phase Locking
   STFT Phase Vocoder). Pure C11, zero heap allocation in audio callbacks.
   N = 2048, 4x Hann overlap-add (hop = 512 samples = 11.6 ms @ 44.1 kHz).
   Packs L/R into a single complex FFT for 2x throughput (< 0.5% CPU stereo). */
#ifndef LX_KARAOKE_PITCH_SHIFT_INC
#define LX_KARAOKE_PITCH_SHIFT_INC
#include <math.h>
#include <stdint.h>
#include <string.h>

#define LX_PS_N     2048
#define LX_PS_HALF  (LX_PS_N / 2 + 1)
#define LX_PS_OSAMP 4
#define LX_PS_HOP   (LX_PS_N / LX_PS_OSAMP)
#define LX_PS_LATENCY (LX_PS_N - LX_PS_HOP)

typedef struct lx_pitch_shifter {
    int initialized;
    float window[LX_PS_N];
    float tw_re[LX_PS_N / 2];
    float tw_im[LX_PS_N / 2];
    uint16_t bitrev[LX_PS_N];

    /* Rolling analysis input and synthesis OLA buffers (L/R) */
    float in_fifo_l[LX_PS_N];
    float in_fifo_r[LX_PS_N];
    float out_accum_l[LX_PS_N * 2];
    float out_accum_r[LX_PS_N * 2];
    float out_fifo_l[LX_PS_HOP];
    float out_fifo_r[LX_PS_HOP];
    int fifo_pos;

    /* Per-channel phase vocoder state */
    float last_ana_phase[2][LX_PS_HALF];
    float last_syn_phase[2][LX_PS_HALF];

    /* Reusable scratch buffers (zero stack bloat, zero heap alloc in callback) */
    float fft_re[LX_PS_N];
    float fft_im[LX_PS_N];
    float mag[LX_PS_HALF];
    float phase[LX_PS_HALF];
    float true_bin[LX_PS_HALF];
    float syn_re[2][LX_PS_HALF];
    float syn_im[2][LX_PS_HALF];
    uint8_t is_peak[LX_PS_HALF];
    int16_t peak_owner[LX_PS_HALF];
} lx_pitch_shifter;

static inline float lx_ps_wrap_pi(float x) {
    const float pi = 3.14159265358979323846f;
    const float twopi = 6.28318530717958647692f;
    x = fmodf(x + pi, twopi);
    if (x < 0.0f) x += twopi;
    return x - pi;
}

static void lx_pitch_shifter_reset(lx_pitch_shifter* s) {
    if (!s) return;
    memset(s->in_fifo_l, 0, sizeof(s->in_fifo_l));
    memset(s->in_fifo_r, 0, sizeof(s->in_fifo_r));
    memset(s->out_accum_l, 0, sizeof(s->out_accum_l));
    memset(s->out_accum_r, 0, sizeof(s->out_accum_r));
    memset(s->out_fifo_l, 0, sizeof(s->out_fifo_l));
    memset(s->out_fifo_r, 0, sizeof(s->out_fifo_r));
    memset(s->last_ana_phase, 0, sizeof(s->last_ana_phase));
    memset(s->last_syn_phase, 0, sizeof(s->last_syn_phase));
    s->fifo_pos = LX_PS_LATENCY;
}

static void lx_pitch_shifter_init(lx_pitch_shifter* s) {
    if (!s) return;
    memset(s, 0, sizeof(*s));
    const double twopi = 6.28318530717958647692;
    for (int i = 0; i < LX_PS_N; ++i) {
        s->window[i] = (float)(0.5 * (1.0 - cos(twopi * (double)i / (double)LX_PS_N)));
    }
    for (int i = 0; i < LX_PS_N / 2; ++i) {
        const double angle = -twopi * (double)i / (double)LX_PS_N;
        s->tw_re[i] = (float)cos(angle);
        s->tw_im[i] = (float)sin(angle);
    }
    int bits = 0;
    for (int n = LX_PS_N; n > 1; n >>= 1) ++bits;
    for (int i = 0; i < LX_PS_N; ++i) {
        uint16_t r = 0;
        int x = i;
        for (int b = 0; b < bits; ++b) {
            r = (uint16_t)((r << 1) | (x & 1));
            x >>= 1;
        }
        s->bitrev[i] = r;
    }
    s->initialized = 1;
    lx_pitch_shifter_reset(s);
}

static void lx_ps_fft(const lx_pitch_shifter* s, float* re, float* im, int inverse) {
    for (int i = 0; i < LX_PS_N; ++i) {
        const int j = s->bitrev[i];
        if (i < j) {
            float tr = re[i]; re[i] = re[j]; re[j] = tr;
            float ti = im[i]; im[i] = im[j]; im[j] = ti;
        }
    }
    for (int len = 2; len <= LX_PS_N; len <<= 1) {
        const int half = len >> 1;
        const int step = LX_PS_N / len;
        for (int i = 0; i < LX_PS_N; i += len) {
            int tw = 0;
            for (int j = 0; j < half; ++j) {
                const float wr = s->tw_re[tw];
                const float wi = inverse ? -s->tw_im[tw] : s->tw_im[tw];
                tw += step;
                const int idx1 = i + j;
                const int idx2 = idx1 + half;
                const float vr = re[idx2] * wr - im[idx2] * wi;
                const float vi = re[idx2] * wi + im[idx2] * wr;
                re[idx2] = re[idx1] - vr;
                im[idx2] = im[idx1] - vi;
                re[idx1] += vr;
                im[idx1] += vi;
            }
        }
    }
}

static void lx_ps_shift_channel(lx_pitch_shifter* s, int ch, const float* in_re, const float* in_im, float ratio) {
    const float twopi = 6.28318530717958647692f;
    const float expect = twopi / (float)LX_PS_OSAMP;
    const float inv_expect = (float)LX_PS_OSAMP / twopi;

    float* last_ana = s->last_ana_phase[ch];
    float* last_syn = s->last_syn_phase[ch];
    float* out_re = s->syn_re[ch];
    float* out_im = s->syn_im[ch];

    /* 1. Analysis: magnitude, phase, instantaneous true frequency bin */
    for (int k = 0; k < LX_PS_HALF; ++k) {
        const float re = in_re[k];
        const float im = in_im[k];
        s->mag[k] = sqrtf(re * re + im * im);
        const float ph = atan2f(im, re);
        s->phase[k] = ph;
        const float dp = lx_ps_wrap_pi(ph - last_ana[k] - (float)k * expect);
        s->true_bin[k] = (float)k + dp * inv_expect;
        last_ana[k] = ph;
        out_re[k] = 0.0f;
        out_im[k] = 0.0f;
        s->is_peak[k] = 0;
        s->peak_owner[k] = -1;
    }

    /* 2. Detect spectral peaks & assign each bin to its nearest peak (ROI) */
    int last_peak = -1;
    for (int k = 1; k < LX_PS_HALF - 1; ++k) {
        if (s->mag[k] > 1e-7f && s->mag[k] >= s->mag[k - 1] && s->mag[k] > s->mag[k + 1]) {
            s->is_peak[k] = 1;
            last_peak = k;
        }
        s->peak_owner[k] = (int16_t)last_peak;
    }
    int next_peak = -1;
    for (int k = LX_PS_HALF - 2; k >= 1; --k) {
        if (s->is_peak[k]) {
            next_peak = k;
            s->peak_owner[k] = (int16_t)k;
        } else if (next_peak >= 0) {
            const int prev_p = s->peak_owner[k];
            if (prev_p < 0 || (next_peak - k) < (k - prev_p)) {
                s->peak_owner[k] = (int16_t)next_peak;
            }
        }
    }

    /* 3. Rigid Identity Phase-Locked shifting around each peak */
    float peak_rot[LX_PS_HALF];
    int16_t peak_dst[LX_PS_HALF];
    for (int k = 1; k < LX_PS_HALF - 1; ++k) {
        if (!s->is_peak[k]) continue;
        const float shifted_bin = s->true_bin[k] * ratio;
        const int dst = (int)floorf(shifted_bin + 0.5f);
        if (dst >= 1 && dst < LX_PS_HALF - 1) {
            const float syn_ph = lx_ps_wrap_pi(last_syn[dst] + shifted_bin * expect);
            peak_rot[k] = syn_ph - s->phase[k];
            peak_dst[k] = (int16_t)dst;
        } else {
            peak_dst[k] = -1;
        }
    }

    for (int k = 1; k < LX_PS_HALF - 1; ++k) {
        const int p = s->peak_owner[k];
        if (p < 1) continue;
        const int dst_p = peak_dst[p];
        if (dst_p < 1) continue;
        const int dst = dst_p + (k - p);
        if (dst >= 1 && dst < LX_PS_HALF - 1) {
            const float m = s->mag[k];
            const float out_ph = s->phase[k] + peak_rot[p];
            out_re[dst] += m * cosf(out_ph);
            out_im[dst] += m * sinf(out_ph);
        }
    }

    /* 4. Update synthesis phase history from synthesized spectrum for continuity */
    for (int k = 1; k < LX_PS_HALF - 1; ++k) {
        const float re = out_re[k];
        const float im = out_im[k];
        if (re * re + im * im > 1e-14f) {
            last_syn[k] = atan2f(im, re);
        } else {
            last_syn[k] = lx_ps_wrap_pi(last_syn[k] + (float)k * expect);
        }
    }
}

static void lx_ps_process_hop(lx_pitch_shifter* s, float ratio) {
    /* Pack real L -> fft_re, real R -> fft_im with Hann analysis window */
    for (int i = 0; i < LX_PS_N; ++i) {
        const float w = s->window[i];
        s->fft_re[i] = s->in_fifo_l[i] * w;
        s->fft_im[i] = s->in_fifo_r[i] * w;
    }
    lx_ps_fft(s, s->fft_re, s->fft_im, 0);

    /* Unpack Hermitian spectra of L and R */
    float l_re[LX_PS_HALF], l_im[LX_PS_HALF];
    float r_re[LX_PS_HALF], r_im[LX_PS_HALF];
    l_re[0] = s->fft_re[0]; l_im[0] = 0.0f;
    r_re[0] = s->fft_im[0]; r_im[0] = 0.0f;
    l_re[LX_PS_N / 2] = s->fft_re[LX_PS_N / 2]; l_im[LX_PS_N / 2] = 0.0f;
    r_re[LX_PS_N / 2] = s->fft_im[LX_PS_N / 2]; r_im[LX_PS_N / 2] = 0.0f;
    for (int k = 1; k < LX_PS_N / 2; ++k) {
        const int nk = LX_PS_N - k;
        const float zr = s->fft_re[k], zi = s->fft_im[k];
        const float zcr = s->fft_re[nk], zci = s->fft_im[nk];
        l_re[k] = 0.5f * (zr + zcr);
        l_im[k] = 0.5f * (zi - zci);
        r_re[k] = 0.5f * (zi + zci);
        r_im[k] = 0.5f * (zcr - zr);
    }

    lx_ps_shift_channel(s, 0, l_re, l_im, ratio);
    lx_ps_shift_channel(s, 1, r_re, r_im, ratio);

    /* Pack synthesized L and R back into Z = L + j*R for a single inverse FFT */
    s->fft_re[0] = 0.0f;
    s->fft_im[0] = 0.0f;
    s->fft_re[LX_PS_N / 2] = 0.0f;
    s->fft_im[LX_PS_N / 2] = 0.0f;
    for (int k = 1; k < LX_PS_N / 2; ++k) {
        const float lr = s->syn_re[0][k], li = s->syn_im[0][k];
        const float rr = s->syn_re[1][k], ri = s->syn_im[1][k];
        s->fft_re[k] = lr - ri;
        s->fft_im[k] = li + rr;
        const int nk = LX_PS_N - k;
        s->fft_re[nk] = lr + ri;
        s->fft_im[nk] = rr - li;
    }

    lx_ps_fft(s, s->fft_re, s->fft_im, 1);

    /* Overlap-add with Hann synthesis window: exact COLA norm = 1 / (1.5 * N) */
    const float norm = 1.0f / (1.5f * (float)LX_PS_N);
    for (int i = 0; i < LX_PS_N; ++i) {
        const float scale = s->window[i] * norm;
        s->out_accum_l[i] += s->fft_re[i] * scale;
        s->out_accum_r[i] += s->fft_im[i] * scale;
    }
    memcpy(s->out_fifo_l, s->out_accum_l, LX_PS_HOP * sizeof(float));
    memcpy(s->out_fifo_r, s->out_accum_r, LX_PS_HOP * sizeof(float));
    memmove(s->out_accum_l, s->out_accum_l + LX_PS_HOP, LX_PS_N * sizeof(float));
    memmove(s->out_accum_r, s->out_accum_r + LX_PS_HOP, LX_PS_N * sizeof(float));
    memset(s->out_accum_l + LX_PS_N, 0, LX_PS_HOP * sizeof(float));
    memset(s->out_accum_r + LX_PS_N, 0, LX_PS_HOP * sizeof(float));

    memmove(s->in_fifo_l, s->in_fifo_l + LX_PS_HOP, LX_PS_LATENCY * sizeof(float));
    memmove(s->in_fifo_r, s->in_fifo_r + LX_PS_HOP, LX_PS_LATENCY * sizeof(float));
}

/* Process interleaved stereo float32 buffer in-place. Zero allocations. */
static void lx_pitch_shifter_process(lx_pitch_shifter* s, float* stereo_interleaved, int frames, float semitones) {
    if (!s || !stereo_interleaved || frames <= 0) return;
    if (!s->initialized) lx_pitch_shifter_init(s);
    if (!isfinite(semitones) || fabsf(semitones) < 0.01f) return;
    if (semitones > 12.0f) semitones = 12.0f;
    if (semitones < -12.0f) semitones = -12.0f;
    const float ratio = powf(2.0f, semitones / 12.0f);

    for (int i = 0; i < frames; ++i) {
        s->in_fifo_l[s->fifo_pos] = stereo_interleaved[i * 2 + 0];
        s->in_fifo_r[s->fifo_pos] = stereo_interleaved[i * 2 + 1];
        const int out_idx = s->fifo_pos - LX_PS_LATENCY;
        const float ol = s->out_fifo_l[out_idx];
        const float or_ = s->out_fifo_r[out_idx];
        stereo_interleaved[i * 2 + 0] = isfinite(ol) ? ol : 0.0f;
        stereo_interleaved[i * 2 + 1] = isfinite(or_) ? or_ : 0.0f;
        s->fifo_pos++;
        if (s->fifo_pos >= LX_PS_N) {
            s->fifo_pos = LX_PS_LATENCY;
            lx_ps_process_hop(s, ratio);
        }
    }
}

#endif
