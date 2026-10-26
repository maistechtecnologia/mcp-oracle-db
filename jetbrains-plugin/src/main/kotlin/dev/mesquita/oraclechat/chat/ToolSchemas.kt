package dev.mesquita.oraclechat.chat

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Tool
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import dev.mesquita.oraclechat.mcp.McpTool

/** Converts an MCP tool (JSON Schema input) into a Claude tool definition. */
internal fun McpTool.toClaudeTool(): Tool {
    val schema = (inputSchema.deepCopy<JsonNode>() as? ObjectNode) ?: JsonNodeFactory.instance.objectNode()
    val properties = schema.remove("properties") as? ObjectNode
    val required = schema.remove("required")?.map { it.asText() }
    schema.remove("type")
    schema.remove("\$schema")

    val schemaBuilder = Tool.InputSchema.builder()
    if (properties != null) {
        val props = Tool.InputSchema.Properties.builder()
        properties.properties().forEach { (key, value) -> props.putAdditionalProperty(key, JsonValue.fromJsonNode(value)) }
        schemaBuilder.properties(props.build())
    }
    if (required != null) schemaBuilder.required(required)
    schema.properties().forEach { (key, value) -> schemaBuilder.putAdditionalProperty(key, JsonValue.fromJsonNode(value)) }

    return Tool.builder()
        .name(name)
        .description(description)
        .inputSchema(schemaBuilder.build())
        .eagerInputStreaming(true)
        .build()
}
