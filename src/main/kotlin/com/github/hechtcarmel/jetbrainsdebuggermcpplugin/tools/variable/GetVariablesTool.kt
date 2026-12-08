package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.variable

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolResult
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.AbstractMcpTool
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.models.VariableInfo
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.models.VariablesResult
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.FrameVariablesCollector
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.StackFrameUtils
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.ToolArguments
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.frame.XStackFrame
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Gets variables from the current stack frame.
 */
class GetVariablesTool : AbstractMcpTool() {

    override val name = "get_variables"

    override val description = """
        Returns all variables visible in the current (or specified) stack frame.
        Use to inspect local variables, parameters, and accessible fields. For complex objects, use evaluate_expression to see their contents.
    """.trimIndent()

    override val inputSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            val (propName, propSchema) = projectPathProperty()
            put(propName, propSchema)
            val (sessionName, sessionSchema) = sessionIdProperty()
            put(sessionName, sessionSchema)
            put("frame_index", integerProperty("Stack frame index (0 = current frame)", default = 0, minimum = 0))
        }
        put("required", buildJsonArray { })
        put("additionalProperties", false)
    }

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolResult {
        val sessionId = ToolArguments.optionalString(arguments, "session_id")
        val frameIndex = ToolArguments.optionalInt(arguments, "frame_index", default = 0, min = 0)

        val session = requirePausedSession(project, sessionId, "get variables")

        val frame = if (frameIndex == 0) {
            session.currentStackFrame
        } else {
            StackFrameUtils.getFrameAtIndex(session, frameIndex)
        } ?: return createErrorResult("No stack frame available at index $frameIndex")

        val variables = getVariablesFromFrame(frame)

        return createJsonResult(VariablesResult(
            sessionId = getSessionId(session),
            frameIndex = frameIndex,
            variables = variables
        ))
    }

    private suspend fun getVariablesFromFrame(frame: XStackFrame): List<VariableInfo> {
        return FrameVariablesCollector.collectVariables(frame)
    }
}
