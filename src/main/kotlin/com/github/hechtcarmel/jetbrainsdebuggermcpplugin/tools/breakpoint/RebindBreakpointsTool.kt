package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.breakpoint

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.AbstractMcpTool
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolResult
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.models.BreakpointInfo
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.models.RebindBreakpointsResult
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.StableObjectIds
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.ToolArguments
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.util.VirtualFileResolver
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Refreshes local VFS/documents and toggles enabled line breakpoints to force rebinding
 * against newly loaded PDBs (for example after Unity script recompilation).
 */
class RebindBreakpointsTool : AbstractMcpTool() {

    override val name = "rebind_breakpoints"

    override val description = """
        Refreshes local source files from disk and rebinds enabled line breakpoints in the active debug session.
        Use after Unity hot-reload recompilation / PDB refresh so previously invalidated breakpoints bind again.
    """.trimIndent()

    override val inputSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            val (propName, propSchema) = projectPathProperty()
            put(propName, propSchema)
            put("file_path", stringProperty("Optional file path filter (only rebinds breakpoints matching this file)."))
        }
        put("required", buildJsonArray { })
        put("additionalProperties", false)
    }

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolResult {
        val filePathFilter = ToolArguments.optionalString(arguments, "file_path")
        val normalizedFilter = filePathFilter?.let { FileUtil.toSystemIndependentName(it.trim()).lowercase() }

        val breakpointManager = getDebuggerManager(project).breakpointManager
        val matchingBreakpoints = breakpointManager.allBreakpoints
            .filterIsInstance<XLineBreakpoint<*>>()
            .filter { bp ->
                if (!bp.isEnabled) return@filter false
                if (normalizedFilter == null) return@filter true
                val bpPath = bp.fileUrl.removePrefix("file://").lowercase()
                bpPath == normalizedFilter || bpPath.endsWith("/$normalizedFilter")
            }

        val filesToRefresh = mutableListOf<VirtualFile>()
        if (filePathFilter != null) {
            VirtualFileResolver.resolve(filePathFilter, refresh = true)?.let {
                if (it.isInLocalFileSystem) filesToRefresh.add(it)
            }
        }
        for (bp in matchingBreakpoints) {
            val rawPath = bp.fileUrl.removePrefix("file://")
            VirtualFileResolver.resolve(rawPath, refresh = true)?.let { vf ->
                if (vf.isInLocalFileSystem && filesToRefresh.none { existing -> existing.url == vf.url }) {
                    filesToRefresh.add(vf)
                }
            }
        }

        return try {
            withContext(Dispatchers.EDT) {
                if (filesToRefresh.isNotEmpty()) {
                    FileDocumentManager.getInstance().reloadFiles(*filesToRefresh.toTypedArray())
                    PsiDocumentManager.getInstance(project).commitAllDocuments()
                }

                WriteAction.run<RuntimeException> {
                    for (bp in matchingBreakpoints) {
                        bp.isEnabled = false
                        bp.isEnabled = true
                    }
                }
            }

            if (matchingBreakpoints.isNotEmpty() &&
                getDebuggerManager(project).debugSessions.any { !it.isStopped }
            ) {
                delay(150)
            }

            val infos = matchingBreakpoints.map { bp ->
                val verification = BreakpointVerificationInspector.inspect(project, bp)
                BreakpointInfo(
                    id = StableObjectIds.idFor(bp),
                    type = "line",
                    file = bp.fileUrl.removePrefix("file://"),
                    line = bp.line + 1,
                    enabled = bp.isEnabled,
                    condition = bp.conditionExpression?.expression,
                    logMessage = bp.logExpressionObject?.expression,
                    suspendPolicy = bp.suspendPolicy?.name?.lowercase(),
                    hitCount = 0,
                    temporary = bp.isTemporary,
                    verified = verification.verified,
                    verificationMessage = verification.message
                )
            }

            val verifiedCount = infos.count { it.verified != false }
            val unverifiedCount = infos.size - verifiedCount
            val summary = if (infos.isEmpty()) {
                "No enabled line breakpoints matched to rebind."
            } else {
                "Rebound ${infos.size} breakpoint(s): $verifiedCount verified, $unverifiedCount unverified."
            }

            createJsonResult(
                RebindBreakpointsResult(
                    reboundCount = infos.size,
                    verifiedCount = verifiedCount,
                    unverifiedCount = unverifiedCount,
                    breakpoints = infos,
                    message = summary
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            createErrorResult("Failed to rebind breakpoints: ${e.message}")
        }
    }
}
