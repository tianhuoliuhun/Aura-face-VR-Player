#include <hilog/log.h>
#include <napi/native_api.h>
#include <zlib.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#ifdef AURA_HAS_TINYASR
#include "tinyasr.h"
#include "tinylid.h"
#endif

#include <multimedia/player_framework/native_avbuffer.h>
#include <multimedia/player_framework/native_avcodec_audiocodec.h>
#include <multimedia/player_framework/native_avcodec_base.h>
#include <multimedia/player_framework/native_avdemuxer.h>
#include <multimedia/player_framework/native_avformat.h>
#include <multimedia/player_framework/native_avsource.h>

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensTinyASR"

namespace {

constexpr int kTargetRate = 16000;

struct CueItem {
    int64_t startMs = 0;
    int64_t endMs = 0;
    std::string text;
};

std::mutex g_mtx;
#ifdef AURA_HAS_TINYASR
tinyasr_models* g_models = nullptr;
tinyasr_session* g_session = nullptr;
#endif

std::atomic<bool> g_asrRunning{false};
std::atomic<bool> g_asrCancel{false};
std::atomic<uint64_t> g_asrGen{0};
std::thread g_asrThread;

std::mutex g_subMtx;
std::vector<CueItem> g_cues;
std::string g_currentSubtitle;
std::string g_statusText = "空闲";
std::string g_activeLang;
int64_t g_lastPosMs = 0;

std::string GetStringArg(napi_env env, napi_value val) {
    size_t len = 0;
    if (napi_get_value_string_utf8(env, val, nullptr, 0, &len) != napi_ok) return {};
    std::string out(len, '\0');
    napi_get_value_string_utf8(env, val, out.data(), len + 1, &len);
    return out;
}

bool ReadFileBytes(const std::string& path, std::vector<uint8_t>& out) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return false;
    const std::streamsize sz = ifs.tellg();
    if (sz <= 0) return false;
    out.resize(static_cast<size_t>(sz));
    ifs.seekg(0, std::ios::beg);
    return static_cast<bool>(ifs.read(reinterpret_cast<char*>(out.data()), sz));
}

void SetStatus(const std::string& s) {
    std::lock_guard<std::mutex> lock(g_subMtx);
    g_statusText = s;
}

void StopWorkerLocked() {
    g_asrCancel.store(true);
    g_asrGen.fetch_add(1);
    if (g_asrThread.joinable()) {
        g_asrThread.join();
    }
    g_asrRunning.store(false);
}

// Natural sentence-splitting accumulator matching Android v3.2.2 & Windows TinyAsrEngine
struct SentenceAccumulator {
    std::string buf;
    double cueStart = -1.0;
    double cueEnd = -1.0;
    double baseOffsetSec = 0.0;

    static size_t Utf8CharCount(const std::string& s) {
        size_t cnt = 0;
        for (unsigned char c : s) {
            if ((c & 0xC0) != 0x80) ++cnt;
        }
        return cnt;
    }

