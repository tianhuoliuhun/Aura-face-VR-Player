// ============================================================================
// Aura Lens HarmonyOS local LLM N-API bridge (llama.cpp, CPU, arm64-v8a)
// Ported from Android llama_mtmd_jni.cpp text-translation path.
// Exposes: getVersion, isLoaded, initAsync, completeAsync, freeModel, copyRawFile
// ============================================================================

#include <napi/native_api.h>
#include <hilog/log.h>

#include <chrono>
#include <cstdint>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <mutex>
#include <set>
#include <string>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <vector>

#ifdef AURA_HAS_LLAMA
#include "llama.h"
#endif

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensLLM"

namespace {

std::string GetStringArg(napi_env env, napi_value val) {
    size_t len = 0;
    if (napi_get_value_string_utf8(env, val, nullptr, 0, &len) != napi_ok) return {};
    std::string out(len, '\0');
    napi_get_value_string_utf8(env, val, out.data(), len + 1, &len);
    return out;
}

napi_value MakeBool(napi_env env, bool v) {
    napi_value out = nullptr;
    napi_get_boolean(env, v, &out);
    return out;
}

napi_value MakeString(napi_env env, const std::string& s) {
    napi_value out = nullptr;
    napi_create_string_utf8(env, s.c_str(), s.size(), &out);
    return out;
}

void ResolveBool(napi_env env, napi_deferred deferred, bool v) {
    napi_resolve_deferred(env, deferred, MakeBool(env, v));
}

void ResolveString(napi_env env, napi_deferred deferred, const std::string& s) {
    napi_resolve_deferred(env, deferred, MakeString(env, s));
}

std::string SanitizeUtf8(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    const unsigned char* p = reinterpret_cast<const unsigned char*>(in.data());
    const size_t n = in.size();
    size_t i = 0;
    while (i < n) {
        const unsigned char c = p[i];
        if (c < 0x80) {
            out.push_back(static_cast<char>(c));
            ++i;
            continue;
        }
        int extra = -1;
        uint32_t cp = 0;
        if ((c & 0xE0) == 0xC0) {
            extra = 1;
            cp = c & 0x1Fu;
        } else if ((c & 0xF0) == 0xE0) {
            extra = 2;
            cp = c & 0x0Fu;
        } else if ((c & 0xF8) == 0xF0) {
            extra = 3;
            cp = c & 0x07u;
        } else {
            out.append("\xEF\xBF\xBD");
            ++i;
            continue;
        }
        if (i + static_cast<size_t>(extra) >= n) {
            out.append("\xEF\xBF\xBD");
            break;
        }
        bool ok = true;
        for (int k = 1; k <= extra; ++k) {
            const unsigned char cc = p[i + k];
            if ((cc & 0xC0) != 0x80) {
                ok = false;
                break;
            }
            cp = (cp << 6) | (cc & 0x3Fu);
        }
        if (!ok) {
            out.append("\xEF\xBF\xBD");
            ++i;
            continue;
        }
        if ((extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) ||
            (extra == 3 && cp < 0x10000) || cp > 0x10FFFF ||
            (cp >= 0xD800 && cp <= 0xDFFF)) {
            out.append("\xEF\xBF\xBD");
            ++i;
            continue;
        }
        out.append(in, i, static_cast<size_t>(extra) + 1);
        i += static_cast<size_t>(extra) + 1;
    }
    return out;
}

void Utf8TruncateToBytes(std::string& s, size_t maxBytes) {
    if (s.size() <= maxBytes) return;
    size_t i = 0;
    size_t lastBoundary = 0;
    while (i < maxBytes) {
        const unsigned char b = static_cast<unsigned char>(s[i]);
        int len = 1;
        if (b < 0x80) len = 1;
        else if ((b & 0xE0) == 0xC0) len = 2;
        else if ((b & 0xF0) == 0xE0) len = 3;
        else if ((b & 0xF8) == 0xF0) len = 4;
        else { ++i; continue; }
        if (i + static_cast<size_t>(len) > maxBytes) break;
        lastBoundary = i + static_cast<size_t>(len);
        i += static_cast<size_t>(len);
    }
    s.resize(lastBoundary > 0 ? lastBoundary : maxBytes);
}

#ifdef AURA_HAS_LLAMA

llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
const llama_vocab* g_vocab = nullptr;
std::mutex g_mutex;
bool g_backend_inited = false;

constexpr int32_t N_BATCH = 512;
constexpr size_t MAX_PROMPT_CHARS = 8192;
constexpr int MAX_OUTPUT_TOKENS = 512;

void FreeAllLocked() {
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
}

int GetPhysicalCoreCount() {
    std::set<int> phys;
    DIR* d = opendir("/sys/devices/system/cpu");
    if (d) {
        struct dirent* e = nullptr;
        while ((e = readdir(d)) != nullptr) {
            std::string name(e->d_name);
            if (name.rfind("cpu", 0) != 0) continue;
            bool allDigit = true;
            for (size_t i = 3; i < name.size(); ++i) {
                if (name[i] < '0' || name[i] > '9') {
                    allDigit = false;
                    break;
                }
            }
            if (!allDigit) continue;
            const std::string path = "/sys/devices/system/cpu/" + name + "/topology/core_id";
            std::ifstream f(path);
            int cid = -1;
            if (f >> cid) phys.insert(cid);
        }
        closedir(d);
    }
    if (!phys.empty()) return static_cast<int>(phys.size());
    const unsigned n = std::thread::hardware_concurrency();
    return n > 0 ? static_cast<int>(n) : 1;
}

bool InitLlamaLocked(const std::string& modelPath, int32_t nCtx, int32_t nThreads) {
    if (modelPath.empty()) return false;
    FreeAllLocked();
    if (!g_backend_inited) {
        llama_backend_init();
        g_backend_inited = true;
    }
    int threads = nThreads;
    if (threads <= 0) threads = GetPhysicalCoreCount();
    if (threads < 1) threads = 1;
    if (threads > 8) threads = 8;

    int ctxSize = nCtx;
    if (ctxSize < 512) ctxSize = 512;
    if (ctxSize > 4096) ctxSize = 4096;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        OH_LOG_ERROR(LOG_APP, "local_llm: model load failed: %{public}s", modelPath.c_str());
        return false;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(ctxSize);
    cparams.n_batch = N_BATCH;
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        OH_LOG_ERROR(LOG_APP, "local_llm: context create failed (n_ctx=%{public}d)", ctxSize);
        FreeAllLocked();
        return false;
    }
    g_vocab = llama_model_get_vocab(g_model);
    OH_LOG_INFO(LOG_APP, "local_llm: loaded n_ctx=%{public}d threads=%{public}d", ctxSize, threads);
    return g_vocab != nullptr;
}

