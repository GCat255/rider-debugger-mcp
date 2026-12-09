package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.settings

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server.DebuggerHttpServer
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server.McpServerService
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolRegistry
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation.CustomEvaluateExpressionBlockRule
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation.CustomEvaluateExpressionBlockRuleValidator
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation.EvaluateExpressionSafetyMode
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.ListTableModel
import java.awt.Dimension
import java.net.InetSocketAddress
import java.net.ServerSocket
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

class McpSettingsConfigurable : Configurable {

    private data class ToolRow(val name: String, var enabled: Boolean)
    private var toolTable: TableView<ToolRow>? = null
    private var toolTableModel: ListTableModel<ToolRow>? = null
    private val toolNames = ToolRegistry().apply { registerBuiltInTools() }.getAllTools().map { it.name }.sorted()

    private var mainPanel: JPanel? = null
    private var serverHostComboBox: JComboBox<String>? = null
    private var maxHistorySpinner: JSpinner? = null
    private var serverPortSpinner: JSpinner? = null
    private var safetyModeComboBox: JComboBox<EvaluateExpressionSafetyMode>? = null
    private var safetyModeExplanationLabel: JBLabel? = null
    private var customRegexTable: TableView<CustomEvaluateExpressionBlockRule>? = null
    private var customRegexTableModel: ListTableModel<CustomEvaluateExpressionBlockRule>? = null

    override fun getDisplayName(): String = McpConstants.SETTINGS_DISPLAY_NAME

    override fun createComponent(): JComponent {
        serverHostComboBox = JComboBox<String>(arrayOf("127.0.0.1", "0.0.0.0")).apply {
            isEditable = true
            toolTipText = "调试桥服务监听地址。127.0.0.1 仅允许本机访问，0.0.0.0 监听全部网卡，也可手动输入自定义 IP。"
        }
        serverPortSpinner = JSpinner(SpinnerNumberModel(McpConstants.getDefaultServerPort(), 1024, 65535, 1)).apply {
            toolTipText = "调试桥服务监听端口（1024-65535）。不同 IDE 使用不同默认端口以避免冲突。"
        }
        maxHistorySpinner = JSpinner(SpinnerNumberModel(1000, 100, 10000, 100))
        safetyModeComboBox = JComboBox(EvaluateExpressionSafetyMode.entries.toTypedArray()).apply {
            toolTipText = "控制在 evaluate_expression 到达 IDE 调试器求值器前的插件侧安全过滤策略。"
            addActionListener { updateSafetyModeExplanation() }
        }
        safetyModeExplanationLabel = JBLabel()
        customRegexTableModel = ListTableModel(createCustomRegexColumns(), mutableListOf())
        customRegexTable = TableView(customRegexTableModel!!).apply {
            emptyText.text = "暂无自定义正则规则"
            tableHeader.reorderingAllowed = false
            setMinRowHeight(24)
        }

        val customRegexPanel = ToolbarDecorator
            .createDecorator(customRegexTable!!)
            .setAddActionName("添加规则")
            .setRemoveActionName("删除规则")
            .setMoveUpActionName("上移")
            .setMoveDownActionName("下移")
            .setAddAction {
                addCustomRegexRule()
            }
            .setRemoveAction {
                removeSelectedCustomRegexRules()
            }
            .setMoveUpAction {
                moveSelectedCustomRegexRule(-1)
            }
            .setMoveDownAction {
                moveSelectedCustomRegexRule(1)
            }
            .setPreferredSize(Dimension(760, 150))
            .createPanel()

        toolTableModel = ListTableModel(arrayOf<ColumnInfo<ToolRow, *>>(
            object : ColumnInfo<ToolRow, Boolean>("启用") {
                override fun valueOf(item: ToolRow) = item.enabled
                override fun isCellEditable(item: ToolRow) = true
                override fun setValue(item: ToolRow, value: Boolean?) { item.enabled = value == true }
                override fun getColumnClass(): Class<*> = java.lang.Boolean::class.java
                override fun getPreferredStringValue() = "启用"
            },
            object : ColumnInfo<ToolRow, String>("工具名称") {
                override fun valueOf(item: ToolRow) = item.name
            }
        ), mutableListOf())
        toolTable = TableView(toolTableModel!!).apply { tableHeader.reorderingAllowed = false; setMinRowHeight(24) }
        val toolsPanel = JScrollPane(toolTable).apply { preferredSize = Dimension(760, 200) }
        updateSafetyModeExplanation()

        mainPanel = FormBuilder.createFormBuilder()
            .addSeparator()
            .addLabeledComponent(JBLabel("监听地址:"), serverHostComboBox!!, 1, false)
            .addLabeledComponent(JBLabel("监听端口:"), serverPortSpinner!!, 1, false)
            .addLabeledComponent(JBLabel("最大历史记录数:"), maxHistorySpinner!!, 1, false)
            .addSeparator()
            .addComponent(JBLabel("<html><b>开放的工具列表</b></html>"))
            .addComponent(JBLabel("修改将在点击应用后生效，客户端可能需要刷新工具列表。"))
            .addComponent(toolsPanel)
            .addSeparator()
            .addComponent(JBLabel("<html><b>表达式求值安全策略</b></html>"))
            .addLabeledComponent(JBLabel("安全模式:"), safetyModeComboBox!!, 1, false)
            .addComponentToRightColumn(safetyModeExplanationLabel!!, 1)
            .addComponentToRightColumn(JBLabel(RESTRICTED_CATEGORIES_HTML), 1)
            .addComponentToRightColumn(JBLabel(CUSTOM_REGEX_HELP_HTML), 1)
            .addLabeledComponent(JBLabel("附加拦截正则规则:"), customRegexPanel, 1, true)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        return mainPanel!!
    }

