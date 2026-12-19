/* Shared karaoke output soft clip for the native engine and its tests.
   Samples at or below the 0.9 knee pass through bit-for-bit; larger
   magnitudes saturate smoothly toward 1.0 with a continuous unit slope. */
#ifndef LX_KARAOKE_SOFT_CLIP_INC
#define LX_KARAOKE_SOFT_CLIP_INC

#include <math.h>

static inline float lx_karaoke_soft_clip(float sample) {
    if (!isfinite(sample)) return 0.0f;
    const float magnitude = fabsf(sample);
    if (magnitude <= 0.9f) return sample;
    float limited = 0.9f + 0.1f * tanhf((magnitude - 0.9f) / 0.1f);
    if (limited > 1.0f) limited = 1.0f;
    return sample < 0.0f ? -limited : limited;
}

#endif