    static bool EndsWithAny(const std::string& s, const char* const* list, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            const size_t n = std::strlen(list[i]);
            if (s.size() >= n && s.compare(s.size() - n, n, list[i]) == 0) return true;
        }
        return false;
    }

    static bool IsHardEnd(const std::string& s) {
        static const char* const kHard[] = { "。", "？", "！", "?", "!", "；", ";" };
        return EndsWithAny(s, kHard, sizeof(kHard) / sizeof(kHard[0]));
    }

    static bool IsSoftBreak(const std::string& s) {
        static const char* const kSoft[] = { "，", ",", "、", "：", ":" };
        return EndsWithAny(s, kSoft, sizeof(kSoft) / sizeof(kSoft[0]));
    }

    static std::string TrimLeadingPunct(const std::string& s) {
        static const char* const kLead[] = { " ", "　", "\t", "，", ",", "。", "、", "：", ":", "；", ";" };
        size_t off = 0;
        while (off < s.size()) {
            bool matched = false;
            for (const char* p : kLead) {
                const size_t n = std::strlen(p);
                if (s.compare(off, n, p) == 0) { off += n; matched = true; break; }
            }
            if (!matched) break;
        }
        return s.substr(off);
    }

    void Flush() {
        std::string text = TrimLeadingPunct(buf);
        if (!text.empty() && cueStart >= 0.0) {
            std::lock_guard<std::mutex> lock(g_subMtx);
            g_cues.push_back(CueItem{
                static_cast<int64_t>((baseOffsetSec + cueStart) * 1000.0),
                static_cast<int64_t>((baseOffsetSec + std::max(cueEnd, cueStart + 0.9)) * 1000.0),
                text
            });
        }
        buf.clear();
        cueStart = -1.0;
        cueEnd = -1.0;
    }

    static bool IsAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '\'';
    }

    static bool HasLatinLetters(const std::string& s) {
        size_t latin = 0;
        for (unsigned char c : s) {
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                if (++latin >= 3) return true;
            }
        }
        return false;
    }

    void PushToken(const std::string& tok, double st, double en) {
        if (tok.empty()) return;
        if (!buf.empty() && st - cueEnd > 0.55) {
            Flush();
        }
        if (cueStart < 0.0) cueStart = st;
        // Insert a space between consecutive Latin/ASCII word tokens (e.g. "Site" + "Nightingale" -> "Site Nightingale")
        if (!buf.empty() && !tok.empty()) {
            const char prev = buf.back();
            const char next = tok.front();
            if (prev != ' ' && next != ' ' &&
                ((IsAsciiWordChar(prev) && IsAsciiWordChar(next)) ||
                 ((prev == ',' || prev == ';' || prev == ':' || prev == '.' || prev == '!' || prev == '?') && IsAsciiWordChar(next)))) {
                buf.push_back(' ');
            }
        }
        buf += tok;
        cueEnd = std::max(cueEnd, en);

        const size_t chars = Utf8CharCount(buf);
        const double dur = cueEnd - cueStart;
        const size_t maxChars = HasLatinLetters(buf) ? 56 : 20;
        if (IsHardEnd(buf)) {
            Flush();
        } else if (IsSoftBreak(buf) && chars >= (HasLatinLetters(buf) ? 24 : 8)) {
            Flush();
        } else if (chars >= maxChars || dur >= 4.5) {
            // Prefer splitting cleanly at the last comma/space if present
            static const char* const kSplits[] = { "，", ",", "、", " " };
            size_t bestPos = std::string::npos;
            size_t bestLen = 0;
            for (const char* sp : kSplits) {
                const size_t n = std::strlen(sp);
                const size_t p = buf.rfind(sp);
                if (p != std::string::npos && p >= buf.size() / 3 && (bestPos == std::string::npos || p > bestPos)) {
                    bestPos = p;
                    bestLen = n;
                }
            }
            if (bestPos != std::string::npos) {
                const std::string tail = buf.substr(bestPos + bestLen);
                buf = buf.substr(0, bestPos);
                const double splitEnd = cueEnd;
                Flush();
                const std::string cleanTail = TrimLeadingPunct(tail);
                if (!cleanTail.empty()) {
                    buf = cleanTail;
                    cueStart = st;
                    cueEnd = splitEnd;
                }
            } else {
                Flush();
            }
        }
    }
};

SentenceAccumulator g_acc;

void AppendCuesFromEventsJson(const char* json, double fallbackSec, bool flushTail) {
    if (json && json[0] != '\0') {
        std::string s(json);
        size_t evPos = 0;
        // Only consume "commit" events (never mix "partial" tokens into committed subtitle cues)
        while ((evPos = s.find("\"type\":\"commit\"", evPos)) != std::string::npos) {
            size_t wordsPos = s.find("\"words\":[", evPos);
            if (wordsPos == std::string::npos) break;
            size_t wordsEnd = s.find(']', wordsPos);
            if (wordsEnd == std::string::npos) break;
            size_t pos = wordsPos;
            while (pos < wordsEnd) {
                pos = s.find("\"text\":\"", pos);
                if (pos == std::string::npos || pos >= wordsEnd) break;
                pos += 8;
                size_t endQ = s.find('"', pos);
                if (endQ == std::string::npos || endQ >= wordsEnd) break;
                std::string tok = s.substr(pos, endQ - pos);
                pos = endQ + 1;

                double st = fallbackSec;
                double en = fallbackSec + 0.3;
                size_t stPos = s.find("\"start\":", pos);
                if (stPos != std::string::npos && stPos < wordsEnd && stPos < pos + 40) {
                    st = std::strtod(s.c_str() + stPos + 8, nullptr);
                }
                size_t enPos = s.find("\"end\":", pos);
                if (enPos != std::string::npos && enPos < wordsEnd && enPos < pos + 64) {
                    en = std::strtod(s.c_str() + enPos + 6, nullptr);
                }
                g_acc.PushToken(tok, st, en);
            }
            evPos = wordsEnd + 1;
        }
    }
    if (flushTail) {
        g_acc.Flush();
    }
}

