package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.ui

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.ServerStatusListener
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandEntry
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandFilter
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandHistoryListener
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandHistoryService
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.history.CommandStatus
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server.McpServerService
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.settings.McpSettingsConfigurable
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.messages.MessageBusConnection
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.*

private fun CommandStatus.displayLabel(): String = when (this) {
    CommandStatus.SUCCESS -> "成功"
    CommandStatus.ERROR -> "失败"
    CommandStatus.PENDING -> "执行中"
}

class McpToolWindowPanel(
    private val project: Project
) : JBPanel<McpToolWindowPanel>(BorderLayout()), Disposable, CommandHistoryListener, ServerStatusListener {

    private val serverStatusPanel: ServerStatusPanel
    private val filterToolbar: FilterToolbar
    private val historyListModel = DefaultListModel<CommandEntry>()
    private val historyList: JBList<CommandEntry>
    private val detailsArea: JBTextArea
    private val historyService: CommandHistoryService
    private var currentFilter = CommandFilter()
    private val messageBusConnection: MessageBusConnection

    init {
        // Subscribe to server status changes
        messageBusConnection = ApplicationManager.getApplication().messageBus.connect(this)
        messageBusConnection.subscribe(McpConstants.SERVER_STATUS_TOPIC, this)

        val headerPanel = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }

        serverStatusPanel = ServerStatusPanel(project)
        headerPanel.add(serverStatusPanel)

        filterToolbar = FilterToolbar { filter ->
            currentFilter = filter
            refreshHistory()
        }
        headerPanel.add(filterToolbar)

        add(headerPanel, BorderLayout.NORTH)

        historyList = JBList(historyListModel).apply {
            cellRenderer = CommandListCellRenderer()
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            addListSelectionListener { e ->
                if (!e.valueIsAdjusting) {
                    selectedValue?.let { showCommandDetails(it) }
                }
            }
        }

        detailsArea = JBTextArea().apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            border = JBUI.Borders.empty(8)
        }

        val splitter = JBSplitter(true, 0.6f).apply {
            firstComponent = JBScrollPane(historyList)
            secondComponent = JBScrollPane(detailsArea)
        }

        add(splitter, BorderLayout.CENTER)

        historyService = CommandHistoryService.getInstance(project)
        historyService.addListener(this)
        refreshHistory()
    }

    fun refresh() {
        serverStatusPanel.refresh()
        refreshHistory()
    }

    private fun refreshHistory() {
        historyListModel.clear()
        val entries = if (currentFilter.isEmpty()) {
            historyService.entries
        } else {
            historyService.getFilteredHistory(currentFilter)
        }
        entries.forEach { historyListModel.addElement(it) }
    }

    private fun showCommandDetails(entry: CommandEntry) {
        val sb = StringBuilder()
        sb.appendLine("工具: ${entry.toolName}")
        sb.appendLine("状态: ${entry.status.displayLabel()}")
        sb.appendLine("时间: ${entry.timestamp}")
        entry.durationMs?.let { sb.appendLine("耗时: ${it}ms") }
        sb.appendLine()
        sb.appendLine("参数:")
        sb.appendLine(entry.parameters.toString())
        sb.appendLine()

        if (entry.error != null) {
            sb.appendLine("错误:")
            sb.appendLine(entry.error)
            sb.appendLine()
        }

        if (entry.result != null) {
            sb.appendLine("结果:")
            sb.appendLine(entry.result)
        }

        if (entry.error == null && entry.result == null && entry.status == CommandStatus.ERROR) {
            sb.appendLine("错误: （无详细信息）")
        }

        entry.affectedFiles?.let { files ->
            if (files.isNotEmpty()) {
                sb.appendLine()
                sb.appendLine("影响的文件:")
                files.forEach { sb.appendLine("  - $it") }
            }
        }

        detailsArea.text = sb.toString()
        detailsArea.caretPosition = 0
    }

    override fun onCommandAdded(entry: CommandEntry) {
        historyListModel.add(0, entry)
        historyList.selectedIndex = 0
    }

    override fun onCommandUpdated(entry: CommandEntry) {
        val index = (0 until historyListModel.size).firstOrNull {
            historyListModel.getElementAt(it).id == entry.id
        }
        index?.let {
            historyListModel.setElementAt(entry, it)
            if (historyList.selectedIndex == it) {
                showCommandDetails(entry)
            }
        }
    }

    override fun onHistoryCleared() {
        historyListModel.clear()
        detailsArea.text = ""
    }

    override fun serverStatusChanged() {
        // Refresh UI when server status changes (e.g., after port change)
        serverStatusPanel.refresh()
    }

    override fun dispose() {
        historyService.removeListener(this)
    }
}

