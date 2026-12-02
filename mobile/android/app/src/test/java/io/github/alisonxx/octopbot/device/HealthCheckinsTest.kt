package io.github.alisonxx.octopbot.device

import io.github.alisonxx.octopbot.net.Http
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HealthCheckinsTest {
    private fun obj(text: String): JsonObject = Http.json.parseToJsonElement(text).jsonObject

    @Test
    fun uploadBodyLeavesOutEmptyDaysAndKeepsMetricKeys() {
        val days = listOf(
            obj("""{"date":"2026-11-29"}"""),
            obj("""{"date":"2026-11-30","steps":8123,"active_energy":420,"exercise_minutes":35}"""),
            obj("""{"date":"2026-12-01","sleep_hours":6.8,"heart_rate":72,"resting_heart_rate":58,"weight":63.2}"""),
        )
        val body = HealthCheckins.uploadBody(days, "Asia/Shanghai")
        assertEquals("Asia/Shanghai", body["timezone"]!!.jsonPrimitive.content)
        assertEquals("android", body["source"]!!.jsonPrimitive.content)
        val sent = body["days"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("2026-11-30", "2026-12-01"), sent.map { it["date"]!!.jsonPrimitive.content })
        assertEquals("8123", sent[0]["steps"]!!.jsonPrimitive.content)
        assertEquals("63.2", sent[1]["weight"]!!.jsonPrimitive.content)
        assertFalse("steps" in sent[1])
    }

    @Test
    fun uploadBodyKeepsAtMostTheNewest31Days() {
        val days = (1..40).map { obj("""{"date":"2026-10-${"%02d".format(it % 31 + 1)}","steps":$it}""") }
        val sent = HealthCheckins.uploadBody(days, "UTC")["days"]!!.jsonArray
        assertEquals(31, sent.size)
        assertEquals("40", sent.last().jsonObject["steps"]!!.jsonPrimitive.content)
    }

    @Test
    fun foregroundSyncWaitsTwoHours() {
        val now = 1_800_000_000_000L
        val hour = 60 * 60 * 1000L
        assertTrue(HealthCheckins.due(null, now))
        assertFalse(HealthCheckins.due(now - hour, now))
        assertFalse(HealthCheckins.due(now - 2 * hour + 1, now))
        assertTrue(HealthCheckins.due(now - 2 * hour, now))
        // A clock that went back never blocks syncing for long.
        assertTrue(HealthCheckins.due(now + hour, now))
    }

    @Test
    fun careMessagesParseSortAndSkipBrokenEntries() {
        val body = Http.parse(
            """{"messages":[
                {"agent_id":"chief","thread_id":"t2","message_id":"m2","text":"Slept well?","pushed_at":1800000200},
                {"agent_id":"chief","thread_id":null,"message_id":7,"text":" Walk today? ","pushed_at":1800000100},
                {"agent_id":"","text":"no bot","pushed_at":1},
                {"agent_id":"chief","text":"   ","pushed_at":2},
                {"agent_id":"chief","text":"no time"},
                "junk"
            ]}""",
        )
        val messages = HealthCheckins.careMessages(body)
        assertEquals(
            listOf(
                CareMessage("chief", null, "7", "Walk today?", 1_800_000_100),
                CareMessage("chief", "t2", "m2", "Slept well?", 1_800_000_200),
            ),
            messages,
        )
        assertEquals(emptyList<CareMessage>(), HealthCheckins.careMessages(Http.parse("""{"messages":[]}""")))
        assertEquals(emptyList<CareMessage>(), HealthCheckins.careMessages(Http.parse("")))
    }

    @Test
    fun lastSeenMovesToTheNewestPushAndNeverBack() {
        val messages = listOf(
            CareMessage("a", null, "1", "x", 150),
            CareMessage("a", null, "2", "y", 120),
        )
        assertEquals(150L, HealthCheckins.lastSeen(100, messages))
        assertEquals(200L, HealthCheckins.lastSeen(200, messages))
        assertEquals(100L, HealthCheckins.lastSeen(100, emptyList()))
    }

    @Test
    fun accountKeyUsesTheTokenSubjectAcrossRenewals() {
        fun token(sub: String, exp: Int): String {
            val encode = { text: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray()) }
            return encode("""{"alg":"HS256"}""") + "." + encode("""{"sub":"$sub","exp":$exp}""") + ".sig"
        }
        val first = HealthCheckins.accountKey("https://bot.example.com/", token("42", 1), "Ann")
        assertEquals("https://bot.example.com#42", first)
        assertEquals(first, HealthCheckins.accountKey("https://bot.example.com", token("42", 2), "Ann B"))
        assertEquals("https://bot.example.com#7", HealthCheckins.accountKey("https://bot.example.com", token("7", 1), "Ann"))
        assertEquals("http://nas:18790#name:Ann", HealthCheckins.accountKey("http://nas:18790", "opaque", "Ann"))
    }
}
