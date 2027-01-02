#pragma once

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>

struct FfmpegPlayerState {
    bool active = false;
    bool paused = false;
    int64_t posMs = 0;
    int64_t durationMs = 0;
    int32_t width = 0;
    int32_t height = 0;
};

class FfmpegFallbackPlayer {
public:
    static FfmpegFallbackPlayer& Instance();

    bool Start(const std::string& uri, int64_t startPosMs, float volume, bool mirrorAudio);
    void Stop();
    void SetPaused(bool paused);
    void Seek(int64_t posMs);
    void SetVolume(float volume);
    void SetAudioMirror(bool mirror);
    FfmpegPlayerState GetState() const;

private:
    FfmpegFallbackPlayer() = default;
    ~FfmpegFallbackPlayer();

    void ThreadMain(std::string uri, int64_t startPosMs);

    std::atomic<bool> m_running{false};
    std::atomic<bool> m_active{false};
    std::atomic<bool> m_paused{false};
    std::atomic<int64_t> m_posMs{0};
    std::atomic<int64_t> m_durationMs{0};
    std::atomic<int32_t> m_width{0};
    std::atomic<int32_t> m_height{0};
    std::atomic<int64_t> m_seekTargetMs{-1};
    std::atomic<float> m_volume{0.85f};
    std::atomic<bool> m_mirrorAudio{false};

    std::mutex m_ctrlMtx;
    std::thread m_thread;
};
