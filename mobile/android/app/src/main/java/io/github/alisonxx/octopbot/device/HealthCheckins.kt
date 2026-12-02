package io.github.alisonxx.octopbot.device

import io.github.alisonxx.octopbot.net.Http
import io.github.alisonxx.octopbot.net.arr
import io.github.alisonxx.octopbot.net.asObject
import io.github.alisonxx.octopbot.net.idString
import io.github.alisonxx.octopbot.net.objects
import io.github.alisonxx.octopbot.net.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Base64

/** A proactive message from `GET /api/me/care-messages`. */
data class CareMessage(val agentId: String, val threadId: String?, val messageId: String?, val text: String, val pushedAt: Long)

/** Health check-ins (mobile/PROTOCOL.md §D): the parts that need no Android. */
object HealthCheckins {
    const val DAYS_PATH = "/api/me/health/days"
    const val CARE_PATH = "/api/me/care-messages"
    /** The phone sends the last 14 days, today included. */
    const val UPLOAD_DAYS = 14
    private const val MAX_DAYS = 31
    /** Coming to the foreground syncs at most this often. */
    const val FOREGROUND_INTERVAL_MS = 2 * 60 * 60 * 1000L

    /** `PUT /api/me/health/days`: days without any value are left out. */
    fun uploadBody(days: List<JsonObject>, timezone: String): JsonObject = buildJsonObject {
        put("timezone", timezone)
        put("source", "android")
        putJsonArray("days") {
            days.filter { day -> day.str("date") != null && day.keys.any { it != "date" } }.takeLast(MAX_DAYS).forEach { add(it) }
        }
    }

    /** The app came to the foreground: sync when the last one is older than [FOREGROUND_INTERVAL_MS] (or in the future). */
    fun due(lastSync: Long?, now: Long): Boolean =
        lastSync == null || now - lastSync >= FOREGROUND_INTERVAL_MS || now < lastSync

    /** Oldest first; entries without a Bot, text or time are skipped. */
    fun careMessages(body: JsonElement): List<CareMessage> =
        body.asObject()?.arr("messages")?.objects().orEmpty().mapNotNull { item ->
            val agent = item.idString("agent_id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val text = item.str("text")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val at = (item["pushed_at"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.toLong() ?: return@mapNotNull null
            CareMessage(agent, item.idString("thread_id"), item.idString("message_id"), text, at)
        }.sortedBy { it.pushedAt }

    /** The `after` for the next fetch: the newest `pushed_at` seen, never going back. */
    fun lastSeen(after: Long, messages: List<CareMessage>): Long = maxOf(after, messages.maxOfOrNull { it.pushedAt } ?: after)

    /**
     * Who the remembered switch belongs to: the server plus the user id (`sub`) in its access token, which
     * stays the same when the token is renewed. Falls back to the display name for a token without one.
     */
    fun accountKey(baseUrl: String, token: String, displayName: String): String {
        val subject = runCatching {
            val payload = token.split('.')[1]
            Http.parse(String(Base64.getUrlDecoder().decode(payload.trimEnd('=')))).asObject()?.idString("sub")
        }.getOrNull()
        return baseUrl.trimEnd('/') + "#" + (subject ?: "name:$displayName")
    }
}
