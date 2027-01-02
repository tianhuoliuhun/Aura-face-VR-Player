# Aura Lens（HarmonyOS）本地离线翻译方案

沿用 Android 端方案：**llama.cpp（CPU）+ Index-Translate Omni 2B（Q4_K_M GGUF）**，全部在设备本地离线运行，移除所有在线翻译引擎与 `ohos.permission.INTERNET`。

## 1. 模型与分发

| 项 | 值 |
|---|---|
| 模型 | Index-Translate Omni 2B（`Index-Translate-omni-2B.Q4_K_M.gguf`） |
| 体积 / 校验大小 | 1,560,461,056 字节（约 1.49 GiB） |
| 来源 | `IndexTeam/Index-Translate-omni-2B-GGUF@41eb7bb3ad13308d2c2c07be76775d2fa31c43a5` |
| 许可 | Apache-2.0 |
| 分发 | 独立 HSP 模块 `llm_ext`（`deliveryWithInstall: false`），未提交到 Git；打包前放入 `harmony/llm_ext/src/main/resources/rawfile/llm/` |
| 获取 | 首次使用本地翻译时由 `@kit.AppGalleryKit` `moduleInstallManager.fetchModules()` 按需拉取，再经 `resourceManager.getRawFd()` + 原生 raw-fd 分块拷贝解压至 `filesDir/llm/` |
| 上下文 | `n_ctx = 1024`（字幕短句足够，KV Cache 约 192MB） |

## 2. 推理实现（复刻 Android）

- 提示词与解码（`SubtitleTranslator.ets`，与 Android `translateViaLocalLlm` 一致）：
  - system：`你是专业的字幕翻译。只输出译文本身，不要解释、不要引号、不要任何多余文字。`
  - user：`请将以下文本翻译为简体中文，直接输出翻译结果，不要进行任何解释。\n\n<text>`
  - ChatML（Qwen3.5）：`<|im_start|>system ... <|im_end|>\n<|im_start|>user\n<think>\n\n</think>\n\n...<|im_end|>\n<|im_start|>assistant\n`，末尾追加 `\n\n`
  - 贪心解码（temperature = 0），`maxTokens = 128`，输出剥离 `<think>` 后取首行非空文本
- 队列：实时字幕优先级高于预取；预取最多 4 条（与 Android 本地引擎一致）
- 原生桥接：`harmony/entry/src/main/cpp/llm_napi.cpp`（`libllm_napi.so`），全部入口持全局互斥锁，`initAsync` / `completeAsync` / `copyRawFile` 使用 N-API async work，不阻塞 UI 线程；采样带 180s 看门狗；输出做 UTF-8 清洗

## 3. llama.cpp OHOS 预编译库

预编译产物位于 `harmony/entry/libs/arm64-v8a/`（`libllama.so`、`libggml.so`、`libggml-base.so`、`libggml-cpu.so`），头文件位于 `harmony/entry/src/main/cpp/third_party/llama/include/`。

构建来源与参数（参考，本地重新编译时使用）：

- 源码：llama.cpp commit `c35b667`（ggml 0.26.0 / llama 0.6.0）
- 工具链：DevEco SDK `openharmony/native/build/cmake/ohos.toolchain.cmake`，`OHOS_ARCH=arm64-v8a`
- CMake 参数：
  `-DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_CURL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF -DGGML_VULKAN=OFF -DCMAKE_C_FLAGS=-D_GNU_SOURCE -DCMAKE_CXX_FLAGS=-D_GNU_SOURCE -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16`
- OHOS 适配补丁：
  1. `ggml-cpu.c` 中将 `#ifdef __ANDROID__` 扩为 `#if defined(__ANDROID__) || defined(__OHOS__)` 以使用 `sched_setaffinity`（OHOS musl 无 `pthread_setaffinity_np`）
  2. 去掉 `libllama.so` / `libggml*.so` 的 `VERSION` / `SOVERSION`，使 SONAME 与 DT_NEEDED 均为无版本号文件名（与 HarmonyOS 打包加载方式一致）
- 仅需纯文本推理，不链接 `mtmd` / Vulkan；固定 CPU 后端（`n_gpu_layers=0`）。
