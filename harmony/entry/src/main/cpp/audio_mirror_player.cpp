#include "audio_mirror_player.h"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <deque>
#include <mutex>
#include <thread>
#include <vector>

#include <hilog/log.h>
#include <multimedia/player_framework/native_avcodec_audiocodec.h>
#include <multimedia/player_framework/native_avcodec_base.h>
#include <multimedia/player_framework/native_avdemuxer.h>
#include <multimedia/player_framework/native_avformat.h>
#include <multimedia/player_framework/native_avsource.h>
#include <ohaudio/native_audiorenderer.h>
#include <ohaudio/native_audiostreambuilder.h>

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensAudioMirror"

namespace {

struct PendingInput {
    uint32_t index = 0;
    OH_AVBuffer* buffer = nullptr;
};

struct MirrorState {
    std::mutex mu;
    std::condition_variable cv;
    std::atomic<bool> stopFlag{false};
    std::atomic<bool> paused{false};
    std::atomic<float> volume{0.85f};
    std::atomic<int64_t> pendingSeekMs{-1};
    std::atomic<bool> running{false};
    std::atomic<int32_t> channels{2};
    std::atomic<int32_t> sampleRate{48000};
    std::atomic<bool> demuxEof{false};
    std::atomic<bool> codecEof{false};

    std::deque<PendingInput> inQueue;
    std::deque<int16_t> pcmRing; // interleaved stereo S16LE (already L/R swapped!)

    std::thread worker;
    OH_AudioStreamBuilder* builder = nullptr;
    OH_AudioRenderer* renderer = nullptr;
};

MirrorState g_state;
constexpr size_t kMaxRingSamples = 48000 * 2 * 3; // 3 seconds cap

void PushSwappedPcm(const uint8_t* data, int32_t sizeBytes, int32_t ch) {
    if (!data || sizeBytes <= 0 || ch <= 0) return;
    const int32_t sampleCount = sizeBytes / static_cast<int32_t>(sizeof(int16_t));
    if (sampleCount <= 0) return;
    const auto* src = reinterpret_cast<const int16_t*>(data);

    std::lock_guard<std::mutex> lk(g_state.mu);
    if (g_state.pcmRing.size() > kMaxRingSamples) {
        return;
    }
    if (ch >= 2) {
        for (int32_t i = 0; i + ch <= sampleCount; i += ch) {
            // Stereo L/R swap (audio mirror)
            g_state.pcmRing.push_back(src[i + 1]);
            g_state.pcmRing.push_back(src[i]);
        }
    } else {
        for (int32_t i = 0; i < sampleCount; ++i) {
            g_state.pcmRing.push_back(src[i]);
            g_state.pcmRing.push_back(src[i]);
        }
    }
}

int32_t OnRendererWriteData(OH_AudioRenderer*, void*, void* buffer, int32_t length) {
    if (!buffer || length <= 0) return 0;
    auto* dst = reinterpret_cast<int16_t*>(buffer);
    const int32_t needed = length / static_cast<int32_t>(sizeof(int16_t));
    const float vol = std::clamp(g_state.volume.load(), 0.0f, 1.0f);
    const bool isPaused = g_state.paused.load();

    std::lock_guard<std::mutex> lk(g_state.mu);
    for (int32_t i = 0; i < needed; ++i) {
        if (isPaused || g_state.pcmRing.empty()) {
            dst[i] = 0;
        } else {
            const float s = static_cast<float>(g_state.pcmRing.front()) * vol;
            g_state.pcmRing.pop_front();
            dst[i] = static_cast<int16_t>(std::clamp(s, -32768.0f, 32767.0f));
        }
    }
    return 0;
}

void OnCodecError(OH_AVCodec*, int32_t errorCode, void*) {
    OH_LOG_ERROR(LOG_APP, "AudioMirror codec error=%{public}d", errorCode);
}

void OnCodecFormatChanged(OH_AVCodec*, OH_AVFormat* format, void*) {
    if (!format) return;
    int32_t ch = 0, sr = 0;
    if (OH_AVFormat_GetIntValue(format, OH_MD_KEY_AUD_CHANNEL_COUNT, &ch) && ch > 0) {
        g_state.channels.store(ch);
    }
    if (OH_AVFormat_GetIntValue(format, OH_MD_KEY_AUD_SAMPLE_RATE, &sr) && sr > 0) {
        g_state.sampleRate.store(sr);
    }
}

void OnCodecNeedInputBuffer(OH_AVCodec*, uint32_t index, OH_AVBuffer* buffer, void*) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    g_state.inQueue.push_back({index, buffer});
    g_state.cv.notify_one();
}

