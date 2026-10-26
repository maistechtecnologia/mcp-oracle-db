package dev.mesquita.oraclechat.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.Tag

class ConnectionEntry : BaseState() {
    var name by string()
    var user by string()
    var connectionString by string()
    var mode by string(MODE_READONLY)
    var description by string()

    companion object {
        const val MODE_READONLY = "readonly"
        const val MODE_READWRITE = "readwrite"
    }
}

/** Non-secret settings. Passwords and the API key live in [OracleChatSecrets]. */
@Service(Service.Level.APP)
@State(name = "OracleChatSettings", storages = [Storage("oracle-chat.xml")])
class OracleChatSettings : SimplePersistentStateComponent<OracleChatSettings.SettingsState>(SettingsState()) {

    class SettingsState : BaseState() {
        var model by string(DEFAULT_MODEL)
        var effort by string(DEFAULT_EFFORT)
        var serverCommand by string(DEFAULT_SERVER_COMMAND)
        var maxRows by property(DEFAULT_MAX_ROWS)

        @get:Tag("connections")
        var connections by list<ConnectionEntry>()
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val DEFAULT_EFFORT = "medium"
        const val DEFAULT_SERVER_COMMAND = "npx -y mcp-oracle-db@^1.1.0"
        const val DEFAULT_MAX_ROWS = 200

        val MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")
        val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")

        fun getInstance(): OracleChatSettings = service()
    }
}

object OracleChatSecrets {
    private const val API_KEY = "anthropic-api-key"

    private fun attributes(key: String) = CredentialAttributes(generateServiceName("Oracle Chat", key))

    private fun connectionKey(name: String) = "connection:$name"

    fun apiKey(): String? = PasswordSafe.instance.getPassword(attributes(API_KEY))?.takeIf { it.isNotBlank() }

    fun setApiKey(value: String?) = PasswordSafe.instance.setPassword(attributes(API_KEY), value?.takeIf { it.isNotBlank() })

    fun connectionPassword(name: String): String? = PasswordSafe.instance.getPassword(attributes(connectionKey(name)))

    fun setConnectionPassword(name: String, value: String?) =
        PasswordSafe.instance.setPassword(attributes(connectionKey(name)), value?.takeIf { it.isNotEmpty() })
}