void RunAudioAsrWorker(std::string uri, std::string modelsDir, std::string preferredLang,
                       bool autoRoute, int64_t startPosMs, uint64_t gen) {
    auto isStale = [&]() { return g_asrCancel.load() || g_asrGen.load() != gen; };
#ifdef AURA_HAS_TINYASR
    const std::string vadPath = modelsDir + "/silero_vad.onnx";
    const std::string tzfPath = modelsDir + "/" + preferredLang + ".tzf";
    if (access(vadPath.c_str(), R_OK) != 0) {
        SetStatus("缺少 silero_vad.onnx，请先下载模型");
        g_asrRunning.store(false);
        return;
    }
    if (access(tzfPath.c_str(), R_OK) != 0) {
        SetStatus("缺少语言包：" + preferredLang + ".tzf，请先点击下载");
        g_asrRunning.store(false);
        return;
    }

    SetStatus("正在打开音轨解码器…");
    OH_AVSource* source = nullptr;
    int fd = -1;
    if (uri.rfind("http://", 0) == 0 || uri.rfind("https://", 0) == 0) {
        source = OH_AVSource_CreateWithURI(const_cast<char*>(uri.c_str()));
    } else if (uri.rfind("fd://", 0) == 0) {
        const int srcFd = std::atoi(uri.c_str() + 5);
        if (srcFd >= 0) {
            // Reopen via /proc/self/fd/<fd> for an independent kernel file offset (dup() shares offset with AVPlayer!)
            const std::string procPath = "/proc/self/fd/" + std::to_string(srcFd);
            fd = open(procPath.c_str(), O_RDONLY);
            if (fd < 0) fd = dup(srcFd);
            if (fd >= 0) {
                const off_t sz = lseek(fd, 0, SEEK_END);
                lseek(fd, 0, SEEK_SET);
                if (sz > 0) source = OH_AVSource_CreateWithFD(fd, 0, sz);
            }
        }
    } else {
        std::string path = uri;
        if (path.rfind("file://", 0) == 0) path = path.substr(7);
        fd = open(path.c_str(), O_RDONLY);
        if (fd >= 0) {
            const off_t sz = lseek(fd, 0, SEEK_END);
            lseek(fd, 0, SEEK_SET);
            if (sz > 0) source = OH_AVSource_CreateWithFD(fd, 0, sz);
        }
    }
    if (!source) {
        if (fd >= 0) close(fd);
        SetStatus("无法打开音轨（不支持的 URI 或权限受限）");
        g_asrRunning.store(false);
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
    std::string mime;
    int32_t srcRate = 48000;
    int32_t srcChannels = 2;
    for (int32_t i = 0; i < trackCount; ++i) {
        OH_AVFormat* tf = OH_AVSource_GetTrackFormat(source, static_cast<uint32_t>(i));
        if (!tf) continue;
        int32_t type = -1;
        OH_AVFormat_GetIntValue(tf, OH_MD_KEY_TRACK_TYPE, &type);
        if (type == MEDIA_TYPE_AUD) {
            audioTrack = i;
            const char* m = nullptr;
            OH_AVFormat_GetStringValue(tf, OH_MD_KEY_CODEC_MIME, &m);
            if (m) mime = m;
            OH_AVFormat_GetIntValue(tf, OH_MD_KEY_AUD_SAMPLE_RATE, &srcRate);
            OH_AVFormat_GetIntValue(tf, OH_MD_KEY_AUD_CHANNEL_COUNT, &srcChannels);
            OH_AVFormat_Destroy(tf);
            break;
        }
        OH_AVFormat_Destroy(tf);
    }

    if (audioTrack < 0 || !demuxer || mime.empty()) {
        if (demuxer) OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (fd >= 0) close(fd);
        SetStatus("未找到可解码音轨");
        g_asrRunning.store(false);
        return;
    }

    OH_AVDemuxer_SelectTrackByID(demuxer, static_cast<uint32_t>(audioTrack));
    if (startPosMs > 0) {
        OH_AVDemuxer_SeekToTime(demuxer, startPosMs, SEEK_MODE_PREVIOUS_SYNC);
    }

    struct DecoderCtx {
        OH_AVDemuxer* demuxer = nullptr;
        uint32_t track = 0;
        int32_t rate = 48000;
        int32_t channels = 2;
        std::atomic<bool> eos{false};
        std::atomic<bool> done{false};
        std::mutex pcmMtx;
        std::vector<float> pcm16k;
        double resamplePos = 0.0;
    } ctx;
    ctx.demuxer = demuxer;
    ctx.track = static_cast<uint32_t>(audioTrack);
    ctx.rate = srcRate > 0 ? srcRate : 48000;
    ctx.channels = srcChannels > 0 ? srcChannels : 2;

    OH_AVCodec* codec = OH_AudioCodec_CreateByMime(mime.c_str(), false);
    if (!codec) {
        OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (fd >= 0) close(fd);
        SetStatus("不支持的音频编码格式：" + mime);
        g_asrRunning.store(false);
        return;
    }

    OH_AVCodecCallback cb{};
    cb.onError = [](OH_AVCodec*, int32_t, void* ud) {
        static_cast<DecoderCtx*>(ud)->done.store(true);
    };
    cb.onStreamChanged = [](OH_AVCodec*, OH_AVFormat* fmt, void* ud) {
        auto* c = static_cast<DecoderCtx*>(ud);
        int32_t r = 0, ch = 0;
        if (OH_AVFormat_GetIntValue(fmt, OH_MD_KEY_AUD_SAMPLE_RATE, &r) && r > 0) c->rate = r;
        if (OH_AVFormat_GetIntValue(fmt, OH_MD_KEY_AUD_CHANNEL_COUNT, &ch) && ch > 0) c->channels = ch;
    };
    cb.onNeedInputBuffer = [](OH_AVCodec* dec, uint32_t idx, OH_AVBuffer* buf, void* ud) {
        auto* c = static_cast<DecoderCtx*>(ud);
        if (g_asrCancel.load() || c->eos.load()) {
            OH_AVCodecBufferAttr attr{};
            attr.flags = AVCODEC_BUFFER_FLAGS_EOS;
            OH_AVBuffer_SetBufferAttr(buf, &attr);
            OH_AudioCodec_PushInputBuffer(dec, idx);
            c->eos.store(true);
            return;
        }
        if (OH_AVDemuxer_ReadSampleBuffer(c->demuxer, c->track, buf) != AV_ERR_OK) {
            c->eos.store(true);
            return;
        }
        OH_AVCodecBufferAttr attr{};
        OH_AVBuffer_GetBufferAttr(buf, &attr);
        if (attr.flags & AVCODEC_BUFFER_FLAGS_EOS) c->eos.store(true);
        OH_AudioCodec_PushInputBuffer(dec, idx);
    };
    cb.onNewOutputBuffer = [](OH_AVCodec* dec, uint32_t idx, OH_AVBuffer* buf, void* ud) {
        auto* c = static_cast<DecoderCtx*>(ud);
        OH_AVCodecBufferAttr attr{};
        OH_AVBuffer_GetBufferAttr(buf, &attr);
        if (attr.flags & AVCODEC_BUFFER_FLAGS_EOS) {
            c->done.store(true);
        }
        const uint8_t* raw = OH_AVBuffer_GetAddr(buf);
        if (raw && attr.size > 0) {
            const int16_t* s16 = reinterpret_cast<const int16_t*>(raw);
            const size_t totalSamples = static_cast<size_t>(attr.size) / sizeof(int16_t);
            const int ch = std::max(1, c->channels);
            const size_t frames = totalSamples / static_cast<size_t>(ch);
            if (frames > 0) {
                std::vector<float> mono(frames);
                for (size_t i = 0; i < frames; ++i) {
                    float sum = 0.0f;
                    for (int k = 0; k < ch; ++k) sum += static_cast<float>(s16[i * ch + k]) / 32768.0f;
                    mono[i] = sum / static_cast<float>(ch);
                }
                const double ratio = static_cast<double>(c->rate) / static_cast<double>(kTargetRate);
                std::lock_guard<std::mutex> lock(c->pcmMtx);
                double p = c->resamplePos;
                while (p < static_cast<double>(frames)) {
                    const size_t i0 = static_cast<size_t>(p);
                    c->pcm16k.push_back(mono[std::min(i0, frames - 1)]);
                    p += ratio;
                }
                c->resamplePos = p - static_cast<double>(frames);
            }
        }
        OH_AudioCodec_FreeOutputBuffer(dec, idx);
    };

    OH_AudioCodec_RegisterCallback(codec, cb, &ctx);
    OH_AVFormat* decFmt = OH_AVSource_GetTrackFormat(source, static_cast<uint32_t>(audioTrack));
    OH_AVFormat_SetIntValue(decFmt, OH_MD_KEY_AUDIO_SAMPLE_FORMAT, SAMPLE_S16LE);
    OH_AudioCodec_Configure(codec, decFmt);
    OH_AVFormat_Destroy(decFmt);
    OH_AudioCodec_Prepare(codec);
    OH_AudioCodec_Start(codec);

    // Optional tinylid 8s probe auto language routing across all downloaded .tzf packs
    std::string activePack = preferredLang;
    std::string chosenLang = preferredLang;
    const std::string lidPath = modelsDir + "/tinylid.bin";
    std::vector<std::string> packs;
    if (DIR* dir = opendir(modelsDir.c_str())) {
        while (struct dirent* ent = readdir(dir)) {
            std::string name(ent->d_name);
            if (name.size() > 4 && name.substr(name.size() - 4) == ".tzf") {
                packs.push_back(name.substr(0, name.size() - 4));
            }
        }
        closedir(dir);
    }

    if (autoRoute && packs.size() >= 2 && access(lidPath.c_str(), R_OK) == 0) {
        SetStatus("tinylid 自动识别语种中…");
        const size_t wantSamples = static_cast<size_t>(kTargetRate) * 8;
        while (!isStale()) {
            size_t avail = 0;
            { std::lock_guard<std::mutex> lock(ctx.pcmMtx); avail = ctx.pcm16k.size(); }
            if (avail >= wantSamples || ctx.done.load()) break;
            usleep(30000);
        }
        std::vector<float> probe;
        {
            std::lock_guard<std::mutex> lock(ctx.pcmMtx);
            const size_t take = std::min(ctx.pcm16k.size(), wantSamples);
            probe.assign(ctx.pcm16k.begin(), ctx.pcm16k.begin() + static_cast<ptrdiff_t>(take));
        }
        std::vector<uint8_t> lidBytes, vadBytes;
        if (!isStale() && probe.size() >= static_cast<size_t>(kTargetRate) && ReadFileBytes(lidPath, lidBytes)) {
            std::string candidates;
            for (const auto& p : packs) {
                size_t s = 0;
                while (s < p.size()) {
                    size_t dash = p.find('-', s);
                    std::string tok = (dash == std::string::npos) ? p.substr(s) : p.substr(s, dash - s);
                    if (!tok.empty()) {
                        if (!candidates.empty()) candidates += ',';
                        candidates += tok;
                    }
                    if (dash == std::string::npos) break;
                    s = dash + 1;
                }
            }
            if (TinylidModel* lid = tinylid_load(lidBytes.data(), lidBytes.size())) {
                if (ReadFileBytes(vadPath, vadBytes)) {
                    tinylid_set_vad(lid, vadBytes.data(), vadBytes.size());
                }
                tinylid_set_threads(lid, 2);
                char langOut[32] = {0};
                float prob = 0.0f;
                const int32_t rc = tinylid_detect(lid, probe.data(), probe.size(),
                                                  candidates.c_str(), langOut, sizeof(langOut), &prob);
                if (rc == 1 && prob >= 0.45f && langOut[0] != '\0') {
                    std::string detected(langOut);
                    for (const auto& p : packs) {
                        if (p == detected || p.find(detected + "-") == 0 || p.find("-" + detected) != std::string::npos) {
                            activePack = p;
                            chosenLang = detected;
                            OH_LOG_INFO(LOG_APP, "tinylid auto-routed pack=%{public}s lang=%{public}s prob=%{public}.3f",
                                        activePack.c_str(), chosenLang.c_str(), prob);
                            break;
                        }
                    }
                }
                tinylid_free(lid);
            }
        }
    }

    const std::string chosenTzf = modelsDir + "/" + activePack + ".tzf";
    SetStatus("正在加载 TinyASR 模型（" + activePack + "）…");
    char err[512] = {0};
    tinyasr_models* model = tinyasr_load_file(chosenTzf.c_str(), vadPath.c_str(), err, sizeof(err));
    if (!model) {
        OH_AudioCodec_Stop(codec);
        OH_AudioCodec_Destroy(codec);
        OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (fd >= 0) close(fd);
        SetStatus(std::string("模型加载失败：") + err);
        g_asrRunning.store(false);
        return;
    }
    tinyasr_set_threads(model, 2);
    if (tinyasr_lang_count(model) > 0) {
        bool matched = false;
        for (uint32_t i = 0; i < tinyasr_lang_count(model); ++i) {
            const char* c = tinyasr_lang(model, i);
            if (c && chosenLang == c) { matched = true; break; }
        }
        if (!matched) {
            const char* first = tinyasr_lang(model, 0);
            if (first && first[0]) chosenLang = first;
        }
    }

    tinyasr_session* sess = tinyasr_session_new(model, chosenLang.c_str(), nullptr, 1, 0, err, sizeof(err));
    if (!sess) {
        OH_AudioCodec_Stop(codec);
        OH_AudioCodec_Destroy(codec);
        tinyasr_free(model);
        OH_AVDemuxer_Destroy(demuxer);
        OH_AVSource_Destroy(source);
        if (fd >= 0) close(fd);
        SetStatus(std::string("会话创建失败：") + err);
        g_asrRunning.store(false);
        return;
    }

    {
        std::lock_guard<std::mutex> lock(g_subMtx);
        g_activeLang = chosenLang;
    }
    g_acc = SentenceAccumulator{};
    g_acc.baseOffsetSec = startPosMs > 0 ? static_cast<double>(startPosMs) / 1000.0 : 0.0;
    SetStatus("正在实时识别（" + chosenLang + "）…");

    size_t processedSamples = 0;
    while (!isStale()) {
        std::vector<float> chunk;
        {
            std::lock_guard<std::mutex> lock(ctx.pcmMtx);
            if (ctx.pcm16k.size() >= 8000) {
                const size_t take = std::min<size_t>(ctx.pcm16k.size(), 16000);
                chunk.assign(ctx.pcm16k.begin(), ctx.pcm16k.begin() + static_cast<ptrdiff_t>(take));
                ctx.pcm16k.erase(ctx.pcm16k.begin(), ctx.pcm16k.begin() + static_cast<ptrdiff_t>(take));
            } else if (ctx.done.load() && !ctx.pcm16k.empty()) {
                chunk.swap(ctx.pcm16k);
            }
        }
        if (!chunk.empty()) {
            const char* ev = tinyasr_session_push(sess, chunk.data(), chunk.size());
            AppendCuesFromEventsJson(ev, static_cast<double>(processedSamples) / kTargetRate, false);
            processedSamples += chunk.size();
        } else if (ctx.done.load()) {
            break;
        } else {
            usleep(25000);
        }
    }

    if (!isStale()) {
        const char* ev = tinyasr_session_finish(sess);
        AppendCuesFromEventsJson(ev, static_cast<double>(processedSamples) / kTargetRate, true);
        SetStatus("识别完成（" + chosenLang + "）");
    } else {
        SetStatus("已停止");
    }

    tinyasr_session_free(sess);
    tinyasr_free(model);
    OH_AudioCodec_Stop(codec);
    OH_AudioCodec_Destroy(codec);
    OH_AVDemuxer_Destroy(demuxer);
    OH_AVSource_Destroy(source);
    if (fd >= 0) close(fd);
    (void)autoRoute;
#else
    (void)uri; (void)modelsDir; (void)preferredLang; (void)autoRoute; (void)isStale;
    SetStatus("当前预览架构未链接 libtinyasr.a（真机 arm64-v8a 可用）");
#endif
    g_asrRunning.store(false);
}

napi_value GetVersion(napi_env env, napi_callback_info) {
    int32_t v = 0;
#ifdef AURA_HAS_TINYASR
    v = static_cast<int32_t>(tinyasr_version());
#endif
    napi_value out = nullptr;
    napi_create_int32(env, v, &out);
    return out;
}

napi_value IsLoaded(napi_env env, napi_callback_info) {
    bool loaded = false;
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    loaded = (g_models != nullptr);
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, loaded, &out);
    return out;
}

