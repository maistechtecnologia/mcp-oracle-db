package dev.mesquita.oraclechat.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory

const val TOOL_WINDOW_ID = "Oracle Chat"

class OracleChatToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ChatPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        project.service<OracleChatProjectService>().panel = panel
    }
}

@Service(Service.Level.PROJECT)
class OracleChatProjectService {
    var panel: ChatPanel? = null

    /** Opens the tool window and puts [text] in the input box for the user to review and send. */
    fun ask(project: Project, text: String) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.activate { panel?.prefill(text) }
    }
}

/** Editor popup action: sends the selected SQL to the chat. */
class AskAboutSelectionAction : DumbAwareAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = e.getData(CommonDataKeys.EDITOR)?.selectionModel?.selectedText?.trim().orEmpty()
        if (selection.isEmpty()) return
        project.service<OracleChatProjectService>().ask(project, "Explain this SQL and check it against the database:\n\n```sql\n$selection\n```")
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible =
            e.project != null && e.getData(CommonDataKeys.EDITOR)?.selectionModel?.hasSelection() == true
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT
}
