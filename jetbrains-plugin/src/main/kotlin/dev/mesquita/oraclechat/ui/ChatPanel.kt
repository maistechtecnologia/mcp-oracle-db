package dev.mesquita.oraclechat.ui

import com.fasterxml.jackson.databind.JsonNode
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.mesquita.oraclechat.chat.ChatSession
import dev.mesquita.oraclechat.mcp.McpToolResult
import dev.mesquita.oraclechat.settings.OracleChatConfigurable
import dev.mesquita.oraclechat.settings.OracleChatSettings
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

class ChatPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {
    private val messages = MessagesPanel()
    private val scroll = JBScrollPane(messages).apply {
        border = JBUI.Borders.empty()
        verticalScrollBar.unitIncrement = JBUI.scale(16)
    }
    private val input = JBTextArea(3, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = "Ask about your Oracle databases (Enter to send, Shift+Enter for a new line)"
    }
    private val sendButton = JButton("Send")

    private val session = ChatSession(SessionListener())
    @Volatile private var running = false

    // State of the response being streamed; touched only on the EDT.
    private var assistantView: MarkdownView? = null
    private val assistantText = StringBuilder()
    private var progressLabel: JBLabel? = null
    private val progressText = StringBuilder()
    private val toolViews = mutableMapOf<String, ToolCallView>()
    private var renderScheduled = false

    init {
        Disposer.register(this, session)
        add(createToolbar(), BorderLayout.NORTH)
        add(scroll, BorderLayout.CENTER)
        add(createInputPanel(), BorderLayout.SOUTH)
        showWelcome()
    }

    fun prefill(text: String) {
        input.text = text
        input.requestFocusInWindow()
        input.caretPosition = input.text.length
    }

    override fun dispose() = Unit

