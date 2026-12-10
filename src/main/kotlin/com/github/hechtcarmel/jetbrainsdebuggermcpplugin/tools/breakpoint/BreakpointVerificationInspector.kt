package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.breakpoint

import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import kotlinx.coroutines.CancellationException

/**
 * Result of inspecting a breakpoint's live verification state against an active debug session.
 */
data class BreakpointVerification(
    val verified: Boolean,
    val message: String? = null
)

/**
 * Inspects whether a line breakpoint is actually bound/verified in an active debug session.
 *
 * Uses safe reflection over `XDebugSessionImpl` presentation APIs so mismatched PDBs or unbound
 * locations (for example after in-memory IL hot-reload) surface honestly instead of reporting
 * a false-positive `verified = true`.
 */
object BreakpointVerificationInspector {

    fun inspect(project: Project, breakpoint: XLineBreakpoint<*>): BreakpointVerification {
        if (!breakpoint.isEnabled) {
            return BreakpointVerification(verified = true)
        }

        val session = resolveActiveSession(project)
            ?: return BreakpointVerification(verified = true)

        return inspectSessionPresentation(session, breakpoint)
    }

    private fun resolveActiveSession(project: Project): XDebugSession? {
        return try {
            val manager = XDebuggerManager.getInstance(project)
            manager.currentSession?.takeIf { !it.isStopped }
                ?: manager.debugSessions.firstOrNull { !it.isStopped }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun inspectSessionPresentation(
        session: XDebugSession,
        breakpoint: XLineBreakpoint<*>
    ): BreakpointVerification {
        val presentation = try {
            val method = session.javaClass.methods.firstOrNull {
                (it.name == "getBreakpointPresentation" || it.name == "getCustomizedPresentation") &&
                    it.parameterCount == 1
            }
            method?.invoke(session, breakpoint)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return BreakpointVerification(verified = true)

        val errorMessage = readErrorMessage(presentation)
        val iconHint = readIconHint(presentation)

        if (!errorMessage.isNullOrBlank()) {
            return BreakpointVerification(verified = false, message = errorMessage)
        }

        if (iconHint != null && (iconHint.contains("invalid", ignoreCase = true) ||
                iconHint.contains("unverified", ignoreCase = true))) {
            return BreakpointVerification(
                verified = false,
                message = "Breakpoint is unbound/unverified in active debug session (source or PDB may be out of sync)"
            )
        }

        return BreakpointVerification(verified = true)
    }

    private fun readErrorMessage(presentation: Any): String? {
        return try {
            val method = presentation.javaClass.methods.firstOrNull {
                it.name == "getErrorMessage" && it.parameterCount == 0
            }
            (method?.invoke(presentation) as? String)?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun readIconHint(presentation: Any): String? {
        return try {
            val method = presentation.javaClass.methods.firstOrNull {
                it.name == "getIcon" && it.parameterCount == 0
            }
            method?.invoke(presentation)?.toString()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
