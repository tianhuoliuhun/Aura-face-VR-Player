package com.example.vr

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * 字幕字体工具（系统字体族 + 特殊字体按需下载加载）
 */
object SubtitleFontHelper {

    @Composable
    fun getFontFamily(fontOption: SubtitleFont, weight: Int, isItalic: Boolean): FontFamily {
        val context = LocalContext.current
        val downloadVer = SubtitleFontManager.downloadVersion
        return remember(fontOption, weight, isItalic, downloadVer) {
            when (fontOption) {
                SubtitleFont.SYSTEM -> FontFamily.Default
                SubtitleFont.SANS_SERIF -> FontFamily.SansSerif
                SubtitleFont.SERIF -> FontFamily.Serif
                SubtitleFont.MONOSPACE -> FontFamily.Monospace
                SubtitleFont.CURSIVE -> FontFamily.Cursive
                SubtitleFont.NOTO_SANS_SC,
                SubtitleFont.NOTO_SERIF_SC,
                SubtitleFont.LXGW_WENKAI -> {
                    val file = SubtitleFontManager.fontFileIfReady(context, fontOption)
                    val loaded = if (file != null) {
                        try {
                            FontFamily(Font(file))
                        } catch (_: Throwable) {
                            null
                        }
                    } else null
                    loaded ?: if (fontOption == SubtitleFont.NOTO_SERIF_SC) {
                        FontFamily.Serif
                    } else {
                        FontFamily.SansSerif
                    }
                }
            }
        }
    }

    fun getFontWeight(weightValue: Int): FontWeight {
        val clamped = weightValue.coerceIn(100, 900)
        return FontWeight(clamped)
    }

    fun getFontStyle(isItalic: Boolean): FontStyle {
        return if (isItalic) FontStyle.Italic else FontStyle.Normal
    }
}
