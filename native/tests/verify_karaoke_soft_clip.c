/* Native verification for the shared karaoke soft clip.
   Includes the production lxaudio.c so the tests exercise the exact
   lx_karaoke_soft_clip function and both playback callback paths. */
#include "../lxaudio.c"
#include <float.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int checks = 0;
static int failures = 0;

#define CHECK(cond, ...) do { \
    ++checks; \
    if (!(cond)) { \
        ++failures; \
        fprintf(stderr, "FAIL %s:%d: ", __FILE__, __LINE__); \
        fprintf(stderr, __VA_ARGS__); \
        fputc('\n', stderr); \
    } \
} while (0)

static uint32_t bits_of(float value) {
    uint32_t bits = 0;
    memcpy(&bits, &value, sizeof(bits));
    return bits;
}

/* Current Kotlin KaraokeAudioDsp.softClip formula, kept as a parity oracle. */
static float kotlin_soft_clip(float value) {
    if (!isfinite(value)) return 0.0f;
    const float magnitude = fabsf(value);
    if (magnitude <= 0.9f) return value;
    const float limited = 0.9f + 0.1f * tanhf((magnitude - 0.9f) / 0.1f);
    return value < 0.0f ? -limited : limited;
}

static void test_identity(void) {
    const float values[] = {
        0.0f, -0.0f, 0.05f, -0.05f, 0.3f, -0.3f, 0.6f, -0.6f, 0.9f, -0.9f
    };
    for (size_t i = 0; i < sizeof(values) / sizeof(values[0]); i++) {
        const float got = lx_karaoke_soft_clip(values[i]);
        CHECK(bits_of(got) == bits_of(values[i]),
            "expected bit-exact identity for %.9g: got %.9g", (double)values[i], (double)got);
        CHECK(isfinite(got) && fabsf(got) <= 1.0f,
            "output not finite/bounded for %.9g", (double)values[i]);
    }
}

static void test_knee_continuity(void) {
    const float knee = 0.9f;
    const float below = nextafterf(knee, 0.0f);
    const float above = nextafterf(knee, 1.0f);
    CHECK(bits_of(lx_karaoke_soft_clip(below)) == bits_of(below), "below knee not exact");
    CHECK(bits_of(lx_karaoke_soft_clip(knee)) == bits_of(knee), "at knee not exact");
    const float y_above = lx_karaoke_soft_clip(above);
    CHECK(fabsf(y_above - above) < 1e-6f, "above knee jump: %.9g", (double)y_above);
    CHECK(y_above >= knee, "above knee below knee");

    const float h = 0.001f;
    const float left_slope = (lx_karaoke_soft_clip(knee) - lx_karaoke_soft_clip(knee - h)) / h;
    const float right_slope = (lx_karaoke_soft_clip(knee + h) - lx_karaoke_soft_clip(knee)) / h;
    CHECK(fabsf(left_slope - 1.0f) < 1e-4f, "left slope %.9g", (double)left_slope);
    CHECK(fabsf(right_slope - 1.0f) < 0.01f, "right slope %.9g", (double)right_slope);
    for (int i = -8; i <= 8; i++) {
        if (i == 0) continue;
        const float magnitude = knee + (float)i * 0.0005f;
        const float positive = lx_karaoke_soft_clip(magnitude);
        const float negative = lx_karaoke_soft_clip(-magnitude);
        CHECK(positive == -negative, "asymmetry at %.9g", (double)magnitude);
    }
}

static void test_monotonic_and_symmetry(void) {
    const int steps = 8000;
    const float start = -4.0f;
    const float step = 0.001f;
    float previous = lx_karaoke_soft_clip(start);
    for (int i = 0; i <= steps; i++) {
        const float x = start + (float)i * step;
        const float y = lx_karaoke_soft_clip(x);
        if (i > 0) CHECK(y >= previous, "not monotonic at %.9g: %.9g < %.9g", (double)x, (double)y, (double)previous);
        previous = y;
        const float opposite = lx_karaoke_soft_clip(-x);
        CHECK(isfinite(y) && fabsf(y) <= 1.0f, "not finite/bounded at %.9g", (double)x);
        CHECK(y == -opposite, "not odd at %.9g", (double)x);
    }
}