napi_value GunzipFile(napi_env env, napi_callback_info info) {
    bool ok = false;
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 2) {
        const std::string gzPath = GetStringArg(env, args[0]);
        const std::string dstPath = GetStringArg(env, args[1]);
        gzFile gz = gzopen(gzPath.c_str(), "rb");
        if (gz) {
            std::ofstream ofs(dstPath, std::ios::binary | std::ios::trunc);
            if (ofs.is_open()) {
                char buf[65536];
                int n = 0;
                ok = true;
                while ((n = gzread(gz, buf, sizeof(buf))) > 0) {
                    ofs.write(buf, n);
                    if (!ofs) { ok = false; break; }
                }
                if (n < 0) ok = false;
            }
            gzclose(gz);
        }
    }
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value StartAudioAsr(napi_env env, napi_callback_info info) {
    size_t argc = 5;
    napi_value args[5]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    bool started = false;
    if (argc >= 3) {
        const std::string uri = GetStringArg(env, args[0]);
        const std::string modelsDir = GetStringArg(env, args[1]);
        const std::string lang = GetStringArg(env, args[2]);
        bool autoRoute = true;
        if (argc >= 4) napi_get_value_bool(env, args[3], &autoRoute);
        int64_t startPosMs = 0;
        if (argc >= 5) napi_get_value_int64(env, args[4], &startPosMs);
        if (startPosMs < 0) startPosMs = 0;
        StopWorkerLocked();
        {
            std::lock_guard<std::mutex> lock(g_subMtx);
            g_cues.clear();
            g_currentSubtitle.clear();
            g_statusText = "正在启动识别…";
        }
        g_asrCancel.store(false);
        g_asrRunning.store(true);
        const uint64_t gen = g_asrGen.fetch_add(1) + 1;
        g_asrThread = std::thread(RunAudioAsrWorker, uri, modelsDir, lang, autoRoute, startPosMs, gen);
        started = true;
    }
    napi_value out = nullptr;
    napi_get_boolean(env, started, &out);
    return out;
}

