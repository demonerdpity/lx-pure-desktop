#include <assert.h>
#include <stdio.h>
#include "../lx_karaoke_ktv_dsp.inc"

int main(void) {
    lx_ktv_dsp dsp;
    lx_ktv_dsp_init(&dsp);

    /* 1. All presets stay finite and bounded on nominal 440 Hz vocal tone. */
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

    /* 2. 2nd-order 85 Hz HPF rejects 35 Hz plosive/rumble by > 14 dB. */
    {
        lx_ktv_dsp_reset(&dsp);
        double in_e = 0.0, out_e = 0.0;
        for (int i = 0; i < 22050; ++i) {
            float x = 0.08f * sinf(6.2831853f * 35.0f * i / 44100.0f);
            float l, r;
            lx_ktv_dsp_process_ex(&dsp, x, 1.0f, LX_MON_PRESET_STUDIO, 0.0f, &l, &r);
            if (i >= 4410) {
                in_e += (double)x * x;
                out_e += (double)l * l;
            }
        }
        double atten_db = 10.0 * log10((in_e + 1e-12) / (out_e + 1e-12));
        assert(atten_db > 14.0);
    }

    /* 3. Dynamic De-Esser activates on harsh 6.5 kHz sibilance without hurting 440 Hz vowels. */
    {
        lx_ktv_dsp_reset(&dsp);
        for (int i = 0; i < 8820; ++i) {
            float x = 0.12f * sinf(6.2831853f * 440.0f * i / 44100.0f);
            float l, r;
            lx_ktv_dsp_process_ex(&dsp, x, 1.0f, LX_MON_PRESET_STUDIO, 0.0f, &l, &r);
        }
        assert(dsp.deess_amt < 0.02f);

        for (int i = 0; i < 8820; ++i) {
            float x = 0.12f * sinf(6.2831853f * 6500.0f * i / 44100.0f);
            float l, r;
            lx_ktv_dsp_process_ex(&dsp, x, 1.0f, LX_MON_PRESET_STUDIO, 0.0f, &l, &r);
        }
        assert(dsp.deess_amt > 0.25f);
    }

    /* 4. Dattorro plate reverb produces decorrelated stereo tail that decays smoothly. */
    {
        lx_ktv_dsp_reset(&dsp);
        for (int i = 0; i < 4410; ++i) {
            float x = 0.15f * sinf(6.2831853f * 523.25f * i / 44100.0f);
            float l, r;
            lx_ktv_dsp_process(&dsp, x, 1.0f, LX_MON_PRESET_HALL, &l, &r);
        }
        double early_e = 0.0, late_e = 0.0, stereo_diff = 0.0;
        for (int i = 0; i < 66150; ++i) {
            float l, r;
            lx_ktv_dsp_process(&dsp, 0.0f, 1.0f, LX_MON_PRESET_HALL, &l, &r);
            assert(isfinite(l) && isfinite(r));
            double e = (double)l * l + (double)r * r;
            if (i < 11025) {
                early_e += e;
                stereo_diff += fabsf(l - r);
            } else if (i >= 55125) {
                late_e += e;
            }
        }
        assert(early_e > 1.0 && stereo_diff > 5.0);
        assert(late_e < early_e * 0.25);
    }

    printf("verify_karaoke_monitor: all studio DSP checks passed\n");
    return 0;
}
