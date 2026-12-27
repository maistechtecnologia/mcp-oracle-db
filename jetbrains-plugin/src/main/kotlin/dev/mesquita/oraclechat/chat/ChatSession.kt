package dev.mesquita.oraclechat.chat

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.http.StreamResponse
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.helpers.MessageAccumulator
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.RawMessageStreamEvent
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.ThinkingConfigAdaptive
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.fasterxml.jackson.databind.JsonNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.thisLogger
import dev.mesquita.oraclechat.mcp.McpServerLauncher
import dev.mesquita.oraclechat.mcp.McpStdioClient
import dev.mesquita.oraclechat.mcp.McpTool
import dev.mesquita.oraclechat.mcp.McpToolResult
import dev.mesquita.oraclechat.settings.OracleChatSecrets
import dev.mesquita.oraclechat.settings.OracleChatSettings

/** Message shown to the user as-is (configuration problems, API errors). */
class UserFacingException(message: String) : RuntimeException(message)

/**
 * One chat conversation: keeps the message history, the mcp-oracle-db process, and runs the
 * Claude tool-use loop. [send] blocks, so call it from a background thread.
 */
class ChatSession(private val listener: Listener) : Disposable {

    interface Listener {
        /** A new assistant response starts (one per model call). */
        fun onAssistantStart()
        fun onTextDelta(text: String)
        /** Progress notes the model writes between tool calls. */
        fun onProgressDelta(text: String)
        fun onToolCall(id: String, name: String, input: JsonNode)
        fun onToolResult(id: String, result: McpToolResult)
        fun onNotice(message: String, isError: Boolean)
        /** Asks the user to approve a write; called from a background thread and must block until answered. */
        fun confirmWrite(toolName: String, input: JsonNode): Boolean
    }

    private val history = mutableListOf<MessageParam>()

    private var mcp: McpStdioClient? = null
    private var mcpKey: String? = null
    private var tools: List<Tool> = emptyList()
    private var serverInstructions: String? = null

    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    @Volatile private var cancelled = false
    @Volatile private var activeStream: StreamResponse<RawMessageStreamEvent>? = null

    fun cancel() {
        cancelled = true
        activeStream?.close()
    }

    @Synchronized
    fun reset() {
        history.clear()
    }

    @Synchronized
    fun send(userText: String) {
        cancelled = false
        // Roll back a failed or cancelled turn so the history never ends with an unanswered tool_use.
        val checkpoint = history.size
        try {
            val settings = OracleChatSettings.getInstance().state
            val anthropic = anthropicClient()
            ensureServer()
            history += MessageParam.ofUser(userText)
            runLoop(anthropic, settings)
        } catch (e: CancelledException) {
            rollback(checkpoint)
            listener.onNotice("Stopped.", isError = false)
        } catch (e: Exception) {
            rollback(checkpoint)
            if (cancelled) {
                listener.onNotice("Stopped.", isError = false)
            } else {
                thisLogger().info("Oracle Chat request failed", e)
                listener.onNotice(describe(e), isError = true)
            }
        } finally {
            activeStream = null
        }
    }

    override fun dispose() {
        cancel()
        stopServer()
        client?.close()
        client = null
    }

    private fun runLoop(anthropic: AnthropicClient, settings: OracleChatSettings.SettingsState) {
        val model = settings.model ?: OracleChatSettings.DEFAULT_MODEL
        repeat(MAX_MODEL_CALLS) {
            checkCancelled()
            listener.onAssistantStart()
            val message = streamResponse(anthropic, buildParams(model, settings))
            history += message.toParam()

            when (message.stopReason().orElse(null)) {
                StopReason.TOOL_USE -> history += runTools(message)
                StopReason.PAUSE_TURN -> Unit
                StopReason.MAX_TOKENS -> {
                    // A cut-off tool call must still get a result, or the next request is invalid.
                    toolResultsFor(message, "Not executed: the response hit the output token limit.")?.let { history += it }
                    listener.onNotice("The response was cut off by the output token limit.", isError = true)
                    return
                }
                StopReason.REFUSAL -> {
                    listener.onNotice("The model declined this request.", isError = true)
                    return
                }
                else -> return
            }
        }
        listener.onNotice("Stopped after $MAX_MODEL_CALLS model calls in one turn.", isError = true)
    }

