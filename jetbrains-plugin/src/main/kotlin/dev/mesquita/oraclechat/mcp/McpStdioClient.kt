package dev.mesquita.oraclechat.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.intellij.execution.configurations.GeneralCommandLine
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class McpException(message: String) : RuntimeException(message)

data class McpTool(val name: String, val description: String, val inputSchema: JsonNode)

data class McpToolResult(val text: String, val isError: Boolean)

/**
 * Minimal MCP client over stdio (newline-delimited JSON-RPC 2.0): initialize, tools/list and tools/call,
 * which is all the chat needs.
 */
class McpStdioClient(commandLine: GeneralCommandLine) : AutoCloseable {
    private val mapper = ObjectMapper()
    private val process: Process = commandLine.createProcess()
    private val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
    private val nextId = AtomicLong(1)
    private val stderrLines = ArrayDeque<String>()

    var instructions: String? = null
        private set

    var serverVersion: String? = null
        private set

    val isAlive: Boolean get() = process.isAlive

    init {
        thread(name = "oracle-chat-mcp-stdout", isDaemon = true) { readStdout() }
        thread(name = "oracle-chat-mcp-stderr", isDaemon = true) {
            process.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                synchronized(stderrLines) {
                    stderrLines.addLast(line)
                    if (stderrLines.size > STDERR_LINES_KEPT) stderrLines.removeFirst()
                }
            }
        }
    }

    fun initialize() {
        val result = request(
            "initialize",
            mapOf(
                "protocolVersion" to PROTOCOL_VERSION,
                "capabilities" to emptyMap<String, Any>(),
                "clientInfo" to mapOf("name" to "oracle-chat-jetbrains", "version" to CLIENT_VERSION),
            ),
            // The first `npx` run may need to download the package.
            Duration.ofMinutes(2),
        )
        instructions = result.path("instructions").takeIf { it.isTextual }?.asText()
        serverVersion = result.path("serverInfo").path("version").takeIf { it.isTextual }?.asText()
        send(mapOf("jsonrpc" to "2.0", "method" to "notifications/initialized"))
    }

    fun listTools(): List<McpTool> =
        request("tools/list", emptyMap<String, Any>(), Duration.ofSeconds(30))
            .path("tools")
            .map { McpTool(it.path("name").asText(), it.path("description").asText(""), it.path("inputSchema")) }

    fun callTool(name: String, arguments: JsonNode, timeout: Duration = Duration.ofMinutes(5)): McpToolResult {
        val result = request("tools/call", mapOf("name" to name, "arguments" to arguments), timeout)
        val text = result.path("content")
            .filter { it.path("type").asText() == "text" }
            .joinToString("\n") { it.path("text").asText() }
        return McpToolResult(text, result.path("isError").asBoolean(false))
    }

    fun stderrTail(): String = synchronized(stderrLines) { stderrLines.joinToString("\n") }

    override fun close() {
        runCatching { writer.close() }
        process.destroy()
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    private fun request(method: String, params: Any, timeout: Duration): JsonNode {
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<JsonNode>()
        pending[id] = future
        send(mapOf("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params))

        val response = try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            pending.remove(id)
            throw McpException("MCP request '$method' timed out after ${timeout.seconds}s")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

        response.get("error")?.let { throw McpException("MCP error in '$method': ${it.path("message").asText()}") }
        return response.path("result")
    }

    @Synchronized
    private fun send(message: Any) {
        if (!process.isAlive) throw McpException("MCP server is not running${exitDetails()}")
        writer.write(mapper.writeValueAsString(message))
        writer.write("\n")
        writer.flush()
    }

    private fun readStdout() {
        try {
            process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val message = runCatching { mapper.readTree(line) }.getOrNull() ?: return@forEachLine
                val id = message.get("id")
                when {
                    id != null && (message.has("result") || message.has("error")) ->
                        pending.remove(id.asLong())?.complete(message)
                    // Server-initiated request: answer pings, decline anything else.
                    id != null && message.has("method") -> answerServerRequest(id, message.path("method").asText())
                }
            }
        } finally {
            val error = McpException("MCP server stopped${exitDetails()}")
            pending.values.forEach { it.completeExceptionally(error) }
            pending.clear()
        }
    }

    private fun answerServerRequest(id: JsonNode, method: String) {
        val reply: Map<String, Any> = if (method == "ping") {
            mapOf("jsonrpc" to "2.0", "id" to id, "result" to emptyMap<String, Any>())
        } else {
            mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to -32601, "message" to "Method not supported: $method"))
        }
        runCatching { send(reply) }
    }

    private fun exitDetails(): String {
        val tail = stderrTail()
        val code = if (process.isAlive) "" else " (exit code ${process.exitValue()})"
        return if (tail.isBlank()) code else "$code:\n$tail"
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        const val CLIENT_VERSION = "0.1.0"
        private const val STDERR_LINES_KEPT = 50
    }
}
