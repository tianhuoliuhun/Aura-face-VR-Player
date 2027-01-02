# Aura Lens（鸿蒙版）隐私政策

**生效日期**：2027-01-02  
**包名**：`com.liuhun.vrfacegoodplayer`  
**应用名称**：Aura Lens  
**适用平台**：HarmonyOS NEXT

---

## 1. 概述

Aura Lens 是一款本地与网络媒体播放工具（支持 2D / VR360 / VR180 / EAC / 鱼眼视频播放、外挂字幕、可选离线语音识别与可选实时翻译）。我们高度重视您的隐私与数据安全。本应用**不提供、存储或托管任何视听内容**，**不要求注册账号**，也**不内置任何广告或第三方统计 SDK**。

## 2. 权限使用说明

| 权限 | 用途 | 是否必需 |
|---|---|---|
| `ohos.permission.INTERNET` | 在您开启在线翻译时请求翻译服务（所有语音模型包均通过华为应用市场官方按需分发通道获取，不额外占用应用网络） | 仅在使用在线翻译时 |
| `ohos.permission.GYROSCOPE` | 在 VR360 / VR180 模式下提供可选的陀螺仪视角联动（可在「控制台 → 投影」随时关闭） | 否（可选） |

- **本地文件访问**：选择本地视频与外挂字幕（`.srt / .vtt / .ass / .ssa`）均通过 HarmonyOS 系统安全选择器（`PhotoViewPicker` / `DocumentViewPicker`）完成，本应用**不申请**全局存储或相册读写权限。

## 3. 信息收集与本地存储

- **我们不收集**：姓名、手机号、位置信息、通讯录、设备唯一识别码（IMEI/OAID）、浏览历史或使用行为分析数据。
- **仅存储在您设备本地的数据**（通过 HarmonyOS `Preferences` 保存）：
  - 字幕样式偏好（字号、颜色、背景透明度、位置、粗体、隐藏标点）；
  - 最近播放进度（用于断点续播记忆，播放完成后自动清零）；
  - 隐私协议同意状态（`privacyAccepted`）；
  - 如您主动填写自定义 OpenAI 兼容翻译接口，Endpoint / 模型名 / API Key 仅存储在您设备本地。
- **一键清除**：您可随时在应用内 **「控制台 → 传输 → 清除缓存记录」** 中一键清除历史记录、翻译缓存与可选 API 配置。

## 4. 第三方服务与数据传输

- **在线翻译（可选）**：仅当您开启字幕翻译并选择相应引擎时，当前需要翻译的字幕文本会被发送至您选定的服务（B站 Index-Translate 开源翻译 / MyMemory / 您自定义的 OpenAI 兼容 API），不会发送视频或音频文件。
- **离线语音识别（可选）**：开启 AI 字幕时，音频解码与语音识别均在**设备本地**通过 `TinyASR` 完成，音频数据不会上传至任何服务器。安装包不内置模型权重；首次使用任一语言包（含中文 `zh`、日语 `ja` 等）时，通过华为应用市场（AppGallery）原生按需分发（动态共享包 `models_ext`）获取全部语音模型，下载安装后仅在设备本地解压与识别。
- **按需模型分发（AppGallery HSP）**：所有语音模型文件（`zh` / `ja` / `ko` / `yue` / `en-es-it-pt` / `en-ru-uk` / `fr-de` / `vi`、`silero_vad`、`tinylid`）均打包在华为应用市场动态共享包 `models_ext` 中，由系统应用市场服务完成下载与安装，本应用不接入任何第三方模型下载服务器。

## 5. 开源组件许可说明

- **Aura Lens**：Apache License 2.0（源码：https://github.com/tianhuoliuhun/Aura-face-VR-Player）
- **TinyASR**（`libtinyasr_napi.so`）：**GPL-3.0-or-later**（源码：https://github.com/dkaraush/tinyasr）
- **Silero VAD**（`silero_vad.onnx`，应用市场按需分发）：**MIT License**（源码：https://github.com/snakers4/silero-vad）
- 完整声明见仓库 [`harmony/OPEN_SOURCE_NOTICES.md`](../harmony/OPEN_SOURCE_NOTICES.md) 与 [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md)。

## 6. 未成年人保护

本应用不向未成年人收集任何个人信息。如您为未成年人，请在监护人指导下使用本应用。

## 7. 联系我们

如对本隐私政策有任何疑问或建议，请通过项目仓库提交 Issue 联系开发者：  
https://github.com/tianhuoliuhun/Aura-face-VR-Player/issues