    private fun buildParams(model: String, settings: OracleChatSettings.SettingsState): MessageCreateParams {
        val betas = mutableListOf<String>()
        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .system(systemPrompt())
            .messages(history)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(settings.effort ?: OracleChatSettings.DEFAULT_EFFORT)).build())
            .cacheControl(CacheControlEphemeral.builder().build())
        tools.forEach { builder.addTool(it) }

        if (model in PROGRESS_UPDATE_MODELS) {
            // Shows the model's short progress notes between tool calls instead of a silent pause.
            builder.thinking(ThinkingConfigAdaptive.builder().display(ThinkingConfigAdaptive.Display.of("updates")).build())
            betas += BETA_THINKING_UPDATES
        }
        if (model in SERVER_FALLBACK_MODELS) {
            // On a safety refusal the API retries on a fallback model chosen by refusal category.
            builder.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            betas += BETA_SERVER_FALLBACK
        }
        if (betas.isNotEmpty()) builder.putAdditionalHeader("anthropic-beta", betas.joinToString(","))
        return builder.build()
    }

    private fun streamResponse(anthropic: AnthropicClient, params: MessageCreateParams): Message {
        val accumulator = MessageAccumulator.create()
        anthropic.messages().createStreaming(params).use { stream ->
            activeStream = stream
            stream.stream().forEach { event ->
                checkCancelled()
                accumulator.accumulate(event)
                event.contentBlockDelta().ifPresent { delta ->
                    delta.delta().text().ifPresent { listener.onTextDelta(it.text()) }
                    delta.delta().thinking().ifPresent { listener.onProgressDelta(it.thinking()) }
                }
            }
        }
        activeStream = null
        return accumulator.message()
    }

    private fun runTools(message: Message): MessageParam {
        val results = message.content().mapNotNull { it.toolUse().orElse(null) }.map { use ->
            checkCancelled()
            val input = runCatching { use._input().convert(JsonNode::class.java) }.getOrNull()
            if (input == null || !input.isObject) {
                return@map toolResult(use.id(), "Invalid tool input: expected a JSON object.", isError = true)
            }
            listener.onToolCall(use.id(), use.name(), input)

            val result = if (use.name() in WRITE_TOOLS && !listener.confirmWrite(use.name(), input)) {
                McpToolResult("The user declined to run this statement.", isError = true)
            } else {
                callTool(use.name(), input)
            }
            listener.onToolResult(use.id(), result)
            toolResult(use.id(), truncate(result.text), result.isError)
        }
        return MessageParam.ofUserOfContentBlockParams(results)
    }

    private fun callTool(name: String, input: JsonNode): McpToolResult {
        val server = mcp ?: return McpToolResult("MCP server is not running.", isError = true)
        return try {
            server.callTool(name, input)
        } catch (e: Exception) {
            McpToolResult("Tool call failed: ${e.message}", isError = true)
        }
    }

    private fun toolResultsFor(message: Message, text: String): MessageParam? {
        val uses = message.content().mapNotNull { it.toolUse().orElse(null) }
        if (uses.isEmpty()) return null
        return MessageParam.ofUserOfContentBlockParams(uses.map { toolResult(it.id(), text, isError = true) })
    }

    private fun toolResult(id: String, text: String, isError: Boolean): ContentBlockParam =
        ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder().toolUseId(id).content(text.ifEmpty { "(empty result)" }).isError(isError).build()
        )

    private fun ensureServer() {
        val spec = McpServerLauncher.specFromSettings()
        if (spec.connections.isEmpty()) {
            throw UserFacingException("No Oracle connections configured. Add one in Settings | Tools | Oracle Chat.")
        }
        val current = mcp
        if (current != null && current.isAlive && mcpKey == spec.key) return

        stopServer()
        val started = McpServerLauncher.start(spec)
        mcp = started
        mcpKey = spec.key
        serverInstructions = started.instructions
        tools = started.listTools().map { it.toClaudeTool() }
    }

    private fun stopServer() {
        mcp?.close()
        mcp = null
        mcpKey = null
    }

    private fun anthropicClient(): AnthropicClient {
        val apiKey = OracleChatSecrets.apiKey()
            ?: throw UserFacingException("Set your Anthropic API key in Settings | Tools | Oracle Chat.")
        client?.let { if (clientKey == apiKey) return it }
        client?.close()
        return AnthropicOkHttpClient.builder().apiKey(apiKey).build().also {
            client = it
            clientKey = apiKey
        }
    }

    private fun systemPrompt(): String = buildString {
        append(SYSTEM_PROMPT)
        serverInstructions?.takeIf { it.isNotBlank() }?.let {
            append("\n\n<database_server_notes>\n").append(it).append("\n</database_server_notes>")
        }
    }

    private fun rollback(checkpoint: Int) {
        while (history.size > checkpoint) history.removeAt(history.size - 1)
    }

    private fun checkCancelled() {
        if (cancelled) throw CancelledException()
    }

    private fun describe(e: Exception): String = when (e) {
        is UserFacingException -> e.message.orEmpty()
        is AnthropicServiceException -> when (e.statusCode()) {
            401 -> "The Anthropic API key was rejected. Check it in Settings | Tools | Oracle Chat."
            429 -> "Rate limited by the Anthropic API. Try again in a moment."
            529 -> "The Anthropic API is overloaded. Try again in a moment."
            else -> "Anthropic API error ${e.statusCode()}: ${e.message}"
        }
        is AnthropicIoException -> "Could not reach the Anthropic API: ${e.message}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun truncate(text: String): String =
        if (text.length <= MAX_TOOL_RESULT_CHARS) text
        else text.take(MAX_TOOL_RESULT_CHARS) + "\n...[truncated: ${text.length - MAX_TOOL_RESULT_CHARS} more characters. Narrow the query.]"

    private class CancelledException : RuntimeException()

    companion object {
        private const val MAX_TOKENS = 64_000L
        private const val MAX_MODEL_CALLS = 25
        private const val MAX_TOOL_RESULT_CHARS = 60_000

        private const val BETA_THINKING_UPDATES = "thinking-display-updates-2026-08-18"
        private const val BETA_SERVER_FALLBACK = "server-side-fallback-2026-07-01"
        private val PROGRESS_UPDATE_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-fable-5-1")
        private val SERVER_FALLBACK_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-fable-5-1")

        val WRITE_TOOLS = setOf("execute", "ddl")

        private val SYSTEM_PROMPT = """
            You are Oracle Chat, an assistant inside a JetBrains IDE (IntelliJ IDEA or DataGrip) with tools that read and, when allowed, change Oracle databases.

            - Answer from the real database: explore with list_tables, describe_table and search_objects before writing a query, instead of guessing table or column names.
            - Several connections may exist (for example hml and prod). Say which connection every result came from. If the user did not say which database they mean and it matters, ask.
            - Use execute or ddl only when the user asked for a change. The IDE shows each write statement to the user for approval before it runs; if they decline, do not retry it.
            - Put SQL in ```sql fenced code blocks so the user can insert it into their editor.
            - Present results compactly: a markdown table for rows, a short summary for large results. Do not paste raw JSON.
            - Reply in the language the user writes in.
        """.trimIndent()
    }
}