napi_value StopAudioAsr(napi_env, napi_callback_info) {
    StopWorkerLocked();
    SetStatus("已停止");
    return nullptr;
}

napi_value UpdatePositionMs(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int64_t posMs = 0;
    if (argc >= 1) napi_get_value_int64(env, args[0], &posMs);
    std::lock_guard<std::mutex> lock(g_subMtx);
    g_lastPosMs = posMs;
    // Keep short utterances readable and linger briefly between sentences
    constexpr int64_t kHoldGraceMs = 1800;
    constexpr int64_t kMinDisplayMs = 1800;
    std::string found;
    // 1. Exact active cue first
    for (auto it = g_cues.rbegin(); it != g_cues.rend(); ++it) {
        if (posMs >= it->startMs && posMs <= it->endMs) {
            found = it->text;
            break;
        }
    }
    // 2. Otherwise linger the most recent cue until its hold window expires
    if (found.empty()) {
        for (auto it = g_cues.rbegin(); it != g_cues.rend(); ++it) {
            if (it->startMs <= posMs) {
                const int64_t effectiveEnd = std::max(it->endMs + kHoldGraceMs, it->startMs + kMinDisplayMs);
                if (posMs <= effectiveEnd) {
                    found = it->text;
                }
                break;
            }
        }
    }
    g_currentSubtitle = found;
    return nullptr;
}