    override fun isModified(): Boolean {
        val settings = McpSettings.getInstance()
        return (serverHostComboBox?.selectedItem as? String ?: McpConstants.DEFAULT_SERVER_HOST) != settings.serverHost ||
               (serverPortSpinner?.value as? Int) != settings.serverPort ||
               (maxHistorySpinner?.value as? Int) != settings.maxHistorySize ||
               (safetyModeComboBox?.selectedItem as? EvaluateExpressionSafetyMode ?: EvaluateExpressionSafetyMode.DEFAULT) != settings.evaluateExpressionSafetyMode ||
               getCustomRegexRulesFromTable() != settings.customEvaluateExpressionBlockRules ||
               disabledToolsFromTable(settings.disabledTools) != settings.disabledTools
    }

    @Throws(ConfigurationException::class)
    override fun apply() {
        val settings = McpSettings.getInstance()
        val oldPort = settings.serverPort
        val oldHost = settings.serverHost
        val newPort = serverPortSpinner?.value as? Int ?: McpConstants.getDefaultServerPort()
        val newHost = (serverHostComboBox?.selectedItem as? String)?.trim() ?: McpConstants.DEFAULT_SERVER_HOST
        val newSafetyMode = safetyModeComboBox?.selectedItem as? EvaluateExpressionSafetyMode
            ?: EvaluateExpressionSafetyMode.DEFAULT
        val newCustomRegexRules = getCustomRegexRulesFromTable()

        CustomEvaluateExpressionBlockRuleValidator.findValidationError(newCustomRegexRules)?.let { error ->
            throw ConfigurationException(error.message, "表达式拦截正则无效")
        }

        // Validate port availability before applying (only if port or host changed)
        if ((newPort != oldPort || newHost != oldHost) && !isPortAvailable(newPort, newHost)) {
            throw ConfigurationException(
                "端口 $newPort 在 $newHost 上已被占用，请更换其他端口或监听地址。",
                "端口不可用"
            )
        }

        val oldDisabled = settings.disabledTools
        val newDisabled = disabledToolsFromTable(oldDisabled)
        settings.disabledTools = newDisabled
        settings.serverPort = newPort
        settings.serverHost = newHost
        settings.maxHistorySize = (maxHistorySpinner?.value as? Int) ?: 1000
        settings.evaluateExpressionSafetyMode = newSafetyMode
        settings.customEvaluateExpressionBlockRules = newCustomRegexRules

        // Auto-restart server if port or host changed
        if (newPort != oldPort || newHost != oldHost) {
            ApplicationManager.getApplication().invokeLater {
                val result = McpServerService.getInstance().restartServer(newPort, newHost)
                when (result) {
                    is DebuggerHttpServer.StartResult.Success -> {
                        NotificationGroupManager.getInstance()
                            .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                            .createNotification(
                                "调试桥已重启",
                                "调试桥现已运行于 $newHost:$newPort",
                                NotificationType.INFORMATION
                            )
                            .notify(null)
                    }
                    is DebuggerHttpServer.StartResult.PortInUse -> {
                        // Validated before apply
                    }
                    is DebuggerHttpServer.StartResult.Error -> {
                        NotificationGroupManager.getInstance()
                            .getNotificationGroup(McpConstants.NOTIFICATION_GROUP_ID)
                            .createNotification(
                                "调试桥错误",
                                result.message,
                                NotificationType.ERROR
                            )
                            .notify(null)
                    }
                }
            }
        }
    }