static void test_special_and_extreme(void) {
    const float non_finite[] = {NAN, -NAN, INFINITY, -INFINITY};
    for (size_t i = 0; i < sizeof(non_finite) / sizeof(non_finite[0]); i++) {
        const float got = lx_karaoke_soft_clip(non_finite[i]);
        CHECK(bits_of(got) == bits_of(0.0f), "non-finite input did not return +0");
    }
    const float extreme[] = {
        2.0f, 5.0f, 10.0f, 100.0f, FLT_MAX, -2.0f, -5.0f, -10.0f, -100.0f, -FLT_MAX
    };
    for (size_t i = 0; i < sizeof(extreme) / sizeof(extreme[0]); i++) {
        const float x = extreme[i];
        const float got = lx_karaoke_soft_clip(x);
        CHECK(isfinite(got) && fabsf(got) <= 1.0f, "extreme %.9g not bounded: %.9g", (double)x, (double)got);
        CHECK(fabsf(got) > 0.9f, "extreme %.9g not saturated: %.9g", (double)x, (double)got);
        if (x > 0.0f) CHECK(got > 0.0f, "positive extreme lost sign");
        else CHECK(got < 0.0f, "negative extreme lost sign");
    }
    CHECK(lx_karaoke_soft_clip(FLT_MAX) == 1.0f, "FLT_MAX did not reach +1");
    CHECK(lx_karaoke_soft_clip(-FLT_MAX) == -1.0f, "-FLT_MAX did not reach -1");

    uint32_t state = 0x9e3779b9u;
    for (int i = 0; i < 50000; i++) {
        state = state * 1664525u + 1013904223u;
        float x = 0.0f;
        memcpy(&x, &state, sizeof(x));
        const float got = lx_karaoke_soft_clip(x);
        CHECK(isfinite(got) && fabsf(got) <= 1.0f, "random input %.9g not bounded", (double)x);
        if (isfinite(x) && fabsf(x) <= 0.9f) {
            CHECK(bits_of(got) == bits_of(x), "random identity failed for %.9g", (double)x);
        }
    }
}

static void test_kotlin_parity(void) {
    for (int i = -10000; i <= 10000; i++) {
        const float x = (float)i * 0.001f;
        const float got = lx_karaoke_soft_clip(x);
        const float want = kotlin_soft_clip(x);
        CHECK(fabsf(got - want) <= 2e-5f, "Kotlin parity failed at %.9g: %.9g vs %.9g",
            (double)x, (double)got, (double)want);
    }
}

static double wave_thd(float amplitude, float gain, double* fundamental_out,
        float* max_linear_error, float* max_kotlin_error, float* linear_samples) {
    enum { N = 44100, CYCLES = 997 };
    const double pi = 3.14159265358979323846;
    float* output = (float*)malloc((size_t)N * sizeof(float));
    if (!output) {
        CHECK(0, "out of memory for THD test");
        return 0.0;
    }
    double max_kotlin = 0.0;
    float max_linear = 0.0f;
    for (int n = 0; n < N; n++) {
        const double angle = 2.0 * pi * (double)CYCLES * (double)n / (double)N;
        const float x = (float)(amplitude * sin(angle)) * gain;
        const float y = lx_karaoke_soft_clip(x);
        output[n] = y;
        const float linear_error = fabsf(y - x);
        if (linear_error > max_linear) max_linear = linear_error;
        if (linear_error == 0.0f) (*linear_samples) += 1.0f;
        const float kotlin_error = fabsf(y - kotlin_soft_clip(x));
        if ((double)kotlin_error > max_kotlin) max_kotlin = (double)kotlin_error;
    }
    double fundamental_re = 0.0;
    double fundamental_im = 0.0;
    for (int n = 0; n < N; n++) {
        const double angle = 2.0 * pi * (double)CYCLES * (double)n / (double)N;
        fundamental_re += (double)output[n] * cos(angle);
        fundamental_im += (double)output[n] * sin(angle);
    }
    const double fundamental = 2.0 / (double)N * sqrt(fundamental_re * fundamental_re +
        fundamental_im * fundamental_im);
    double harmonic_power = 0.0;
    for (int harmonic = 2; harmonic <= 10; harmonic++) {
        double re = 0.0;
        double im = 0.0;
        for (int n = 0; n < N; n++) {
            const double angle = 2.0 * pi * (double)CYCLES * (double)harmonic * (double)n / (double)N;
            re += (double)output[n] * cos(angle);
            im += (double)output[n] * sin(angle);
        }
        const double amplitude_h = 2.0 / (double)N * sqrt(re * re + im * im);
        harmonic_power += amplitude_h * amplitude_h;
    }
    free(output);
    if (fundamental_out) *fundamental_out = fundamental;
    if (max_linear_error) *max_linear_error = max_linear;
    if (max_kotlin_error) *max_kotlin_error = (float)max_kotlin;
    return fundamental > 0.0 ? sqrt(harmonic_power) / fundamental : 0.0;
}

