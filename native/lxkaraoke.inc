/* Karaoke engine: dual-track synced playback, mic capture and review mix.
   Created only while the karaoke screen is open; lx_karaoke_close releases all
   devices, buffers and file handles. The playback callback never allocates,
   locks or decodes; WAV/MP3/FLAC/Vorbis/Opus/M4A decoding is a separate
   streaming pass into 44.1 kHz stereo float32 PCM. */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "lx_karaoke_soft_clip.inc"
#include "lx_karaoke_ktv_dsp.inc"
#include "lx_karaoke_pitch_shift.inc"
#ifdef _WIN32
#include <io.h>
#include <wchar.h>
#else
#include <unistd.h>
#endif

#define LX_KARAOKE_RATE 44100
#define LX_KARAOKE_CHANNELS 2
#define LX_KARAOKE_CHUNK_FRAMES 512
#define LX_KARAOKE_MIC_RING 32768
#define LX_KARAOKE_MON_RING 8192 /* power of 2, ~185 ms at 44.1 kHz */
#define LX_KARAOKE_COMB_FRAMES 1323 /* ~30 ms at 44.1 kHz */

/* ---- file helpers (UTF-8 paths, 64-bit offsets) ---- */
#ifdef _WIN32
static wchar_t* lx_karaoke_utf8_to_wide(const char* path) {
    if (!path || !path[0]) return NULL;
    const int len = MultiByteToWideChar(CP_UTF8, 0, path, -1, NULL, 0);
    if (len <= 0) return NULL;
    wchar_t* wide = (wchar_t*)malloc((size_t)len * sizeof(wchar_t));
    if (!wide) return NULL;
    if (MultiByteToWideChar(CP_UTF8, 0, path, -1, wide, len) <= 0) {
        free(wide);
        return NULL;
    }
    return wide;
}
#endif

static FILE* lx_karaoke_open_file(const char* path, int write) {
    if (!path || !path[0]) return NULL;
#ifdef _WIN32
    wchar_t* wide = lx_karaoke_utf8_to_wide(path);
    if (!wide) return NULL;
    FILE* file = NULL;
    if (_wfopen_s(&file, wide, write ? L"wb+" : L"rb") != 0) file = NULL;
    free(wide);
    return file;
#else
    return fopen(path, write ? "wb+" : "rb");
#endif
}

static int lx_karaoke_seek_file(FILE* file, ma_int64 byte_offset) {
#ifdef _WIN32
    return _fseeki64(file, byte_offset, SEEK_SET);
#else
    return fseeko(file, (off_t)byte_offset, SEEK_SET);
#endif
}

static ma_int64 lx_karaoke_file_bytes(FILE* file) {
#ifdef _WIN32
    if (_fseeki64(file, 0, SEEK_END) != 0) return -1;
    return _ftelli64(file);
#else
    if (fseeko(file, 0, SEEK_END) != 0) return -1;
    return (ma_int64)ftello(file);
#endif
}

static void lx_karaoke_truncate_file(FILE* file, ma_int64 byte_len) {
    fflush(file);
#ifdef _WIN32
    (void)_chsize_s(_fileno(file), byte_len);
#else
    (void)ftruncate(fileno(file), (off_t)byte_len);
#endif
}

static void lx_karaoke_remove_file(const char* path) {
#ifdef _WIN32
    wchar_t* wide = lx_karaoke_utf8_to_wide(path);
    if (wide) {
        _wremove(wide);
        free(wide);
    }
#else
    (void)remove(path);
#endif
}

static ma_uint64 lx_karaoke_file_frames(FILE* file, ma_uint32 channels) {
    if (!file) return 0;
#ifdef _WIN32
    if (_fseeki64(file, 0, SEEK_END) != 0) return 0;
    const ma_int64 bytes = _ftelli64(file);
    if (_fseeki64(file, 0, SEEK_SET) != 0) return 0;
#else
    if (fseeko(file, 0, SEEK_END) != 0) return 0;
    const ma_int64 bytes = ftello(file);
    if (fseeko(file, 0, SEEK_SET) != 0) return 0;
#endif
    if (bytes <= 0) return 0;
    return (ma_uint64)bytes / ((ma_uint64)channels * sizeof(float));
}

/* ---- decode any supported file into raw f32 PCM ---- */
LX_EXPORT int lx_karaoke_decode_to_pcm(const char* input_path, const char* out_pcm_path, int target_sr, int target_ch) {
    if (!input_path || !input_path[0] || !out_pcm_path || !out_pcm_path[0] ||
        target_sr < 8000 || target_sr > 192000 || target_ch < 1 || target_ch > LX_KARAOKE_CHANNELS)
        return MA_INVALID_ARGS;

    ma_decoder_config config = ma_decoder_config_init(ma_format_f32, (ma_uint32)target_ch, (ma_uint32)target_sr);
#if defined(_WIN32) || defined(LX_ENABLE_VORBIS) || defined(LX_ENABLE_OPUS)
    config.ppCustomBackendVTables = lx_codec_backends;
    config.customBackendCount = (ma_uint32)(sizeof(lx_codec_backends) / sizeof(lx_codec_backends[0]));
#endif

    ma_decoder decoder;
    ma_result result;
#ifdef _WIN32
    wchar_t* wide = lx_karaoke_utf8_to_wide(input_path);
    const wchar_t* wide_path = wide;
    if (wide) {
        /* The Windows Media Foundation backend reads this wide path from user data. */
        config.pCustomBackendUserData = (void*)&wide_path;
        result = ma_decoder_init_file_w(wide, &config, &decoder);
    } else {
        result = ma_decoder_init_file(input_path, &config, &decoder);
    }
#else
    result = ma_decoder_init_file(input_path, &config, &decoder);
#endif
    if (result != MA_SUCCESS) {
#ifdef _WIN32
        free(wide);
#endif
        return (int)result;
    }

    FILE* out = lx_karaoke_open_file(out_pcm_path, 1);
    if (!out) {
        ma_decoder_uninit(&decoder);
#ifdef _WIN32
        free(wide);
#endif
        return MA_IO_ERROR;
    }

    float buffer[4096 * LX_KARAOKE_CHANNELS];
    for (;;) {
        ma_uint64 frames_read = 0;
        result = ma_decoder_read_pcm_frames(&decoder, buffer, 4096, &frames_read);
        if (frames_read > 0) {
            const size_t samples = (size_t)frames_read * (size_t)target_ch;
            if (fwrite(buffer, sizeof(float), samples, out) != samples) {
                result = MA_IO_ERROR;
                break;
            }
        }
        if (result == MA_AT_END) {
            result = MA_SUCCESS;
            break;
        }
        if (result != MA_SUCCESS) break;
        if (frames_read == 0) break;
    }
    if (fclose(out) != 0 && result == MA_SUCCESS) result = MA_IO_ERROR;
    ma_decoder_uninit(&decoder);
#ifdef _WIN32
    free(wide);
#endif
    if (result != MA_SUCCESS) lx_karaoke_remove_file(out_pcm_path);
    return (int)result;
}

