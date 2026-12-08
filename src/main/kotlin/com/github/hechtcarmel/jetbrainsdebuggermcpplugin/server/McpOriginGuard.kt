package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server

import java.net.URI

/**
 * HTTP Origin 校验器：禁止非本机 loopback 来源的浏览器页面跨站调用调试桥。
 * 无 Origin 头时放行（CLI / curl 不会发送 Origin）。
 */
internal object McpOriginGuard {

    private val ALLOWED_SCHEMES = setOf("http", "https")
    private val ALLOWED_HOSTS = setOf("127.0.0.1", "localhost", "::1")

    fun isAllowedOrigin(origin: String?): Boolean {
        if (origin == null) return true
        if (origin.isBlank()) return false

        val uri = try {
            URI(origin)
        } catch (_: Exception) {
            return false
        }

        val scheme = uri.scheme?.lowercase() ?: return false
        val host = normalizeHost(uri.host?.lowercase() ?: return false)
        return scheme in ALLOWED_SCHEMES && host in ALLOWED_HOSTS
    }

    private fun normalizeHost(host: String): String = host.removePrefix("[").removeSuffix("]")
}
