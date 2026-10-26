package dev.mesquita.oraclechat.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBIntSpinner
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.ListTableModel
import dev.mesquita.oraclechat.mcp.McpServerLauncher
import javax.swing.JComponent

/** Editable copy of a connection. [password] is null when unchanged; [originalName] tracks renames. */
data class ConnectionRow(
    var name: String = "",
    var user: String = "",
    var connectionString: String = "",
    var mode: String = ConnectionEntry.MODE_READONLY,
    var description: String = "",
    var password: String? = null,
    val originalName: String? = null,
)

class OracleChatConfigurable : Configurable {
    private val apiKeyField = JBPasswordField()
    private val modelCombo = ComboBox(OracleChatSettings.MODELS.toTypedArray()).apply { isEditable = true }
    private val effortCombo = ComboBox(OracleChatSettings.EFFORTS.toTypedArray())
    private val serverCommandField = JBTextField()
    private val maxRowsSpinner = JBIntSpinner(OracleChatSettings.DEFAULT_MAX_ROWS, 1, 100_000)

    private val tableModel = ListTableModel<ConnectionRow>(
        column("Name") { it.name },
        column("Mode") { it.mode },
        column("User") { it.user },
        column("Connection string") { it.connectionString },
        column("Description") { it.description },
    )
    private val table = TableView(tableModel)
    private var loadedApiKey: String? = null

    override fun getDisplayName() = "Oracle Chat"

    override fun createComponent(): JComponent {
        val connectionsPanel = ToolbarDecorator.createDecorator(table)
            .setAddAction { ConnectionDialog(null, existingNames(null)).takeIf { it.showAndGet() }?.let { tableModel.addRow(it.result()) } }
            .setEditAction { editSelected() }
            .setRemoveAction { table.selectedObject?.let { tableModel.removeRow(tableModel.indexOf(it)) } }
            .createPanel()

        return panel {
            group("Claude") {
                row("Anthropic API key:") { cell(apiKeyField).align(AlignX.FILL).comment("Stored in the IDE password safe.") }
                row("Model:") { cell(modelCombo) }
                row("Effort:") { cell(effortCombo).comment("Higher effort reasons more and costs more per answer.") }
            }
            group("Database Server") {
                row("Command:") {
                    cell(serverCommandField).align(AlignX.FILL)
                        .comment("How to start mcp-oracle-db. Requires Node.js 18+. For a local build: <code>node /path/to/mcp-oracle-db/dist/index.js</code>")
                }
                row("Max rows per query:") { cell(maxRowsSpinner) }
            }
            group("Connections") {
                row {
                    cell(connectionsPanel).align(AlignX.FILL).align(AlignY.FILL)
                        .comment("Passwords are stored in the IDE password safe. Use a read-only database user for production.")
                }.resizableRow()
            }.resizableRow()
        }
    }

    override fun isModified(): Boolean {
        val state = OracleChatSettings.getInstance().state
        return String(apiKeyField.password) != loadedApiKey.orEmpty() ||
            modelCombo.item != state.model ||
            effortCombo.item != state.effort ||
            serverCommandField.text != state.serverCommand ||
            maxRowsSpinner.number != state.maxRows ||
            tableModel.items != rowsFromState()
    }

    override fun apply() {
        val state = OracleChatSettings.getInstance().state
        val apiKey = String(apiKeyField.password).trim()
        if (apiKey != loadedApiKey.orEmpty()) {
            OracleChatSecrets.setApiKey(apiKey)
            loadedApiKey = apiKey
        }
        state.model = (modelCombo.item ?: OracleChatSettings.DEFAULT_MODEL).trim()
        state.effort = effortCombo.item
        state.serverCommand = serverCommandField.text.trim()
        state.maxRows = maxRowsSpinner.number

        val rows = tableModel.items
        val kept = rows.map { it.name }.toSet()
        state.connections.mapNotNull { it.name }.filter { it !in kept }.forEach { OracleChatSecrets.setConnectionPassword(it, null) }
        rows.forEach { row ->
            val password = row.password
                ?: row.originalName?.takeIf { it != row.name }?.let { OracleChatSecrets.connectionPassword(it) }
            if (password != null) OracleChatSecrets.setConnectionPassword(row.name, password)
            if (row.originalName != null && row.originalName != row.name && row.originalName !in kept) {
                OracleChatSecrets.setConnectionPassword(row.originalName, null)
            }
        }
        state.connections = rows.map { row ->
            ConnectionEntry().apply {
                name = row.name
                user = row.user
                connectionString = row.connectionString
                mode = row.mode
                description = row.description.ifBlank { null }
            }
        }.toMutableList()
        state.intIncrementModificationCount()
        tableModel.items = rowsFromState()
    }

    override fun reset() {
        val state = OracleChatSettings.getInstance().state
        loadedApiKey = OracleChatSecrets.apiKey()
        apiKeyField.text = loadedApiKey.orEmpty()
        modelCombo.item = state.model
        effortCombo.item = state.effort
        serverCommandField.text = state.serverCommand
        maxRowsSpinner.number = state.maxRows
        tableModel.items = rowsFromState()
    }

    private fun editSelected() {
        val row = table.selectedObject ?: return
        val dialog = ConnectionDialog(row, existingNames(row))
        if (dialog.showAndGet()) {
            val index = tableModel.indexOf(row)
            tableModel.removeRow(index)
            tableModel.insertRow(index, dialog.result())
        }
    }

    private fun existingNames(except: ConnectionRow?) = tableModel.items.filter { it !== except }.map { it.name }.toSet()

    private fun rowsFromState(): List<ConnectionRow> =
        OracleChatSettings.getInstance().state.connections.map {
            ConnectionRow(
                name = it.name.orEmpty(),
                user = it.user.orEmpty(),
                connectionString = it.connectionString.orEmpty(),
                mode = it.mode ?: ConnectionEntry.MODE_READONLY,
                description = it.description.orEmpty(),
                originalName = it.name,
            )
        }

    private fun column(title: String, value: (ConnectionRow) -> String) = object : ColumnInfo<ConnectionRow, String>(title) {
        override fun valueOf(item: ConnectionRow) = value(item)
    }

    companion object {
        /** Command used by "Test connection"; resolved the same way as the chat's server. */
        fun serverCommand(): List<String> = McpServerLauncher.parseCommand(OracleChatSettings.getInstance().state.serverCommand)
    }
}