/* ---- session state ---- */
typedef struct lx_karaoke {
    int silent;
    int mode; /* 0 = performance, 1 = review */

    ma_context playback_context;
    int playback_context_ready;
    ma_device playback;
    int playback_ready;
    int playback_index;
    int playback_exclusive;

    ma_context capture_context;
    int capture_context_ready;
    ma_device capture;
    int capture_ready;
    int capture_index;
    int capture_exclusive;
    int exclusive_requested;

    FILE* acc;
    FILE* voc;
    FILE* rec;
    FILE* mic_out;

    ma_uint64 total_frames;
    ma_uint64 voc_frames;
    ma_uint64 rec_frames;

    MA_ATOMIC(8, ma_uint64) frame_cursor;
    MA_ATOMIC(8, ma_uint64) mic_seek_frame;
    MA_ATOMIC(4, ma_uint32) acc_gain_bits;
    MA_ATOMIC(4, ma_uint32) voc_gain_bits;
    MA_ATOMIC(4, ma_uint32) reverb_wet_bits;
    MA_ATOMIC(4, ma_uint32) mon_gain_bits;
    MA_ATOMIC(4, ma_uint32) mon_wet_bits;
    MA_ATOMIC(4, ma_int32) mon_preset;
    int mon_preset_locked;
    MA_ATOMIC(4, ma_int32) rec_offset_frames;
    MA_ATOMIC(4, ma_uint32) pitch_semitones_bits;
    MA_ATOMIC(4, ma_uint32) pitch_reset_flag;
    lx_pitch_shifter* pitch_shifter;

    /* Only the playback callback touches these file positions. */
    ma_uint64 acc_pos;
    ma_uint64 voc_pos;
    ma_uint64 rec_pos;

    float comb[LX_KARAOKE_COMB_FRAMES];
    ma_uint32 comb_index;

    MA_ATOMIC(4, ma_uint32) mic_written;
    MA_ATOMIC(4, ma_uint32) mic_popped;
    float mic_ring[LX_KARAOKE_MIC_RING];

    /* Low-latency live monitor ring: capture writes, playback reads. */
    MA_ATOMIC(4, ma_uint32) mon_written;
    MA_ATOMIC(4, ma_uint32) mon_read;
    MA_ATOMIC(4, ma_uint32) mon_reset_flag;
    float mon_ring[LX_KARAOKE_MON_RING];
    float mon_last;
    float mon_frac;
    float mon_level, mon_peak, mon_voice_env;
    int mon_primed;
    ma_uint32 mon_fade;
    MA_ATOMIC(4, ma_uint32) mon_capture_block;
    lx_ktv_dsp mon_dsp;
} lx_karaoke;

static ma_uint32 lx_karaoke_float_bits(float value) {
    ma_uint32 bits = 0;
    memcpy(&bits, &value, sizeof(bits));
    return bits;
}

static float lx_karaoke_bits_float(ma_uint32 bits) {
    float value = 0.0f;
    memcpy(&value, &bits, sizeof(value));
    return value;
}

static void lx_karaoke_store_gain(ma_uint32* slot, float gain) {
    if (!isfinite(gain) || gain < 0.0f) gain = 0.0f;
    ma_atomic_store_32(slot, lx_karaoke_float_bits(gain));
}

static float lx_karaoke_load_gain(ma_uint32* slot) {
    return lx_karaoke_bits_float(ma_atomic_load_32(slot));
}

static void lx_karaoke_store_wet(ma_uint32* slot, float wet) {
    if (!isfinite(wet) || wet < 0.0f) wet = 0.0f;
    if (wet > 1.0f) wet = 1.0f;
    ma_atomic_store_32(slot, lx_karaoke_float_bits(wet));
}

/* Flush the monitor backlog and clear the reverb/HPF state. Only safe while
   the playback callback is not concurrently running. */
static void lx_karaoke_reset_monitor(lx_karaoke* p) {
    ma_atomic_store_32(&p->mon_read, ma_atomic_load_32(&p->mon_written));
    p->mon_last = 0.0f;
    p->mon_frac = 0.0f;
    p->mon_level = p->mon_peak = p->mon_voice_env = 0.0f;
    p->mon_primed = 0;
    p->mon_fade = 0;
    lx_ktv_dsp_reset(&p->mon_dsp);
}

static int64_t lx_karaoke_frames_to_ms(ma_uint64 frames) {
    if (frames > (ma_uint64)INT64_MAX / 1000) return INT64_MAX;
    return (int64_t)(frames * 1000 / LX_KARAOKE_RATE);
}

/* ---- streaming readers (playback callback only) ---- */
static void lx_karaoke_read_stereo(FILE* file, ma_uint64* file_pos, ma_uint64 cursor, float* out, ma_uint32 frames) {
    memset(out, 0, (size_t)frames * LX_KARAOKE_CHANNELS * sizeof(float));
    if (!file) return;
    if (*file_pos != cursor) {
        if (lx_karaoke_seek_file(file, (ma_int64)(cursor * LX_KARAOKE_CHANNELS * sizeof(float))) != 0) {
            *file_pos = UINT64_MAX;
            return;
        }
        *file_pos = cursor;
    }
    const ma_uint64 got = (ma_uint64)fread(out, LX_KARAOKE_CHANNELS * sizeof(float), frames, file);
    *file_pos += got;
}

static void lx_karaoke_read_mono_shifted(FILE* file, ma_uint64* file_pos, ma_uint64 total_frames,
        ma_int64 start, float* out, ma_uint32 frames) {
    memset(out, 0, (size_t)frames * sizeof(float));
    if (!file || total_frames == 0) return;
    const ma_int64 end = start + (ma_int64)frames;
    if (end <= 0 || start >= (ma_int64)total_frames) return;
    const ma_uint32 skip = start < 0 ? (ma_uint32)(-start) : 0;
    const ma_uint64 source = start < 0 ? 0 : (ma_uint64)start;
    if (source >= total_frames) return;
    ma_uint64 count = (ma_uint64)(frames - skip);
    const ma_uint64 available = total_frames - source;
    if (count > available) count = available;
    if (!count) return;
    if (*file_pos != source) {
        if (lx_karaoke_seek_file(file, (ma_int64)(source * sizeof(float))) != 0) {
            *file_pos = UINT64_MAX;
            return;
        }
        *file_pos = source;
    }
    const ma_uint64 got = (ma_uint64)fread(out + skip, sizeof(float), (size_t)count, file);
    *file_pos += got;
}

