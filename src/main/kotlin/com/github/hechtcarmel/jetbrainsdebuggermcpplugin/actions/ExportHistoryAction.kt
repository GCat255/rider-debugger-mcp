package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.actions

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandHistoryService
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.vfs.VirtualFile

class ExportHistoryAction : AnAction(
    "导出历史",
    "将命令调用历史导出为文件",
    AllIcons.ToolbarDecorator.Export
) {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val historyService = CommandHistoryService.getInstance(project)

        // withExtensionFilter returns the parent FileChooserDescriptor type, so mutate in an
        // apply block and keep the FileSaverDescriptor-typed reference the save dialog needs.
        val descriptor = FileSaverDescriptor("导出命令历史", "将命令调用历史保存到文件")
            .apply { withExtensionFilter("命令历史文件", "json", "csv") }

        val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
        val wrapper = dialog.save(null as VirtualFile?, "debugger-mcp-history")

        wrapper?.let { vfw ->
            val file = vfw.file
            val extension = file.extension.lowercase()

            val content = when (extension) {
                "csv" -> historyService.exportToCsv()
                else -> historyService.exportToJson()
            }

            file.writeText(content)

            NotificationGroupManager.getInstance()
                .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                .createNotification(
                    "历史记录已导出至 ${file.path}",
                    NotificationType.INFORMATION
                )
                .notify(project)
        }
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }
}