void OnCodecNewOutputBuffer(OH_AVCodec* codec, uint32_t index, OH_AVBuffer* buffer, void*) {
    if (!buffer) return;
    OH_AVCodecBufferAttr attr{};
    if (OH_AVBuffer_GetBufferAttr(buffer, &attr) == AV_ERR_OK) {
        if (attr.flags & AVCODEC_BUFFER_FLAGS_EOS) {
            g_state.codecEof.store(true);
        } else if (attr.size > 0) {
            uint8_t* addr = OH_AVBuffer_GetAddr(buffer);
            if (addr) {
                PushSwappedPcm(addr + attr.offset, attr.size, g_state.channels.load());
            }
        }
    }
    OH_AudioCodec_FreeOutputBuffer(codec, index);
}

void DestroyRenderer() {
    if (g_state.renderer) {
        OH_AudioRenderer_Stop(g_state.renderer);
        OH_AudioRenderer_Release(g_state.renderer);
        g_state.renderer = nullptr;
    }
    if (g_state.builder) {
        OH_AudioStreamBuilder_Destroy(g_state.builder);
        g_state.builder = nullptr;
    }
}

bool CreateRenderer(int32_t sampleRate) {
    DestroyRenderer();
    if (OH_AudioStreamBuilder_Create(&g_state.builder, AUDIOSTREAM_TYPE_RENDERER) != AUDIOSTREAM_SUCCESS) {
        OH_LOG_ERROR(LOG_APP, "AudioStreamBuilder_Create failed");
        return false;
    }
    OH_AudioStreamBuilder_SetSamplingRate(g_state.builder, sampleRate > 0 ? sampleRate : 48000);
    OH_AudioStreamBuilder_SetChannelCount(g_state.builder, 2);
    OH_AudioStreamBuilder_SetSampleFormat(g_state.builder, AUDIOSTREAM_SAMPLE_S16LE);
    OH_AudioStreamBuilder_SetRendererInfo(g_state.builder, AUDIOSTREAM_USAGE_MOVIE);

    OH_AudioRenderer_Callbacks cbs{};
    cbs.OH_AudioRenderer_OnWriteData = OnRendererWriteData;
    OH_AudioStreamBuilder_SetRendererCallback(g_state.builder, cbs, nullptr);

    if (OH_AudioStreamBuilder_GenerateRenderer(g_state.builder, &g_state.renderer) != AUDIOSTREAM_SUCCESS) {
        OH_LOG_ERROR(LOG_APP, "GenerateRenderer failed");
        DestroyRenderer();
        return false;
    }
    if (OH_AudioRenderer_Start(g_state.renderer) != AUDIOSTREAM_SUCCESS) {
        OH_LOG_ERROR(LOG_APP, "AudioRenderer_Start failed");
        DestroyRenderer();
        return false;
    }
    OH_LOG_INFO(LOG_APP, "OH_AudioRenderer started sr=%{public}d ch=2 (L/R swapped)", sampleRate);
    return true;
}