napi_value GetUpcomingSubtitles(napi_env env, napi_callback_info info) {
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int64_t posMs = 0;
    int32_t limit = 10;
    if (argc >= 1) napi_get_value_int64(env, args[0], &posMs);
    if (argc >= 2) napi_get_value_int32(env, args[1], &limit);
    if (limit <= 0) limit = 10;
    if (limit > 24) limit = 24;

    std::vector<std::string> texts;
    {
        std::lock_guard<std::mutex> lock(g_subMtx);
        for (const auto& cue : g_cues) {
            if (cue.endMs >= posMs && !cue.text.empty()) {
                texts.push_back(cue.text);
                if (static_cast<int32_t>(texts.size()) >= limit) {
                    break;
                }
            }
        }
    }

    napi_value arr = nullptr;
    napi_create_array_with_length(env, texts.size(), &arr);
    for (size_t i = 0; i < texts.size(); ++i) {
        napi_value str = nullptr;
        napi_create_string_utf8(env, texts[i].c_str(), texts[i].size(), &str);
        napi_set_element(env, arr, static_cast<uint32_t>(i), str);
    }
    return arr;
}

napi_value GetCurrentSubtitle(napi_env env, napi_callback_info) {
    std::string s;
    { std::lock_guard<std::mutex> lock(g_subMtx); s = g_currentSubtitle; }
    napi_value out = nullptr;
    napi_create_string_utf8(env, s.c_str(), s.size(), &out);
    return out;
}

