# HarmonyOS 华为应用市场（AppGallery）上架自查清单

## 1. 已在代码层面完成的适配

- **首次启动隐私指引与免责声明弹窗**：
  - 未同意前弹出不可跳过弹窗，提供「同意并继续」与「不同意并退出」（`terminateSelf()`）双按钮；
  - 同意状态通过 `Preferences` 持久化（`privacyAccepted`）。
- **常驻隐私与数据清除入口**：
  - 「控制台 → 传输」内置 **「隐私与许可」** 与 **「清除缓存记录」**（一键清除最近播放、翻译缓存与可选 API Key）。
- **最小权限原则**：
  - 仅声明 `ohos.permission.INTERNET`（网络流 / 按需模型下载 / 在线翻译）和 `ohos.permission.GYROSCOPE`（可选 VR 陀螺仪）；
  - 本地视频与外挂字幕均使用系统 `PhotoViewPicker` / `DocumentViewPicker`，无全局存储权限。
- **后台功耗与生命周期合规**：
  - `onPageHide()` 自动注销陀螺仪监听、保存播放进度并暂停播放；
  - `onBackPress()` 优先关闭抽屉或弹窗，避免误退出。
- **安全加固**：
  - 内置 `ArkWeb` 使用 `MixedMode.Compatible`（不再使用 `MixedMode.All`）；
  - 无硬编码密钥或私人 API Key。
- **多设备兼容**：
  - `EntryAbility` 状态栏 API 已按设备类型保护，避免在 `2in1` 上出现不支持调用。

---

## 2. 应用基础信息（提交 AGC 前核对）

| 字段 | 当前值 | 备注 |
|---|---|---|
| `bundleName` | `com.liuhun.vrfacegoodplayer` | 需与 AGC 创建的应用包名完全一致 |
| `versionName` | `0.1.0` | 正式上架建议升至 `1.0.0` |
| `versionCode` | `1000000` | 每次提审需递增 |
| `deviceTypes` | `phone`, `tablet`, `2in1` | 若首版仅上架手机，可先保留 `phone` |
| `app_icon.png` | `256×256` PNG | **AGC 推荐至少 `512×512`（或 `1024×1024`）**，提审前建议替换高清源图 |

---

## 3. 你在 AGC（AppGallery Connect）还需手动完成的事项

1. **正式发布签名（Release Signing）**：
   - 当前本地包为 Debug 调试签名，**无法直接上架**；
   - 需在 AGC 申请正式发布证书（`.p12` + `.cer`）和 Release Profile（`.p7b`），打 **`.app`**（App Pack）包提审。
2. **在线隐私政策 URL（HTTPS）**：
   - 必须提供可公网访问的 HTTPS 隐私政策页面链接，并与应用内弹窗表述一致。
3. **App 备案（中国大陆区必做）**：
   - 在工信部完成 HarmonyOS App 备案后，AGC 审核才可通过。
4. **高清图标与商店截图**：
   - 替换 `harmony/AppScope/resources/base/media/app_icon.png` 和 `harmony/entry/src/main/resources/base/media/app_icon.png` 为 `512×512` 或 `1024×1024` PNG；
   - 准备真机截图（建议竖屏 + 横屏各数张），不要包含第三方版权视频画面。
5. **合规说明建议**：
   - 商店描述中突出「本地/网络 VR 播放器」「离线 AI 字幕」「隐私安全」，避免出现敏感嗅探/破解等字眼。
   - 若内置开源组件 `TinyASR`（GPL-3.0-or-later），需确保合规披露并提供对应源码说明。