void AppendTokenPiece(const llama_vocab* vocab, llama_token id, std::string& out) {
    char smallBuf[512];
    int n = llama_token_to_piece(vocab, id, smallBuf, static_cast<int32_t>(sizeof(smallBuf)), 0, true);
    if (n < 0) {
        std::string tmp;
        tmp.resize(static_cast<size_t>(-n));
        n = llama_token_to_piece(vocab, id, &tmp[0], static_cast<int32_t>(tmp.size()), 0, true);
        if (n > 0) out.append(tmp, static_cast<size_t>(n));
    } else if (n > 0) {
        out.append(smallBuf, static_cast<size_t>(n));
    }
}

std::string CompleteLocked(const std::string& rawPrompt, int32_t maxTokens) {
    if (!g_model || !g_ctx || !g_vocab) return {};
    std::string prompt = rawPrompt;
    if (prompt.empty()) return {};
    if (prompt.size() > MAX_PROMPT_CHARS) {
        Utf8TruncateToBytes(prompt, MAX_PROMPT_CHARS);
    }
    int maxTok = maxTokens;
    if (maxTok <= 0) maxTok = 128;
    if (maxTok > MAX_OUTPUT_TOKENS) maxTok = MAX_OUTPUT_TOKENS;

    llama_memory_t mem = llama_get_memory(g_ctx);
    if (mem) {
        llama_memory_clear(mem, true);
    }

    int32_t cap = static_cast<int32_t>(prompt.size()) + 64;
    std::vector<llama_token> toks(static_cast<size_t>(cap));
    int32_t n = llama_tokenize(g_vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                               toks.data(), cap, true, true);
    if (n < 0) {
        toks.resize(static_cast<size_t>(-n));
        n = llama_tokenize(g_vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                           toks.data(), static_cast<int32_t>(toks.size()), true, true);
    }
    if (n <= 0) {
        OH_LOG_WARN(LOG_APP, "local_llm: tokenize failed n=%{public}d", n);
        return {};
    }
    toks.resize(static_cast<size_t>(n));

    const uint32_t ctxN = llama_n_ctx(g_ctx);
    if (static_cast<uint32_t>(n) + static_cast<uint32_t>(maxTok) + 8u > ctxN) {
        OH_LOG_WARN(LOG_APP, "local_llm: prompt too long tokens=%{public}d ctx=%{public}u", n, ctxN);
        return {};
    }

    llama_batch batch = llama_batch_get_one(toks.data(), n);
    if (llama_decode(g_ctx, batch) != 0) {
        OH_LOG_WARN(LOG_APP, "local_llm: prompt decode failed tokens=%{public}d", n);
        return {};
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    if (!smpl) return {};
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    std::string out;
    const auto t0 = std::chrono::steady_clock::now();
    constexpr long long kTimeoutMs = 180000;
    for (int i = 0; i < maxTok; ++i) {
        const auto now = std::chrono::steady_clock::now();
        if (std::chrono::duration_cast<std::chrono::milliseconds>(now - t0).count() > kTimeoutMs) {
            OH_LOG_WARN(LOG_APP, "local_llm: sample loop timeout, out=%{public}zu bytes", out.size());
            break;
        }
        const llama_token id = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, id)) break;
        AppendTokenPiece(g_vocab, id, out);
        llama_sampler_accept(smpl, id);
        llama_token tok = id;
        llama_batch next = llama_batch_get_one(&tok, 1);
        if (llama_decode(g_ctx, next) != 0) {
            OH_LOG_WARN(LOG_APP, "local_llm: decode failed at token %{public}d", i);
            break;
        }
    }
    llama_sampler_free(smpl);
    const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();
    OH_LOG_INFO(LOG_APP, "local_llm: complete %{public}lldms out=%{public}zu bytes",
                static_cast<long long>(ms), out.size());
    return SanitizeUtf8(out);
}