napi_value GetAsrStatus(napi_env env, napi_callback_info) {
    std::string s;
    { std::lock_guard<std::mutex> lock(g_subMtx); s = g_statusText; }
    napi_value out = nullptr;
    napi_create_string_utf8(env, s.c_str(), s.size(), &out);
    return out;
}

napi_value GetCueCount(napi_env env, napi_callback_info) {
    int32_t c = 0;
    { std::lock_guard<std::mutex> lock(g_subMtx); c = static_cast<int32_t>(g_cues.size()); }
    napi_value out = nullptr;
    napi_create_int32(env, c, &out);
    return out;
}

napi_value LoadModel(napi_env env, napi_callback_info info) {
    bool ok = false;
#ifdef AURA_HAS_TINYASR
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 2) {
        const std::string tzfPath = GetStringArg(env, args[0]);
        const std::string vadPath = GetStringArg(env, args[1]);
        int32_t threads = 2;
        if (argc >= 3) napi_get_value_int32(env, args[2], &threads);
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
        if (g_models) { tinyasr_free(g_models); g_models = nullptr; }
        char err[512] = {0};
        g_models = tinyasr_load_file(tzfPath.c_str(), vadPath.c_str(), err, sizeof(err));
        if (g_models) {
            tinyasr_set_threads(g_models, threads > 0 ? static_cast<uint32_t>(threads) : 1);
            ok = true;
        }
    }
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value FreeModel(napi_env, napi_callback_info) {
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
    if (g_models) { tinyasr_free(g_models); g_models = nullptr; }
#endif
    return nullptr;
}