static void test_integer_period_sine_thd(void) {
    const struct { float amplitude; float gain; } cases[] = {
        {0.3f, 1.0f}, {0.6f, 1.0f}, {0.9f, 1.0f}, {0.3f, 2.0f}
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        double fundamental = 0.0;
        float max_linear = 0.0f;
        float max_kotlin = 0.0f;
        float linear_samples = 0.0f;
        const double thd = wave_thd(cases[i].amplitude, cases[i].gain, &fundamental,
            &max_linear, &max_kotlin, &linear_samples);
        const float expected_fundamental = cases[i].amplitude * cases[i].gain;
        printf("  THD amp=%.2f gain=%.2f: thd=%.3e fundamental=%.6f linear_samples=%.0f\n",
            (double)cases[i].amplitude, (double)cases[i].gain, thd, fundamental, (double)linear_samples);
        CHECK(thd < 1e-4, "ordinary sine THD too high: %.3e", thd);
        CHECK(fabsf((float)fundamental - expected_fundamental) < 2e-4f,
            "fundamental mismatch: %.6f vs %.6f", fundamental, (double)expected_fundamental);
        CHECK(max_linear == 0.0f, "ordinary sine not exact linear: max error %.3e", (double)max_linear);
        CHECK(max_kotlin <= 2e-5f, "ordinary sine Kotlin mismatch: %.3e", (double)max_kotlin);
        CHECK(linear_samples == 44100.0f, "ordinary sine identity count %.0f", (double)linear_samples);
    }

    double high_fundamental = 0.0;
    float high_linear = 0.0f;
    float high_kotlin = 0.0f;
    float high_identity = 0.0f;
    const double high_thd = wave_thd(1.2f, 1.0f, &high_fundamental, &high_linear,
        &high_kotlin, &high_identity);
    printf("  THD amp=1.20 gain=1.00: thd=%.3e fundamental=%.6f\n", high_thd, high_fundamental);
    CHECK(high_thd > 1e-3, "above-knee sine unexpectedly undistorted: %.3e", high_thd);
    CHECK(high_kotlin <= 2e-5f, "above-knee Kotlin mismatch: %.3e", (double)high_kotlin);
}

static int make_temp_path(const char* tag, char* path, size_t capacity) {
    char dir[MAX_PATH];
    if (GetTempPathA((DWORD)sizeof(dir), dir) == 0) return 0;
    char name[MAX_PATH];
    if (GetTempFileNameA(dir, tag, 0, name) == 0) return 0;
    const size_t length = strlen(name);
    if (length + 1 > capacity) {
        DeleteFileA(name);
        return 0;
    }
    memcpy(path, name, length + 1);
    return 1;
}

static int write_pcm(const char* path, const float* data, size_t count) {
    FILE* file = NULL;
    if (fopen_s(&file, path, "wb") != 0 || !file) return 0;
    const size_t wrote = fwrite(data, sizeof(float), count, file);
    const int closed = fclose(file);
    return wrote == count && closed == 0;
}