    private fun createToolbar(): JComponent {
        val group = DefaultActionGroup(
            object : DumbAwareAction("New Chat", "Start a new conversation", AllIcons.General.Add) {
                override fun actionPerformed(e: AnActionEvent) = newChat()
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = !running }
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            },
            object : DumbAwareAction("Settings", "Oracle Chat settings", AllIcons.General.Settings) {
                override fun actionPerformed(e: AnActionEvent) =
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, OracleChatConfigurable::class.java)
            },
        )
        val toolbar = ActionManager.getInstance().createActionToolbar("OracleChat", group, true)
        toolbar.targetComponent = this
        return toolbar.component
    }

    private fun createInputPanel(): JComponent {
        input.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "oracle-chat-send")
        input.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK), "insert-break")
        input.actionMap.put("oracle-chat-send", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = submit()
        })
        sendButton.addActionListener { if (running) session.cancel() else submit() }

        return JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(6))
            add(JBScrollPane(input).apply { preferredSize = Dimension(0, JBUI.scale(70)) }, BorderLayout.CENTER)
            add(sendButton, BorderLayout.EAST)
        }
    }

    private fun submit() {
        val text = input.text.trim()
        if (text.isEmpty() || running) return
        input.text = ""
        if (messages.componentCount == 1 && messages.getComponent(0) is WelcomeView) messages.removeAll()
        addBubble(userView(text))
        setRunning(true)
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                session.send(text)
            } finally {
                onEdt { finishResponse(); setRunning(false) }
            }
        }
    }

    private fun newChat() {
        session.reset()
        messages.removeAll()
        toolViews.clear()
        showWelcome()
    }

    private fun setRunning(value: Boolean) {
        running = value
        sendButton.text = if (value) "Stop" else "Send"
        sendButton.icon = if (value) AnimatedIcon.Default.INSTANCE else null
    }

    private fun showWelcome() {
        val connections = OracleChatSettings.getInstance().state.connections
        messages.add(WelcomeView(connections.mapNotNull { c -> c.name?.let { "$it (${c.mode})" } }))
        messages.revalidate()
        messages.repaint()
    }

    private fun finishResponse() {
        renderAssistant()
        // Responses that only called tools have no text; drop their empty view.
        assistantView?.let { if (assistantText.isBlank()) messages.remove(it) }
        assistantView = null
        assistantText.setLength(0)
        progressLabel?.let { if (progressText.isBlank()) messages.remove(it) }
        progressLabel = null
        progressText.setLength(0)
    }

    private fun renderAssistant() {
        renderScheduled = false
        val view = assistantView ?: return
        view.setMarkdown(assistantText.toString())
        messages.revalidate()
        scrollToBottom()
    }

    private fun addBubble(component: JComponent) {
        messages.add(component)
        messages.revalidate()
        scrollToBottom()
    }

    private fun scrollToBottom() = SwingUtilities.invokeLater {
        messages.scrollRectToVisible(Rectangle(0, messages.height - 1, 1, 1))
    }

    private fun userView(text: String): JComponent = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = USER_BUBBLE
        border = JBUI.Borders.empty(6, 8)
        add(MarkdownView(::onCodeAction).apply { setMarkdown(text) }, BorderLayout.CENTER)
    }

    private fun onCodeAction(action: String, code: String) {
        when (action) {
            "copy" -> CopyPasteManager.getInstance().setContents(StringSelection(code))
            "insert" -> insertIntoEditor(code)
        }
    }

    private fun insertIntoEditor(code: String) {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        if (editor == null) {
            notify("Open an SQL console or file to insert the query into.", NotificationType.WARNING)
            return
        }
        WriteCommandAction.runWriteCommandAction(project, "Insert SQL from Oracle Chat", null, {
            val caret = editor.caretModel.primaryCaret
            val start = if (caret.hasSelection()) caret.selectionStart else caret.offset
            val end = if (caret.hasSelection()) caret.selectionEnd else caret.offset
            editor.document.replaceString(start, end, code)
            caret.removeSelection()
            caret.moveToOffset(start + code.length)
        })
    }

    private fun notify(message: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("Oracle Chat").createNotification(message, type).notify(project)
    }

    private fun onEdt(block: () -> Unit) = ApplicationManager.getApplication().invokeLater(block, ModalityState.any())

    private inner class SessionListener : ChatSession.Listener {
        override fun onAssistantStart() = onEdt {
            finishResponse()
            val view = MarkdownView(::onCodeAction)
            assistantView = view
            val label = JBLabel().apply {
                foreground = UIUtil.getContextHelpForeground()
                icon = AnimatedIcon.Default.INSTANCE
                text = "Thinking..."
            }
            progressLabel = label
            addBubble(label)
            addBubble(view)
        }

        override fun onTextDelta(text: String) = onEdt {
            progressLabel?.icon = null
            assistantText.append(text)
            if (!renderScheduled) {
                renderScheduled = true
                // Coalesce re-renders while tokens stream in.
                ApplicationManager.getApplication().invokeLater({ renderAssistant() }, ModalityState.any())
            }
        }

        override fun onProgressDelta(text: String) = onEdt {
            progressText.append(text)
            progressLabel?.text = "<html><i>${progressText.toString().trim().takeLast(300).escapeHtml()}</i></html>"
        }

        override fun onToolCall(id: String, name: String, input: JsonNode) = onEdt {
            progressLabel?.icon = null
            val view = ToolCallView(name, input)
            toolViews[id] = view
            addBubble(view)
        }

        override fun onToolResult(id: String, result: McpToolResult) = onEdt {
            toolViews[id]?.setResult(result)
        }

        override fun onNotice(message: String, isError: Boolean) = onEdt {
            addBubble(JBLabel(message).apply {
                foreground = if (isError) JBColor.RED else UIUtil.getContextHelpForeground()
                icon = if (isError) AllIcons.General.Error else AllIcons.General.Information
            })
        }

        override fun confirmWrite(toolName: String, input: JsonNode): Boolean {
            val connection = input.path("connection").asText("(default)")
            val sql = input.path("sql").asText()
            val production = PRODUCTION_HINT.containsMatchIn(connection)
            var approved = false
            ApplicationManager.getApplication().invokeAndWait({
                approved = Messages.showOkCancelDialog(
                    project,
                    "Connection: $connection\n\n$sql",
                    if (production) "Run on PRODUCTION ($connection)?" else "Run $toolName on $connection?",
                    "Run",
                    "Cancel",
                    if (production) Messages.getErrorIcon() else Messages.getWarningIcon(),
                ) == Messages.OK
            }, ModalityState.any())
            return approved
        }
    }

    /** Collapsible line showing a tool call; click to see its arguments and result. */
    private class ToolCallView(name: String, input: JsonNode) : JPanel(VerticalLayout(JBUI.scale(2))) {
        private val header = JBLabel()
        private val details = JBTextArea().apply {
            isEditable = false
            lineWrap = true
            font = JBUI.Fonts.create("JetBrains Mono", JBUI.Fonts.smallFont().size)
            border = JBUI.Borders.empty(4)
            isVisible = false
        }
        private val title: String
        private val arguments: String

        init {
            isOpaque = false
            val connection = input.path("connection").asText("").takeIf { it.isNotEmpty() }
            title = listOfNotNull(name, connection).joinToString(" · ")
            arguments = input.path("sql").asText("").ifEmpty { input.toPrettyString() }
            header.text = title
            header.icon = AnimatedIcon.Default.INSTANCE
            header.foreground = UIUtil.getContextHelpForeground()
            header.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            header.toolTipText = "Show details"
            header.addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    details.isVisible = !details.isVisible
                    revalidate()
                }
            })
            details.text = arguments
            add(header)
            add(details)
        }

        fun setResult(result: McpToolResult) {
            header.icon = if (result.isError) AllIcons.General.Error else AllIcons.General.InspectionsOK
            details.text = "$arguments\n\n── result ──\n${result.text.take(20_000)}"
        }
    }

    private class WelcomeView(connections: List<String>) : JBLabel() {
        init {
            verticalAlignment = SwingConstants.TOP
            foreground = UIUtil.getContextHelpForeground()
            text = if (connections.isEmpty()) {
                "<html>No Oracle connections yet.<br>Add one in <b>Settings | Tools | Oracle Chat</b>.</html>"
            } else {
                "<html>Connected databases: <b>${connections.joinToString(", ").escapeHtml()}</b><br><br>" +
                    "Try: <i>which tables store customer data?</i> or <i>compare the APP schema between hml and prod</i></html>"
            }
        }
    }

    /** Column that tracks the viewport width so long text wraps instead of scrolling sideways. */
    private class MessagesPanel : JPanel(VerticalLayout(JBUI.scale(8))), Scrollable {
        init {
            border = JBUI.Borders.empty(8)
        }

        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = JBUI.scale(16)
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = visibleRect.height
        override fun getScrollableTracksViewportWidth() = true
        override fun getScrollableTracksViewportHeight() = false
    }

    companion object {
        private val PRODUCTION_HINT = Regex("pro?d", RegexOption.IGNORE_CASE)
        private val USER_BUBBLE = JBColor(0xEEF3FA, 0x2E3440)

        private fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