    /**
     * Checks if a port is available for binding.
     * Returns true if we can bind to the port, false if it's in use.
     */
    private fun isPortAvailable(port: Int, host: String = McpSettings.getInstance().serverHost): Boolean {
        val settings = McpSettings.getInstance()
        val currentPort = settings.serverPort
        val currentHost = settings.serverHost
        if (port == currentPort && host == currentHost && McpServerService.getInstance().isServerRunning()) {
            return true
        }

        return try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(host, port))
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    override fun reset() {
        val settings = McpSettings.getInstance()
        serverHostComboBox?.selectedItem = settings.serverHost
        serverPortSpinner?.value = settings.serverPort
        maxHistorySpinner?.value = settings.maxHistorySize
        safetyModeComboBox?.selectedItem = settings.evaluateExpressionSafetyMode
        customRegexTableModel?.setItems(settings.customEvaluateExpressionBlockRules)
        toolTable?.stopEditing()
        toolTableModel?.items = toolNames.map { ToolRow(it, it !in settings.disabledTools) }
        updateSafetyModeExplanation()
    }

    override fun disposeUIResources() {
        toolTable = null
        toolTableModel = null
        mainPanel = null
        serverHostComboBox = null
        serverPortSpinner = null
        maxHistorySpinner = null
        safetyModeComboBox = null
        safetyModeExplanationLabel = null
        customRegexTable = null
        customRegexTableModel = null
    }

    private fun disabledToolsFromTable(previous: Set<String>): Set<String> {
        toolTable?.stopEditing()
        val rows = toolTableModel?.items ?: return previous
        return (previous - toolNames.toSet()) + rows.filterNot { it.enabled }.map { it.name }
    }

    private fun createCustomRegexColumns(): Array<ColumnInfo<CustomEvaluateExpressionBlockRule, *>> {
        return arrayOf(
            object : ColumnInfo<CustomEvaluateExpressionBlockRule, Boolean>("启用") {
                override fun valueOf(item: CustomEvaluateExpressionBlockRule): Boolean = item.enabled

                override fun isCellEditable(item: CustomEvaluateExpressionBlockRule): Boolean = true

                override fun setValue(item: CustomEvaluateExpressionBlockRule, value: Boolean?) {
                    item.enabled = value == true
                }

                override fun getColumnClass(): Class<*> = java.lang.Boolean::class.java

                override fun getPreferredStringValue(): String = "启用"
            },
            object : ColumnInfo<CustomEvaluateExpressionBlockRule, String>("正则表达式") {
                override fun valueOf(item: CustomEvaluateExpressionBlockRule): String = item.pattern

                override fun isCellEditable(item: CustomEvaluateExpressionBlockRule): Boolean = true

                override fun setValue(item: CustomEvaluateExpressionBlockRule, value: String?) {
                    item.pattern = value.orEmpty()
                }

                override fun getPreferredStringValue(): String = "com\\.company\\.SecretStore"
            },
            object : ColumnInfo<CustomEvaluateExpressionBlockRule, String>("拦截时显示的提示原因") {
                override fun valueOf(item: CustomEvaluateExpressionBlockRule): String = item.reason

                override fun isCellEditable(item: CustomEvaluateExpressionBlockRule): Boolean = true

                override fun setValue(item: CustomEvaluateExpressionBlockRule, value: String?) {
                    item.reason = value.orEmpty()
                }

                override fun getPreferredStringValue(): String = "内部安全策略"
            }
        )
    }

