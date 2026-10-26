package dev.mesquita.oraclechat

import com.anthropic.core.jsonMapper
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.mesquita.oraclechat.chat.toClaudeTool
import dev.mesquita.oraclechat.mcp.McpTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemasTest {
    private val mapper = ObjectMapper()

    @Test
    fun `converts an MCP input schema into a Claude tool`() {
        // Shape produced by the MCP TypeScript SDK for the 'query' tool.
        val schema = mapper.readTree(
            """
            {
              "${'$'}schema": "http://json-schema.org/draft-07/schema#",
              "type": "object",
              "properties": {
                "connection": { "type": "string", "enum": ["hml", "prod"], "description": "Connection to use" },
                "sql": { "type": "string" },
                "max_rows": { "type": "integer", "exclusiveMinimum": 0 }
              },
              "required": ["connection", "sql"],
              "additionalProperties": false
            }
            """
        )

        val tool = McpTool("query", "Execute a SELECT query", schema).toClaudeTool()
        val json = jsonMapper().valueToTree<JsonNode>(tool)

        assertEquals("query", json.path("name").asText())
        assertTrue(json.path("eager_input_streaming").asBoolean())
        val input = json.path("input_schema")
        assertEquals("object", input.path("type").asText())
        assertEquals(listOf("hml", "prod"), input.path("properties").path("connection").path("enum").map { it.asText() })
        assertEquals(listOf("connection", "sql"), input.path("required").map { it.asText() })
        assertFalse(input.path("additionalProperties").asBoolean(true))
        assertFalse(input.has("\$schema"))
    }

    @Test
    fun `handles tools without parameters`() {
        val tool = McpTool("list_connections", "", mapper.readTree("""{"type":"object","properties":{}}""")).toClaudeTool()
        val json = jsonMapper().valueToTree<JsonNode>(tool)
        assertEquals("object", json.path("input_schema").path("type").asText())
        assertEquals(0, json.path("input_schema").path("properties").size())
    }
}
