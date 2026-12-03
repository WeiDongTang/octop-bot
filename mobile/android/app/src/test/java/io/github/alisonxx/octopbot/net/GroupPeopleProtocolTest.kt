package io.github.alisonxx.octopbot.net

import io.github.alisonxx.octopbot.model.BotProfile
import io.github.alisonxx.octopbot.model.GroupBot
import io.github.alisonxx.octopbot.model.GroupMembers
import io.github.alisonxx.octopbot.model.GroupMessage
import io.github.alisonxx.octopbot.model.GroupPerson
import io.github.alisonxx.octopbot.model.GroupSummary
import io.github.alisonxx.octopbot.model.Look
import io.github.alisonxx.octopbot.ui.group.MentionOption
import io.github.alisonxx.octopbot.ui.group.RoomCast
import io.github.alisonxx.octopbot.ui.group.mentionOptions
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 协作群: groups that mix Lynxce friends and Bots (PROTOCOL.md, F3). */
class GroupPeopleProtocolTest {
    @Test
    fun groupsReadPeopleFieldsAndOldServersMeanMine() {
        val groups = ServerProtocol.groups(
            Http.parse(
                """[
                {"group_id":"g1","name":"Team","admin_id":"","member_ids":["a1"],"reply_mode":"mention_only",
                 "is_owner":false,"collaborative":true,"allow_member_invite":true},
                {"group_id":"g2","name":"Old","admin_id":"a1","member_ids":["a1","b2"],"reply_mode":"admin_first"}
                ]""",
            ),
        )
        val shared = groups[0]
        assertNull(shared.adminId)
        assertEquals("mention_only", shared.replyMode)
        assertFalse(shared.isOwner)
        assertTrue(shared.collaborative)
        assertTrue(shared.allowMemberInvite)
        val old = groups[1]
        assertEquals("a1", old.adminId)
        assertTrue(old.isOwner)
        assertFalse(old.collaborative)
        assertFalse(old.allowMemberInvite)
    }

    @Test
    fun messagesCarryTheSenderAndEvents() {
        val rows = ServerProtocol.groupMessages(
            Http.parse(
                """[
                {"message_id":"1","role":"user","agent_id":null,"sender_id":"u2","from_me":false,"text":"hi","created_at":1,"request_id":"q1"},
                {"message_id":"2","role":"event","agent_id":null,"event":"people","text":"林晓 joined","created_at":2,"request_id":"e"},
                {"message_id":"3","role":"user","agent_id":null,"text":"old","created_at":3,"request_id":"q2"}
                ]""",
            ),
        )
        assertEquals("u2", rows[0].senderId)
        assertFalse(rows[0].fromMe)
        assertEquals("people", rows[1].event)
        // Older servers: no sender, and every user row is mine.
        assertNull(rows[2].senderId)
        assertTrue(rows[2].fromMe)
    }

    @Test
    fun membersListPeopleAndWhoBroughtEachBot() {
        val members = ServerProtocol.groupMembers(
            Http.parse(
                """{"people":[
                  {"lynxce_id":"me","display_name":"Alex","avatar_url":"https://a/x.png","role":"owner","state":"active","is_me":true},
                  {"lynxce_id":"u2","display_name":"","role":"member","state":"pending","is_me":false},
                  {"display_name":"no id"}
                ],"bots":[
                  {"agent_id":"a1","name":"Chief","description":"","avatar":{"shape":"star","color":"rose","source":"character"},"owner_id":"me","mine":true,"accepts_guests":true},
                  {"agent_id":"b9","name":"Writer","avatar":{"shape":"whale","color":"deepseek","source":"character"},"owner_id":"u2","mine":false,"accepts_guests":false},
                  {"agent_id":"c3","name":"Solo","avatar":{"shape":"acorn","color":"blue","source":"character"},"owner_id":null}
                ],"allow_member_invite":false,"can_invite":true}""",
            ),
        )
        assertEquals(listOf("me", "u2"), members.people.map { it.lynxceId })
        assertTrue(members.people[0].isOwner && members.people[0].isMe)
        assertEquals("https://a/x.png", members.people[0].avatarUrl)
        assertTrue(members.people[1].pending)
        // A person without a name shows their id.
        assertEquals("u2", members.people[1].displayName)
        val writer = members.bots[1]
        assertEquals("u2", writer.ownerId)
        assertFalse(writer.mine)
        assertFalse(writer.acceptsGuests)
        // Same look remapping as the directory (whale → gumdrop, deepseek → blue).
        assertEquals(Look("gumdrop", "blue"), writer.look)
        assertNull(members.bots[2].ownerId)
        assertTrue(members.bots[2].mine)
        assertTrue(members.bots[2].acceptsGuests)
        assertTrue(members.canInvite)
        assertFalse(members.allowMemberInvite)
        // Anything else (an old server's error body) is an empty roster.
        assertEquals(GroupMembers(emptyList(), emptyList()), ServerProtocol.groupMembers(Http.parse("[]")))
    }

    @Test
    fun activityGivesMentionsAndThePreview() {
        val activity = ServerProtocol.groupActivity(
            Http.parse(
                """{"bots":[],"groups":[
                  {"group_id":"g1","unread_count":3,"mention_count":1,"last_message":{"message_id":"9","role":"user","text":" @Alex 看一下 ","sender_id":"u2","from_me":false,"created_at":1,"request_id":"q"}},
                  {"group_id":"g2","unread_count":0}
                ]}""",
            ),
        )
        assertEquals(1, activity[0].mentionCount)
        assertEquals(3, activity[0].unread)
        assertEquals("@Alex 看一下", activity[0].lastText)
        assertEquals(0, activity[1].mentionCount)
        assertNull(activity[1].lastText)
    }