void WorkerMain(std::string uri, int64_t startPosMs) {
    int openedFd = -1;
    OH_AVSource* source = nullptr;
    if (uri.rfind("fd://", 0) == 0) {
        const int srcFd = atoi(uri.c_str() + 5);
        char procPath[64] = {0};
        snprintf(procPath, sizeof(procPath), "/proc/self/fd/%d", srcFd);
        openedFd = open(procPath, O_RDONLY);
        if (openedFd >= 0) {
            struct stat st{};
            if (fstat(openedFd, &st) == 0 && st.st_size > 0) {
                source = OH_AVSource_CreateWithFD(openedFd, 0, st.st_size);
            }
        }
    } else if (uri.rfind("http://", 0) == 0 || uri.rfind("https://", 0) == 0) {
        source = OH_AVSource_CreateWithURI(const_cast<char*>(uri.c_str()));
    } else {
        openedFd = open(uri.c_str(), O_RDONLY);
        if (openedFd >= 0) {
            struct stat st{};
            if (fstat(openedFd, &st) == 0 && st.st_size > 0) {
                source = OH_AVSource_CreateWithFD(openedFd, 0, st.st_size);
            }
        }
    }

    if (!source) {
        OH_LOG_ERROR(LOG_APP, "AudioMirror OH_AVSource failed for %{public}s", uri.c_str());
        if (openedFd >= 0) close(openedFd);
        g_state.running.store(false);
        return;
    }

    OH_AVDemuxer* demuxer = OH_AVDemuxer_CreateWithSource(source);
    OH_AVFormat* srcFmt = OH_AVSource_GetSourceFormat(source);
    int32_t trackCount = 0;
    if (srcFmt) {
        OH_AVFormat_GetIntValue(srcFmt, OH_MD_KEY_TRACK_COUNT, &trackCount);
        OH_AVFormat_Destroy(srcFmt);
    }

    int32_t audioTrack = -1;
    const char* mime = nullptr;
    int32_t sr = 48000;
    int32_t ch = 2;
    OH_AVFormat* trackFmt = nullptr;
    for (int32_t i = 0; i < trackCount; ++i) {
        OH_AVFormat* f = OH_AVSource_GetTrackFormat(source, i);
        if (!f) continue;
        int32_t type = -1;
        OH_AVFormat_GetIntValue(f, OH_MD_KEY_TRACK_TYPE, &type);
        if (type == MEDIA_TYPE_AUD) {
            audioTrack = i;
            OH_AVFormat_GetStringValue(f, OH_MD_KEY_CODEC_MIME, &mime);
            OH_AVFormat_GetIntValue(f, OH_MD_KEY_AUD_SAMPLE_RATE, &sr);
            OH_AVFormat_GetIntValue(f, OH_MD_KEY_AUD_CHANNEL_COUNT, &ch);
            trackFmt = f;
            break;
        }
        OH_AVFormat_Destroy(f);
    }

    if (audioTrack < 0 || !mime || !trackFmt) {
        OH_LOG_ERROR(LOG_APP, "AudioMirror no audio track found");
        if (trackFmt) OH_AVFormat_Destroy(trackFmt);
        if (demuxer) OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (openedFd >= 0) close(openedFd);
        g_state.running.store(false);
        return;
    }

    g_state.sampleRate.store(sr > 0 ? sr : 48000);
    g_state.channels.store(ch > 0 ? ch : 2);
    OH_AVDemuxer_SelectTrackByID(demuxer, static_cast<uint32_t>(audioTrack));
    if (startPosMs > 0) {
        OH_AVDemuxer_SeekToTime(demuxer, startPosMs, SEEK_MODE_PREVIOUS_SYNC);
    }

    OH_AVCodec* codec = OH_AudioCodec_CreateByMime(mime, false);
    if (!codec) {
        OH_AVFormat_Destroy(trackFmt);
        OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (openedFd >= 0) close(openedFd);
        g_state.running.store(false);
        return;
    }

    OH_AVFormat_SetIntValue(trackFmt, OH_MD_KEY_AUDIO_SAMPLE_FORMAT, SAMPLE_S16LE);
    OH_AVCodecCallback cb{OnCodecError, OnCodecFormatChanged, OnCodecNeedInputBuffer, OnCodecNewOutputBuffer};
    OH_AudioCodec_RegisterCallback(codec, cb, nullptr);
    OH_AudioCodec_Configure(codec, trackFmt);
    OH_AVFormat_Destroy(trackFmt);
    OH_AudioCodec_Prepare(codec);

    if (!CreateRenderer(g_state.sampleRate.load())) {
        OH_AudioCodec_Destroy(codec);
        OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (openedFd >= 0) close(openedFd);
        g_state.running.store(false);
        return;
    }

    g_state.demuxEof.store(false);
    g_state.codecEof.store(false);
    OH_AudioCodec_Start(codec);

    while (!g_state.stopFlag.load()) {
        const int64_t seekTarget = g_state.pendingSeekMs.exchange(-1);
        if (seekTarget >= 0) {
            {
                std::lock_guard<std::mutex> lk(g_state.mu);
                g_state.pcmRing.clear();
                g_state.inQueue.clear();
            }
            OH_AudioCodec_Flush(codec);
            OH_AVDemuxer_SeekToTime(demuxer, seekTarget, SEEK_MODE_PREVIOUS_SYNC);
            g_state.demuxEof.store(false);
            g_state.codecEof.store(false);
            OH_AudioCodec_Start(codec);
        }

        // Backpressure if ring buffer has plenty of decoded samples
        bool ringFull = false;
        PendingInput item{};
        bool hasInput = false;
        {
            std::unique_lock<std::mutex> lk(g_state.mu);
            ringFull = g_state.pcmRing.size() > (kMaxRingSamples * 2 / 3);
            if (!ringFull && !g_state.demuxEof.load()) {
                g_state.cv.wait_for(lk, std::chrono::milliseconds(15), [] {
                    return g_state.stopFlag.load() || !g_state.inQueue.empty() || g_state.pendingSeekMs.load() >= 0;
                });
                if (!g_state.inQueue.empty()) {
                    item = g_state.inQueue.front();
                    g_state.inQueue.pop_front();
                    hasInput = true;
                }
            }
        }
        if (ringFull) {
            std::this_thread::sleep_for(std::chrono::milliseconds(15));
            continue;
        }
        if (!hasInput) {
            if (g_state.codecEof.load()) {
                std::this_thread::sleep_for(std::chrono::milliseconds(30));
            }
            continue;
        }

        OH_AVCodecBufferAttr attr{};
        if (OH_AVDemuxer_ReadSampleBuffer(demuxer, static_cast<uint32_t>(audioTrack), item.buffer) == AV_ERR_OK) {
            OH_AVBuffer_GetBufferAttr(item.buffer, &attr);
            if (attr.flags & AVCODEC_BUFFER_FLAGS_EOS) {
                g_state.demuxEof.store(true);
            }
            OH_AudioCodec_PushInputBuffer(codec, item.index);
        } else {
            g_state.demuxEof.store(true);
            attr.flags = AVCODEC_BUFFER_FLAGS_EOS;
            attr.size = 0;
            OH_AVBuffer_SetBufferAttr(item.buffer, &attr);
            OH_AudioCodec_PushInputBuffer(codec, item.index);
        }
    }

    DestroyRenderer();
    OH_AudioCodec_Stop(codec);
    OH_AudioCodec_Destroy(codec);
    OH_AVDemuxer_Destroy(demuxer);
    OH_AVSource_Destroy(source);
    if (openedFd >= 0) close(openedFd);
    g_state.running.store(false);
}

} // namespace