/* ---- audio callbacks ---- */
static void lx_karaoke_playback_callback(ma_device* device, void* output, const void* input, ma_uint32 frame_count) {
    (void)input;
    lx_karaoke* p = (lx_karaoke*)device->pUserData;
    float* out = (float*)output;
    if (!p || !out || frame_count == 0) return;

    const ma_uint64 start = ma_atomic_load_64(&p->frame_cursor);
    const float acc_gain = lx_karaoke_load_gain(&p->acc_gain_bits);
    const float voc_gain = lx_karaoke_load_gain(&p->voc_gain_bits);
    const float pitch_semitones = lx_karaoke_bits_float(ma_atomic_load_32(&p->pitch_semitones_bits));
    const int pitch_active = p->pitch_shifter && isfinite(pitch_semitones) && fabsf(pitch_semitones) >= 0.01f;
    if (ma_atomic_exchange_32(&p->pitch_reset_flag, 0) != 0 && p->pitch_shifter) {
        lx_pitch_shifter_reset(p->pitch_shifter);
    }
    float acc_buf[LX_KARAOKE_CHUNK_FRAMES * LX_KARAOKE_CHANNELS];
    float voc_buf[LX_KARAOKE_CHUNK_FRAMES * LX_KARAOKE_CHANNELS];

    if (p->mode == 1) {
        if (ma_atomic_exchange_32(&p->mon_reset_flag, 0) != 0) lx_ktv_dsp_reset(&p->mon_dsp);
        const float wet = lx_karaoke_load_gain(&p->reverb_wet_bits);
        const ma_int64 offset_frames = (ma_int64)ma_atomic_load_i32(&p->rec_offset_frames);
        const float gsum = acc_gain + voc_gain;
        const float headroom = gsum > 1.15f ? (1.15f / gsum) : 1.0f;
        const float acc_mix_gain = acc_gain * headroom;
        const float rec_gain = voc_gain * headroom;
        const int review_preset = wet <= 0.001f ? LX_MON_PRESET_DRY
            : (wet < 0.25f ? LX_MON_PRESET_STUDIO
            : (wet < 0.40f ? LX_MON_PRESET_KTV : LX_MON_PRESET_HALL));
        float rec_buf[LX_KARAOKE_CHUNK_FRAMES];
        ma_uint32 done = 0;
        while (done < frame_count) {
            ma_uint32 chunk = frame_count - done;
            if (chunk > LX_KARAOKE_CHUNK_FRAMES) chunk = LX_KARAOKE_CHUNK_FRAMES;
            const ma_uint64 cursor = start + done;
            lx_karaoke_read_stereo(p->acc, &p->acc_pos, cursor, acc_buf, chunk);
            if (pitch_active) {
                lx_pitch_shifter_process(p->pitch_shifter, acc_buf, (int)chunk, pitch_semitones);
            }
            lx_karaoke_read_mono_shifted(p->rec, &p->rec_pos, p->rec_frames,
                (ma_int64)cursor - offset_frames, rec_buf, chunk);
            if (review_preset == LX_MON_PRESET_DRY) {
                for (ma_uint32 i = 0; i < chunk; i++) {
                    const float vocal = rec_buf[i] * rec_gain;
                    out[(done + i) * 2 + 0] = lx_karaoke_soft_clip(acc_buf[i * 2 + 0] * acc_mix_gain + vocal);
                    out[(done + i) * 2 + 1] = lx_karaoke_soft_clip(acc_buf[i * 2 + 1] * acc_mix_gain + vocal);
                }
            } else {
                p->mon_dsp.enhance = 0.0f;
                for (ma_uint32 i = 0; i < chunk; i++) {
                    float voc_l = 0.0f, voc_r = 0.0f;
                    lx_ktv_dsp_process_ex(&p->mon_dsp, rec_buf[i], rec_gain, review_preset, wet, &voc_l, &voc_r);
                    out[(done + i) * 2 + 0] = lx_karaoke_soft_clip(acc_buf[i * 2 + 0] * acc_mix_gain + voc_l);
                    out[(done + i) * 2 + 1] = lx_karaoke_soft_clip(acc_buf[i * 2 + 1] * acc_mix_gain + voc_r);
                }
            }
            done += chunk;
        }
    } else {
        const float gsum = acc_gain + voc_gain;
        const float headroom = gsum > 1.05f ? (1.05f / gsum) : 1.0f;
        const float acc_mix_gain = acc_gain * headroom;
        const float voc_mix_gain = voc_gain * headroom;
        const float mon_gain = lx_karaoke_load_gain(&p->mon_gain_bits);
        int mon_preset = (int)ma_atomic_load_i32(&p->mon_preset);
        if (mon_preset < 0) mon_preset = 0;
        if (mon_preset > 3) mon_preset = 3;
        if (ma_atomic_exchange_32(&p->mon_reset_flag, 0) != 0) lx_karaoke_reset_monitor(p);
        const int mon_on = mon_gain > 0.0001f;
        ma_uint32 mw = 0;
        ma_uint32 mr = 0;
        float mon_step = 1.0f;
        if (mon_on) {
            mw = ma_atomic_load_32(&p->mon_written);
            mr = ma_atomic_load_32(&p->mon_read);
            const ma_uint32 avail = mw - mr;
            /* Capture can arrive in larger bursts than the playback period.
               Keep one jitter reserve instead of dropping part of each burst. */
            const ma_uint32 capture_block = ma_atomic_load_32(&p->mon_capture_block);
            const ma_uint32 period = capture_block > frame_count ? capture_block : frame_count;
            const ma_uint32 target = period < LX_KARAOKE_MON_RING / 4 ? period * 2 : LX_KARAOKE_MON_RING / 2;
            if (avail > target + period) {
                mr = mw - target;
                p->mon_frac = 0.0f;
                p->mon_fade = 64;
            }
            if (!p->mon_primed && avail >= target) {
                p->mon_primed = 1;
                p->mon_frac = 0.0f;
                p->mon_fade = 64;
            }
            /* Micro-drift adaptive rate matching (±0.04%, < 0.7 cents, inaudible)
               absorbs clock drift between separate USB/motherboard audio devices
               without hard ring-buffer skips or clicks. */
            if (p->mon_primed && avail <= target + period) {
                const float err = (float)((int)(mw - mr) - (int)target);
                const float deadband = (float)period * 0.5f;
                if (err > deadband) {
                    const float adj = (err - deadband) * 0.000003f;
                    mon_step = 1.0f + (adj > 0.0004f ? 0.0004f : adj);
                } else if (err < -deadband) {
                    const float adj = (-err - deadband) * 0.000003f;
                    mon_step = 1.0f - (adj > 0.0004f ? 0.0004f : adj);
                } else {
                    p->mon_frac = 0.0f;
                }
            }
        } else {
            ma_atomic_store_32(&p->mon_read, ma_atomic_load_32(&p->mon_written));
            p->mon_last = 0.0f;
            p->mon_frac = 0.0f;
            p->mon_level = p->mon_peak = p->mon_voice_env = 0.0f;
            p->mon_primed = 0;
        }
        ma_uint32 done = 0;
        while (done < frame_count) {
            ma_uint32 chunk = frame_count - done;
            if (chunk > LX_KARAOKE_CHUNK_FRAMES) chunk = LX_KARAOKE_CHUNK_FRAMES;
            const ma_uint64 cursor = start + done;
            lx_karaoke_read_stereo(p->acc, &p->acc_pos, cursor, acc_buf, chunk);
            lx_karaoke_read_stereo(p->voc, &p->voc_pos, cursor, voc_buf, chunk);
            if (pitch_active) {
                /* Shift the summed accompaniment + guide vocal bus together so they stay 100% phase-aligned. */
                for (ma_uint32 i = 0; i < chunk * LX_KARAOKE_CHANNELS; i++) {
                    acc_buf[i] = acc_buf[i] * acc_mix_gain + voc_buf[i] * voc_mix_gain;
                }
                lx_pitch_shifter_process(p->pitch_shifter, acc_buf, (int)chunk, pitch_semitones);
            }
            if (mon_on) {
                for (ma_uint32 i = 0; i < chunk; i++) {
                    float x;
                    if (p->mon_primed && mr != mw) {
                        if (mon_step == 1.0f && p->mon_frac == 0.0f) {
                            x = p->mon_ring[mr & (LX_KARAOKE_MON_RING - 1)];
                            mr++;
                        } else {
                            const float s0 = p->mon_ring[mr & (LX_KARAOKE_MON_RING - 1)];
                            const ma_uint32 mr_next = (mr + 1 != mw) ? (mr + 1) : mr;
                            const float s1 = p->mon_ring[mr_next & (LX_KARAOKE_MON_RING - 1)];
                            x = s0 + (s1 - s0) * p->mon_frac;
                            p->mon_frac += mon_step;
                            while (p->mon_frac >= 1.0f && mr != mw) {
                                p->mon_frac -= 1.0f;
                                mr++;
                            }
                        }
                        if (p->mon_fade) {
                            x += (p->mon_last - x) * ((float)p->mon_fade / 64.0f);
                            p->mon_fade--;
                        }
                        p->mon_last = x;
                    } else {
                        p->mon_primed = 0;
                        p->mon_frac = 0.0f;
                        p->mon_last *= 0.85f;
                        x = p->mon_last;
                    }
                    float mon_l = 0.0f;
                    float mon_r = 0.0f;
                    /* Ramp the monitor only (~5 ms); no lookahead or extra buffering. */
                    p->mon_level += (mon_gain - p->mon_level) * 0.005f;
                    p->mon_dsp.enhance = fminf(1.0f, fmaxf(0.0f, (p->mon_level - 8.0f) / 16.0f));
                    const float mon_wet = p->mon_preset_locked ? -1.0f : lx_karaoke_load_gain(&p->mon_wet_bits);
                    lx_ktv_dsp_process_ex(&p->mon_dsp, x, 1.0f, mon_preset, mon_wet, &mon_l, &mon_r);
                    /* Stereo-linked peak hold with ~80 ms release, before mixing music. */
                    const float peak = fmaxf(fabsf(mon_l), fabsf(mon_r));
                    p->mon_peak = fmaxf(peak, p->mon_peak * 0.99972f);
                    const float level = p->mon_peak * p->mon_level > 0.94f
                        ? 0.94f / p->mon_peak : p->mon_level;
                    mon_l *= level;
                    mon_r *= level;
                    /* Subtle vocal-priority sidechain ducking (-1.4 dB max) when effects active */
                    float duck = 1.0f;
                    if (mon_preset != LX_MON_PRESET_DRY) {
                        const float v_amp = fmaxf(fabsf(mon_l), fabsf(mon_r));
                        p->mon_voice_env += (v_amp - p->mon_voice_env) * (v_amp > p->mon_voice_env ? 0.003f : 0.00015f);
                        const float d_amt = fminf(1.0f, fmaxf(0.0f, (p->mon_voice_env - 0.04f) * 3.0f));
                        duck = 1.0f - 0.15f * d_amt;
                    }
                    const float music_l = pitch_active
                        ? acc_buf[i * 2 + 0] * duck
                        : (acc_buf[i * 2 + 0] * acc_mix_gain * duck + voc_buf[i * 2 + 0] * voc_mix_gain);
                    const float music_r = pitch_active
                        ? acc_buf[i * 2 + 1] * duck
                        : (acc_buf[i * 2 + 1] * acc_mix_gain * duck + voc_buf[i * 2 + 1] * voc_mix_gain);
                    out[(done + i) * 2 + 0] = lx_karaoke_soft_clip(music_l + mon_l);
                    out[(done + i) * 2 + 1] = lx_karaoke_soft_clip(music_r + mon_r);
                }
            } else {
                for (ma_uint32 i = 0; i < chunk * LX_KARAOKE_CHANNELS; i++) {
                    const float mixed = pitch_active
                        ? acc_buf[i]
                        : (acc_buf[i] * acc_mix_gain + voc_buf[i] * voc_mix_gain);
                    out[done * LX_KARAOKE_CHANNELS + i] = lx_karaoke_soft_clip(mixed);
                }
            }
            done += chunk;
        }
        if (mon_on) ma_atomic_store_32(&p->mon_read, mr);
    }

    /* Do not clobber a concurrent seek; it wins and the next callback starts there. */
    ma_uint64 expected = start;
    ma_atomic_compare_exchange_strong_64(&p->frame_cursor, &expected, start + (ma_uint64)frame_count);
}