class ServerStatusPanel(private val project: Project) : JBPanel<ServerStatusPanel>(BorderLayout()) {

    private val statusLabel: JBLabel
    private val urlLabel: JBLabel
    private val projectLabel: JBLabel
    private val settingsLink: JBLabel

    init {
        border = JBUI.Borders.empty(8)

        val leftPanel = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, 8, 0))

        statusLabel = JBLabel().apply {
            icon = null
            font = font.deriveFont(Font.BOLD)
        }

        urlLabel = JBLabel().apply {
            foreground = JBColor.BLUE
        }

        projectLabel = JBLabel()

        settingsLink = JBLabel("打开设置").apply {
            foreground = JBColor.BLUE
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            isVisible = false
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    ShowSettingsUtil.getInstance()
                        .showSettingsDialog(project, McpSettingsConfigurable::class.java)
                }
                override fun mouseEntered(e: MouseEvent) {
                    text = "<html><u>打开设置</u></html>"
                }
                override fun mouseExited(e: MouseEvent) {
                    text = "打开设置"
                }
            })
        }

        leftPanel.add(statusLabel)
        leftPanel.add(urlLabel)
        leftPanel.add(settingsLink)
        leftPanel.add(projectLabel)

        add(leftPanel, BorderLayout.WEST)

        refresh()
    }

    fun refresh() {
        try {
            // serviceIfCreated: opening the tool window must never construct the service —
            // startup drives the server lifecycle, the panel only reports on it.
            val mcpService = ApplicationManager.getApplication().serviceIfCreated<McpServerService>()
            val error = mcpService?.getServerError()

            if (mcpService == null) {
                statusLabel.text = "调试桥已停止"
                statusLabel.foreground = JBColor.GRAY
                urlLabel.text = ""
                settingsLink.isVisible = true
                projectLabel.text = ""
            } else if (error != null) {
                statusLabel.text = "调试桥异常"
                statusLabel.foreground = JBColor.RED
                urlLabel.text = error.message
                urlLabel.foreground = JBColor.RED
                settingsLink.isVisible = true
                projectLabel.text = ""
            } else if (mcpService.isServerRunning()) {
                val url = mcpService.getServerUrl()
                statusLabel.text = "调试桥运行中"
                statusLabel.foreground = JBColor(0x59A869, 0x59A869)
                urlLabel.text = url ?: ""
                urlLabel.foreground = JBColor.BLUE
                settingsLink.isVisible = false
                projectLabel.text = "| 当前项目: ${project.name}"
            } else {
                statusLabel.text = "调试桥已停止"
                statusLabel.foreground = JBColor.GRAY
                urlLabel.text = ""
                settingsLink.isVisible = true
                projectLabel.text = ""
            }
        } catch (e: Exception) {
            statusLabel.text = "调试桥异常"
            statusLabel.foreground = JBColor.RED
            urlLabel.text = e.message ?: ""
            urlLabel.foreground = JBColor.RED
            settingsLink.isVisible = true
            projectLabel.text = ""
        }
    }
}

class CommandListCellRenderer : ListCellRenderer<CommandEntry> {

    private val panel = JPanel(BorderLayout())
    private val timestampLabel = JBLabel()
    private val toolNameLabel = JBLabel()
    private val statusLabel = JBLabel()