    @Test
    fun createWithFriendsAndNoAdmin() {
        val researcher = BotProfile("r1", "Researcher", look = Look("acorn", "violet"))
        val body = ServerProtocol.groupCreate("Trip", listOf(researcher), people = listOf("u2", "u3"), adminId = null, replyMode = "mention_only")
        assertEquals("", body["admin_id"]!!.jsonPrimitive.content)
        assertEquals("mention_only", body["reply_mode"]!!.jsonPrimitive.content)
        assertEquals(listOf("r1"), body["member_ids"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("u2", "u3"), body["people"]!!.jsonArray.map { it.jsonPrimitive.content })
        // Friends only, no Bots.
        val friendsOnly = ServerProtocol.groupCreate("Chat", emptyList(), people = listOf("u2"), adminId = null, replyMode = "mention_only")
        assertEquals(emptyList<String>(), friendsOnly["member_ids"]!!.jsonArray.map { it.jsonPrimitive.content })
        // Bots only: no people key at all.
        assertNull(ServerProtocol.groupCreate("Docs", listOf(researcher))["people"])
    }

    @Test
    fun postsNameThePeopleToNotify() {
        val post = ServerProtocol.groupPost("r1", "@林晓 @Writer hi", listOf("b9"), listOf("u2"))
        assertEquals(listOf("u2"), post["mention_people"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertNull(ServerProtocol.groupPost("r2", "hi", emptyList())["mention_people"])
    }

    @Test
    fun guestTurnsFollowWhoStartedThem() {
        val theirs = GroupBot("b9", "Writer", Look.fallback, ownerId = "u2", mine = false)
        val mine = GroupBot("a1", "Chief", Look.chief, ownerId = "me", mine = true)
        val rows = listOf(
            GroupMessage("1", "user", null, "@Writer", 1, "q1", senderId = "me"),
            GroupMessage("2", "assistant", "b9", "done", 2, "q1"),
            GroupMessage("3", "user", null, "@Writer", 3, "q2", senderId = "u2", fromMe = false),
            GroupMessage("4", "assistant", "b9", "done", 4, "q2"),
            GroupMessage("5", "user", null, "@Chief", 5, "q3", senderId = "u2", fromMe = false),
            GroupMessage("6", "assistant", "a1", "done", 6, "q3"),
            GroupMessage("7", "assistant", "b9", "relay", 7, "q9"),
        )
        // I called their Bot: guest. Its owner called it: not a guest. They called mine: guest.
        assertTrue(ServerProtocol.isGuestTurn(rows[1], theirs, rows, collaborative = true))
        assertFalse(ServerProtocol.isGuestTurn(rows[3], theirs, rows, collaborative = true))
        assertTrue(ServerProtocol.isGuestTurn(rows[5], mine, rows, collaborative = true))
        // No caller found: a Bot I didn't bring counts as a guest.
        assertTrue(ServerProtocol.isGuestTurn(rows[6], theirs, rows, collaborative = true))
        // Groups without people never show the tag.
        assertFalse(ServerProtocol.isGuestTurn(rows[1], theirs, rows, collaborative = false))
    }

    @Test
    fun mentionPickerOrdersPeopleThenMyBotsThenOthers() {
        val chief = BotProfile("a1", "Chief", look = Look.chief, isChief = true)
        val members = GroupMembers(
            people = listOf(
                GroupPerson("me", "Alex", role = "owner", isMe = true),
                GroupPerson("u2", "林晓"),
                GroupPerson("u3", "Writer"),
                GroupPerson("u4", "Sam", state = "pending"),
            ),
            bots = listOf(
                GroupBot("b9", "Writer", Look.fallback, ownerId = "u2", mine = false, acceptsGuests = false),
                GroupBot("a1", "Chief", Look.chief, ownerId = "me"),
            ),
        )
        val group = GroupSummary("g", "Team", null, listOf("a1", "b9"), collaborative = true)
        val cast = RoomCast.of(group, members, listOf(chief))
        // My Bots first; someone else's Bot gets a profile from the members list.
        assertEquals(listOf("a1", "b9"), cast.bots.map { it.id })
        assertEquals("林晓", cast.ownerOf("b9"))
        assertNull(cast.ownerOf("a1"))
        val options = mentionOptions(cast, "")
        // Me and pending people are not offered.
        assertEquals(listOf("u2", "u3"), options.filterIsInstance<MentionOption.Person>().map { it.person.lynxceId })
        val bots = options.filterIsInstance<MentionOption.Bot>()
        assertEquals(listOf("a1", "b9"), bots.map { it.bot.id })
        assertTrue(bots[1].theirs && bots[1].closed)
        assertEquals("林晓", bots[1].owner)
        // A person named like a Bot is mentioned by id, and their name resolves to the Bot.
        assertEquals("u3", options.filterIsInstance<MentionOption.Person>().first { it.person.lynxceId == "u3" }.token)
        val people = cast.peopleHandles()
        assertEquals(listOf("u2"), Mentions.resolve("@林晓 @Writer 看看", people))
        assertEquals(listOf("u3"), Mentions.resolve("@u3 看看", people))
        assertEquals(listOf("b9"), Mentions.resolve("@Writer 看看", cast.bots.map { Mentions.Member(it.id, it.name) }))
        assertEquals(listOf("u2"), mentionOptions(cast, "林").map { (it as MentionOption.Person).person.lynxceId })
    }
}
