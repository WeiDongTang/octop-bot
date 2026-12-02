package io.github.alisonxx.octopbot.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectorsTest {
    private fun parse(text: String) = Http.parse(text)

    private val catalogBody = parse(
        """
        [
          {"kind":"tencent-docs","name":"腾讯文档","description":"Docs","auth_kind":"personal_token","color":"#0052d9",
           "phase":"available","mcp_mode":"remote","category":"office","guide_url":"https://docs.qq.com/open/auth/mcp.html",
           "auth_hint":"Copy the token","oauth_ready":false,"credential_fields":[]},
          {"kind":"tencent-ima","name":"IMA","description":"","auth_kind":"api_key","color":"#123456","phase":"available",
           "mcp_mode":"gateway","category":"knowledge","guide_url":null,"auth_hint":null,"oauth_ready":false,"credential_fields":[]},
          {"kind":"qq-mail","name":"QQ Mail","auth_kind":"imap_app_password","phase":"available","category":"productivity"},
          {"kind":"notion","name":"Notion","auth_kind":"oauth2","phase":"available","category":"knowledge","oauth_ready":true},
          {"kind":"dida365","name":"Dida","auth_kind":"oauth2","phase":"available","category":"productivity","oauth_ready":false},
          {"kind":"feishu-cli","name":"Feishu","auth_kind":"api_key","phase":"available","category":"office"},
          {"kind":"yuque-mcp","name":"Yuque","auth_kind":"personal_token","phase":"available","category":"knowledge","mcp_mode":"stdio"},
          {"kind":"qcc","name":"QCC","auth_kind":"auth_code","phase":"available","category":"professional"},
          {"kind":"x-creds","name":"X","auth_kind":"api_credentials","phase":"available","category":"professional"},
          {"kind":"gitea","name":"Gitea","auth_kind":"custom_fields","phase":"available","category":"professional",
           "credential_fields":[
             {"key":"base_url","label":"Instance URL","field_type":"url","required":true,"placeholder":"https://gitea.example.com","secret":false},
             {"key":"token","label":"Token","field_type":"password","required":true,"secret":false},
             {"key":"repos","label":"Repos","field_type":"tags","required":false,"secret":false}
           ]},
          {"kind":"soon","name":"Soon","auth_kind":"api_key","phase":"coming_soon","category":"office"},
          {"name":"no kind"}
        ]
        """,
    )

    private val catalog = ConnectorsProtocol.catalog(catalogBody)
    private fun entry(kind: String) = catalog.first { it.kind == kind }

    @Test
    fun parsesCatalogEntries() {
        assertEquals(11, catalog.size)
        val docs = entry("tencent-docs")
        assertEquals("腾讯文档", docs.name)
        assertEquals("personal_token", docs.authKind)
        assertEquals("#0052d9", docs.color)
        assertEquals("https://docs.qq.com/open/auth/mcp.html", docs.guideUrl)
        assertEquals("Copy the token", docs.authHint)
        assertNull(entry("tencent-ima").guideUrl)
        assertTrue(entry("notion").oauthReady)
        val gitea = entry("gitea").credentialFields
        assertEquals(listOf("base_url", "token", "repos"), gitea.map { it.key })
        assertTrue(gitea[1].secret) // field_type password counts as secret
        assertFalse(gitea[2].required)
        assertEquals("tags", gitea[2].type)
    }

    @Test
    fun instancesKeepManageableNonCustomRows() {
        val rows = ConnectorsProtocol.instances(
            parse(
                """
                [
                  {"instance_id":"c1","kind":"notion","display_name":"Notion","status":"active","default_open":true,"can_manage":true},
                  {"instance_id":"c2","kind":"github","display_name":"GitHub","status":"error","default_open":true,"can_manage":true},
                  {"instance_id":"c3","kind":"qq-mail","display_name":"Mail","status":"active","default_open":false,"can_manage":true},
                  {"instance_id":"custom:abc","kind":"custom_mcp","display_name":"Mine","status":"active","can_manage":true},
                  {"instance_id":"c4","kind":"notion","display_name":"Shared","status":"active","can_manage":false}
                ]
                """,
            ),
        )
        assertEquals(listOf("c1", "c2", "c3"), rows.map { it.id })
        assertEquals(ConnectorState.Available, ConnectorsProtocol.state(rows[0]))
        assertEquals(ConnectorState.Attention, ConnectorsProtocol.state(rows[1]))
        assertEquals(ConnectorState.Off, ConnectorsProtocol.state(rows[2]))
    }

    @Test
    fun addMethodsFollowTheSpec() {
        assertEquals(AddMethod.OAuth, ConnectorsProtocol.method(entry("notion")))
        listOf("dida365", "feishu-cli", "yuque-mcp", "qcc", "x-creds").forEach {
            assertEquals(it, AddMethod.Web, ConnectorsProtocol.method(entry(it)))
        }
        val token = ConnectorsProtocol.method(entry("tencent-docs")) as AddMethod.Form
        assertEquals(listOf("token"), token.fields.map { it.key })
        assertTrue(token.fields.single().secret)
        val ima = ConnectorsProtocol.method(entry("tencent-ima")) as AddMethod.Form
        assertEquals(listOf("api_key", "client_id"), ima.fields.map { it.key })
        assertFalse(ima.fields[1].required)
        assertFalse(ima.fields[1].secret)
        val mail = ConnectorsProtocol.method(entry("qq-mail")) as AddMethod.Form
        assertEquals(listOf("email" to false, "password" to true), mail.fields.map { it.key to it.secret })
        val gitea = ConnectorsProtocol.method(entry("gitea")) as AddMethod.Form
        assertEquals(entry("gitea").credentialFields, gitea.fields)
        // A plain api_key kind has no client_id.
        val plain = ConnectorsProtocol.catalog(parse("""[{"kind":"qq-music","auth_kind":"api_key","phase":"available"}]""")).single()
        assertEquals(listOf("api_key"), (ConnectorsProtocol.method(plain) as AddMethod.Form).fields.map { it.key })
    }

    @Test
    fun addableSkipsConnectedAndUnavailableAndGroupsInCatalogOrder() {
        val connected = listOf(ConnectorInstance("c1", "notion", "Notion", "active", true))
        val groups = ConnectorsProtocol.addable(catalog, connected)
        assertEquals(listOf("office", "knowledge", "productivity", "professional"), groups.map { it.first })
        assertEquals(listOf("tencent-docs", "feishu-cli"), groups[0].second.map { it.kind })
        assertEquals(listOf("tencent-ima", "yuque-mcp"), groups[1].second.map { it.kind })
        assertFalse(groups.flatMap { it.second }.any { it.kind == "soon" || it.kind == "notion" })
        // Connecting a category's first kind keeps the category where the catalog puts it.
        val docs = listOf(ConnectorInstance("c2", "tencent-docs", "Docs", "active", true))
        assertEquals("office", ConnectorsProtocol.addable(catalog, docs).first().first)
        assertEquals("connector_tencent_docs", ConnectorsProtocol.logoName("tencent-docs"))
        assertEquals("connector_baidu_map", ConnectorsProtocol.logoName("baidu_map"))
    }

    @Test
    fun credentialsTrimOmitEmptyAndSplitTags() {
        val fields = entry("gitea").credentialFields
        val values = mapOf("base_url" to "  https://git.example.com ", "token" to " t0k ", "repos" to " a, b ,,c，d ")
        val credentials = ConnectorsProtocol.credentials(fields, values)
        assertEquals(
            buildJsonObject {
                put("base_url", "https://git.example.com")
                put("token", "t0k")
                put("repos", JsonArray(listOf("a", "b", "c", "d").map(::JsonPrimitive)))
            },
            credentials,
        )
        val sparse = ConnectorsProtocol.credentials(fields, mapOf("base_url" to "https://x", "token" to "t", "repos" to " , "))
        assertEquals(setOf("base_url", "token"), sparse.keys)
        assertTrue(ConnectorsProtocol.complete(fields, mapOf("base_url" to "https://x", "token" to "t")))
        assertFalse(ConnectorsProtocol.complete(fields, mapOf("base_url" to "https://x", "token" to "   ")))
        val ima = (ConnectorsProtocol.method(entry("tencent-ima")) as AddMethod.Form).fields
        assertEquals(setOf("api_key"), ConnectorsProtocol.credentials(ima, mapOf("api_key" to "k", "client_id" to " ")).keys)
        assertTrue(ConnectorsProtocol.complete(ima, mapOf("api_key" to "k")))
    }

    @Test
    fun requiredTagsNeedATag() {
        val tags = listOf(ConnectorField("ids", "IDs", type = "tags", required = true))
        assertFalse(ConnectorsProtocol.complete(tags, mapOf("ids" to " , ")))
        assertTrue(ConnectorsProtocol.complete(tags, mapOf("ids" to "x")))
    }

    @Test
    fun oauthTokensBecomeCredentials() {
        val ok = ConnectorsProtocol.oauthOutcome(
            parse(
                """
                {"status":"ok","message":null,"kind":"notion","tokens":{
                  "access_token":"at","refresh_token":"rt","expires_at":1767225600,"token_type":"bearer",
                  "oauth_client_id":"cid","oauth_client_secret":null,"openid":""}}
                """,
            ),
        ) as OAuthOutcome.Ok
        assertEquals(
            buildJsonObject {
                put("access_token", "at")
                put("refresh_token", "rt")
                put("expires_at", 1767225600)
                put("oauth_client_id", "cid")
            },
            ok.credentials,
        )
        assertEquals(OAuthOutcome.Failed("Denied"), ConnectorsProtocol.oauthOutcome(parse("""{"status":"error","message":"Denied","tokens":{}}""")))
        assertEquals(OAuthOutcome.Failed(null), ConnectorsProtocol.oauthOutcome(parse("""{"status":"denied"}""")))
        assertEquals(JsonObject(emptyMap()), ConnectorsProtocol.oauthCredentials(null))
    }

    @Test
    fun requestBodies() {
        val credentials = buildJsonObject { put("token", "t") }
        assertEquals(
            """{"kind":"tencent-docs","display_name":"腾讯文档","credentials":{"token":"t"},"default_open":true}""",
            ConnectorsProtocol.createBody("tencent-docs", "腾讯文档", credentials).toString(),
        )
        assertEquals("""{"target":{"type":"catalog","kind":"notion"}}""", ConnectorsProtocol.oauthStartBody("notion").toString())
    }

    @Test
    fun badgeColorAndInitial() {
        assertEquals(0xFF0052D9L, ConnectorsProtocol.argb("#0052d9"))
        assertEquals(0xFFAABBCCL, ConnectorsProtocol.argb("abc"))
        assertNull(ConnectorsProtocol.argb("blue"))
        assertNull(ConnectorsProtocol.argb(null))
        assertEquals("腾", ConnectorsProtocol.initial(" 腾讯文档"))
        assertEquals("N", ConnectorsProtocol.initial("notion"))
        assertEquals("😀", ConnectorsProtocol.initial("😀 Fun"))
        assertEquals("?", ConnectorsProtocol.initial("  "))
    }

    @Test
    fun pollWaitsUntilAnOutcome() = runTest {
        var calls = 0
        val outcome = ConnectorsProtocol.poll(
            fetch = { if (++calls < 3) null else OAuthOutcome.Failed("x") },
            deadline = { Long.MAX_VALUE },
            now = { currentTime },
        )
        assertEquals(OAuthOutcome.Failed("x"), outcome)
        assertEquals(3, calls)
        assertEquals(2 * ConnectorsProtocol.POLL_INTERVAL_MS, currentTime)
    }

    @Test
    fun pollGivesUpAtTheDeadlineAndFollowsAnEarlierOne() = runTest {
        var calls = 0
        assertNull(ConnectorsProtocol.poll(fetch = { calls++; null }, deadline = { ConnectorsProtocol.POLL_TIMEOUT_MS }, now = { currentTime }))
        assertEquals(ConnectorsProtocol.POLL_TIMEOUT_MS / ConnectorsProtocol.POLL_INTERVAL_MS + 1, calls.toLong())
        assertTrue(currentTime <= ConnectorsProtocol.POLL_TIMEOUT_MS)

        // The browser was closed after 3 s: a short grace instead of the full five minutes.
        val start = currentTime
        var deadline = start + ConnectorsProtocol.POLL_TIMEOUT_MS
        calls = 0
        assertNull(
            ConnectorsProtocol.poll(
                fetch = { if (++calls == 2) deadline = start + 6_000; null },
                deadline = { deadline },
                now = { currentTime },
            ),
        )
        assertTrue(currentTime - start <= 6_000)
        assertEquals(5, calls)
    }
}