static void lx_karaoke_apply_mic_seek(lx_karaoke* p) {
    const ma_uint64 pending = ma_atomic_exchange_64(&p->mic_seek_frame, UINT64_MAX);
    if (pending == UINT64_MAX || !p->mic_out) return;
    const ma_int64 target_bytes = (ma_int64)pending * (ma_int64)sizeof(float);
    fflush(p->mic_out);
    const ma_int64 cur_bytes = lx_karaoke_file_bytes(p->mic_out);
    if (cur_bytes < 0) return;
    if (target_bytes < cur_bytes) {
        lx_karaoke_truncate_file(p->mic_out, target_bytes);
        lx_karaoke_seek_file(p->mic_out, target_bytes);
    } else if (target_bytes > cur_bytes) {
        static const char zeros[4096] = {0};
        ma_int64 remaining = target_bytes - cur_bytes;
        while (remaining > 0) {
            const size_t chunk = remaining > (ma_int64)sizeof(zeros) ? sizeof(zeros) : (size_t)remaining;
            if (fwrite(zeros, 1, chunk, p->mic_out) != chunk) break;
            remaining -= (ma_int64)chunk;
        }
        lx_karaoke_seek_file(p->mic_out, target_bytes);
    } else {
        lx_karaoke_seek_file(p->mic_out, target_bytes);
    }
}

static void lx_karaoke_capture_callback(ma_device* device, void* output, const void* input, ma_uint32 frame_count) {
    (void)output;
    lx_karaoke* p = (lx_karaoke*)device->pUserData;
    const float* samples = (const float*)input;
    if (!p || !samples || frame_count == 0) return;
    /* Feed the live monitor before any file I/O so disk flushes cannot stall it. */
    ma_uint32 mon_w = ma_atomic_load_32(&p->mon_written);
    const ma_uint32 queued = mon_w - ma_atomic_load_32(&p->mon_read);
    const ma_uint32 free_frames = queued < LX_KARAOKE_MON_RING ? LX_KARAOKE_MON_RING - queued : 0;
    ma_atomic_store_32(&p->mon_capture_block, frame_count);
    for (ma_uint32 i = 0; i < frame_count && i < free_frames; i++) {
        p->mon_ring[mon_w & (LX_KARAOKE_MON_RING - 1)] = samples[i];
        mon_w++;
    }
    ma_atomic_store_32(&p->mon_written, mon_w);
    if (p->mic_out) {
        lx_karaoke_apply_mic_seek(p);
        fwrite(samples, sizeof(float), frame_count, p->mic_out);
    }
    ma_uint32 written = ma_atomic_load_32(&p->mic_written);
    for (ma_uint32 i = 0; i < frame_count; i++) {
        p->mic_ring[written % LX_KARAOKE_MIC_RING] = samples[i];
        written++;
    }
    ma_atomic_store_32(&p->mic_written, written);
}

/* ---- device lifecycle ---- */
static ma_result lx_karaoke_context_init(ma_context* context, int silent) {
    if (silent) {
        ma_backend backend = ma_backend_null;
        return ma_context_init(&backend, 1, NULL, context);
    }
    return ma_context_init(NULL, 0, NULL, context);
}

