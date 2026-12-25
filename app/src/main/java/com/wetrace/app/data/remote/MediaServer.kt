package com.wetrace.app.data.remote

import java.net.URI

/**
 * 媒体服务器配置：导出 HTML / SVG 时把二进制非文本媒体上传到该服务器，并在导出文件中使用远程地址渲染。
 * 默认关闭；只有用户显式开启并填写了合法的服务器地址后才会上传。
 */
data class MediaServerConfig(
    val baseUrl: String = "",
    val token: String = "",
    val enabled: Boolean = false,
) {
    /** 规范化后的服务器地址（自动补全 http://、去掉末尾斜杠）。 */
    val normalizedBaseUrl: String get() = normalizeBaseUrl(baseUrl)

    /** 是否启用并可用。 */
    val isActive: Boolean get() = enabled && isValidBaseUrl(baseUrl)

    /** 用于界面展示的主机名（含端口）。 */
    val displayHost: String
        get() = runCatching {
            val uri = URI(normalizedBaseUrl)
            val host = uri.host.orEmpty()
            if (host.isEmpty()) normalizedBaseUrl else if (uri.port > 0) "$host:${uri.port}" else host
        }.getOrDefault(normalizedBaseUrl)

    fun normalized(): MediaServerConfig = copy(baseUrl = normalizedBaseUrl, token = token.trim())

    companion object {
        /**
         * 默认配置：不预置任何服务器地址或令牌，用户需在设置页自行填写并开启。
         */
        val DEFAULT = MediaServerConfig(
            baseUrl = "",
            token = "",
            enabled = false,
        )

        fun normalizeBaseUrl(raw: String): String {
            var value = raw.trim()
            if (value.isEmpty()) return ""
            if (!value.contains("://")) value = "http://$value"
            value = value.replace(Regex("\\s+"), "")
            return value.trimEnd('/')
        }

        fun isValidBaseUrl(raw: String): Boolean {
            val value = normalizeBaseUrl(raw)
            if (value.isEmpty()) return false
            return runCatching {
                val uri = URI(value)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host.orEmpty()
                (scheme == "http" || scheme == "https") && host.isNotBlank() &&
                    (host == "localhost" || host.contains('.') || host.contains(':'))
            }.getOrDefault(false)
        }
    }
}
