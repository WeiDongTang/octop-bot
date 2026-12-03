package io.github.alisonxx.octopbot.notify

import io.github.alisonxx.octopbot.net.Http
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerNotificationsTest {
    @Test
    fun parseKeepsItemsWithABodyOldestFirst() {
        val body = Http.json.parseToJsonElement(
            """
            {"notifications": [
              {"id": 9, "kind": "cron", "title": "Daily digest", "body": "Two stories", "data": {"agent_id": "a1", "thread_id": "t1"}, "created_at": 1},
              {"id": 7, "kind": "cron", "title": "Chief", "body": "Done", "data": {"agent_id": "a2", "thread_id": "t2"}, "created_at": 1},
              {"id": 8, "kind": "cron", "title": "Chief", "body": "", "data": {}, "created_at": 1}
            ], "latest_id": 9}
            """,
        )
        val (items, latest) = ServerNotifications.parse(body)
        assertEquals(9L, latest)
        assertEquals(
            listOf(
                ServerNotification(7, "Chief", "Done", "a2", "t2"),
                ServerNotification(9, "Daily digest", "Two stories", "a1", "t1"),
            ),
            items,
        )
        assertEquals(emptyList<ServerNotification>() to 0L, ServerNotifications.parse(JsonNull))
    }
}
