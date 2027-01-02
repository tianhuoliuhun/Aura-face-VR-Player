#include "ffmpeg_fallback_player.h"
#include "vr_renderer.h"

#include <hilog/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <deque>
#include <vector>

#ifdef AURA_HAS_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/imgutils.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
}
#include <ohaudio/native_audiorenderer.h>
#include <ohaudio/native_audiostreambuilder.h>
#endif

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensFFmpeg"

namespace {

#ifdef AURA_HAS_FFMPEG
struct PcmRing {
    std::mutex mtx;
    std::deque<int16_t> samples; // interleaved stereo S16LE
    std::atomic<float> volume{0.85f};
    std::atomic<bool> mirror{false};
    std::atomic<bool> paused{false};

    void Push(const int16_t* data, size_t count) {
        std::lock_guard<std::mutex> lock(mtx);
        constexpr size_t kMaxSamples = 48000 * 2 * 2; // 2s cap
        if (samples.size() > kMaxSamples) {
            const size_t drop = std::min(samples.size() - kMaxSamples / 2, count);
            samples.erase(samples.begin(), samples.begin() + static_cast<long>(drop));
        }
        samples.insert(samples.end(), data, data + count);
    }

    void Clear() {
        std::lock_guard<std::mutex> lock(mtx);
        samples.clear();
    }

    size_t Size() {
        std::lock_guard<std::mutex> lock(mtx);
        return samples.size();
    }
};

PcmRing g_pcm;

int32_t OnAudioWriteData(OH_AudioRenderer*, void*, void* buffer, int32_t length) {
    auto* out = static_cast<int16_t*>(buffer);
    const size_t totalSamples = static_cast<size_t>(length) / sizeof(int16_t);
    const float vol = g_pcm.volume.load();
    const bool mirror = g_pcm.mirror.load();
    if (g_pcm.paused.load()) {
        std::fill_n(out, totalSamples, int16_t(0));
        return 0;
    }
    std::lock_guard<std::mutex> lock(g_pcm.mtx);
    for (size_t i = 0; i + 1 < totalSamples; i += 2) {
        if (g_pcm.samples.size() >= 2) {
            int16_t l = g_pcm.samples.front();
            g_pcm.samples.pop_front();
            int16_t r = g_pcm.samples.front();
            g_pcm.samples.pop_front();
            if (mirror) {
                std::swap(l, r);
            }
            out[i] = static_cast<int16_t>(std::clamp(static_cast<int>(l * vol), -32768, 32767));
            out[i + 1] = static_cast<int16_t>(std::clamp(static_cast<int>(r * vol), -32768, 32767));
        } else {
            out[i] = 0;
            out[i + 1] = 0;
        }
    }
    return 0;
}

std::string NormalizeUri(const std::string& uri) {
    if (uri.rfind("fd://", 0) == 0) {
        return "/proc/self/fd/" + uri.substr(5);
    }
    return uri;
}
#endif

} // namespace

FfmpegFallbackPlayer& FfmpegFallbackPlayer::Instance() {
    static FfmpegFallbackPlayer inst;
    return inst;
}

FfmpegFallbackPlayer::~FfmpegFallbackPlayer() {
    Stop();
}

bool FfmpegFallbackPlayer::Start(const std::string& uri, int64_t startPosMs, float volume, bool mirrorAudio) {
#ifdef AURA_HAS_FFMPEG
    Stop();
    std::lock_guard<std::mutex> lock(m_ctrlMtx);
    m_volume.store(std::clamp(volume, 0.0f, 1.0f));
    m_mirrorAudio.store(mirrorAudio);
    m_paused.store(false);
    m_seekTargetMs.store(-1);
    m_posMs.store(std::max<int64_t>(0, startPosMs));
    m_durationMs.store(0);
    m_width.store(0);
    m_height.store(0);
    m_running.store(true);
    m_active.store(true);
    g_pcm.volume.store(m_volume.load());
    g_pcm.mirror.store(mirrorAudio);
    g_pcm.paused.store(false);
    g_pcm.Clear();
    m_thread = std::thread(&FfmpegFallbackPlayer::ThreadMain, this, uri, startPosMs);
    return true;
#else
    (void)uri;
    (void)startPosMs;
    (void)volume;
    (void)mirrorAudio;
    return false;
#endif
}

void FfmpegFallbackPlayer::Stop() {
    m_running.store(false);
    m_active.store(false);
    std::thread toJoin;
    {
        std::lock_guard<std::mutex> lock(m_ctrlMtx);
        if (m_thread.joinable()) {
            toJoin = std::move(m_thread);
        }
    }
    if (toJoin.joinable()) {
        toJoin.join();
    }
#ifdef AURA_HAS_FFMPEG
    g_pcm.Clear();
#endif
}

void FfmpegFallbackPlayer::SetPaused(bool paused) {
    m_paused.store(paused);
#ifdef AURA_HAS_FFMPEG
    g_pcm.paused.store(paused);
#endif
}

void FfmpegFallbackPlayer::Seek(int64_t posMs) {
    m_seekTargetMs.store(std::max<int64_t>(0, posMs));
}

