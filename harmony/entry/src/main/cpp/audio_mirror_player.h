#pragma once

#include <string>

class AudioMirrorPlayer {
public:
    static AudioMirrorPlayer& Instance();

    bool Start(const std::string& uri, int64_t startPosMs, float volume);
    void Stop();
    void SetPaused(bool paused);
    void SetVolume(float volume);
    void Seek(int64_t posMs);
    bool IsRunning() const;

private:
    AudioMirrorPlayer() = default;
    ~AudioMirrorPlayer();
};
