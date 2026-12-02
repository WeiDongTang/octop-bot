package io.github.alisonxx.octopbot.net

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

// Settings → Connections (mobile/PROTOCOL.md §E): the account's third-party connectors, as on the web's Connectors page.

/** One credential the add form asks for. [label] is null for the built-in kinds; the app names those itself. */
data class ConnectorField(
    val key: String,
    val label: String? = null,
    /** `text`, `url`, `password` or `tags` (comma-separated, sent as a string array). */
    val type: String = "text",
    val required: Boolean = true,
    val secret: Boolean = false,
    val placeholder: String? = null,
    val help: String? = null,
)

/** A catalog entry (`GET /api/connectors/catalog`). */
data class CatalogConnector(
    val kind: String,
    val name: String,
    val description: String,
    val authKind: String,
    val color: String?,
    val phase: String,
    val mcpMode: String?,
    val category: String,
    val guideUrl: String?,
    val authHint: String?,
    val oauthReady: Boolean,
    val credentialFields: List<ConnectorField>,
)

/** One of the user's connected accounts (`GET /api/connector-instances`). */
data class ConnectorInstance(
    val id: String,
    val kind: String,
    val displayName: String,
    val status: String,
    val defaultOpen: Boolean,
)

/** How a connector is added from the phone. */
sealed interface AddMethod {
    data object OAuth : AddMethod
    data class Form(val fields: List<ConnectorField>) : AddMethod
    /** Set up on the web or desktop app. */
    data object Web : AddMethod
}

/** The state line under a connected row. */
enum class ConnectorState { Available, Off, Attention }

/** The outcome of `GET /api/connectors/oauth/pending/{state_id}` once it is there. */
sealed interface OAuthOutcome {
    data class Ok(val credentials: JsonObject) : OAuthOutcome
    data class Failed(val message: String?) : OAuthOutcome
}

object ConnectorsProtocol {
    /** Kinds whose `api_key` form also takes an optional `client_id`. */
    private val CLIENT_ID_KINDS = setOf("tencent-ima", "tencent-lexiang")
    /** OAuth token fields copied into `credentials`, when present. */
    private val TOKEN_KEYS = listOf("access_token", "refresh_token", "expires_at", "oauth_client_id", "oauth_client_secret", "openid")
    const val POLL_INTERVAL_MS = 1_500L
    const val POLL_TIMEOUT_MS = 5 * 60_000L

