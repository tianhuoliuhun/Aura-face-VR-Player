# HarmonyOS 华为应用市场（AppGallery）上架自查清单

## 1. 已在代码层面完成的适配

- **首次启动隐私指引与免责声明弹窗**：
  - 未同意前弹出不可跳过弹窗，提供「同意并继续」与「不同意并退出」（`terminateSelf()`）双按钮；
  - 同意状态通过 `Preferences` 持久化（`privacyAccepted`）。
- **常驻隐私与数据清除入口**：
  - 「控制台 → 传输」内置 **「隐私与许可」** 与 **「清除缓存记录」**（一键清除最近播放、翻译缓存与可选 API Key）。
- **最小权限原则**：
  - 仅声明 `ohos.permission.GYROSCOPE`（可选 VR 陀螺仪）；已移除 `ohos.permission.INTERNET`，应用完全离线；
  - 本地视频与外挂字幕均使用系统 `PhotoViewPicker` / `DocumentViewPicker`，无全局存储权限。
- **后台功耗与生命周期合规**：
  - `onPageHide()` 自动注销陀螺仪监听、保存播放进度并暂停播放；
  - `onBackPress()` 优先关闭抽屉或弹窗，避免误退出。
- **安全加固**：
  - 已彻底移除网页嗅探与内置浏览器页面（`BrowserPage.ets`），仅保留本地文件与用户主动输入的视频直链播放；
  - 无硬编码密钥或私人 API Key。
- **多设备兼容**：
  - `EntryAbility` 状态栏 API 已按设备类型保护，避免在 `2in1` 上出现不支持调用；
  - `deviceTypes` 已收敛为 `phone`、`tablet`，仅保留 `arm64-v8a` ABI。
- **按需分发（HSP）**：
  - 新增独立动态共享包模块 `models_ext`（语音模型）与 `llm_ext`（本地翻译模型），均为 `type: "shared"`、`deliveryWithInstall: false`，随 `.app` 一并上传 AGC，安装时不占用主包体积；
  - **全部语音语言模型**（`zh` / `ja` / `ko` / `yue` / `en-es-it-pt` / `en-ru-uk` / `fr-de` / `vi`、`silero_vad`、`tinylid`）放入 `harmony/models_ext/src/main/resources/rawfile/tinyasr/`（已 gitignore）；
  - **本地翻译模型** Index-Translate Omni 2B（`Index-Translate-omni-2B.Q4_K_M.gguf`，1.56GB，Apache-2.0）放入 `harmony/llm_ext/src/main/resources/rawfile/llm/`（已 gitignore），与安卓端复用同一模型与 ChatML/贪心解码方案；
  - 首次使用任一语言包或本地翻译时，通过 `@kit.AppGalleryKit` 的 `moduleInstallManager.fetchModules()` 从华为应用市场官方通道拉取对应 HSP，随后通过 `application.createModuleContext` 读取 rawfile（GGUF 使用 raw fd 分块拷贝）解压至应用私有目录。

---

## 2. 应用基础信息（提交 AGC 前核对）

| 字段 | 当前值 | 备注 |
|---|---|---|
| `bundleName` | `com.liuhun.vrfacegoodplayer` | 需与 AGC 创建的应用包名完全一致 |
| `versionName` | `1.0.0` | 已在 `AppScope/app.json5` 升版 |
| `versionCode` | `1000000` | 每次提审需递增 |
| `deviceTypes` | `phone`, `tablet` | 已移除 `2in1` |
| `app_icon.png` | `1024×1024` PNG | 已从安卓原图 `img_vr_beauty_icon_1784255617741.jpg` 升级为 `1024×1024` 高清 PNG |

---

## 3. 你在 AGC（AppGallery Connect）还需手动完成的事项

1. **正式发布签名（Release Signing）**：
   - 需在 AGC 申请正式发布证书（`.cer`）与 Release Profile（`.p7b`），并在本地 DevEco 配置 `.p12`/`.cer`/`.p7b` 后打 Release 签名的 **`.app`**（App Pack）包提审；
   - **切勿**将签名配置（密钥库路径/密码）提交到 Git 仓库。
2. **在线隐私政策 URL（HTTPS）**：
   - 必须提供可公网访问的 HTTPS 隐私政策页面链接，并与应用内弹窗表述一致。
3. **App 备案（中国大陆区）**：
   - 当前应用已移除 `ohos.permission.INTERNET` 及在线翻译/第三方下载逻辑，语音与翻译全部在本地离线完成；模型按需分发使用 AppGallery 系统服务，不依赖应用自建服务器；
   - 如按「您的APP为单机APP」提交，版本审核时不应检测到应用联网行为（请勿在审核版本中重新引入网络权限或在线接口）。
4. **商店截图**：
   - 准备真机截图（建议竖屏 + 横屏各数张），不要包含第三方版权视频画面（`app_icon.png` 已升级为 `1024×1024` PNG）。
5. **合规说明建议**：
   - 商店描述中突出「本地/网络 VR 播放器」「离线 AI 字幕」「隐私安全」，避免出现敏感嗅探/破解等字眼。
   - 若内置开源组件 `TinyASR`（GPL-3.0-or-later），需确保合规披露并提供对应源码说明。