static const ma_device_id* lx_karaoke_pick_device_id(ma_context* context, int is_capture, int index) {
    if (index < 0) return NULL;
    ma_device_info* playback = NULL;
    ma_device_info* capture = NULL;
    ma_uint32 playback_count = 0;
    ma_uint32 capture_count = 0;
    if (ma_context_get_devices(context, &playback, &playback_count, &capture, &capture_count) != MA_SUCCESS)
        return NULL;
    if (is_capture) {
        return (ma_uint32)index < capture_count && capture ? &capture[index].id : NULL;
    }
    return (ma_uint32)index < playback_count && playback ? &playback[index].id : NULL;
}

static ma_result lx_karaoke_init_playback(lx_karaoke* p, int playback_index, int try_exclusive) {
    p->playback_index = playback_index;
    ma_result result = lx_karaoke_context_init(&p->playback_context, p->silent);
    if (result != MA_SUCCESS) return result;
    p->playback_context_ready = 1;
    ma_device_config config = ma_device_config_init(ma_device_type_playback);
    config.playback.format = ma_format_f32;
    config.playback.channels = LX_KARAOKE_CHANNELS;
    config.sampleRate = LX_KARAOKE_RATE;
    config.periods = 2;
    config.performanceProfile = ma_performance_profile_low_latency;
    config.wasapi.noAutoConvertSRC = MA_TRUE;
    config.wasapi.usage = ma_wasapi_usage_pro_audio;
    config.dataCallback = lx_karaoke_playback_callback;
    config.pUserData = p;
    config.playback.pDeviceID = lx_karaoke_pick_device_id(&p->playback_context, 0, playback_index);
    if (try_exclusive && !p->silent) {
        config.playback.shareMode = ma_share_mode_exclusive;
        config.periodSizeInMilliseconds = 3;
        result = ma_device_init(&p->playback_context, &config, &p->playback);
        if (result == MA_SUCCESS) {
            p->playback_exclusive = 1;
            p->playback_ready = 1;
            return MA_SUCCESS;
        }
    }
    config.playback.shareMode = ma_share_mode_shared;
    config.periodSizeInMilliseconds = try_exclusive ? 3 : 5;
    p->playback_exclusive = 0;
    result = ma_device_init(&p->playback_context, &config, &p->playback);
    if (result != MA_SUCCESS) return result;
    p->playback_ready = 1;
    return MA_SUCCESS;
}

static ma_result lx_karaoke_init_capture(lx_karaoke* p, const char* rec_out_pcm_path, int capture_index,
        int try_exclusive) {
    p->capture_index = capture_index;
    if (rec_out_pcm_path && rec_out_pcm_path[0]) {
        p->mic_out = lx_karaoke_open_file(rec_out_pcm_path, 1);
        if (!p->mic_out) return MA_IO_ERROR;
    }
    ma_result result = lx_karaoke_context_init(&p->capture_context, 0);
    if (result != MA_SUCCESS) return result;
    p->capture_context_ready = 1;
    ma_device_config config = ma_device_config_init(ma_device_type_capture);
    config.capture.format = ma_format_f32;
    config.capture.channels = 1;
    config.sampleRate = LX_KARAOKE_RATE;
    config.periods = 2;
    config.performanceProfile = ma_performance_profile_low_latency;
    config.wasapi.noAutoConvertSRC = MA_TRUE;
    config.wasapi.usage = ma_wasapi_usage_pro_audio;
    config.dataCallback = lx_karaoke_capture_callback;
    config.pUserData = p;
    config.capture.pDeviceID = lx_karaoke_pick_device_id(&p->capture_context, 1, capture_index);
    if (try_exclusive) {
        config.capture.shareMode = ma_share_mode_exclusive;
        config.periodSizeInMilliseconds = 3;
        result = ma_device_init(&p->capture_context, &config, &p->capture);
        if (result == MA_SUCCESS) {
            p->capture_exclusive = 1;
            p->capture_ready = 1;
            return MA_SUCCESS;
        }
    }
    config.capture.shareMode = ma_share_mode_shared;
    config.periodSizeInMilliseconds = try_exclusive ? 3 : 5;
    p->capture_exclusive = 0;
    result = ma_device_init(&p->capture_context, &config, &p->capture);
    if (result != MA_SUCCESS) return result;
    p->capture_ready = 1;
    return MA_SUCCESS;
}

static void lx_karaoke_teardown_playback(lx_karaoke* p) {
    if (p->playback_ready) {
        ma_device_stop(&p->playback);
        ma_device_uninit(&p->playback);
        p->playback_ready = 0;
    }
    if (p->playback_context_ready) {
        ma_context_uninit(&p->playback_context);
        p->playback_context_ready = 0;
    }
    p->playback_exclusive = 0;
}

/* Tears down only the capture device/context so live exclusive switching can
   re-init it without touching the open p->mic_out recording file. */
static void lx_karaoke_teardown_capture_device_only(lx_karaoke* p) {
    if (p->capture_ready) {
        ma_device_stop(&p->capture);
        ma_device_uninit(&p->capture);
        p->capture_ready = 0;
    }
    if (p->capture_context_ready) {
        ma_context_uninit(&p->capture_context);
        p->capture_context_ready = 0;
    }
    p->capture_exclusive = 0;
}

static void lx_karaoke_teardown_capture(lx_karaoke* p) {
    lx_karaoke_teardown_capture_device_only(p);
    if (p->mic_out) {
        fflush(p->mic_out);
        fclose(p->mic_out);
        p->mic_out = NULL;
    }
}

static void lx_karaoke_init_defaults(lx_karaoke* p, int mode, int silent) {
    p->mode = mode;
    p->silent = silent != 0;
    lx_karaoke_store_gain(&p->acc_gain_bits, 1.0f);
    lx_karaoke_store_gain(&p->voc_gain_bits, 1.0f);
    lx_karaoke_store_wet(&p->reverb_wet_bits, 0.0f);
    lx_karaoke_store_gain(&p->mon_gain_bits, 0.0f);
    lx_karaoke_store_wet(&p->mon_wet_bits, 0.18f);
    ma_atomic_store_i32(&p->mon_preset, LX_MON_PRESET_KTV);
    p->mon_preset_locked = 0;
    lx_ktv_dsp_init(&p->mon_dsp);
    ma_atomic_store_i32(&p->rec_offset_frames, 0);
    ma_atomic_store_32(&p->pitch_semitones_bits, lx_karaoke_float_bits(0.0f));
    ma_atomic_store_32(&p->pitch_reset_flag, 0);
    p->pitch_shifter = NULL;
    ma_atomic_store_64(&p->frame_cursor, 0);
    ma_atomic_store_64(&p->mic_seek_frame, UINT64_MAX);
    ma_atomic_store_32(&p->mic_written, 0);
    ma_atomic_store_32(&p->mic_popped, 0);
    ma_atomic_store_32(&p->mon_written, 0);
    ma_atomic_store_32(&p->mon_read, 0);
    ma_atomic_store_32(&p->mon_reset_flag, 0);
}

/* ---- exported API ---- */
LX_EXPORT void lx_karaoke_close(void* handle);

