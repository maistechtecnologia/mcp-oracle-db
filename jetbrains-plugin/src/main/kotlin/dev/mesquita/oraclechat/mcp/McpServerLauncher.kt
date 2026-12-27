package dev.mesquita.oraclechat.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.execution.ParametersListUtil
import dev.mesquita.oraclechat.settings.ConnectionEntry
import dev.mesquita.oraclechat.settings.OracleChatSecrets
import dev.mesquita.oraclechat.settings.OracleChatSettings
import java.io.File

data class ConnectionSpec(
    val name: String,
    val user: String,
    val password: String,
    val connectionString: String,
    val mode: String,
    val description: String?,
)

/** How to start the mcp-oracle-db server. [key] changes whenever a restart is needed. */
data class ServerSpec(val command: List<String>, val maxRows: Int, val connections: List<ConnectionSpec>) {
    val key: String get() = hashCode().toString()
}

object McpServerLauncher {
    private val mapper = ObjectMapper()

    /** Reads settings and secrets. Calls PasswordSafe, so run it off the EDT. */
    fun specFromSettings(): ServerSpec {
        val state = OracleChatSettings.getInstance().state
        val connections = state.connections.map { it.toSpec(OracleChatSecrets.connectionPassword(it.name.orEmpty()).orEmpty()) }
        return ServerSpec(parseCommand(state.serverCommand), state.maxRows, connections)
    }

    fun parseCommand(command: String?): List<String> =
        ParametersListUtil.parse(command?.takeIf { it.isNotBlank() } ?: OracleChatSettings.DEFAULT_SERVER_COMMAND)

    fun start(spec: ServerSpec): McpStdioClient {
        require(spec.connections.isNotEmpty()) { "No connections configured" }

        // Passwords go to the child process environment only; the config file references them by name.
        val env = mutableMapOf("ORACLE_MAX_ROWS" to spec.maxRows.toString())
        val connections = linkedMapOf<String, Any>()
        spec.connections.forEachIndexed { index, conn ->
            val passwordEnv = "ORACLE_CHAT_PASSWORD_$index"
            env[passwordEnv] = conn.password
            connections[conn.name] = buildMap {
                put("user", conn.user)
                put("passwordEnv", passwordEnv)
                put("connectionString", conn.connectionString)
                put("mode", conn.mode)
                conn.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
            }
        }

        val configFile = FileUtil.createTempFile("oracle-chat-connections", ".json", true)
        configFile.setReadable(false, false)
        configFile.setReadable(true, true)
        configFile.writeText(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(mapOf("connections" to connections)))
        env["ORACLE_CONFIG"] = configFile.absolutePath

        val commandLine = GeneralCommandLine(spec.command)
            .withEnvironment(env)
            // GUI apps on macOS don't inherit the shell PATH; CONSOLE makes `npx`/`node` resolvable.
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withWorkingDirectory(File(System.getProperty("user.home")).toPath())

        val client = try {
            McpStdioClient(commandLine)
        } catch (e: Exception) {
            throw McpException("Could not start '${spec.command.joinToString(" ")}': ${e.message}. Is Node.js installed?")
        }
        try {
            client.initialize()
            if (!isSupportedVersion(client.serverVersion)) throw McpException(outdatedMessage(spec, client.serverVersion))
        } catch (e: Exception) {
            client.close()
            // mcp-oracle-db 1.0.x exits at startup because it only reads ORACLE_USER/ORACLE_PASSWORD.
            if (e.message.orEmpty().contains("Missing required environment variables")) throw McpException(outdatedMessage(spec, "1.0.x"))
            throw e
        }
        return client
    }

    /** True for 1.1.0 and newer, which read ORACLE_CONFIG (multiple connections). */
    fun isSupportedVersion(version: String?): Boolean {
        val parts = version?.substringBefore('-')?.split('.')?.map { it.toIntOrNull() ?: return false } ?: return false
        val (major, minor) = (parts + listOf(0, 0)).take(2)
        return major > MIN_MAJOR || (major == MIN_MAJOR && minor >= MIN_MINOR)
    }

    private fun outdatedMessage(spec: ServerSpec, version: String?) =
        "The server started by '${spec.command.joinToString(" ")}' is mcp-oracle-db ${version ?: "(unknown version)"}, " +
            "but Oracle Chat needs $MIN_MAJOR.$MIN_MINOR.0 or newer. Set Settings | Tools | Oracle Chat | Command to " +
            "'${OracleChatSettings.DEFAULT_SERVER_COMMAND}', or to 'node /path/to/mcp-oracle-db/dist/index.js' for a local build."

    private const val MIN_MAJOR = 1
    private const val MIN_MINOR = 1

    private fun ConnectionEntry.toSpec(password: String) = ConnectionSpec(
        name = name.orEmpty(),
        user = user.orEmpty(),
        password = password,
        connectionString = connectionString.orEmpty(),
        mode = mode ?: ConnectionEntry.MODE_READONLY,
        description = description,
    )
}
