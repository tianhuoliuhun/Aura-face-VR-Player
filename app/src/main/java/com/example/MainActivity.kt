package com.example

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
// ⚠️ 本项目 MainActivity 在 `com.example` 包，而自检类在 `com.example.vr` —— **不同包**，
//    必须显式 import（与 `R` 类那条同型的坑：漏了就是 Unresolved reference）。
import com.example.vr.OnnxCoexistSelfTest
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.ui.theme.MyApplicationTheme
import com.example.vr.AnalyticsManager
import com.example.vr.LanguageManager
import com.example.vr.VRPlayerScreen

class MainActivity : ComponentActivity(), LanguageManager.LanguageHost {
    private var externalMediaUriState by mutableStateOf<String?>(null)
    // v107：首次启动隐私同意弹窗（未同意前不采集任何数据）
    private var showPrivacyDialog by mutableStateOf(false)
    // v2.0.131：当前界面语言（变更即触发重组，不重建 Activity）
    private var appLanguageTag by mutableStateOf(LanguageManager.SYSTEM)

    // v2.0.129：应用内界面语言。必须在 attachBaseContext 阶段包装 Context，
    // 晚于此（如 onCreate 里改 configuration）对已加载的资源不生效。
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LanguageManager.wrap(newBase))
    }

    /**
     * v2.6.22（用户要求「去除对华为眼镜的兼容」）：原来这里有一个 `onResume`，
     * 作用是把内置测试卡从低清档复位回高清 —— 因为华为 VR Glass 通路
     * （`HuaweiVrActivity`）进入时会主动切低清（它每帧回读人脸 ROI，扛不住 4096×2048）。
     * 该通路已整体移除，`DemoMediaProvider.setHighResEnabled(false)` 再无调用方，
     * 这个复位钩子也就没有存在意义，一并删掉。
     */

    /**
     * v2.1.210：**VR 手柄按键转发**（当前主要面向奇遇一体机的追光手柄）。
     *
     * 为什么放在 Activity 而不是 Compose 里：一体机手柄按键是**全局系统输入**，
     * 走 `dispatchKeyEvent` 才能可靠拿到（Compose 的 `onKeyEvent` 需要焦点，
     * 而播放界面里有大量可聚焦控件，焦点归属不稳定）。
     *
     * 流程：原生事件 → [VrGamepad] 归一化 → [VrGamepadBus] 投递给当前注册的界面。
     * 未被映射的按键（返回 null）或无人消费时，一律交回 `super`，
     * 避免吞掉系统级快捷键与音量键。
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        com.example.vr.vrinput.VrGamepad.mapKeyEvent(event)?.let { action ->
            if (com.example.vr.vrinput.VrGamepadBus.dispatch(action)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideSystemUi()

        handleIncomingIntent(intent)
        appLanguageTag = LanguageManager.getTag(this)

        // v2.4.67：**一次性 native 共存自检**（阶段 A 验证）——
        // onnxruntime-android 与 sherpa-onnx 都带 libonnxruntime.so，打包用 pickFirsts 去重后，
        // 两份 Java 层能否共用同一份 native 库**只能同进程实测**（native 崩了 Java 抓不到）。
        // 异步 + 延后 5 秒 + 只跑一次，结果看 logcat 的 `OnnxCoexist` 标签。详见 OnnxCoexistSelfTest。
        OnnxCoexistSelfTest.runOnce(this)

        // v107：统计隐私同意检查 —— 默认不采集，用户同意后才初始化统计 SDK
        if (!AnalyticsManager.hasConsent(this)) {
            showPrivacyDialog = true
        } else {
            AnalyticsManager.init(this)
            AnalyticsManager.reportAppOpen(this)
        }

        setContent {
            // v2.0.131：界面语言。
            // 原先切语言要 Activity.recreate()，会把播放器、当前视频与预览图一起重建掉。
            // 改为只替换 LocalContext：Compose 树用新语言的 Context 取资源并重组，
            // Activity 与播放状态原样保留。
            val localizedContext = remember(appLanguageTag) {
                LanguageManager.wrap(this@MainActivity, appLanguageTag)
            }
            CompositionLocalProvider(LocalContext provides localizedContext) {
            MyApplicationTheme {
                // v107：隐私与数据统计同意弹窗（不可忽略，必须二选一）
                if (showPrivacyDialog) {
                    AlertDialog(
                        onDismissRequest = { /* 必须明确选择，不允许点击外部关闭 */ },
                        title = { Text(stringResource(R.string.privacy_dialog_title)) },
                        text = {
                            Text(
                                stringResource(R.string.privacy_dialog_msg1) +
                                    stringResource(R.string.privacy_dialog_msg2) +
                                    stringResource(R.string.privacy_bullet_1) +
                                    stringResource(R.string.privacy_bullet_2) +
                                    stringResource(R.string.privacy_bullet_3) +
                                    stringResource(R.string.privacy_bullet_4)
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                AnalyticsManager.setConsent(this@MainActivity, true)
                                showPrivacyDialog = false
                                AnalyticsManager.reportAppOpen(this@MainActivity)
                            }) { Text(stringResource(R.string.action_agree)) }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                AnalyticsManager.setConsent(this@MainActivity, false)
                                showPrivacyDialog = false
                            }) { Text(stringResource(R.string.action_decline)) }
                        }
                    )
                }
                VRPlayerScreen(
                    modifier = Modifier.fillMaxSize(),
                    initialVideoUri = externalMediaUriState,
                    onExternalUriConsumed = {
                        externalMediaUriState = null
                    }
                )
            }
            }
        }
    }

    /**
     * v2.0.131：切换界面语言——只更新 Compose 的 LocalContext，不重建 Activity，
     * 因此当前视频、播放进度与预览缩略图都不会丢。
     */
    override fun applyLanguage(tag: String) {
        LanguageManager.setTag(this, tag)
        appLanguageTag = tag
    }

    // v107：活跃统计由火山引擎 SDK 自动采集（前台/后台切换），无需手动上报

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUi()
        }
    }

    private fun hideSystemUi() {
        val window = this.window ?: return
        val insetsController = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        insetsController.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val type = intent.type
        Log.d("MainActivity", "handleIncomingIntent: action=$action, type=$type")

        if (Intent.ACTION_VIEW == action) {
            val dataUri = intent.data
            if (dataUri != null) {
                externalMediaUriState = dataUri.toString()
                Log.d("MainActivity", "ACTION_VIEW video Uri: $externalMediaUriState")
            }
        } else if (Intent.ACTION_SEND == action && type != null) {
            if (type.startsWith("video/") || type.equals("application/x-bittorrent", ignoreCase = true)) {
                val streamUri = intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? android.net.Uri
                if (streamUri != null) {
                    externalMediaUriState = streamUri.toString()
                    Log.d("MainActivity", "ACTION_SEND video Uri: $externalMediaUriState")
                }
            } else if (type.startsWith("text/")) {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                val extracted = extractSharedPlayableUri(sharedText)
                if (extracted != null) {
                    externalMediaUriState = extracted
                    Log.d("MainActivity", "ACTION_SEND text Uri: $externalMediaUriState")
                }
            }
        }
    }

    private fun extractSharedPlayableUri(text: String): String? {
        if (text.isBlank()) return null
        if (BuildConfig.ENABLE_WEB_SNIFFER) {
            Regex("""magnet:\?[^\s"'<>]+""", RegexOption.IGNORE_CASE).find(text)?.value?.let { return it }
            com.example.vr.Ed2kLinkParser.extractFromText(text)?.let { return it }
        }
        return Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE).find(text)?.value
    }
}
