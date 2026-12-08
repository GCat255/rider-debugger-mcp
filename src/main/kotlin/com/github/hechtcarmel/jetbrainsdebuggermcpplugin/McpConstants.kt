package com.github.hechtcarmel.jetbrainsdebuggermcpplugin

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.util.IdeProductInfo
import com.intellij.util.messages.Topic

object McpConstants {
    const val PLUGIN_NAME = "Rider Debugger Bridge"
    const val PLUGIN_ID = "com.github.gcat255.riderdebuggermcp"
    const val TOOL_WINDOW_ID = PLUGIN_NAME
    const val NOTIFICATION_GROUP_ID = PLUGIN_NAME
    const val SETTINGS_DISPLAY_NAME = PLUGIN_NAME

    // Server configuration - IDE-specific defaults
    const val DEFAULT_SERVER_HOST = "127.0.0.1"

    /**
     * Returns the IDE-specific default server port.
     */
    @JvmStatic
    fun getDefaultServerPort(): Int = IdeProductInfo.getDefaultPort()

    // HTTP Bridge Endpoint paths
    const val HEALTH_PATH = "/health"
    const val TOOLS_PATH = "/tools"
    const val CALL_PATH = "/call"

    // Server identification - IDE-specific
    @JvmStatic
    fun getServerName(): String = IdeProductInfo.getServerName()

    /** Last-resort value if the generated version resource is somehow absent. */
    private const val FALLBACK_SERVER_VERSION = "0.0.0"

    @JvmStatic
    val SERVER_VERSION: String by lazy {
        McpConstants::class.java.getResourceAsStream("/META-INF/mcp-server-version.txt")
            ?.bufferedReader()?.use { it.readText().trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: FALLBACK_SERVER_VERSION
    }

    /**
     * Topic for server status change notifications.
     */
    @JvmField
    val SERVER_STATUS_TOPIC: Topic<ServerStatusListener> = Topic.create(
        "Debugger Bridge Status",
        ServerStatusListener::class.java
    )
}

/**
 * Listener interface for server status changes.
 */
interface ServerStatusListener {
    fun serverStatusChanged()
}
