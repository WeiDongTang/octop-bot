package io.github.alisonxx.octopbot.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendsProtocolTest {
    // Android's collator orders Chinese by pinyin; a desktop JVM's does not, so tests spell the pinyin out.
    private val pinyin = mapOf(
        '阿' to "a", '八' to "ba", '嚓' to "ca", '哒' to "da", '妸' to "e", '发' to "fa", '旮' to "ga", '哈' to "ha",
        '讥' to "ji", '咔' to "ka", '垃' to "la", '妈' to "ma", '拏' to "na", '噢' to "o", '妑' to "pa", '七' to "qi",
        '呥' to "ran", '仨' to "sa", '他' to "ta", '屲' to "wa", '夕' to "xi", '丫' to "ya", '帀' to "za",
        '赵' to "zhao", '磊' to "lei", '林' to "lin", '王' to "wang", '芳' to "fang", '设' to "she", '计' to "ji",
    )
    private val order = Comparator<String> { a, b ->
        fun key(text: String) = text.map { pinyin[it] ?: it.lowercase() }.joinToString(" ")
        key(a).compareTo(key(b))
    }

    @Test
    fun initialsFollowPinyinAndLatinLetters() {
        assertEquals("Z", FriendsProtocol.initialOf("赵磊", order))
        assertEquals("L", FriendsProtocol.initialOf("林", order))
        assertEquals("W", FriendsProtocol.initialOf("王芳", order))
        assertEquals("A", FriendsProtocol.initialOf("amy", order))
        assertEquals("#", FriendsProtocol.initialOf("123", order))
        assertEquals("#", FriendsProtocol.initialOf("  ", order))
    }

    @Test
    fun groupsAreSortedWithHashLast() {
        val sections = FriendsProtocol.groupByInitial(listOf("赵磊", "Amy", "设计", "9号", "Bob 林"), order) { it }
        assertEquals(listOf("A", "B", "S", "Z", "#"), sections.map { it.first })
        assertEquals(listOf("赵磊"), sections.first { it.first == "Z" }.second)
    }

    @Test
    fun inviteLinksGiveTheUserId() {
        assertEquals("cm_me_000001", FriendsProtocol.parseFriendLink("lynxce://friend/cm_me_000001"))
        assertEquals("cm_me_000001", FriendsProtocol.parseFriendLink(" https://download.lynxce.cn/f/cm_me_000001?n=Alex "))
        assertNull(FriendsProtocol.parseFriendLink("https://example.com/f/cm_me_000001"))
        assertNull(FriendsProtocol.parseFriendLink("lynxce://friend/abc"))
    }

    @Test
    fun eventsAndMessagesParse() {
        val created = FriendsProtocol.event(
            """{"type":"message.created","conversation_id":"dm_1","message":{"id":"m1","conversation_id":"dm_1","sender_id":"bob",""" +
                """"sender_kind":"user","content":"hi","attachments":[{"kind":"image","key":"k","url":"https://x/y.png"}],""" +
                """"client_message_id":null,"recalled":false,"created_at":"2026-12-03T10:00:00.000Z"}}""",
        ) as FriendEvent.Created
        assertEquals("dm_1", created.conversationId)
        assertEquals("https://x/y.png", created.message.images.single().url)
        assertEquals(FriendEvent.Recalled("dm_1", "m1"), FriendsProtocol.event("""{"type":"message.recalled","conversation_id":"dm_1","message_id":"m1"}"""))
        assertEquals(FriendEvent.FriendsChanged, FriendsProtocol.event("""{"type":"friend.accepted"}"""))
        assertEquals(FriendEvent.Heartbeat, FriendsProtocol.event("""{"type":"heartbeat"}"""))
        assertEquals(FriendEvent.ChatsChanged, FriendsProtocol.event("""{"type":"read.updated","conversation_id":"dm_1"}"""))
        assertNull(FriendsProtocol.event("not json"))
    }

    @Test
    fun mergeReplacesMyPendingCopy() {
        fun message(id: String, client: String?, at: String, pending: Boolean = false) = FriendMessage(
            id, "dm_1", "me", "user", "x", emptyList(), client, false, at, pending,
        )
        val pending = message("pending-c1", "c1", "2026-12-03T10:00:02Z", pending = true)
        val merged = FriendsProtocol.merge(listOf(message("m0", null, "2026-12-03T10:00:00Z"), pending), listOf(message("m1", "c1", "2026-12-03T10:00:01Z")))
        assertEquals(listOf("m0", "m1"), merged.map { it.id })
        assertTrue(FriendsProtocol.isMine(merged.last(), "bob"))
        assertFalse(FriendsProtocol.isMine(merged.last().copy(senderId = "bob"), "bob"))
    }

    @Test
    fun deleteRemovesAWholeEmoji() {
        assertEquals("hi", FriendsProtocol.dropLastCharacter("hi😂"))
        assertEquals("", FriendsProtocol.dropLastCharacter("a"))
        assertEquals("", FriendsProtocol.dropLastCharacter(""))
        assertTrue(FriendsProtocol.EMOJI.size > 100)
        assertTrue(FriendsProtocol.EMOJI.none { it.isBlank() })
    }
}