    private fun updateSafetyModeExplanation() {
        val mode = safetyModeComboBox?.selectedItem as? EvaluateExpressionSafetyMode
            ?: EvaluateExpressionSafetyMode.DEFAULT
        safetyModeExplanationLabel?.text = modeExplanationHtml(mode)
    }

    private fun addCustomRegexRule() {
        val table = customRegexTable ?: return
        val model = customRegexTableModel ?: return
        table.stopEditing()
        model.addRow(CustomEvaluateExpressionBlockRule())
        selectModelRow(model.rowCount - 1)
    }

    private fun removeSelectedCustomRegexRules() {
        val table = customRegexTable ?: return
        val model = customRegexTableModel ?: return
        table.stopEditing()
        table.selectedRows
            .map { table.convertRowIndexToModel(it) }
            .sortedDescending()
            .forEach { model.removeRow(it) }
    }

    private fun moveSelectedCustomRegexRule(direction: Int) {
        val table = customRegexTable ?: return
        val model = customRegexTableModel ?: return
        table.stopEditing()
        val row = table.selectedRow.takeIf { it >= 0 }?.let { table.convertRowIndexToModel(it) } ?: return
        val newRow = row + direction
        if (newRow !in 0 until model.rowCount) return
        model.exchangeRows(row, newRow)
        selectModelRow(newRow)
    }

    private fun selectModelRow(row: Int) {
        val table = customRegexTable ?: return
        val viewRow = table.convertRowIndexToView(row)
        if (viewRow >= 0) {
            table.selectionModel.setSelectionInterval(viewRow, viewRow)
        }
    }

    private fun getCustomRegexRulesFromTable(): MutableList<CustomEvaluateExpressionBlockRule> {
        customRegexTable?.stopEditing()
        return customRegexTableModel
            ?.items
            ?.map { it.copyForPersistence() }
            ?.filter { it.pattern.isNotBlank() || it.reason.isNotBlank() || it.enabled }
            ?.toMutableList()
            ?: mutableListOf()
    }

    companion object {
        private const val HTML_WIDTH = 620

        const val CUSTOM_REGEX_HELP_HTML =
            "<html><body width='$HTML_WIDTH'>" +
                "<b>附加拦截正则规则：</b>在移除注释与字符串字面量后进行匹配。" +
                "仅在「默认黑名单」与「只读模式」下生效，在「无限制」模式下不会生效。" +
                "自定义规则是在内置限制基础上追加，不会替换内置限制。" +
                "</body></html>"

        private const val RESTRICTED_CATEGORIES_HTML =
            "<html><body width='$HTML_WIDTH'>" +
                "<b>内置高风险拦截类别：</b>进程执行、JVM 终止、文件系统访问、" +
                "网络访问、反射/权限绕过、原生代码加载以及环境变量/系统属性访问。" +
                "</body></html>"

        fun modeExplanationHtml(mode: EvaluateExpressionSafetyMode): String {
            return "<html><body width='$HTML_WIDTH'><b>${mode}：</b>${mode.explanation}</body></html>"
        }
    }
}