static void test_playback_callback_paths(void) {
    enum { FRAMES = 16 };
    float acc[FRAMES * 2];
    float voc[FRAMES * 2];
    for (int i = 0; i < FRAMES; i++) {
        acc[i * 2 + 0] = (float)(i - 4) * 0.2f;
        acc[i * 2 + 1] = (float)(i - 8) * -0.15f;
        voc[i * 2 + 0] = (float)(i % 5) * 0.2f;
        voc[i * 2 + 1] = (float)(i % 4) * -0.25f;
    }
    const float acc_gain = 0.75f;
    const float voc_gain = 0.5f;
    const float gsum = acc_gain + voc_gain;
    const float perf_headroom = gsum > 1.05f ? (1.05f / gsum) : 1.0f;
    const float review_headroom = gsum > 1.15f ? (1.15f / gsum) : 1.0f;
    const float perf_acc_gain = acc_gain * perf_headroom;
    const float perf_voc_gain = voc_gain * perf_headroom;
    const float review_acc_gain = acc_gain * review_headroom;
    const float review_rec_gain = voc_gain * review_headroom;

    char acc_path[MAX_PATH];
    char voc_path[MAX_PATH];
    char rec_path[MAX_PATH];
    if (!make_temp_path("lxa", acc_path, sizeof(acc_path)) ||
        !make_temp_path("lxv", voc_path, sizeof(voc_path)) ||
        !make_temp_path("lxr", rec_path, sizeof(rec_path))) {
        CHECK(0, "failed to create temporary PCM paths");
        return;
    }
    const int wrote = write_pcm(acc_path, acc, FRAMES * 2) &&
        write_pcm(voc_path, voc, FRAMES * 2);
    CHECK(wrote, "failed to write temporary PCM files");
    if (!wrote) {
        remove(acc_path);
        remove(voc_path);
        remove(rec_path);
        return;
    }

    lx_karaoke p;
    memset(&p, 0, sizeof(p));
    p.mode = 0;
    p.acc = lx_karaoke_open_file(acc_path, 0);
    p.voc = lx_karaoke_open_file(voc_path, 0);
    CHECK(p.acc && p.voc, "failed to open performance PCM files");
    if (p.acc && p.voc) {
        lx_karaoke_store_gain(&p.acc_gain_bits, acc_gain);
        lx_karaoke_store_gain(&p.voc_gain_bits, voc_gain);
        ma_atomic_store_64(&p.frame_cursor, 0);
        ma_device device;
        memset(&device, 0, sizeof(device));
        device.pUserData = &p;
        float out[FRAMES * 2];
        memset(out, 0, sizeof(out));
        lx_karaoke_playback_callback(&device, out, NULL, FRAMES);
        CHECK(ma_atomic_load_64(&p.frame_cursor) == FRAMES, "performance cursor not advanced");
        int below_count = 0;
        int above_count = 0;
        for (int i = 0; i < FRAMES * 2; i++) {
            const float raw = acc[i] * perf_acc_gain + voc[i] * perf_voc_gain;
            const float want = lx_karaoke_soft_clip(raw);
            CHECK(bits_of(out[i]) == bits_of(want),
                "performance callback mismatch at %d: %.9g vs %.9g", i, (double)out[i], (double)want);
            if (fabsf(raw) <= 0.9f) {
                below_count++;
                CHECK(out[i] == raw, "performance callback distorted below knee at %d", i);
            } else {
                above_count++;
            }
            CHECK(isfinite(out[i]) && fabsf(out[i]) <= 1.0f, "performance output unbounded at %d", i);
        }
        CHECK(below_count > 0 && above_count > 0, "performance test lacked below/above coverage");
    }
    if (p.acc) fclose(p.acc);
    if (p.voc) fclose(p.voc);

    float rec[FRAMES];
    for (int i = 0; i < FRAMES; i++) rec[i] = (float)(i - 6) * 0.17f;
    CHECK(write_pcm(rec_path, rec, FRAMES), "failed to write review vocal PCM");
    memset(&p, 0, sizeof(p));
    p.mode = 1;
    p.acc = lx_karaoke_open_file(acc_path, 0);
    p.rec = lx_karaoke_open_file(rec_path, 0);
    CHECK(p.acc && p.rec, "failed to open review PCM files");
    if (p.acc && p.rec) {
        p.rec_frames = FRAMES;
        p.total_frames = FRAMES;
        lx_karaoke_store_gain(&p.acc_gain_bits, acc_gain);
        lx_karaoke_store_gain(&p.voc_gain_bits, voc_gain);
        lx_karaoke_store_wet(&p.reverb_wet_bits, 0.0f);
        ma_atomic_store_i32(&p.rec_offset_frames, 0);
        ma_atomic_store_64(&p.frame_cursor, 0);
        ma_device device;
        memset(&device, 0, sizeof(device));
        device.pUserData = &p;
        float out[FRAMES * 2];
        memset(out, 0, sizeof(out));
        lx_karaoke_playback_callback(&device, out, NULL, FRAMES);
        CHECK(ma_atomic_load_64(&p.frame_cursor) == FRAMES, "review cursor not advanced");
        int below_count = 0;
        int above_count = 0;
        for (int i = 0; i < FRAMES; i++) {
            for (int c = 0; c < 2; c++) {
                const int index = i * 2 + c;
                const float raw = acc[index] * review_acc_gain + rec[i] * review_rec_gain;
                const float want = lx_karaoke_soft_clip(raw);
                CHECK(bits_of(out[index]) == bits_of(want),
                    "review callback mismatch at %d: %.9g vs %.9g", index, (double)out[index], (double)want);
                if (fabsf(raw) <= 0.9f) {
                    below_count++;
                    CHECK(out[index] == raw, "review callback distorted below knee at %d", index);
                } else {
                    above_count++;
                }
                CHECK(isfinite(out[index]) && fabsf(out[index]) <= 1.0f, "review output unbounded at %d", index);
            }
        }
        CHECK(below_count > 0 && above_count > 0, "review test lacked below/above coverage");
    }
    if (p.acc) fclose(p.acc);
    if (p.rec) fclose(p.rec);
    remove(acc_path);
    remove(voc_path);
    remove(rec_path);
}

