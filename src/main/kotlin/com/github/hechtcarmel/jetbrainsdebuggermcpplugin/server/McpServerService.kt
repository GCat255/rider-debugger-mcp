package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.mcp.McpToolBridge
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.settings.McpSettings
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.settings.McpSettingsConfigurable
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolRegistry
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.options.ShowSettingsUtil
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用级调试桥服务：管理 [ToolRegistry] 与基于 JDK HttpServer 的 [DebuggerHttpServer]。
 */
@Service(Service.Level.APP)
class McpServerService(@Suppress("unused") private val coroutineScope: CoroutineScope) : Disposable {

    private val toolRegistry: ToolRegistry = ToolRegistry()
    private val bridge = McpToolBridge()
    private var httpServer: DebuggerHttpServer? = null
    private var serverError: ServerError? = null
    private val startRequested = AtomicBoolean(false)

    /**
     * Represents a server error state.
     */
    data class ServerError(
        val message: String,
        val port: Int? = null
    )

    companion object {
        private val LOG = logger<McpServerService>()

        fun getInstance(): McpServerService = service()
    }

    init {
        LOG.info("Initializing Debugger Bridge Service")
        toolRegistry.registerBuiltInTools()
        LOG.info("Debugger Bridge Service initialized (server not yet started)")
    }

    fun ensureStarted() {
        if (startRequested.compareAndSet(false, true)) {
            val settings = McpSettings.getInstance()
            startServer(settings.serverPort, settings.serverHost)
        }
    }

    fun startServer(port: Int, host: String = McpSettings.getInstance().serverHost): DebuggerHttpServer.StartResult {
        stopServer()

        LOG.info("Starting Debugger HTTP Bridge on $host:$port")

        val server = DebuggerHttpServer(
            port = port,
            host = host,
            toolRegistry = toolRegistry,
            bridge = bridge,
        )

        val result = when (val startResult = server.start()) {
            is DebuggerHttpServer.StartResult.Success -> {
                httpServer = server
                serverError = null
                LOG.info("Debugger HTTP Bridge started successfully on port $port")
                startResult
            }
            is DebuggerHttpServer.StartResult.PortInUse -> {
                serverError = ServerError("Port $port is already in use", port)
                showPortInUseNotification(port)
                startResult
            }
            is DebuggerHttpServer.StartResult.Error -> {
                serverError = ServerError(startResult.message)
                LOG.error("Failed to start Debugger HTTP Bridge: ${startResult.message}")
                startResult
            }
        }

        notifyStatusChanged()
        return result
    }

    private fun notifyStatusChanged() {
        ApplicationManager.getApplication().invokeLater({
            ApplicationManager.getApplication().messageBus
                .syncPublisher(McpConstants.SERVER_STATUS_TOPIC)
                .serverStatusChanged()
        }, com.intellij.openapi.application.ModalityState.any())
    }

    fun stopServer() {
        httpServer?.stop()
        httpServer = null
    }

    fun restartServer(newPort: Int, newHost: String = McpSettings.getInstance().serverHost): DebuggerHttpServer.StartResult {
        LOG.info("Restarting Debugger HTTP Bridge on $newHost:$newPort")
        return startServer(newPort, newHost)
    }

    fun isServerRunning(): Boolean = httpServer?.isRunning() == true

    fun getServerError(): ServerError? = serverError

    fun getToolRegistry(): ToolRegistry = toolRegistry

    fun getServerUrl(): String? {
        if (httpServer == null || serverError != null) return null
        val settings = McpSettings.getInstance()
        return "http://${settings.serverHost}:${settings.serverPort}"
    }

    private fun showPortInUseNotification(port: Int) {
        ApplicationManager.getApplication().invokeLater {
            NotificationGroupManager.getInstance()
                .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                .createNotification(
                    "Debugger Bridge Error",
                    "Port $port is already in use. Please choose a different port in Settings.",
                    NotificationType.ERROR
                )
                .addAction(object : NotificationAction("Open Settings") {
                    override fun actionPerformed(e: AnActionEvent, notification: Notification) {
                        ShowSettingsUtil.getInstance().showSettingsDialog(null, McpSettingsConfigurable::class.java)
                        notification.expire()
                    }
                })
                .notify(null)
        }
    }

    override fun dispose() {
        LOG.info("Disposing Debugger Bridge Service")
        stopServer()
    }
}

