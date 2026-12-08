package com.github.hechtcarmel.jetbrainsdebuggermcpplugin

import org.junit.Assert.*
import org.junit.Test

class McpConstantsTest {

    @Test
    fun `plugin name is set correctly`() {
        assertEquals("Rider Debugger Bridge", McpConstants.PLUGIN_NAME)
    }

    @Test
    fun `tool window id matches plugin name`() {
        assertEquals(McpConstants.PLUGIN_NAME, McpConstants.TOOL_WINDOW_ID)
    }

    @Test
    fun `notification group id matches plugin name`() {
        assertEquals(McpConstants.PLUGIN_NAME, McpConstants.NOTIFICATION_GROUP_ID)
    }

    @Test
    fun `settings display name matches plugin name`() {
        assertEquals(McpConstants.PLUGIN_NAME, McpConstants.SETTINGS_DISPLAY_NAME)
    }

    @Test
    fun `bridge endpoint paths start with slash`() {
        assertEquals("/health", McpConstants.HEALTH_PATH)
        assertEquals("/tools", McpConstants.TOOLS_PATH)
        assertEquals("/call", McpConstants.CALL_PATH)
    }

    @Test
    fun `getServerName returns IDE-specific name`() {
        val serverName = McpConstants.getServerName()
        assertTrue(serverName.isNotEmpty())
        assertTrue(serverName.endsWith("-debugger"))
    }

    @Test
    fun `server version follows semver pattern`() {
        val semverRegex = Regex("""\d+\.\d+\.\d+(-[\w.]+)?""")
        assertTrue(semverRegex.matches(McpConstants.SERVER_VERSION))
    }

    @Test
    fun `server version matches the shipped plugin version`() {
        val pluginVersion = java.io.File("gradle.properties").readLines()
            .firstOrNull { it.trimStart().startsWith("pluginVersion") }
            ?.substringAfter('=')?.trim()

        assertNotNull("Could not read pluginVersion from gradle.properties", pluginVersion)
        assertEquals(pluginVersion, McpConstants.SERVER_VERSION)
    }
}
