#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "../lx_karaoke_pitch_shift.inc"

/* Estimate dominant frequency via positive-going zero-crossing interval over settled signal. */
static double estimate_freq_hz(const float* stereo, int ch, int start_frame, int end_frame) {
    double first_zc = -1.0;
    double last_zc = -1.0;
    int crossings = 0;
    for (int i = start_frame + 1; i < end_frame; ++i) {
        const float a = stereo[(i - 1) * 2 + ch];
        const float b = stereo[i * 2 + ch];
        if (a <= 0.0f && b > 0.0f) {
            const double frac = (double)(-a) / (double)(b - a);
            const double pos = (double)(i - 1) + frac;
            if (first_zc < 0.0) first_zc = pos;
            last_zc = pos;
            crossings++;
        }
    }
    if (crossings < 4 || last_zc <= first_zc) return 0.0;
    const double avg_period = (last_zc - first_zc) / (double)(crossings - 1);
    return 44100.0 / avg_period;
}

int main(void) {
    lx_pitch_shifter* s = (lx_pitch_shifter*)calloc(1, sizeof(lx_pitch_shifter));
    assert(s != NULL);
    lx_pitch_shifter_init(s);

    const float shifts[] = { -6.0f, -3.0f, -1.0f, 0.0f, 1.0f, 2.0f, 6.0f };
    const int total_frames = 44100; /* 1 second */
    const double f_left = 440.0;
    const double f_right = 554.36526; /* C#5 */
    const double twopi = 6.28318530717958647692;
    float* buf = (float*)malloc((size_t)total_frames * 2 * sizeof(float));
    assert(buf != NULL);

    for (size_t idx = 0; idx < sizeof(shifts) / sizeof(shifts[0]); ++idx) {
        const float st = shifts[idx];
        lx_pitch_shifter_reset(s);
        for (int i = 0; i < total_frames; ++i) {
            buf[i * 2 + 0] = (float)(0.4 * sin(twopi * f_left * (double)i / 44100.0));
            buf[i * 2 + 1] = (float)(0.4 * sin(twopi * f_right * (double)i / 44100.0));
        }

        /* Process in realistic 512-frame chunks */
        for (int off = 0; off < total_frames; off += 512) {
            int n = total_frames - off;
            if (n > 512) n = 512;
            lx_pitch_shifter_process(s, buf + off * 2, n, st);
        }

        double rms_l = 0.0, rms_r = 0.0;
        const int settle = 8192;
        for (int i = settle; i < total_frames; ++i) {
            const float l = buf[i * 2 + 0];
            const float r = buf[i * 2 + 1];
            assert(isfinite(l) && isfinite(r));
            assert(fabsf(l) < 1.2f && fabsf(r) < 1.2f);
            rms_l += (double)l * l;
            rms_r += (double)r * r;
        }
        rms_l = sqrt(rms_l / (double)(total_frames - settle));
        rms_r = sqrt(rms_r / (double)(total_frames - settle));

        const double ratio = pow(2.0, (double)st / 12.0);
        const double want_l = f_left * ratio;
        const double want_r = f_right * ratio;
        const double got_l = estimate_freq_hz(buf, 0, settle, total_frames);
        const double got_r = estimate_freq_hz(buf, 1, settle, total_frames);
        printf("shift=%+4.1f st: L=%.2f Hz (want %.2f, rms=%.3f) | R=%.2f Hz (want %.2f, rms=%.3f)\n",
            (double)st, got_l, want_l, rms_l, got_r, want_r, rms_r);

        assert(fabs(got_l - want_l) < 2.0);
        assert(fabs(got_r - want_r) < 2.5);
        assert(rms_l > 0.22 && rms_l < 0.35);
        assert(rms_r > 0.22 && rms_r < 0.35);
    }

    free(buf);
    free(s);
    printf("verify_karaoke_pitch_shift: all checks passed\n");
    return 0;
}