LX_EXPORT int lx_karaoke_list_devices(int is_capture, char* out_buf, int buf_cap) {
    if (!out_buf || buf_cap <= 0) return -1;
    out_buf[0] = '\0';
    ma_context context;
    ma_result result = ma_context_init(NULL, 0, NULL, &context);
    if (result != MA_SUCCESS) return -1;
    ma_device_info* playback = NULL;
    ma_device_info* capture = NULL;
    ma_uint32 playback_count = 0;
    ma_uint32 capture_count = 0;
    result = ma_context_get_devices(&context, &playback, &playback_count, &capture, &capture_count);
    if (result != MA_SUCCESS) {
        ma_context_uninit(&context);
        return -1;
    }
    ma_device_info* infos = is_capture ? capture : playback;
    ma_uint32 count = is_capture ? capture_count : playback_count;
    if (!infos) count = 0;
    int written = 0;
    int pos = 0;
    for (ma_uint32 i = 0; i < count; i++) {
        char name[512];
        size_t length = strlen(infos[i].name);
        if (length >= sizeof(name)) length = sizeof(name) - 1;
        for (size_t j = 0; j < length; j++) {
            const char c = infos[i].name[j];
            name[j] = (c == '\t' || c == '\r' || c == '\n') ? ' ' : c;
        }
        name[length] = '\0';
        char line[640];
        int len = snprintf(line, sizeof(line), "%u\t%d\t%s\n", i, infos[i].isDefault ? 1 : 0, name);
        if (len < 0) continue;
        if (len >= (int)sizeof(line)) len = (int)sizeof(line) - 1;
        if (pos + len >= buf_cap) break;
        memcpy(out_buf + pos, line, (size_t)len);
        pos += len;
        written++;
    }
    out_buf[pos] = '\0';
    ma_context_uninit(&context);
    return written;
}

LX_EXPORT void* lx_karaoke_open_ex(const char* acc_pcm_path, const char* voc_pcm_path,
        const char* rec_out_pcm_path, int enable_mic, int silent, int playback_index, int capture_index) {
    if (!acc_pcm_path || !acc_pcm_path[0]) return NULL;
    lx_karaoke* p = (lx_karaoke*)calloc(1, sizeof(*p));
    if (!p) return NULL;
    lx_karaoke_init_defaults(p, 0, silent);
    p->acc = lx_karaoke_open_file(acc_pcm_path, 0);
    if (!p->acc) {
        free(p);
        return NULL;
    }
    p->total_frames = lx_karaoke_file_frames(p->acc, LX_KARAOKE_CHANNELS);
    if (p->total_frames == 0) {
        fclose(p->acc);
        free(p);
        return NULL;
    }
    if (voc_pcm_path && voc_pcm_path[0]) {
        p->voc = lx_karaoke_open_file(voc_pcm_path, 0);
        if (p->voc) p->voc_frames = lx_karaoke_file_frames(p->voc, LX_KARAOKE_CHANNELS);
    }
    p->pitch_shifter = (lx_pitch_shifter*)calloc(1, sizeof(lx_pitch_shifter));
    if (p->pitch_shifter) lx_pitch_shifter_init(p->pitch_shifter);
    if (lx_karaoke_init_playback(p, playback_index, 0) != MA_SUCCESS) {
        lx_karaoke_close(p);
        return NULL;
    }
    if (enable_mic && !p->silent) {
        /* A missing/unavailable microphone must not prevent accompaniment playback. */
        if (lx_karaoke_init_capture(p, rec_out_pcm_path, capture_index, 0) != MA_SUCCESS) lx_karaoke_teardown_capture(p);
    }
    return p;
}

LX_EXPORT void* lx_karaoke_open(const char* acc_pcm_path, const char* voc_pcm_path,
        const char* rec_out_pcm_path, int enable_mic, int silent) {
    return lx_karaoke_open_ex(acc_pcm_path, voc_pcm_path, rec_out_pcm_path, enable_mic, silent, -1, -1);
}

LX_EXPORT void* lx_karaoke_open_review_ex(const char* acc_pcm_path, const char* rec_mono_pcm_path,
        int silent, int playback_index) {
    if (!acc_pcm_path || !acc_pcm_path[0]) return NULL;
    lx_karaoke* p = (lx_karaoke*)calloc(1, sizeof(*p));
    if (!p) return NULL;
    lx_karaoke_init_defaults(p, 1, silent);
    p->acc = lx_karaoke_open_file(acc_pcm_path, 0);
    if (!p->acc) {
        free(p);
        return NULL;
    }
    p->total_frames = lx_karaoke_file_frames(p->acc, LX_KARAOKE_CHANNELS);
    if (p->total_frames == 0) {
        fclose(p->acc);
        free(p);
        return NULL;
    }
    if (rec_mono_pcm_path && rec_mono_pcm_path[0]) {
        p->rec = lx_karaoke_open_file(rec_mono_pcm_path, 0);
        if (p->rec) p->rec_frames = lx_karaoke_file_frames(p->rec, 1);
    }
    p->pitch_shifter = (lx_pitch_shifter*)calloc(1, sizeof(lx_pitch_shifter));
    if (p->pitch_shifter) lx_pitch_shifter_init(p->pitch_shifter);
    if (lx_karaoke_init_playback(p, playback_index, 0) != MA_SUCCESS) {
        lx_karaoke_close(p);
        return NULL;
    }
    return p;
}

LX_EXPORT void* lx_karaoke_open_review(const char* acc_pcm_path, const char* rec_mono_pcm_path, int silent) {
    return lx_karaoke_open_review_ex(acc_pcm_path, rec_mono_pcm_path, silent, -1);
}

LX_EXPORT int lx_karaoke_play(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || !p->playback_ready) return MA_INVALID_ARGS;
    lx_karaoke_reset_monitor(p);
    ma_result result = ma_device_start(&p->playback);
    if (result != MA_SUCCESS) return (int)result;
    if (p->capture_ready) {
        if (ma_device_start(&p->capture) != MA_SUCCESS) ma_device_stop(&p->capture);
    }
    return 0;
}

LX_EXPORT int lx_karaoke_pause(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || !p->playback_ready) return MA_INVALID_ARGS;
    if (p->capture_ready) {
        ma_device_stop(&p->capture);
        if (p->mic_out) fflush(p->mic_out);
    }
    const ma_result result = ma_device_stop(&p->playback);
    lx_karaoke_reset_monitor(p);
    return (int)result;
}

LX_EXPORT int lx_karaoke_seek_ms(void* handle, int64_t ms) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || ms < 0) return MA_INVALID_ARGS;
    ma_uint64 frame = p->total_frames;
    if ((ma_uint64)ms <= UINT64_MAX / LX_KARAOKE_RATE) {
        frame = (ma_uint64)ms * LX_KARAOKE_RATE / 1000;
        if (frame > p->total_frames) frame = p->total_frames;
    }
    ma_atomic_store_64(&p->frame_cursor, frame);
    ma_atomic_store_64(&p->mic_seek_frame, frame);
    ma_atomic_store_32(&p->mon_reset_flag, 1);
    ma_atomic_store_32(&p->pitch_reset_flag, 1);
    return 0;
}

LX_EXPORT int64_t lx_karaoke_position_ms(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return 0;
    ma_uint64 cursor = ma_atomic_load_64(&p->frame_cursor);
    if (cursor > p->total_frames) cursor = p->total_frames;
    return lx_karaoke_frames_to_ms(cursor);
}

