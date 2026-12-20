#include <assert.h>
#include "../lx_karaoke_ktv_dsp.inc"

int main(void) {
    lx_ktv_dsp dsp;
    lx_ktv_dsp_init(&dsp);
    for (int preset = 0; preset <= 3; ++preset) {
        lx_ktv_dsp_reset(&dsp);
        float peak = 0;
        for (int i = 0; i < 44100; ++i) {
            float x = 0.02f * sinf(0.06269f * i);
            float l, r;
            lx_ktv_dsp_process(&dsp, x, 0.75f, preset, &l, &r);
            assert(isfinite(l) && isfinite(r));
            if (!preset) assert(l == x * 0.75f && r == l);
            peak = fmaxf(peak, fmaxf(fabsf(l), fabsf(r)));
        }
        assert(peak > 0.005f && peak < 0.05f);
    }
    return 0;
}