napi_value CreateSession(napi_env env, napi_callback_info info) {
    bool ok = false;
#ifdef AURA_HAS_TINYASR
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 1) {
        const std::string lang = GetStringArg(env, args[0]);
        int32_t beam = 1;
        if (argc >= 2) napi_get_value_int32(env, args[1], &beam);
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
        if (g_models) {
            char err[512] = {0};
            g_session = tinyasr_session_new(g_models, lang.c_str(), nullptr,
                                            beam > 0 ? static_cast<uint32_t>(beam) : 1,
                                            0, err, sizeof(err));
            ok = (g_session != nullptr);
        }
    }
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value PushPcm(napi_env env, napi_callback_info info) {
    std::string json = "[]";
#ifdef AURA_HAS_TINYASR
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 1) {
        napi_typedarray_type type;
        size_t len = 0;
        void* data = nullptr;
        napi_value buf = nullptr;
        size_t offset = 0;
        if (napi_get_typedarray_info(env, args[0], &type, &len, &data, &buf, &offset) == napi_ok
            && type == napi_float32_array && data && len > 0) {
            std::lock_guard<std::mutex> lock(g_mtx);
            if (g_session) {
                const char* res = tinyasr_session_push(g_session, static_cast<const float*>(data), len);
                if (res && res[0] != '\0') json = res;
            }
        }
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, json.c_str(), json.size(), &out);
    return out;
}

napi_value FinishSession(napi_env env, napi_callback_info) {
    std::string json = "[]";
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) {
        const char* res = tinyasr_session_finish(g_session);
        if (res && res[0] != '\0') json = res;
        tinyasr_session_free(g_session);
        g_session = nullptr;
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, json.c_str(), json.size(), &out);
    return out;
}

napi_value FreeSession(napi_env, napi_callback_info) {
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
#endif
    return nullptr;
}

napi_value DetectLanguage(napi_env env, napi_callback_info info) {
    std::string lang;
#ifdef AURA_HAS_TINYASR
    size_t argc = 5;
    napi_value args[5]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 4) {
        const std::string lidPath = GetStringArg(env, args[0]);
        const std::string vadPath = GetStringArg(env, args[1]);
        const std::string candidates = GetStringArg(env, args[3]);
        int32_t threads = 2;
        if (argc >= 5) napi_get_value_int32(env, args[4], &threads);

        napi_typedarray_type type;
        size_t len = 0;
        void* data = nullptr;
        napi_value buf = nullptr;
        size_t offset = 0;
        std::vector<uint8_t> lidBytes, vadBytes;
        if (napi_get_typedarray_info(env, args[2], &type, &len, &data, &buf, &offset) == napi_ok
            && type == napi_float32_array && data && len >= 16000
            && ReadFileBytes(lidPath, lidBytes)) {
            if (TinylidModel* lid = tinylid_load(lidBytes.data(), lidBytes.size())) {
                if (ReadFileBytes(vadPath, vadBytes)) {
                    tinylid_set_vad(lid, vadBytes.data(), vadBytes.size());
                }
                tinylid_set_threads(lid, threads > 0 ? static_cast<uint32_t>(threads) : 1);
                char langOut[32] = {0};
                float prob = 0.0f;
                const int32_t rc = tinylid_detect(lid, static_cast<const float*>(data), len,
                                                  candidates.c_str(), langOut, sizeof(langOut), &prob);
                if (rc == 1 && prob >= 0.45f && langOut[0] != '\0') {
                    lang = langOut;
                }
                tinylid_free(lid);
            }
        }
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, lang.c_str(), lang.size(), &out);
    return out;
}

} // namespace

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        { "getVersion", nullptr, GetVersion, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "isLoaded", nullptr, IsLoaded, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "gunzipFile", nullptr, GunzipFile, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "startAudioAsr", nullptr, StartAudioAsr, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "stopAudioAsr", nullptr, StopAudioAsr, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "updatePositionMs", nullptr, UpdatePositionMs, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "getCurrentSubtitle", nullptr, GetCurrentSubtitle, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "getUpcomingSubtitles", nullptr, GetUpcomingSubtitles, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "getAsrStatus", nullptr, GetAsrStatus, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "getCueCount", nullptr, GetCueCount, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "loadModel", nullptr, LoadModel, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "freeModel", nullptr, FreeModel, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "createSession", nullptr, CreateSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "pushPcm", nullptr, PushPcm, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "finishSession", nullptr, FinishSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "freeSession", nullptr, FreeSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "detectLanguage", nullptr, DetectLanguage, nullptr, nullptr, nullptr, napi_default, nullptr },
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module g_tinyAsrModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "tinyasr_napi",
    .nm_priv = nullptr,
    .reserved = { 0 },
};

extern "C" __attribute__((constructor)) void RegisterTinyAsrModule(void) {
    napi_module_register(&g_tinyAsrModule);
}
