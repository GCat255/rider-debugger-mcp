package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools

import com.intellij.openapi.project.Project
import kotlinx.serialization.json.JsonObject

/**
 * A debugger capability exposed over the HTTP Bridge / CLI.
 */
interface McpTool {
    val name: String
    val description: String
    val inputSchema: JsonObject

    suspend fun execute(project: Project, arguments: JsonObject): ToolResult
}