LX_EXPORT int64_t lx_karaoke_duration_ms(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    return p ? lx_karaoke_frames_to_ms(p->total_frames) : 0;
}

LX_EXPORT int lx_karaoke_is_playing(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    return p && p->playback_ready && ma_device_is_started(&p->playback) ? 1 : 0;
}

LX_EXPORT void lx_karaoke_set_gains(void* handle, float acc_gain, float voc_gain) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    lx_karaoke_store_gain(&p->acc_gain_bits, acc_gain);
    lx_karaoke_store_gain(&p->voc_gain_bits, voc_gain);
}

LX_EXPORT void lx_karaoke_set_pitch_shift(void* handle, float semitones) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    if (!isfinite(semitones)) semitones = 0.0f;
    if (semitones > 12.0f) semitones = 12.0f;
    if (semitones < -12.0f) semitones = -12.0f;
    const float prev = lx_karaoke_bits_float(ma_atomic_load_32(&p->pitch_semitones_bits));
    ma_atomic_store_32(&p->pitch_semitones_bits, lx_karaoke_float_bits(semitones));
    if (fabsf(prev) < 0.01f && fabsf(semitones) >= 0.01f) {
        ma_atomic_store_32(&p->pitch_reset_flag, 1);
    }
}

LX_EXPORT float lx_karaoke_get_pitch_shift(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return 0.0f;
    return lx_karaoke_bits_float(ma_atomic_load_32(&p->pitch_semitones_bits));
}

/* Offline streaming pitch shift of stereo f32 PCM (for WAV export parity).
   Compensates framing latency so output has exact frame count and alignment. */
LX_EXPORT int lx_karaoke_pitch_shift_pcm(const char* in_pcm_path, const char* out_pcm_path, float semitones) {
    if (!in_pcm_path || !in_pcm_path[0] || !out_pcm_path || !out_pcm_path[0]) return MA_INVALID_ARGS;
    if (!isfinite(semitones)) semitones = 0.0f;
    if (semitones > 12.0f) semitones = 12.0f;
    if (semitones < -12.0f) semitones = -12.0f;
    FILE* fin = lx_karaoke_open_file(in_pcm_path, 0);
    if (!fin) return MA_IO_ERROR;
    const ma_uint64 total_frames = lx_karaoke_file_frames(fin, LX_KARAOKE_CHANNELS);
    if (total_frames == 0) {
        fclose(fin);
        return MA_INVALID_ARGS;
    }
    FILE* fout = lx_karaoke_open_file(out_pcm_path, 1);
    if (!fout) {
        fclose(fin);
        return MA_IO_ERROR;
    }
    lx_pitch_shifter* shifter = (lx_pitch_shifter*)calloc(1, sizeof(lx_pitch_shifter));
    if (!shifter) {
        fclose(fin);
        fclose(fout);
        lx_karaoke_remove_file(out_pcm_path);
        return MA_OUT_OF_MEMORY;
    }
    lx_pitch_shifter_init(shifter);
    const int bypass = fabsf(semitones) < 0.01f;
    /* Total algorithmic delay of lx_pitch_shifter is LX_PS_N frames (1536 in_fifo + 512 out_fifo). */
    ma_uint64 skip_remaining = bypass ? 0 : (ma_uint64)LX_PS_N;
    ma_uint64 written_frames = 0;
    float buf[LX_PS_HOP * LX_KARAOKE_CHANNELS];
    int io_err = 0;
    for (;;) {
        const size_t got = fread(buf, LX_KARAOKE_CHANNELS * sizeof(float), LX_PS_HOP, fin);
        if (got == 0) break;
        if (!bypass) lx_pitch_shifter_process(shifter, buf, (int)got, semitones);
        size_t start = 0;
        if (skip_remaining > 0) {
            if ((ma_uint64)got <= skip_remaining) {
                skip_remaining -= (ma_uint64)got;
                continue;
            }
            start = (size_t)skip_remaining;
            skip_remaining = 0;
        }
        const size_t to_write = got - start;
        if (to_write > 0) {
            if (fwrite(buf + start * LX_KARAOKE_CHANNELS, LX_KARAOKE_CHANNELS * sizeof(float), to_write, fout) != to_write) {
                io_err = 1;
                break;
            }
            written_frames += (ma_uint64)to_write;
        }
    }
    if (!io_err && !bypass) {
        while (written_frames < total_frames) {
            const ma_uint64 rem = total_frames - written_frames;
            const size_t chunk = rem > LX_PS_HOP ? LX_PS_HOP : (size_t)rem;
            memset(buf, 0, chunk * LX_KARAOKE_CHANNELS * sizeof(float));
            lx_pitch_shifter_process(shifter, buf, (int)chunk, semitones);
            size_t start = 0;
            if (skip_remaining > 0) {
                if ((ma_uint64)chunk <= skip_remaining) {
                    skip_remaining -= (ma_uint64)chunk;
                    continue;
                }
                start = (size_t)skip_remaining;
                skip_remaining = 0;
            }
            const size_t to_write = chunk - start;
            if (to_write > 0) {
                if (fwrite(buf + start * LX_KARAOKE_CHANNELS, LX_KARAOKE_CHANNELS * sizeof(float), to_write, fout) != to_write) {
                    io_err = 1;
                    break;
                }
                written_frames += (ma_uint64)to_write;
            }
        }
    }
    free(shifter);
    fclose(fin);
    if (fclose(fout) != 0) io_err = 1;
    if (io_err) {
        lx_karaoke_remove_file(out_pcm_path);
        return MA_IO_ERROR;
    }
    return MA_SUCCESS;
}

LX_EXPORT void lx_karaoke_set_monitor(void* handle, float gain, float reverb_wet) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    if (!isfinite(gain) || gain < 0.0f) gain = 0.0f;
    if (gain > 24.0f) gain = 24.0f;
    ma_atomic_store_32(&p->mon_gain_bits, lx_karaoke_float_bits(gain));
    if (!isfinite(reverb_wet) || reverb_wet < 0.0f) reverb_wet = 0.0f;
    if (reverb_wet > 0.6f) reverb_wet = 0.6f;
    lx_karaoke_store_wet(&p->mon_wet_bits, reverb_wet);
    if (!p->mon_preset_locked) {
        int preset = LX_MON_PRESET_KTV;
        if (reverb_wet <= 0.001f) preset = LX_MON_PRESET_DRY;
        else if (reverb_wet < 0.30f) preset = LX_MON_PRESET_KTV;
        else if (reverb_wet < 0.40f) preset = LX_MON_PRESET_STUDIO;
        else preset = LX_MON_PRESET_HALL;
        ma_atomic_store_i32(&p->mon_preset, preset);
    }
    if (gain <= 0.0001f)
        ma_atomic_store_32(&p->mon_reset_flag, 1);
}

LX_EXPORT void lx_karaoke_set_monitor_preset(void* handle, float gain, int preset) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    if (!isfinite(gain) || gain < 0.0f) gain = 0.0f;
    if (gain > 24.0f) gain = 24.0f;
    if (preset < 0) preset = 0;
    if (preset > 3) preset = 3;
    ma_atomic_store_32(&p->mon_gain_bits, lx_karaoke_float_bits(gain));
    if (ma_atomic_load_i32(&p->mon_preset) != preset) {
        ma_atomic_store_i32(&p->mon_preset, preset);
        ma_atomic_store_32(&p->mon_reset_flag, 1);
    }
    p->mon_preset_locked = 1;
    if (gain <= 0.0001f)
        ma_atomic_store_32(&p->mon_reset_flag, 1);
}

