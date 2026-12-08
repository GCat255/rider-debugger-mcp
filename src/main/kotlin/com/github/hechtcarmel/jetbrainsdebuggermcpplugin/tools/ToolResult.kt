package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools

import kotlinx.serialization.json.JsonObject

/**
 * 内部工具执行结果，替代原 MCP SDK 的 ToolResult。
 */
data class ToolResult(
    val text: String,
    val isError: Boolean = false,
    val data: JsonObject? = null
)