AudioMirrorPlayer& AudioMirrorPlayer::Instance() {
    static AudioMirrorPlayer inst;
    return inst;
}

AudioMirrorPlayer::~AudioMirrorPlayer() {
    Stop();
}

bool AudioMirrorPlayer::Start(const std::string& uri, int64_t startPosMs, float volume) {
    Stop();
    if (uri.empty()) return false;
    g_state.stopFlag.store(false);
    g_state.paused.store(false);
    g_state.volume.store(std::clamp(volume, 0.0f, 1.0f));
    g_state.pendingSeekMs.store(-1);
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        g_state.inQueue.clear();
        g_state.pcmRing.clear();
    }
    g_state.running.store(true);
    g_state.worker = std::thread(WorkerMain, uri, startPosMs);
    return true;
}

void AudioMirrorPlayer::Stop() {
    g_state.stopFlag.store(true);
    g_state.cv.notify_all();
    if (g_state.worker.joinable()) {
        g_state.worker.join();
    }
    DestroyRenderer();
    g_state.running.store(false);
}

void AudioMirrorPlayer::SetPaused(bool paused) {
    g_state.paused.store(paused);
}

void AudioMirrorPlayer::SetVolume(float volume) {
    g_state.volume.store(std::clamp(volume, 0.0f, 1.0f));
}

void AudioMirrorPlayer::Seek(int64_t posMs) {
    g_state.pendingSeekMs.store(std::max<int64_t>(0, posMs));
    g_state.cv.notify_all();
}

bool AudioMirrorPlayer::IsRunning() const {
    return g_state.running.load();
}
