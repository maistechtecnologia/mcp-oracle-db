package dev.mesquita.oraclechat

import dev.mesquita.oraclechat.mcp.ConnectionSpec
import dev.mesquita.oraclechat.mcp.McpException
import dev.mesquita.oraclechat.mcp.McpServerLauncher
import dev.mesquita.oraclechat.mcp.ServerSpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerVersionTest {
    @Test
    fun `accepts 1_1 and newer only`() {
        assertTrue(McpServerLauncher.isSupportedVersion("1.1.0"))
        assertTrue(McpServerLauncher.isSupportedVersion("1.12.3"))
        assertTrue(McpServerLauncher.isSupportedVersion("2.0.0-beta.1"))
        assertFalse(McpServerLauncher.isSupportedVersion("1.0.0"))
        assertFalse(McpServerLauncher.isSupportedVersion("0.9"))
        assertFalse(McpServerLauncher.isSupportedVersion(null))
        assertFalse(McpServerLauncher.isSupportedVersion("dev"))
    }

    @Test
    fun `explains an outdated server that exits at startup`() {
        // Same failure as mcp-oracle-db 1.0.0 when started with ORACLE_CONFIG only.
        val oldServer = listOf(
            "node", "-e",
            "console.error('Fatal error: Error: Missing required environment variables: ORACLE_USER, ORACLE_PASSWORD'); process.exit(1)",
        )
        val spec = ServerSpec(oldServer, 10, listOf(ConnectionSpec("hml", "u", "p", "h:1521/s", "readonly", null)))

        val error = assertThrows(McpException::class.java) { McpServerLauncher.start(spec) }
        assertTrue(error.message, error.message!!.contains("needs 1.1.0 or newer"))
    }
}
