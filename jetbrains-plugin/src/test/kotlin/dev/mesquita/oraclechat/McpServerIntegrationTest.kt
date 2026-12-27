package dev.mesquita.oraclechat

import com.fasterxml.jackson.databind.ObjectMapper
import dev.mesquita.oraclechat.mcp.ConnectionSpec
import dev.mesquita.oraclechat.mcp.McpServerLauncher
import dev.mesquita.oraclechat.mcp.ServerSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the real mcp-oracle-db server (../dist) against a live database. Skipped unless
 * ORACLE_TEST_CONNECTION_STRING, ORACLE_TEST_USER and ORACLE_TEST_PASSWORD are set, e.g. for
 * `docker run -p 1521:1521 -e ORACLE_PASSWORD=... -e APP_USER=APP -e APP_USER_PASSWORD=... gvenzl/oracle-free`.
 */
class McpServerIntegrationTest {
    private val mapper = ObjectMapper()
    private val server = File("../dist/index.js").absoluteFile

    private fun spec(vararg connections: ConnectionSpec): ServerSpec {
        val connectionString = System.getenv("ORACLE_TEST_CONNECTION_STRING")
        assumeTrue("ORACLE_TEST_* not set", connectionString != null && System.getenv("ORACLE_TEST_PASSWORD") != null)
        assumeTrue("server not built: run npm run build in the repo root", server.exists())
        return ServerSpec(listOf("node", server.path), maxRows = 5, connections = connections.toList())
    }

    private fun connection(name: String, mode: String) = ConnectionSpec(
        name = name,
        user = System.getenv("ORACLE_TEST_USER") ?: "",
        password = System.getenv("ORACLE_TEST_PASSWORD") ?: "",
        connectionString = System.getenv("ORACLE_TEST_CONNECTION_STRING") ?: "",
        mode = mode,
        description = "test $name",
    )

    @Test
    fun `lists tools and queries through two connections`() {
        McpServerLauncher.start(spec(connection("hml", "readwrite"), connection("prod", "readonly"))).use { client ->
            assertTrue(client.instructions.orEmpty().contains("hml: readwrite"))

            val tools = client.listTools().associateBy { it.name }
            assertTrue("query" in tools && "execute" in tools && "compare_schemas" in tools)
            val connectionEnum = tools.getValue("execute").inputSchema.path("properties").path("connection").path("enum")
            assertEquals(listOf("hml"), connectionEnum.map { it.asText() })

            val result = client.callTool("query", mapper.readTree("""{"connection":"prod","sql":"SELECT 1 AS one FROM dual"}"""))
            assertFalse(result.text, result.isError)
            val payload = mapper.readTree(result.text)
            assertEquals("prod", payload.path("connection").asText())
            assertEquals(1, payload.path("rows").path(0).path("ONE").asInt())
        }
    }

    @Test
    fun `returns tool errors without breaking the session`() {
        McpServerLauncher.start(spec(connection("hml", "readonly"))).use { client ->
            val blocked = client.callTool("query", mapper.readTree("""{"sql":"DELETE FROM dual"}"""))
            assertTrue(blocked.isError)

            val bad = client.callTool("query", mapper.readTree("""{"sql":"SELECT * FROM table_that_does_not_exist"}"""))
            assertTrue(bad.isError)
            assertTrue(bad.text, bad.text.contains("ORA-00942"))

            val ok = client.callTool("session_info", mapper.createObjectNode())
            assertFalse(ok.text, ok.isError)
        }
    }

    @Test
    fun `reports a wrong password as a tool error`() {
        val wrong = connection("hml", "readonly").copy(password = "definitely-wrong")
        McpServerLauncher.start(spec(wrong)).use { client ->
            val result = client.callTool("session_info", mapper.createObjectNode())
            assertTrue(result.isError)
            assertTrue(result.text, result.text.contains("ORA-01017"))
        }
    }
}