    private val formatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    init {
        panel.border = JBUI.Borders.empty(4, 8)

        val leftPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        leftPanel.isOpaque = false
        leftPanel.add(timestampLabel)
        leftPanel.add(toolNameLabel)

        panel.add(leftPanel, BorderLayout.WEST)
        panel.add(statusLabel, BorderLayout.EAST)
    }

    override fun getListCellRendererComponent(
        list: JList<out CommandEntry>,
        value: CommandEntry,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        timestampLabel.text = value.timestamp.atZone(ZoneId.systemDefault()).format(formatter)
        timestampLabel.foreground = JBColor.GRAY

        toolNameLabel.text = value.toolName
        toolNameLabel.font = toolNameLabel.font.deriveFont(Font.BOLD)

        statusLabel.text = value.status.displayLabel()
        statusLabel.foreground = when (value.status) {
            CommandStatus.SUCCESS -> JBColor(0x59A869, 0x59A869)
            CommandStatus.ERROR -> JBColor(0xE05555, 0xE05555)
            CommandStatus.PENDING -> JBColor(0xD9A343, 0xD9A343)
        }

        panel.background = if (isSelected) {
            list.selectionBackground
        } else {
            list.background
        }

        toolNameLabel.foreground = if (isSelected) list.selectionForeground else list.foreground

        return panel
    }
}

class FilterToolbar(
    private val onFilterChanged: (CommandFilter) -> Unit
) : JBPanel<FilterToolbar>(FlowLayout(FlowLayout.LEFT, 8, 4)) {

    private companion object {
        const val ALL_TOOLS_LABEL = "全部"
    }

    private data class StatusFilterOption(
        val status: CommandStatus?,
        val label: String
    ) {
        override fun toString(): String = label
    }

    private val toolNameComboBox: JComboBox<String>
    private val statusComboBox: JComboBox<StatusFilterOption>
    private val searchField: SearchTextField

    init {
        border = JBUI.Borders.empty(4, 8)

        add(JBLabel("工具:"))
        toolNameComboBox = JComboBox(getToolNames()).apply {
            addActionListener { notifyFilterChanged() }
        }
        add(toolNameComboBox)

        add(JBLabel("状态:"))
        statusComboBox = JComboBox(
            arrayOf(
                StatusFilterOption(null, "全部"),
                StatusFilterOption(CommandStatus.SUCCESS, "成功"),
                StatusFilterOption(CommandStatus.ERROR, "失败"),
                StatusFilterOption(CommandStatus.PENDING, "执行中")
            )
        ).apply {
            addActionListener { notifyFilterChanged() }
        }
        add(statusComboBox)

        add(JBLabel("搜索:"))
        searchField = SearchTextField().apply {
            textEditor.columns = 15
            addDocumentListener(object : com.intellij.ui.DocumentAdapter() {
                override fun textChanged(e: javax.swing.event.DocumentEvent) {
                    notifyFilterChanged()
                }
            })
        }
        add(searchField)
    }

    private fun getToolNames(): Array<String> {
        // serviceIfCreated so that opening the tool window never constructs the service;
        // before startup finishes the filter simply offers "All".
        val toolNames = ApplicationManager.getApplication().serviceIfCreated<McpServerService>()
            ?.getToolRegistry()?.getAllTools()?.map { it.name }
            .orEmpty()
        return (listOf(ALL_TOOLS_LABEL) + toolNames).toTypedArray()
    }

    private fun notifyFilterChanged() {
        val toolName = toolNameComboBox.selectedItem as? String
        val statusOption = statusComboBox.selectedItem as? StatusFilterOption
        val searchText = searchField.text.takeIf { it.isNotBlank() }

        val filter = CommandFilter(
            toolName = if (toolName == null || toolName == ALL_TOOLS_LABEL) null else toolName,
            status = statusOption?.status,
            searchText = searchText
        )
        onFilterChanged(filter)
    }
}
