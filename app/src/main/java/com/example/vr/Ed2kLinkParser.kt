package com.example.vr

import java.net.URLDecoder

/**
 * 纯本地 `ed2k://` 链接解析器（零外部依赖）。
 *
 * 支持标准格式：
 *   `ed2k://|file|<name>|<size>|<32-hex-MD4>|/`
 *   可选附加字段：`p=<hashset>`、`h=<aich_root>`、`s=<http_source_url>`、`sources,...`
 */
object Ed2kLinkParser {

    data class Ed2kFile(
        val rawUri: String,
        val fileName: String,
        val fileSize: Long,
        val md4Hash: String,
        val httpSources: List<String>,
    )

    fun isEd2kUri(raw: String): Boolean =
        raw.trim().startsWith("ed2k://", ignoreCase = true)

    /** 从任意分享文本中提取首个 `ed2k://.../` 链接 */
    fun extractFromText(text: String): String? {
        if (text.isBlank()) return null
        return Regex("""ed2k://\|file\|[^\s"'<>]+""", RegexOption.IGNORE_CASE)
            .find(text)?.value
    }

    fun parse(raw: String): Ed2kFile? {
        val trimmed = raw.trim()
        if (!isEd2kUri(trimmed)) return null

        val parts = trimmed.split('|')
        // 标准结构: [0]="ed2k://", [1]="file", [2]=name, [3]=size, [4]=md4, [5...]=optional
        if (parts.size < 5) return null
        if (!parts[1].equals("file", ignoreCase = true)) return null

        val rawName = parts[2].trim()
        val decodedName = runCatching {
            URLDecoder.decode(rawName, "UTF-8")
        }.getOrDefault(rawName).ifBlank { "ed2k_file" }

        val size = parts[3].trim().toLongOrNull() ?: return null
        if (size < 0L) return null

        val hash = parts[4].trim().uppercase()
        if (!hash.matches(Regex("^[0-9A-F]{32}$"))) return null

        val httpSources = mutableListOf<String>()
        for (i in 5 until parts.size) {
            val token = parts[i].trim()
            if (token.startsWith("s=", ignoreCase = true)) {
                val url = token.substring(2).trim()
                if (url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true)
                ) {
                    httpSources.add(url)
                }
            }
        }

        return Ed2kFile(
            rawUri = trimmed,
            fileName = decodedName,
            fileSize = size,
            md4Hash = hash,
            httpSources = httpSources,
        )
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}
