package dev.mesquita.oraclechat

import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.xmlb.XmlSerializer
import dev.mesquita.oraclechat.settings.ConnectionEntry
import dev.mesquita.oraclechat.settings.OracleChatSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SettingsSerializationTest {
    @Test
    fun `connections survive a save and load`() {
        val state = OracleChatSettings.SettingsState().apply {
            model = "claude-sonnet-5-5"
            maxRows = 50
            connections = mutableListOf(
                ConnectionEntry().apply {
                    name = "hml"; user = "APP"; connectionString = "hml:1521/APP"; mode = ConnectionEntry.MODE_READWRITE
                },
                ConnectionEntry().apply {
                    name = "prod"; user = "APP_RO"; connectionString = "prod:1521/APP"; description = "Production"
                },
            )
        }

        val xml = XmlSerializer.serialize(state)
        assertFalse("passwords must never be serialized", JDOMUtil.writeElement(xml).contains("password", ignoreCase = true))

        val loaded = XmlSerializer.deserialize(xml, OracleChatSettings.SettingsState::class.java)
        assertEquals("claude-sonnet-5-5", loaded.model)
        assertEquals(50, loaded.maxRows)
        assertEquals(listOf("hml", "prod"), loaded.connections.map { it.name })
        assertEquals(ConnectionEntry.MODE_READWRITE, loaded.connections[0].mode)
        assertEquals(ConnectionEntry.MODE_READONLY, loaded.connections[1].mode)
        assertEquals("Production", loaded.connections[1].description)
    }
}