LX_EXPORT int lx_karaoke_set_exclusive(void* handle, int enable_exclusive) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || p->mode != 0 || p->silent) return 0;
    const int want = enable_exclusive ? 1 : 0;
    if (want == p->exclusive_requested)
        return (p->playback_exclusive && (!p->capture_ready || p->capture_exclusive)) ? 1 : 0;

    const int was_playing = p->playback_ready && ma_device_is_started(&p->playback);
    const int had_capture = p->capture_ready;
    if (p->capture_ready) {
        ma_device_stop(&p->capture);
        if (p->mic_out) fflush(p->mic_out);
    }
    if (p->playback_ready) ma_device_stop(&p->playback);
    lx_karaoke_teardown_playback(p);
    lx_karaoke_teardown_capture_device_only(p);

    const ma_result playback_result = lx_karaoke_init_playback(p, p->playback_index, want);
    if (had_capture) {
        if (lx_karaoke_init_capture(p, NULL, p->capture_index, want) != MA_SUCCESS)
            lx_karaoke_teardown_capture_device_only(p);
    }
    p->exclusive_requested = want;
    lx_karaoke_reset_monitor(p);
    if (playback_result != MA_SUCCESS) {
        lx_karaoke_teardown_playback(p);
        return 0;
    }
    if (was_playing) {
        if (ma_device_start(&p->playback) == MA_SUCCESS) {
            if (p->capture_ready && ma_device_start(&p->capture) != MA_SUCCESS)
                ma_device_stop(&p->capture);
        }
    }
    return (p->playback_exclusive && (!p->capture_ready || p->capture_exclusive)) ? 1 : 0;
}

LX_EXPORT void lx_karaoke_set_review_mix(void* handle, float acc_gain, float rec_gain, int offset_ms, float reverb_wet) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    lx_karaoke_store_gain(&p->acc_gain_bits, acc_gain);
    lx_karaoke_store_gain(&p->voc_gain_bits, rec_gain);
    if (offset_ms > 600000) offset_ms = 600000;
    if (offset_ms < -600000) offset_ms = -600000;
    ma_atomic_store_i32(&p->rec_offset_frames, (ma_int32)((ma_int64)offset_ms * LX_KARAOKE_RATE / 1000));
    lx_karaoke_store_wet(&p->reverb_wet_bits, reverb_wet);
}

LX_EXPORT int lx_karaoke_poll_mic(void* handle, float* out_buf, int max_frames) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || !out_buf || max_frames <= 0) return 0;
    const ma_uint32 head = ma_atomic_load_32(&p->mic_written);
    ma_uint32 tail = ma_atomic_load_32(&p->mic_popped);
    ma_uint32 available = head - tail;
    if (available == 0) return 0;
    if (available > LX_KARAOKE_MIC_RING) {
        tail = head - LX_KARAOKE_MIC_RING;
        available = LX_KARAOKE_MIC_RING;
    }
    /* Deliver the newest frames; older unread samples are dropped on overflow. */
    if (available > (ma_uint32)max_frames) {
        tail = head - (ma_uint32)max_frames;
        available = (ma_uint32)max_frames;
    }
    for (ma_uint32 i = 0; i < available; i++) {
        out_buf[i] = p->mic_ring[(tail + i) % LX_KARAOKE_MIC_RING];
    }
    ma_atomic_store_32(&p->mic_popped, tail + available);
    return (int)available;
}

static int lx_karaoke_device_buffer_ms(const ma_device* dev, int is_capture) {
    if (!dev) return 0;
    const ma_uint32 rate = is_capture ? dev->capture.internalSampleRate : dev->playback.internalSampleRate;
    if (!rate) return 0;
    ma_uint32 frames = 0;
#ifdef MA_SUPPORT_WASAPI
    frames = is_capture ? dev->wasapi.actualBufferSizeInFramesCapture
                        : dev->wasapi.actualBufferSizeInFramesPlayback;
#endif
    if (!frames) {
        const ma_uint32 period = is_capture ? dev->capture.internalPeriodSizeInFrames
                                            : dev->playback.internalPeriodSizeInFrames;
        const ma_uint32 periods = is_capture ? dev->capture.internalPeriods
                                             : dev->playback.internalPeriods;
        if (!period || !periods) return 0;
        frames = period * periods;
    }
    return (int)((ma_uint64)frames * 1000 / rate);
}

LX_EXPORT int lx_karaoke_get_monitor_latency_ms(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return 0;
    const ma_uint32 block = ma_atomic_load_32(&p->mon_capture_block);
    int total = block ? (int)(block * 1000 / LX_KARAOKE_RATE) : 4;
    if (p->playback_ready) total += lx_karaoke_device_buffer_ms(&p->playback, 0);
    if (p->capture_ready) total += lx_karaoke_device_buffer_ms(&p->capture, 1);
    return total;
}

LX_EXPORT int lx_karaoke_is_exclusive(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    return p && p->playback_exclusive && (!p->capture_ready || p->capture_exclusive) ? 1 : 0;
}

LX_EXPORT int lx_karaoke_get_output_latency_ms(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p || !p->playback_ready) return 0;
    const ma_uint32 period = p->playback.playback.internalPeriodSizeInFrames;
    const ma_uint32 periods = p->playback.playback.internalPeriods;
    if (!period || !periods) return 0;
    return (int)((ma_uint64)period * periods * 1000 / LX_KARAOKE_RATE);
}

LX_EXPORT int lx_karaoke_default_output_device(char* out_name, int cap) {
    if (!out_name || cap <= 0) return MA_INVALID_ARGS;
    out_name[0] = '\0';
    ma_context context;
    ma_result result = ma_context_init(NULL, 0, NULL, &context);
    if (result != MA_SUCCESS) return (int)result;
    ma_device_info* playback = NULL;
    ma_uint32 count = 0;
    result = ma_context_get_devices(&context, &playback, &count, NULL, NULL);
    if (result == MA_SUCCESS && playback && count > 0) {
        const ma_device_info* chosen = &playback[0];
        for (ma_uint32 i = 0; i < count; i++) {
            if (playback[i].isDefault) {
                chosen = &playback[i];
                break;
            }
        }
        size_t length = strlen(chosen->name);
        if (length >= (size_t)cap) length = (size_t)cap - 1;
        memcpy(out_name, chosen->name, length);
        out_name[length] = '\0';
    } else {
        result = MA_ERROR;
    }
    ma_context_uninit(&context);
    return result == MA_SUCCESS ? 0 : (int)result;
}

LX_EXPORT void lx_karaoke_close(void* handle) {
    lx_karaoke* p = (lx_karaoke*)handle;
    if (!p) return;
    lx_karaoke_teardown_capture(p);
    lx_karaoke_teardown_playback(p);
    if (p->pitch_shifter) {
        free(p->pitch_shifter);
        p->pitch_shifter = NULL;
    }
    if (p->acc) fclose(p->acc);
    if (p->voc) fclose(p->voc);
    if (p->rec) fclose(p->rec);
    free(p);
}