    fun catalog(body: JsonElement): List<CatalogConnector> = body.asArray()?.objects().orEmpty().mapNotNull { row ->
        val kind = row.str("kind")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        CatalogConnector(
            kind = kind,
            name = row.str("name")?.takeIf { it.isNotBlank() } ?: kind,
            description = row.str("description").orEmpty(),
            authKind = row.str("auth_kind").orEmpty(),
            color = row.str("color"),
            phase = row.str("phase").orEmpty(),
            mcpMode = row.str("mcp_mode"),
            category = row.str("category").orEmpty(),
            guideUrl = row.str("guide_url")?.takeIf { it.isNotBlank() },
            authHint = row.str("auth_hint")?.takeIf { it.isNotBlank() },
            oauthReady = row.bool("oauth_ready") == true,
            credentialFields = row.arr("credential_fields")?.objects().orEmpty().mapNotNull { field ->
                val key = field.str("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val type = field.str("field_type") ?: "text"
                ConnectorField(
                    key = key,
                    label = field.str("label")?.takeIf { it.isNotBlank() } ?: key,
                    type = type,
                    required = field.bool("required") != false,
                    secret = field.bool("secret") == true || type == "password",
                    placeholder = field.str("placeholder")?.takeIf { it.isNotBlank() },
                    help = field.str("help")?.takeIf { it.isNotBlank() },
                )
            },
        )
    }

    /** The rows this user manages; custom MCP servers (`custom:…`) stay on the web. */
    fun instances(body: JsonElement): List<ConnectorInstance> = body.asArray()?.objects().orEmpty().mapNotNull { row ->
        val id = row.idString("instance_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (id.startsWith("custom:") || row.bool("can_manage") != true) return@mapNotNull null
        val kind = row.str("kind").orEmpty()
        ConnectorInstance(
            id = id,
            kind = kind,
            displayName = row.str("display_name")?.takeIf { it.isNotBlank() } ?: kind,
            status = row.str("status").orEmpty(),
            defaultOpen = row.bool("default_open") == true,
        )
    }

    fun state(instance: ConnectorInstance): ConnectorState = when {
        instance.status != "active" -> ConnectorState.Attention
        instance.defaultOpen -> ConnectorState.Available
        else -> ConnectorState.Off
    }

    fun method(entry: CatalogConnector): AddMethod {
        if (entry.kind.endsWith("-cli") || entry.mcpMode == "stdio") return AddMethod.Web
        return when (entry.authKind) {
            "oauth2" -> if (entry.oauthReady) AddMethod.OAuth else AddMethod.Web
            "personal_token" -> AddMethod.Form(listOf(ConnectorField("token", secret = true)))
            "api_key" -> AddMethod.Form(
                listOfNotNull(
                    ConnectorField("api_key", secret = true),
                    ConnectorField("client_id", required = false).takeIf { entry.kind in CLIENT_ID_KINDS },
                ),
            )
            "imap_app_password" -> AddMethod.Form(listOf(ConnectorField("email"), ConnectorField("password", secret = true)))
            "custom_fields" -> if (entry.credentialFields.isEmpty()) AddMethod.Web else AddMethod.Form(entry.credentialFields)
            else -> AddMethod.Web
        }
    }

    /** The bundled logo's drawable name for a kind (`connector_<kind>`, `-` → `_`). */
    fun logoName(kind: String): String = "connector_" + kind.lowercase().replace('-', '_').replace(' ', '_')

    /** The bundled logo's drawable id, or 0 when the kind has none. */
    @android.annotation.SuppressLint("DiscouragedApi")
    fun logoResource(context: android.content.Context, kind: String): Int =
        context.resources.getIdentifier(logoName(kind), "drawable", context.packageName)

    /** Available catalog entries not connected yet, grouped by category in catalog order. */
    fun addable(catalog: List<CatalogConnector>, connected: List<ConnectorInstance>): List<Pair<String, List<CatalogConnector>>> {
        val have = connected.map { it.kind }.toSet()
        val available = catalog.filter { it.phase == "available" }
        // Categories keep their catalog position even after their first kinds are connected.
        return available.map { it.category }.distinct().mapNotNull { category ->
            available.filter { it.category == category && it.kind !in have }.takeIf { it.isNotEmpty() }?.let { category to it }
        }
    }

    /** Every required field has a value (after trimming; a tags field needs at least one tag). */
    fun complete(fields: List<ConnectorField>, values: Map<String, String>): Boolean =
        fields.filter { it.required }.all { field -> field.key in credentials(listOf(field), values) }

    /** Trimmed form values, empty ones left out; `tags` become a string array. */
    fun credentials(fields: List<ConnectorField>, values: Map<String, String>): JsonObject = buildJsonObject {
        for (field in fields) {
            val value = values[field.key]?.trim().orEmpty()
            if (field.type == "tags") {
                val tags = value.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                if (tags.isNotEmpty()) put(field.key, JsonArray(tags.map(::JsonPrimitive)))
            } else if (value.isNotEmpty()) {
                put(field.key, value)
            }
        }
    }

    /** OAuth `tokens` → `credentials`: only the known fields that are present. */
    fun oauthCredentials(tokens: JsonObject?): JsonObject = buildJsonObject {
        for (key in TOKEN_KEYS) {
            val value = tokens?.get(key) ?: continue
            if (value is JsonNull || (value is JsonPrimitive && value.isString && value.content.isBlank())) continue
            put(key, value)
        }
    }

    fun oauthOutcome(body: JsonElement): OAuthOutcome {
        val row = body.asObject() ?: return OAuthOutcome.Failed(null)
        return if ((row.str("status") ?: "ok") == "ok") {
            OAuthOutcome.Ok(oauthCredentials(row.obj("tokens")))
        } else {
            OAuthOutcome.Failed(row.str("message")?.takeIf { it.isNotBlank() })
        }
    }

    fun createBody(kind: String, displayName: String, credentials: JsonObject): JsonObject = buildJsonObject {
        put("kind", kind)
        put("display_name", displayName)
        put("credentials", credentials)
        put("default_open", true)
    }

    fun oauthStartBody(kind: String): JsonObject = buildJsonObject {
        putJsonObject("target") {
            put("type", "catalog")
            put("kind", kind)
        }
    }

    /** `#0052d9` → 0xFF0052D9; null for anything else. */
    fun argb(color: String?): Long? {
        val hex = color?.trim()?.removePrefix("#") ?: return null
        val rgb = when (hex.length) {
            6 -> hex
            3 -> hex.map { "$it$it" }.joinToString("")
            else -> return null
        }
        return rgb.toLongOrNull(16)?.let { 0xFF000000L or it }
    }

    /** The first character of the name, for the row's square. */
    fun initial(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        return trimmed.substring(0, trimmed.offsetByCodePoints(0, 1)).uppercase()
    }

    /**
     * Polls [fetch] every [interval] ms until it has an outcome (null = not yet), or until [deadline] (read before every
     * wait, so it can move closer) passes; then null. Cancelling the coroutine stops it.
     */
    suspend fun poll(
        fetch: suspend () -> OAuthOutcome?,
        deadline: () -> Long,
        now: () -> Long,
        interval: Long = POLL_INTERVAL_MS,
    ): OAuthOutcome? {
        while (true) {
            fetch()?.let { return it }
            if (now() + interval > deadline()) return null
            delay(interval)
        }
    }
}

/** The connector endpoints of a signed-in server (self-hosted or Octop Bot cloud). */
class ServerConnectors(private val server: ServerBackend) {
    /** The web app's Connectors page, for kinds the phone can't set up. */
    val webPage: String get() = server.baseUrl.trimEnd('/') + "/connectors"

    suspend fun catalog(): List<CatalogConnector> = ConnectorsProtocol.catalog(server.call("GET", "/api/connectors/catalog"))

    suspend fun instances(): List<ConnectorInstance> = ConnectorsProtocol.instances(server.call("GET", INSTANCES))

    suspend fun create(kind: String, displayName: String, credentials: JsonObject) {
        server.call("POST", INSTANCES, ConnectorsProtocol.createBody(kind, displayName, credentials))
    }

    suspend fun setDefaultOpen(id: String, open: Boolean) {
        server.call("PATCH", instance(id), buildJsonObject { put("default_open", open) })
    }

    suspend fun updateCredentials(id: String, credentials: JsonObject) {
        server.call("PATCH", instance(id), buildJsonObject { put("credentials", credentials) })
    }

    /** `{ok, error?}`: the error text when the server could not reach the service. */
    suspend fun test(id: String): Pair<Boolean, String?> {
        val body = server.call("POST", instance(id) + "/test").asObject()
        return (body?.bool("ok") == true) to body?.str("error")?.takeIf { it.isNotBlank() }
    }

    suspend fun delete(id: String) {
        server.call("DELETE", instance(id))
    }

    /** `{authorize_url, state_id}`. */
    suspend fun startOAuth(kind: String): Pair<String, String> {
        val body = server.call("POST", "/api/connectors/oauth/start", ConnectorsProtocol.oauthStartBody(kind)).asObject()
        val url = body?.str("authorize_url")?.takeIf { it.isNotBlank() } ?: throw ApiException.badResponse()
        val state = body.str("state_id")?.takeIf { it.isNotBlank() } ?: throw ApiException.badResponse()
        return url to state
    }

    /** null until the browser sign-in has come back to the server (404). */
    suspend fun oauthPending(stateId: String): OAuthOutcome? = try {
        ConnectorsProtocol.oauthOutcome(server.call("GET", "/api/connectors/oauth/pending/" + escape(stateId)))
    } catch (error: ApiException) {
        if (error.status == 404) null else throw error
    }

    private fun instance(id: String) = "$INSTANCES/" + escape(id)

    private fun escape(id: String) = URLEncoder.encode(id, "UTF-8").replace("+", "%20")

    private companion object {
        const val INSTANCES = "/api/connector-instances"
    }
}