void FfmpegFallbackPlayer::SetVolume(float volume) {
    const float v = std::clamp(volume, 0.0f, 1.0f);
    m_volume.store(v);
#ifdef AURA_HAS_FFMPEG
    g_pcm.volume.store(v);
#endif
}

void FfmpegFallbackPlayer::SetAudioMirror(bool mirror) {
    m_mirrorAudio.store(mirror);
#ifdef AURA_HAS_FFMPEG
    g_pcm.mirror.store(mirror);
#endif
}

FfmpegPlayerState FfmpegFallbackPlayer::GetState() const {
    FfmpegPlayerState s;
    s.active = m_active.load();
    s.paused = m_paused.load();
    s.posMs = m_posMs.load();
    s.durationMs = m_durationMs.load();
    s.width = m_width.load();
    s.height = m_height.load();
    return s;
}

void FfmpegFallbackPlayer::ThreadMain(std::string uri, int64_t startPosMs) {
#ifdef AURA_HAS_FFMPEG
    const std::string path = NormalizeUri(uri);
    AVFormatContext* fmt = nullptr;
    if (avformat_open_input(&fmt, path.c_str(), nullptr, nullptr) < 0 || !fmt) {
        OH_LOG_ERROR(LOG_APP, "FFmpeg open failed: %{public}s", path.c_str());
        m_active.store(false);
        return;
    }
    if (avformat_find_stream_info(fmt, nullptr) < 0) {
        avformat_close_input(&fmt);
        m_active.store(false);
        return;
    }
    if (fmt->duration > 0) {
        m_durationMs.store(fmt->duration / 1000);
    }

    const int vIdx = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int aIdx = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);

    AVCodecContext* vCtx = nullptr;
    SwsContext* sws = nullptr;
    int outW = 0;
    int outH = 0;
    std::vector<uint8_t> rgbaBuf;
    double vTimeBase = 0.001;

    if (vIdx >= 0) {
        AVStream* vs = fmt->streams[vIdx];
        vTimeBase = av_q2d(vs->time_base);
        const AVCodec* vCodec = avcodec_find_decoder(vs->codecpar->codec_id);
        if (vCodec) {
            vCtx = avcodec_alloc_context3(vCodec);
            if (vCtx && avcodec_parameters_to_context(vCtx, vs->codecpar) >= 0) {
                vCtx->thread_count = 4;
                vCtx->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
                if (avcodec_open2(vCtx, vCodec, nullptr) >= 0) {
                    const int srcW = vCtx->width;
                    const int srcH = vCtx->height;
                    m_width.store(srcW);
                    m_height.store(srcH);
                    // Cap CPU fallback upload width at 1920 to keep memory & frame rate smooth
                    if (srcW > 1920) {
                        outW = 1920;
                        outH = std::max(2, (srcH * 1920 / srcW) & ~1);
                    } else {
                        outW = std::max(2, srcW);
                        outH = std::max(2, srcH);
                    }
                    rgbaBuf.resize(static_cast<size_t>(outW) * static_cast<size_t>(outH) * 4);
                } else {
                    avcodec_free_context(&vCtx);
                }
            } else {
                avcodec_free_context(&vCtx);
            }
        }
    }

    AVCodecContext* aCtx = nullptr;
    SwrContext* swr = nullptr;
    OH_AudioStreamBuilder* aBuilder = nullptr;
    OH_AudioRenderer* aRenderer = nullptr;
    if (aIdx >= 0) {
        AVStream* as = fmt->streams[aIdx];
        const AVCodec* aCodec = avcodec_find_decoder(as->codecpar->codec_id);
        if (aCodec) {
            aCtx = avcodec_alloc_context3(aCodec);
            if (aCtx && avcodec_parameters_to_context(aCtx, as->codecpar) >= 0 &&
                avcodec_open2(aCtx, aCodec, nullptr) >= 0) {
                AVChannelLayout outLayout{};
                av_channel_layout_default(&outLayout, 2);
                if (swr_alloc_set_opts2(&swr, &outLayout, AV_SAMPLE_FMT_S16, 48000,
                                        &aCtx->ch_layout, aCtx->sample_fmt, aCtx->sample_rate, 0, nullptr) >= 0 &&
                    swr_init(swr) >= 0) {
                    if (OH_AudioStreamBuilder_Create(&aBuilder, AUDIOSTREAM_TYPE_RENDERER) == AUDIOSTREAM_SUCCESS) {
                        OH_AudioStreamBuilder_SetSamplingRate(aBuilder, 48000);
                        OH_AudioStreamBuilder_SetChannelCount(aBuilder, 2);
                        OH_AudioStreamBuilder_SetSampleFormat(aBuilder, AUDIOSTREAM_SAMPLE_S16LE);
                        OH_AudioStreamBuilder_SetEncodingType(aBuilder, AUDIOSTREAM_ENCODING_TYPE_RAW);
                        OH_AudioRenderer_Callbacks cbs{};
                        cbs.OH_AudioRenderer_OnWriteData = OnAudioWriteData;
                        OH_AudioStreamBuilder_SetRendererCallback(aBuilder, cbs, nullptr);
                        if (OH_AudioStreamBuilder_GenerateRenderer(aBuilder, &aRenderer) == AUDIOSTREAM_SUCCESS && aRenderer) {
                            OH_AudioRenderer_Start(aRenderer);
                        }
                    }
                }
                av_channel_layout_uninit(&outLayout);
            } else {
                avcodec_free_context(&aCtx);
            }
        }
    }

    if (startPosMs > 0) {
        av_seek_frame(fmt, -1, startPosMs * 1000, AVSEEK_FLAG_BACKWARD);
    }

    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();
    auto clockBase = std::chrono::steady_clock::now();
    int64_t ptsBaseMs = startPosMs;
    bool hasClockBase = false;

    while (m_running.load()) {
        const int64_t reqSeek = m_seekTargetMs.exchange(-1);
        if (reqSeek >= 0) {
            av_seek_frame(fmt, -1, reqSeek * 1000, AVSEEK_FLAG_BACKWARD);
            if (vCtx) avcodec_flush_buffers(vCtx);
            if (aCtx) avcodec_flush_buffers(aCtx);
            g_pcm.Clear();
            ptsBaseMs = reqSeek;
            clockBase = std::chrono::steady_clock::now();
            hasClockBase = false;
            m_posMs.store(reqSeek);
        }

        if (m_paused.load()) {
            hasClockBase = false;
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            continue;
        }

        const int ret = av_read_frame(fmt, pkt);
        if (ret < 0) {
            std::this_thread::sleep_for(std::chrono::milliseconds(25));
            break;
        }

        if (pkt->stream_index == vIdx && vCtx) {
            if (avcodec_send_packet(vCtx, pkt) >= 0) {
                while (m_running.load() && avcodec_receive_frame(vCtx, frame) >= 0) {
                    const int64_t pts = (frame->best_effort_timestamp != AV_NOPTS_VALUE)
                        ? static_cast<int64_t>(frame->best_effort_timestamp * vTimeBase * 1000.0)
                        : m_posMs.load();
                    if (!hasClockBase) {
                        ptsBaseMs = pts;
                        clockBase = std::chrono::steady_clock::now();
                        hasClockBase = true;
                    } else {
                        const int64_t elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now() - clockBase).count();
                        const int64_t waitMs = (pts - ptsBaseMs) - elapsed;
                        if (waitMs > 2 && waitMs < 500) {
                            std::this_thread::sleep_for(std::chrono::milliseconds(waitMs));
                        }
                    }
                    if (!sws && frame->width > 0 && frame->height > 0) {
                        sws = sws_getContext(frame->width, frame->height,
                                             static_cast<AVPixelFormat>(frame->format),
                                             outW, outH, AV_PIX_FMT_RGBA,
                                             SWS_FAST_BILINEAR, nullptr, nullptr, nullptr);
                    }
                    if (sws && !rgbaBuf.empty()) {
                        uint8_t* dstData[4] = { rgbaBuf.data(), nullptr, nullptr, nullptr };
                        int dstLinesize[4] = { outW * 4, 0, 0, 0 };
                        sws_scale(sws, frame->data, frame->linesize, 0, frame->height, dstData, dstLinesize);
                        VrRenderer::Instance().SetPanoramaRgba(rgbaBuf.data(), outW, outH);
                    }
                    m_posMs.store(pts);
                    av_frame_unref(frame);
                }
            }
        } else if (pkt->stream_index == aIdx && aCtx && swr) {
            if (avcodec_send_packet(aCtx, pkt) >= 0) {
                while (m_running.load() && avcodec_receive_frame(aCtx, frame) >= 0) {
                    const int maxOut = swr_get_out_samples(swr, frame->nb_samples);
                    if (maxOut > 0) {
                        std::vector<int16_t> pcm(static_cast<size_t>(maxOut) * 2);
                        uint8_t* outPtr[1] = { reinterpret_cast<uint8_t*>(pcm.data()) };
                        const int got = swr_convert(swr, outPtr, maxOut,
                                                    const_cast<const uint8_t**>(frame->data), frame->nb_samples);
                        if (got > 0) {
                            g_pcm.Push(pcm.data(), static_cast<size_t>(got) * 2);
                        }
                    }
                    av_frame_unref(frame);
                }
            }
        }
        av_packet_unref(pkt);
    }

    av_frame_free(&frame);
    av_packet_free(&pkt);
    if (aRenderer) {
        OH_AudioRenderer_Stop(aRenderer);
        OH_AudioRenderer_Release(aRenderer);
    }
    if (aBuilder) {
        OH_AudioStreamBuilder_Destroy(aBuilder);
    }
    if (swr) swr_free(&swr);
    if (sws) sws_freeContext(sws);
    if (aCtx) avcodec_free_context(&aCtx);
    if (vCtx) avcodec_free_context(&vCtx);
    avformat_close_input(&fmt);
    m_active.store(false);
#else
    (void)uri;
    (void)startPosMs;
    m_active.store(false);
#endif
}