static void push_render(lx_karaoke* p, ma_device* device, const float* in, float* out, int frames) {
    lx_karaoke_capture_callback(device, NULL, in, frames);
    lx_karaoke_playback_callback(device, out, NULL, frames);
}

static float gen_sine(float amplitude, int base_frame, int i) {
    const double pi = 3.14159265358979323846;
    return (float)((double)amplitude * sin(2.0 * pi * 440.0 * (double)(base_frame + i) / 44100.0));
}

static void test_live_monitor(void) {
    enum { FRAMES = 512, PUSH = 10 * FRAMES };
    float zeros[FRAMES * 2];
    memset(zeros, 0, sizeof(zeros));

    char acc_path[MAX_PATH];
    char voc_path[MAX_PATH];
    char rec_path[MAX_PATH];
    if (!make_temp_path("lxa", acc_path, sizeof(acc_path)) ||
        !make_temp_path("lxv", voc_path, sizeof(voc_path)) ||
        !make_temp_path("lxm", rec_path, sizeof(rec_path))) {
        CHECK(0, "failed to create temporary monitor PCM paths");
        return;
    }
    if (!write_pcm(acc_path, zeros, FRAMES * 2) ||
        !write_pcm(voc_path, zeros, FRAMES * 2)) {
        CHECK(0, "failed to write temporary monitor PCM files");
        remove(acc_path);
        remove(voc_path);
        remove(rec_path);
        return;
    }

    ma_device device;
    memset(&device, 0, sizeof(device));

    /* Default monitor off: no mic bleed into playback, dry recording is bit-exact. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        CHECK(ma_atomic_load_i32(&p.mon_preset) == LX_MON_PRESET_KTV,
            "monitor default preset should be KTV");
        device.pUserData = &p;
        CHECK(bits_of(lx_karaoke_load_gain(&p.mon_gain_bits)) == bits_of(0.0f),
            "monitor default gain should be 0");
        float sine[FRAMES];
        for (int i = 0; i < FRAMES; i++) sine[i] = gen_sine(0.4f, 0, i);
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open monitor performance PCM files");
        if (p.acc && p.voc) {
            p.mic_out = lx_karaoke_open_file(rec_path, 1);
            CHECK(p.mic_out != NULL, "failed to open dry monitor recording file");
            lx_karaoke_capture_callback(&device, NULL, sine, FRAMES);
            if (p.mic_out) {
                fflush(p.mic_out);
                fclose(p.mic_out);
                p.mic_out = NULL;
            }
            float recorded[FRAMES];
            int read_ok = 0;
            FILE* file = NULL;
            if (fopen_s(&file, rec_path, "rb") == 0 && file) {
                read_ok = fread(recorded, sizeof(float), FRAMES, file) == FRAMES;
                fclose(file);
            }
            CHECK(read_ok, "failed to read dry monitor recording");
            if (read_ok) {
                CHECK(memcmp(recorded, sine, sizeof(recorded)) == 0,
                    "dry recording altered by capture");
            }
            float out[FRAMES * 2];
            for (int i = 0; i < FRAMES * 2; i++) out[i] = 9.0f;
            lx_karaoke_playback_callback(&device, out, NULL, FRAMES);
            float max_abs = 0.0f;
            for (int i = 0; i < FRAMES * 2; i++) {
                if (fabsf(out[i]) > max_abs) max_abs = fabsf(out[i]);
            }
            CHECK(max_abs == 0.0f, "monitor off leaked mic into output: max_abs %.9g",
                (double)max_abs);
            const ma_uint32 mw = ma_atomic_load_32(&p.mon_written);
            const ma_uint32 mr = ma_atomic_load_32(&p.mon_read);
            CHECK(mw == (ma_uint32)FRAMES, "monitor ring captured %u frames, expected %d", mw, FRAMES);
            CHECK(mr == mw, "monitor off did not flush backlog: mw=%u mr=%u", mw, mr);
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* Monitor on: dry recording unchanged, adaptive backlog cap, KTV stereo spread + tail. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open monitor-enabled PCM files");
        if (p.acc && p.voc) {
            float push_sine[PUSH];
            for (int i = 0; i < PUSH; i++) push_sine[i] = gen_sine(0.4f, 0, i);
            lx_karaoke_set_monitor_preset(&p, 0.8f, LX_MON_PRESET_KTV);
            p.mic_out = lx_karaoke_open_file(rec_path, 1);
            CHECK(p.mic_out != NULL, "failed to open monitor-enabled dry recording file");
            /* Simulate a stalled renderer, not a single 116 ms capture period. */
            for (int offset = 0; offset < PUSH; offset += FRAMES)
                lx_karaoke_capture_callback(&device, NULL, push_sine + offset, FRAMES);
            if (p.mic_out) {
                fflush(p.mic_out);
                fclose(p.mic_out);
                p.mic_out = NULL;
            }
            CHECK(ma_atomic_load_32(&p.mon_written) == (ma_uint32)PUSH,
                "monitor ring should hold %d pushed frames", PUSH);
            float recorded[PUSH];
            int read_ok = 0;
            FILE* file = NULL;
            if (fopen_s(&file, rec_path, "rb") == 0 && file) {
                read_ok = fread(recorded, sizeof(float), PUSH, file) == PUSH;
                fclose(file);
            }
            CHECK(read_ok, "failed to read monitor-enabled dry recording");
            if (read_ok) {
                CHECK(memcmp(recorded, push_sine, sizeof(recorded)) == 0,
                    "monitor KTV chain altered dry recording");
            }

            float out[FRAMES * 2];
            memset(out, 0, sizeof(out));
            lx_karaoke_playback_callback(&device, out, NULL, FRAMES);
            const ma_uint32 mw = ma_atomic_load_32(&p.mon_written);
            const ma_uint32 mr = ma_atomic_load_32(&p.mon_read);
            CHECK(p.mon_primed, "monitor did not resume after backlog");
            CHECK(mw - mr == FRAMES, "monitor should leave one period, got %u", mw - mr);
            for (int i = 0; i < FRAMES * 2; i++) {
                CHECK(isfinite(out[i]) && fabsf(out[i]) <= 1.0f, "KTV monitor output unbounded at %d", i);
            }
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* DRY at unity must preserve the sine RMS and the original recording. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open quiet monitor PCM files");
        if (p.acc && p.voc) {
            lx_karaoke_set_monitor_preset(&p, 1.0f, LX_MON_PRESET_DRY);
            p.mic_out = lx_karaoke_open_file(rec_path, 1);
            CHECK(p.mic_out != NULL, "failed to open quiet dry recording file");
            float in[FRAMES];
            float out[FRAMES * 2];
            double energy = 0.0;
            double diff = 0.0;
            int settled = 0;
            const int chunks = 40;
            for (int c = 0; c < chunks; c++) {
                for (int i = 0; i < FRAMES; i++) in[i] = gen_sine(0.04f, c * FRAMES, i);
                memset(out, 0, sizeof(out));
                push_render(&p, &device, in, out, FRAMES);
                if (c >= 10) {
                    for (int i = 0; i < FRAMES; i++) {
                        const float l = out[i * 2 + 0];
                        const float r = out[i * 2 + 1];
                        energy += (double)l * (double)l;
                        diff += fabsf(l - r);
                        CHECK(isfinite(l) && isfinite(r), "quiet DRY output non-finite");
                    }
                    settled += FRAMES;
                }
            }
            const double out_rms = sqrt(energy / (double)settled);
            printf("  monitor DRY quiet: out_rms=%.4f\n", out_rms);
            CHECK(fabs(out_rms - 0.04 / sqrt(2.0)) < 0.0002, "DRY gain mismatch: rms %.4f", out_rms);
            CHECK(diff == 0.0, "DRY preset should be mono: diff %.6g", diff);
            if (p.mic_out) {
                fflush(p.mic_out);
                fclose(p.mic_out);
                p.mic_out = NULL;
            }
            float recorded[FRAMES * 40];
            int read_ok = 0;
            FILE* file = NULL;
            if (fopen_s(&file, rec_path, "rb") == 0 && file) {
                read_ok = fread(recorded, sizeof(float), (size_t)FRAMES * chunks, file) == FRAMES * chunks;
                fclose(file);
            }
            CHECK(read_ok, "failed to read quiet dry recording");
            if (read_ok) {
                int exact = 1;
                for (int c = 0; c < chunks && exact; c++) {
                    for (int i = 0; i < FRAMES; i++) {
                        const float want = gen_sine(0.04f, c * FRAMES, i);
                        if (bits_of(recorded[c * FRAMES + i]) != bits_of(want)) exact = 0;
                    }
                }
                CHECK(exact, "quiet monitor run altered dry mic samples");
            }
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* Tiny 0.0005 noise floor: gate mutes idle hiss. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open noise-floor monitor PCM files");
        if (p.acc && p.voc) {
            lx_karaoke_set_monitor_preset(&p, 1.0f, LX_MON_PRESET_DRY);
            float in[FRAMES];
            float out[FRAMES * 2];
            double energy = 0.0;
            int settled = 0;
            const int chunks = 30;
            for (int c = 0; c < chunks; c++) {
                for (int i = 0; i < FRAMES; i++) in[i] = gen_sine(0.0005f, c * FRAMES, i);
                memset(out, 0, sizeof(out));
                push_render(&p, &device, in, out, FRAMES);
                if (c >= 10) {
                    for (int i = 0; i < FRAMES; i++) {
                        energy += (double)out[i * 2 + 0] * (double)out[i * 2 + 0] +
                            (double)out[i * 2 + 1] * (double)out[i * 2 + 1];
                    }
                    settled += FRAMES * 2;
                }
            }
            const double out_rms = sqrt(energy / (double)settled);
            printf("  monitor noise floor: out_rms=%.6f\n", out_rms);
            CHECK(out_rms < 0.001, "noise gate leaked hiss: rms %.6f", out_rms);
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* Loud 0.50 mic sine: compressor keeps peaks clean below soft-clip ceiling. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open loud monitor PCM files");
        if (p.acc && p.voc) {
            lx_karaoke_set_monitor_preset(&p, 1.0f, LX_MON_PRESET_DRY);
            float in[FRAMES];
            float out[FRAMES * 2];
            float peak = 0.0f;
            const int chunks = 40;
            for (int c = 0; c < chunks; c++) {
                for (int i = 0; i < FRAMES; i++) in[i] = gen_sine(0.50f, c * FRAMES, i);
                memset(out, 0, sizeof(out));
                push_render(&p, &device, in, out, FRAMES);
                for (int i = 0; i < FRAMES * 2; i++) {
                    CHECK(isfinite(out[i]) && fabsf(out[i]) <= 1.0f, "loud monitor output unbounded");
                    if (fabsf(out[i]) > peak) peak = fabsf(out[i]);
                }
            }
            printf("  monitor DRY loud: peak=%.4f\n", (double)peak);
            CHECK(peak <= 0.99f, "loud mic sine not cleanly compressed: peak %.4f", (double)peak);
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* KTV preset: genuine stereo spread and audible reverb tail after input stops. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        CHECK(p.acc && p.voc, "failed to open KTV monitor PCM files");
        if (p.acc && p.voc) {
            lx_karaoke_set_monitor_preset(&p, 1.0f, LX_MON_PRESET_KTV);
            float in[FRAMES];
            float out[FRAMES * 2];
            double spread = 0.0;
            const int chunks = 40;
            for (int c = 0; c < chunks; c++) {
                for (int i = 0; i < FRAMES; i++) in[i] = gen_sine(0.25f, c * FRAMES, i);
                memset(out, 0, sizeof(out));
                push_render(&p, &device, in, out, FRAMES);
                if (c >= 20) {
                    for (int i = 0; i < FRAMES; i++) {
                        spread += fabsf(out[i * 2 + 0] - out[i * 2 + 1]);
                    }
                }
            }
            CHECK(spread > 1e-3, "KTV monitor is not stereo: spread %.6g", spread);

            double tail_energy = 0.0;
            for (int c = 0; c < 12; c++) {
                memset(in, 0, sizeof(in));
                memset(out, 0, sizeof(out));
                push_render(&p, &device, in, out, FRAMES);
                for (int i = 0; i < FRAMES * 2; i++) {
                    CHECK(isfinite(out[i]), "KTV tail non-finite");
                    tail_energy += (double)out[i] * (double)out[i];
                }
            }
            printf("  monitor KTV: spread=%.4f tail_energy=%.6g\n", spread, tail_energy);
            CHECK(tail_energy > 1e-6, "KTV monitor missing reverb tail: %.6g", tail_energy);
        }
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    for (int preset = 0; preset <= 1; ++preset) {
        lx_karaoke p = {0};
        lx_karaoke_init_defaults(&p, 0, 0);
        device.pUserData = &p;
        p.acc = lx_karaoke_open_file(acc_path, 0);
        p.voc = lx_karaoke_open_file(voc_path, 0);
        double rms[3] = {0};
        float peak = 0;
        for (int phase = 0; phase < 3; ++phase) {
            lx_karaoke_set_monitor_preset(&p, phase ? 8.f : 2.f, preset);
            for (int c = 0; c < 64; ++c) {
                float in[FRAMES], out[FRAMES * 2];
                for (int i = 0; i < FRAMES; ++i)
                    in[i] = gen_sine(phase == 2 ? 0.95f : 0.02f, (phase * 64 + c) * FRAMES, i);
                push_render(&p, &device, in, out, FRAMES);
                for (int i = 0; i < FRAMES * 2; ++i) {
                    CHECK(isfinite(out[i]), "invalid monitor output");
                    if (phase == 2) peak = fmaxf(peak, fabsf(out[i]));
                    if (c >= 32) rms[phase] += out[i] * out[i];
                }
            }
            rms[phase] = sqrt(rms[phase] / (64 * FRAMES));
        }
        double db = 20 * log10(rms[1] / rms[0]);
        printf("preset %d RMS %.6f -> %.6f (+%.2f dB), loud peak %.5f\n", preset, rms[0], rms[1], db, peak);
        CHECK(fabs(db - 12.04) < 0.3 && peak > 0.8f && peak <= 0.95f, "monitor gain/limit");
        if (p.acc) fclose(p.acc);
        if (p.voc) fclose(p.voc);
    }

    /* Feed identical synthetic signals through both real device callbacks, offline. */
    for (int preset = 0; preset <= 3; ++preset) {
        double weak[2];
        for (int j = 0; j < 2; ++j) {
            lx_karaoke p = {0};
            lx_karaoke_init_defaults(&p, 0, 0);
            device.pUserData = &p;
            p.acc = lx_karaoke_open_file(acc_path, 0);
            p.voc = lx_karaoke_open_file(voc_path, 0);
            CHECK(p.acc && p.voc, "monitor fixture");
            lx_karaoke_set_monitor_preset(&p, j ? 24.f : 8.f, preset);
            uint32_t seed = 12;
            double energy[2] = {0};
            float peak = 0;
            for (int c = 0; c < 300; ++c) {
                float in[FRAMES], out[FRAMES * 2];
                for (int i = 0; i < FRAMES; ++i) {
                    seed = 1664525u * seed + 1013904223u;
                    in[i] = c < 100 ? ((seed >> 8) / 8388608.f - 1.f) * 0.0018f
                        : gen_sine(c < 200 ? 0.01f : 0.95f, c * FRAMES, i);
                }
                push_render(&p, &device, in, out, FRAMES);
                for (int i = 0; i < FRAMES * 2; ++i) {
                    CHECK(isfinite(out[i]), "nonfinite monitor");
                    if (c >= 200) peak = fmaxf(peak, fabsf(out[i]));
                    else if (c % 100 >= 60) energy[c / 100] += out[i] * out[i];
                }
            }
            weak[j] = sqrt(energy[1] / (80 * FRAMES));
            double noise = sqrt(energy[0] / (80 * FRAMES));
            printf("preset %d %dx weak %.7f peak %.6f noise %.8f\n", preset, j ? 24 : 8, weak[j], peak, noise);
            CHECK(peak > 0.8f && peak <= 0.94f, "linked limiter");
            if (preset && j) CHECK(noise < 0.001, "enhanced idle noise");
            if (p.acc) fclose(p.acc);
            if (p.voc) fclose(p.voc);
        }
        CHECK(fabs(20 * log10(weak[1] / weak[0]) - 9.54) < 0.35, "weak monitor gain");
    }

    /* Backwards-compatible set_monitor maps reverb_wet to presets. */
    {
        lx_karaoke p;
        memset(&p, 0, sizeof(p));
        lx_karaoke_init_defaults(&p, 0, 0);
        lx_karaoke_set_monitor(&p, 1.6f, 0.0f);
        CHECK(ma_atomic_load_i32(&p.mon_preset) == LX_MON_PRESET_DRY, "wet=0 should map to DRY");
        CHECK(fabsf(lx_karaoke_load_gain(&p.mon_gain_bits) - 1.6f) < 1e-5f,
            "legacy set_monitor should preserve gain");
        lx_karaoke_set_monitor(&p, 25.f, 0.f);
        CHECK(lx_karaoke_load_gain(&p.mon_gain_bits) == 24.f, "legacy monitor ceiling");
        lx_karaoke_set_monitor(&p, 0.75f, 0.18f);
        CHECK(ma_atomic_load_i32(&p.mon_preset) == LX_MON_PRESET_KTV, "wet=0.18 should map to KTV");
    }
    remove(acc_path);
    remove(voc_path);
    remove(rec_path);
}

int main(void) {
    test_identity();
    test_knee_continuity();
    test_monotonic_and_symmetry();
    test_special_and_extreme();
    test_kotlin_parity();
    test_integer_period_sine_thd();
    test_playback_callback_paths();
    test_live_monitor();
    printf("verify_karaoke_soft_clip: %d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