#endif // AURA_HAS_LLAMA

// ---------------- Async work structs ----------------

struct InitJob {
    napi_env env = nullptr;
    napi_async_work work = nullptr;
    napi_deferred deferred = nullptr;
    std::string modelPath;
    int32_t nCtx = 1024;
    int32_t nThreads = 0;
    bool ok = false;
};

void InitExecute(napi_env, void* data) {
    auto* job = static_cast<InitJob*>(data);
#ifdef AURA_HAS_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    job->ok = InitLlamaLocked(job->modelPath, job->nCtx, job->nThreads);
#else
    job->ok = false;
#endif
}

void InitComplete(napi_env env, napi_status, void* data) {
    auto* job = static_cast<InitJob*>(data);
    ResolveBool(env, job->deferred, job->ok);
    napi_delete_async_work(env, job->work);
    delete job;
}

struct CompleteJob {
    napi_env env = nullptr;
    napi_async_work work = nullptr;
    napi_deferred deferred = nullptr;
    std::string prompt;
    int32_t maxTokens = 128;
    std::string out;
};

void CompleteExecute(napi_env, void* data) {
    auto* job = static_cast<CompleteJob*>(data);
#ifdef AURA_HAS_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    job->out = CompleteLocked(job->prompt, job->maxTokens);
#else
    job->out.clear();
#endif
}

void CompleteComplete(napi_env env, napi_status, void* data) {
    auto* job = static_cast<CompleteJob*>(data);
    ResolveString(env, job->deferred, job->out);
    napi_delete_async_work(env, job->work);
    delete job;
}

struct CopyJob {
    napi_env env = nullptr;
    napi_async_work work = nullptr;
    napi_deferred deferred = nullptr;
    int32_t srcFd = -1;
    int64_t offset = 0;
    int64_t length = 0;
    std::string destPath;
    bool ok = false;
};

