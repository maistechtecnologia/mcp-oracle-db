package dev.mesquita.oraclechat.settings

import com.fasterxml.jackson.databind.ObjectMapper
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.mesquita.oraclechat.mcp.ConnectionSpec
import dev.mesquita.oraclechat.mcp.McpServerLauncher
import dev.mesquita.oraclechat.mcp.ServerSpec
import javax.swing.JComponent

class ConnectionDialog(private val original: ConnectionRow?, private val takenNames: Set<String>) : DialogWrapper(true) {
    private val nameField = JBTextField(original?.name.orEmpty())
    private val userField = JBTextField(original?.user.orEmpty())
    private val passwordField = JBPasswordField().apply {
        original?.password?.let { text = it }
    }
    @Volatile private var storedPasswordMissing = false
    private val connectionStringField = JBTextField(original?.connectionString.orEmpty()).apply {
        emptyText.text = "host:1521/service or TNS alias"
    }
    private val modeCombo = ComboBox(arrayOf(ConnectionEntry.MODE_READONLY, ConnectionEntry.MODE_READWRITE)).apply {
        item = original?.mode ?: ConnectionEntry.MODE_READONLY
    }
    private val descriptionField = JBTextField(original?.description.orEmpty()).apply {
        emptyText.text = "e.g. Production - read only"
    }

    init {
        title = if (original == null) "Add Oracle Connection" else "Edit Oracle Connection"
        init()
        loadStoredPassword()
    }

    /** Shows the saved password (masked) so it is visible that it was stored; PasswordSafe is read off the EDT. */
    private fun loadStoredPassword() {
        val savedName = original?.originalName ?: return
        if (original.password != null) return
        passwordField.emptyText.text = "Loading..."
        ApplicationManager.getApplication().executeOnPooledThread {
            val stored = OracleChatSecrets.connectionPassword(savedName)
            ApplicationManager.getApplication().invokeLater({
                if (stored.isNullOrEmpty()) {
                    storedPasswordMissing = true
                    passwordField.emptyText.text = "No password saved - enter it"
                } else if (passwordField.password.isEmpty()) {
                    passwordField.text = stored
                }
            }, ModalityState.any())
        }
    }

    override fun createCenterPanel(): JComponent = panel {
        row("Name:") { cell(nameField).align(AlignX.FILL).comment("Short id the assistant uses, e.g. hml or prod") }
        row("User:") { cell(userField).align(AlignX.FILL) }
        row("Password:") { cell(passwordField).align(AlignX.FILL) }
        row("Connection string:") { cell(connectionStringField).align(AlignX.FILL) }
        row("Mode:") { cell(modeCombo).comment("readwrite enables INSERT/UPDATE/DELETE/DDL; each write still asks for confirmation") }
        row("Description:") { cell(descriptionField).align(AlignX.FILL) }
        row { button("Test Connection") { testConnection() } }
    }

    override fun getPreferredFocusedComponent(): JComponent = nameField

    override fun doValidate(): ValidationInfo? {
        val name = nameField.text.trim()
        return when {
            !NAME_PATTERN.matches(name) -> ValidationInfo("Start with a letter; use letters, digits, '_' or '-' (max 32)", nameField)
            name in takenNames -> ValidationInfo("A connection with this name already exists", nameField)
            userField.text.isBlank() -> ValidationInfo("User is required", userField)
            connectionStringField.text.isBlank() -> ValidationInfo("Connection string is required", connectionStringField)
            (original?.originalName == null || storedPasswordMissing) && passwordField.password.isEmpty() ->
                ValidationInfo("Password is required", passwordField)
            else -> null
        }
    }

    fun result() = ConnectionRow(
        name = nameField.text.trim(),
        user = userField.text.trim(),
        connectionString = connectionStringField.text.trim(),
        mode = modeCombo.item,
        description = descriptionField.text.trim(),
        password = String(passwordField.password).takeIf { it.isNotEmpty() } ?: original?.password,
        originalName = original?.originalName,
    )

    private fun testConnection() {
        doValidate()?.let {
            Messages.showErrorDialog(contentPanel, it.message, "Test Connection")
            return
        }
        val row = result()
        val outcome = try {
            runTest(row)
        } catch (e: Exception) {
            Messages.showErrorDialog(contentPanel, e.message ?: e.javaClass.simpleName, "Test Connection Failed")
            return
        }

        val info = runCatching { ObjectMapper().readTree(outcome) }.getOrNull()
        val summary = info?.let {
            val session = it.path("session")
            "Connected as ${session.path("SESSION_USER").asText()} to ${session.path("DB_NAME").asText()} " +
                "(Oracle ${it.path("dbVersion").asText()})"
        } ?: outcome
        Messages.showInfoMessage(contentPanel, summary, "Test Connection")
    }

    private fun runTest(row: ConnectionRow): String =
        ProgressManager.getInstance().runProcessWithProgressSynchronously(ThrowableComputable<String, Exception> {
            val password = row.password ?: row.originalName?.let { OracleChatSecrets.connectionPassword(it) }.orEmpty()
            val spec = ServerSpec(
                OracleChatConfigurable.serverCommand(),
                maxRows = 1,
                connections = listOf(ConnectionSpec(row.name, row.user, password, row.connectionString, row.mode, null)),
            )
            McpServerLauncher.start(spec).use { client ->
                val result = client.callTool("session_info", ObjectMapper().createObjectNode())
                if (result.isError) throw IllegalStateException(result.text)
                result.text
            }
        }, "Connecting to ${row.name}...", true, null)

    override fun doOKAction() {
        if (doValidate() == null) super.doOKAction()
    }

    companion object {
        private val NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_-]{0,31}$")
    }
}
