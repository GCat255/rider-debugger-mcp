package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.mcp

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandEntry
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandHistoryService
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandStatus
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.McpTool
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolResult
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * 统一封装工具调用的模态上下文、工程解析、历史记录与异常捕获。
 */
class McpToolBridge {

    private companion object {
        private val LOG = logger<McpToolBridge>()
    }

    suspend fun invoke(tool: McpTool, arguments: JsonObject): ToolResult =
        runWithIdeModality {
            when (val resolution = McpProjectResolver.resolve(arguments)) {
                is McpProjectResolver.Resolution.Failed ->
                    ToolResult(text = resolution.payload, isError = true)

                is McpProjectResolver.Resolution.Resolved ->
                    execute(tool, resolution.project, arguments)
            }
        }

    private suspend fun execute(tool: McpTool, project: Project, arguments: JsonObject): ToolResult {
        val history = CommandHistoryService.getInstance(project)
        val entry = CommandEntry(toolName = tool.name, parameters = arguments)
        history.recordCommand(entry)

        val startedAt = System.currentTimeMillis()
        return try {
            val result = tool.execute(project, arguments)
            history.updateCommandStatus(
                id = entry.id,
                status = if (result.isError) CommandStatus.ERROR else CommandStatus.SUCCESS,
                result = result.text,
                durationMs = System.currentTimeMillis() - startedAt,
            )
            result
        } catch (e: CancellationException) {
            // Cancellation is the caller going away, not a tool failure — never report it as one.
            history.updateCommandStatus(
                id = entry.id,
                status = CommandStatus.ERROR,
                result = "Cancelled",
                durationMs = System.currentTimeMillis() - startedAt,
            )
            throw e
        } catch (e: Exception) {
            LOG.error("Tool execution failed: ${tool.name}", e)
            history.updateCommandStatus(
                id = entry.id,
                status = CommandStatus.ERROR,
                result = e.message ?: "Unknown error",
                durationMs = System.currentTimeMillis() - startedAt,
            )
            ToolResult(
                text = e.message ?: "Unknown error",
                isError = true,
            )
        }
    }
}
