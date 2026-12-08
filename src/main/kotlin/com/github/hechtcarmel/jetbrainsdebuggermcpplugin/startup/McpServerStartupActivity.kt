package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.startup

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server.McpServerService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicBoolean

class McpServerStartupActivity : ProjectActivity {

    companion object {
        private val LOG = logger<McpServerStartupActivity>()
        private val serverStartedBalloonShown = AtomicBoolean(false)

        fun shouldShowServerStartedBalloon(): Boolean =
            serverStartedBalloonShown.compareAndSet(false, true)

        @TestOnly
        fun resetServerStartedBalloonForTests() {
            serverStartedBalloonShown.set(false)
        }
    }

    override suspend fun execute(project: Project) {
        LOG.info("Debugger Bridge startup activity executing for project: ${project.name}")

        try {
            val bridgeService = McpServerService.getInstance()
            bridgeService.ensureStarted()
            val serverUrl = bridgeService.getServerUrl()
            val serverError = bridgeService.getServerError()

            if (serverError != null) {
                LOG.warn("Debugger HTTP Bridge failed to start: ${serverError.message}")
            } else if (serverUrl != null) {
                LOG.info("Debugger HTTP Bridge available at: $serverUrl")

                if (shouldShowServerStartedBalloon()) {
                    NotificationGroupManager.getInstance()
                        .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                        .createNotification(
                            McpConstants.PLUGIN_NAME,
                            "Debugger HTTP Bridge started at $serverUrl",
                            NotificationType.INFORMATION
                        )
                        .notify(project)
                }
            }
        } catch (e: Exception) {
            LOG.error("Failed to start Debugger HTTP Bridge", e)

            NotificationGroupManager.getInstance()
                .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                .createNotification(
                    McpConstants.PLUGIN_NAME,
                    "Error: ${e.message ?: "Unknown error"}",
                    NotificationType.ERROR
                )
                .notify(project)
        }
    }
}