void CopyExecute(napi_env, void* data) {
    auto* job = static_cast<CopyJob*>(data);
    job->ok = false;
    if (job->srcFd < 0 || job->length <= 0 || job->destPath.empty()) return;
    const int dst = open(job->destPath.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (dst < 0) {
        OH_LOG_ERROR(LOG_APP, "local_llm: copy open dest failed");
        return;
    }
    constexpr size_t kChunk = 4 * 1024 * 1024;
    std::vector<char> buf(kChunk);
    int64_t done = 0;
    bool ok = true;
    while (done < job->length) {
        const size_t want = static_cast<size_t>(
            (job->length - done) < static_cast<int64_t>(kChunk) ? (job->length - done) : static_cast<int64_t>(kChunk));
        ssize_t r = pread(job->srcFd, buf.data(), want, static_cast<off_t>(job->offset + done));
        if (r < 0) {
            if (errno == EINTR) continue;
            ok = false;
            break;
        }
        if (r == 0) {
            ok = false;
            break;
        }
        ssize_t written = 0;
        while (written < r) {
            const ssize_t w = write(dst, buf.data() + written, static_cast<size_t>(r - written));
            if (w <= 0) {
                if (w < 0 && errno == EINTR) continue;
                ok = false;
                break;
            }
            written += w;
        }
        if (!ok) break;
        done += r;
    }
    fsync(dst);
    close(dst);
    if (!ok || done != job->length) {
        unlink(job->destPath.c_str());
        OH_LOG_ERROR(LOG_APP, "local_llm: copy failed done=%{public}lld/%{public}lld",
                     static_cast<long long>(done), static_cast<long long>(job->length));
        return;
    }
    job->ok = true;
}

void CopyComplete(napi_env env, napi_status, void* data) {
    auto* job = static_cast<CopyJob*>(data);
    ResolveBool(env, job->deferred, job->ok);
    napi_delete_async_work(env, job->work);
    delete job;
}

// ---------------- Exported N-API functions ----------------

napi_value GetVersion(napi_env env, napi_callback_info) {
    napi_value out = nullptr;
    napi_create_int32(env, 1, &out);
    return out;
}

napi_value IsLoaded(napi_env env, napi_callback_info) {
#ifdef AURA_HAS_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    return MakeBool(env, g_ctx != nullptr && g_model != nullptr);
#else
    return MakeBool(env, false);
#endif
}

napi_value InitAsync(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    auto* job = new InitJob();
    job->env = env;
    if (argc >= 1) job->modelPath = GetStringArg(env, args[0]);
    if (argc >= 2) napi_get_value_int32(env, args[1], &job->nCtx);
    if (argc >= 3) napi_get_value_int32(env, args[2], &job->nThreads);
    napi_value promise = nullptr;
    napi_create_promise(env, &job->deferred, &promise);
    napi_value name = nullptr;
    napi_create_string_utf8(env, "llm_init", NAPI_AUTO_LENGTH, &name);
    napi_create_async_work(env, nullptr, name, InitExecute, InitComplete, job, &job->work);
    napi_queue_async_work(env, job->work);
    return promise;
}

napi_value CompleteAsync(napi_env env, napi_callback_info info) {
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    auto* job = new CompleteJob();
    job->env = env;
    if (argc >= 1) job->prompt = GetStringArg(env, args[0]);
    if (argc >= 2) napi_get_value_int32(env, args[1], &job->maxTokens);
    napi_value promise = nullptr;
    napi_create_promise(env, &job->deferred, &promise);
    napi_value name = nullptr;
    napi_create_string_utf8(env, "llm_complete", NAPI_AUTO_LENGTH, &name);
    napi_create_async_work(env, nullptr, name, CompleteExecute, CompleteComplete, job, &job->work);
    napi_queue_async_work(env, job->work);
    return promise;
}

napi_value FreeModel(napi_env, napi_callback_info) {
#ifdef AURA_HAS_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    FreeAllLocked();
#endif
    return nullptr;
}

napi_value CopyRawFile(napi_env env, napi_callback_info info) {
    size_t argc = 4;
    napi_value args[4]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    auto* job = new CopyJob();
    job->env = env;
    if (argc >= 4) {
        napi_get_value_int32(env, args[0], &job->srcFd);
        napi_get_value_int64(env, args[1], &job->offset);
        napi_get_value_int64(env, args[2], &job->length);
        job->destPath = GetStringArg(env, args[3]);
    }
    napi_value promise = nullptr;
    napi_create_promise(env, &job->deferred, &promise);
    napi_value name = nullptr;
    napi_create_string_utf8(env, "llm_copy_raw", NAPI_AUTO_LENGTH, &name);
    napi_create_async_work(env, nullptr, name, CopyExecute, CopyComplete, job, &job->work);
    napi_queue_async_work(env, job->work);
    return promise;
}

} // namespace

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        { "getVersion", nullptr, GetVersion, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "isLoaded", nullptr, IsLoaded, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "initAsync", nullptr, InitAsync, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "completeAsync", nullptr, CompleteAsync, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "freeModel", nullptr, FreeModel, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "copyRawFile", nullptr, CopyRawFile, nullptr, nullptr, nullptr, napi_default, nullptr },
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module g_llmModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "llm_napi",
    .nm_priv = nullptr,
    .reserved = { 0 },
};

extern "C" __attribute__((constructor)) void RegisterLlmModule(void) {
    napi_module_register(&g_llmModule);
}
