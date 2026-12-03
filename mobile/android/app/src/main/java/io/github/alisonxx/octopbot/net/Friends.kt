package io.github.alisonxx.octopbot.net

import io.github.alisonxx.octopbot.model.ImageAttachment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.text.Collator
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** A Lynxce account as friends see it: a friend, a stranger's card, a request's peer or a blocked person. */
data class Person(
    val userId: String,
    val displayName: String,
    val avatarUrl: String = "",
    /** self, friend, pending_out, pending_in or none (Lynxce's view). */
    val relation: String = "none",
    val blocked: Boolean = false,
    /** Only I see it. */
    val remark: String = "",
    /** How we became friends: phone, qr, link or org. */
    val source: String = "",
) {
    /** The remark when I set one, else their name. */
    val shownName: String get() = remark.ifBlank { displayName }
}

data class MyCard(val person: Person, val inviteUrl: String, val qrPayload: String)

data class FriendRequest(val id: String, val inbox: Boolean, val peer: Person, val message: String, val status: String)

data class ChatImage(
    val key: String?,
    val url: String?,
    val name: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
)

data class FriendMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    /** user or system. */
    val senderKind: String,
    val content: String,
    val images: List<ChatImage>,
    val clientMessageId: String?,
    val recalled: Boolean,
    val createdAt: String,
    /** My copy, shown while it is being sent. */
    val pending: Boolean = false,
) {
    val at: Long get() = FriendsProtocol.millis(createdAt)
}

data class FriendChat(
    val id: String,
    val peer: Person?,
    val preview: String,
    val lastAt: String?,
    val unread: Int,
    val muted: Boolean,
)

data class MessagePage(val items: List<FriendMessage>, val hasMore: Boolean)

/** One live event from the server-relayed Lynxce stream. */
sealed interface FriendEvent {
    /** The stream is open (not a server event). */
    data object Connected : FriendEvent
    data object Heartbeat : FriendEvent
    data class Created(val conversationId: String, val message: FriendMessage) : FriendEvent
    data class Recalled(val conversationId: String, val messageId: String) : FriendEvent
    /** friend.request or friend.accepted. */
    data object FriendsChanged : FriendEvent
    /** read.updated, conversation.* and the rest. */
    data object ChatsChanged : FriendEvent
}

/** Parsing and pure helpers for friends (PROTOCOL.md §F), kept free of I/O so they can be unit tested. */
object FriendsProtocol {
    const val RECALL_WINDOW_MS = 2 * 60_000L
    /** The friend chat's emoji panel; the same list on iOS, Android and the web. */
    val EMOJI: List<String> = """
        😀 😃 😄 😁 😆 😅 🤣 😂 🙂 😉 😊 😇 🥰 😍 🤩 😘 😋 😛 😜 🤪 😝 🤗 🤭 🤫 🤔 🤐 😐 😑 😶 😏 😒 🙄
        😬 😌 😔 😪 😴 😷 🤒 🤕 🤢 🤮 🥵 🥶 😵 🤯 🥳 😎 🤓 🧐 😕 😟 🙁 😮 😲 😳 🥺 😦 😨 😰 😥 😢 😭 😱
        😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 💀 💩 🤡 👻 👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 👋 🙌
        👏 🤝 🙏 💪 ❤️ 🧡 💛 💚 💙 💜 🖤 💔 💯 💢 💥 💤 💦 🔥 ✨ 🎉 🎁 🎂 🌹 🌈 ☀️ 🌙 ⭐ ☕ 🍺 🍻 🍉 🐶 🐱 🐷 🐼
    """.trim().split(Regex("\\s+"))

    /** [text] without its last character as people see it (a whole emoji, not half of one). */
    fun dropLastCharacter(text: String): String {
        if (text.isEmpty()) return text
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(text)
        return text.substring(0, it.preceding(text.length).coerceAtLeast(0))
    }
    val REPORT_REASONS = listOf("骚扰辱骂", "色情低俗", "诈骗广告", "暴力威胁", "其他违规")

    fun person(obj: JsonObject?): Person? {
        obj ?: return null
        val id = obj.str("user_id") ?: return null
        return Person(
            userId = id,
            displayName = obj.str("display_name").orEmpty(),
            avatarUrl = obj.str("avatar_url").orEmpty(),
            relation = obj.str("relation") ?: "none",
            blocked = obj.bool("blocked") ?: false,
            remark = obj.str("remark").orEmpty(),
            source = obj.str("source").orEmpty(),
        )
    }

    fun people(data: JsonElement): List<Person> = data.asArray()?.objects()?.mapNotNull(::person).orEmpty()

    fun request(obj: JsonObject): FriendRequest? {
        val peer = person(obj.obj("peer")) ?: return null
        return FriendRequest(
            id = obj.str("id") ?: return null,
            inbox = obj.str("direction") != "outbox",
            peer = peer,
            message = obj.str("message").orEmpty(),
            status = obj.str("status") ?: "pending",
        )
    }

    fun image(obj: JsonObject): ChatImage = ChatImage(
        key = obj.str("key"),
        url = obj.str("url"),
        name = obj.str("name"),
        mimeType = obj.str("mime_type"),
        sizeBytes = obj.long("size_bytes"),
        width = obj.long("width")?.toInt(),
        height = obj.long("height")?.toInt(),
    )

    fun message(obj: JsonObject?): FriendMessage? {
        obj ?: return null
        return FriendMessage(
            id = obj.idString("id") ?: return null,
            conversationId = obj.str("conversation_id").orEmpty(),
            senderId = obj.str("sender_id").orEmpty(),
            senderKind = obj.str("sender_kind") ?: "user",
            content = obj.str("content").orEmpty(),
            images = obj.arr("attachments")?.objects()?.map(::image).orEmpty(),
            clientMessageId = obj.str("client_message_id"),
            recalled = obj.bool("recalled") ?: false,
            createdAt = obj.str("created_at").orEmpty(),
        )
    }

    fun page(data: JsonElement): MessagePage {
        val obj = data.asObject() ?: return MessagePage(emptyList(), false)
        return MessagePage(obj.arr("items")?.objects()?.mapNotNull(::message).orEmpty(), obj.bool("has_more") ?: false)
    }

    fun chat(obj: JsonObject): FriendChat? = FriendChat(
        id = obj.str("id") ?: return null,
        peer = person(obj.obj("peer")),
        preview = obj.obj("last_message")?.str("preview").orEmpty(),
        lastAt = obj.str("last_message_at") ?: obj.obj("last_message")?.str("created_at"),
        unread = obj.long("unread_count")?.toInt() ?: 0,
        muted = obj.bool("muted") ?: false,
    )

    fun chats(data: JsonElement): List<FriendChat> = data.asArray()?.objects()?.mapNotNull(::chat).orEmpty()

    fun event(data: String): FriendEvent? {
        val obj = Http.parse(data).asObject() ?: return null
        val conversation = obj.str("conversation_id").orEmpty()
        return when (val type = obj.str("type")) {
            "heartbeat" -> FriendEvent.Heartbeat
            "message.created" -> message(obj.obj("message"))?.let { FriendEvent.Created(conversation, it) }
            "message.recalled" -> obj.idString("message_id")?.let { FriendEvent.Recalled(conversation, it) }
            "friend.request", "friend.accepted" -> FriendEvent.FriendsChanged
            null -> null
            else -> if (type.isNotBlank()) FriendEvent.ChatsChanged else null
        }
    }

    /** ISO time → epoch millis (0 when unreadable). */
    fun millis(iso: String?): Long = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

    /** Insert or replace by id (or by the client id of my optimistic copy), oldest first. */
    fun merge(rows: List<FriendMessage>, incoming: List<FriendMessage>): List<FriendMessage> {
        val next = rows.toMutableList()
        for (row in incoming) {
            val index = next.indexOfFirst { it.id == row.id || (row.clientMessageId != null && it.clientMessageId == row.clientMessageId) }
            if (index >= 0) next[index] = row else next += row
        }
        return next.sortedBy { it.at }
    }

    /** A message is mine unless the friend (or the system) sent it. */
    fun isMine(message: FriendMessage, friendId: String): Boolean =
        message.pending || (message.senderKind == "user" && message.senderId != friendId)

    fun clientId(): String = "android-" + UUID.randomUUID().toString().replace("-", "")

    private val LINK_PATTERNS = listOf(
        Regex("^lynxce://friend/([A-Za-z0-9_-]{6,64})(?:[/?#]|$)"),
        Regex("^https://download\\.lynxce\\.cn/f/([A-Za-z0-9_-]{6,64})(?:[/?#]|$)"),
    )

    /** The Lynxce user id in a friend invite link or QR text, or null. */
    fun parseFriendLink(text: String): String? {
        val value = text.trim()
        return LINK_PATTERNS.firstNotNullOfOrNull { it.find(value)?.groupValues?.get(1) }
    }

    // The first character of each pinyin initial in the zh pinyin collation; a Chinese name sorts after the
    // boundary of its initial and before the next one (same table as the web).
    private val PINYIN_BOUNDARIES = listOf(
        "A" to "阿", "B" to "八", "C" to "嚓", "D" to "哒", "E" to "妸", "F" to "发", "G" to "旮", "H" to "哈",
        "J" to "讥", "K" to "咔", "L" to "垃", "M" to "妈", "N" to "拏", "O" to "噢", "P" to "妑", "Q" to "七",
        "R" to "呥", "S" to "仨", "T" to "他", "W" to "屲", "X" to "夕", "Y" to "丫", "Z" to "帀",
    )

    /** Pinyin order on Android, whose java.text.Collator is ICU's (a desktop JVM's zh rules differ). */
    fun pinyinOrder(): Comparator<String> {
        val collator = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
        return Comparator { a, b -> collator.compare(a, b) }
    }

    /** "A"–"Z" for Latin letters and Chinese characters (by pinyin), "#" otherwise. */
    fun initialOf(name: String, order: Comparator<String> = pinyinOrder()): String {
        val first = name.trim().firstOrNull() ?: return "#"
        if (first in 'a'..'z' || first in 'A'..'Z') return first.uppercaseChar().toString()
        if (first !in '\u3400'..'\u9FFF') return "#"
        var letter = "#"
        for ((initial, boundary) in PINYIN_BOUNDARIES) {
            if (order.compare(first.toString(), boundary) >= 0) letter = initial else break
        }
        return letter
    }

    /** Sections "A"…"Z", then "#", each sorted by name. */
    fun <T> groupByInitial(items: List<T>, order: Comparator<String> = pinyinOrder(), name: (T) -> String): List<Pair<String, List<T>>> {
        val sorted = items.sortedWith { a, b -> order.compare(name(a), name(b)) }
        return sorted.groupBy { initialOf(name(it), order) }.entries
            .sortedWith { a, b ->
                when {
                    a.key == b.key -> 0
                    a.key == "#" -> 1
                    b.key == "#" -> -1
                    else -> a.key.compareTo(b.key)
                }
            }
            .map { it.key to it.value }
    }
}

/** Lynxce friends and one-to-one chats through this server (`/api/octop-bot/friends`, `/friend-chats`). */
class FriendsApi(private val server: ServerBackend) {
    private fun id(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private suspend fun call(method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonObject? = null): JsonElement =
        server.friendsCall(method, path, query, body?.let { Http.body(it) })

    private fun chat(chatId: String) = "$C/${id(chatId)}"

    suspend fun available(): Boolean = call("GET", "$F/status").asObject()?.bool("available") == true

    suspend fun friends(): List<Person> = FriendsProtocol.people(call("GET", F))

    suspend fun searchPhone(phone: String): Person? = FriendsProtocol.person(call("GET", "$F/search", mapOf("phone" to phone)).asObject())

    suspend fun myCard(): MyCard {
        val obj = call("GET", "$F/me/card").asObject() ?: throw ApiException.badResponse()
        val person = FriendsProtocol.person(obj) ?: throw ApiException.badResponse()
        return MyCard(person, obj.str("invite_url").orEmpty(), obj.str("qr_payload").orEmpty())
    }

    suspend fun card(userId: String): Person =
        FriendsProtocol.person(call("GET", "$F/users/${id(userId)}").asObject()) ?: throw ApiException.badResponse()

    suspend fun requests(inbox: Boolean): List<FriendRequest> =
        call("GET", "$F/requests", mapOf("box" to if (inbox) "inbox" else "outbox")).asArray()?.objects()
            ?.mapNotNull(FriendsProtocol::request).orEmpty()

    /** True when Lynxce made you friends at once. */
    suspend fun sendRequest(userId: String, message: String, source: String?): Boolean {
        val body = buildJsonObject {
            put("to_user_id", userId)
            put("message", message)
            if (source != null) put("source", source)
        }
        return call("POST", "$F/requests", body = body).asObject()?.bool("auto_accepted") == true
    }

    suspend fun accept(requestId: String) { call("POST", "$F/requests/${id(requestId)}/accept") }
    suspend fun reject(requestId: String) { call("POST", "$F/requests/${id(requestId)}/reject") }
    suspend fun cancel(requestId: String) { call("DELETE", "$F/requests/${id(requestId)}") }

    suspend fun setRemark(userId: String, remark: String) {
        call("PATCH", "$F/${id(userId)}", body = buildJsonObject { put("remark", remark) })
    }

    suspend fun remove(userId: String) { call("DELETE", "$F/${id(userId)}") }
    suspend fun blocked(): List<Person> = FriendsProtocol.people(call("GET", "$F/blocked"))
    suspend fun block(userId: String) { call("POST", "$F/blocked/${id(userId)}") }
    suspend fun unblock(userId: String) { call("DELETE", "$F/blocked/${id(userId)}") }

    suspend fun report(userId: String, reason: String, details: String) {
        call("POST", "$F/reports", body = buildJsonObject {
            put("user_id", userId)
            put("reason", reason)
            put("details", details)
        })
    }

    suspend fun chats(): List<FriendChat> = FriendsProtocol.chats(call("GET", C))

    /** Pending friend requests waiting for my reply. */
    suspend fun pendingRequests(): Int = call("GET", "$C/unread").asObject()?.long("friend_requests")?.toInt() ?: 0

    suspend fun openChat(userId: String): FriendChat =
        call("POST", "$C/with/${id(userId)}").asObject()?.let(FriendsProtocol::chat) ?: throw ApiException.badResponse()

    suspend fun messages(chatId: String, before: String? = null): MessagePage =
        FriendsProtocol.page(call("GET", chat(chatId) + "/messages", buildMap {
            put("limit", "30")
            if (before != null) put("before", before)
        }))

    suspend fun send(chatId: String, content: String, clientId: String, images: List<ChatImage>): FriendMessage {
        val body = buildJsonObject {
            put("content", content)
            put("client_message_id", clientId)
            put("images", buildJsonArray {
                images.filter { it.key != null }.forEach { image ->
                    add(buildJsonObject {
                        put("key", image.key)
                        image.name?.let { put("name", it) }
                        image.mimeType?.let { put("mime_type", it) }
                        image.sizeBytes?.let { put("size_bytes", it) }
                        image.width?.let { put("width", it) }
                        image.height?.let { put("height", it) }
                    })
                }
            })
        }
        return FriendsProtocol.message(call("POST", chat(chatId) + "/messages", body = body).asObject())
            ?: throw ApiException.badResponse()
    }

    suspend fun uploadImage(chatId: String, image: ImageAttachment): ChatImage {
        val name = "photo-${System.currentTimeMillis() / 1000}.jpg"
        val form = Http.form(listOf(FormPart.File("file", image.jpeg, name, "image/jpeg")))
        val obj = server.friendsCall("POST", chat(chatId) + "/images", body = form).asObject() ?: throw ApiException.badResponse()
        return FriendsProtocol.image(obj)
    }

    suspend fun recall(chatId: String, messageId: String) { call("POST", chat(chatId) + "/messages/${id(messageId)}/recall") }

    suspend fun markRead(chatId: String, upTo: String?) {
        call("POST", chat(chatId) + "/read", body = JsonObject(upTo?.let { mapOf("up_to_message_id" to JsonPrimitive(it)) }.orEmpty()))
    }

    /** Live events until the stream ends; [FriendEvent.Connected] first. */
    fun events(): Flow<FriendEvent> = server.eventStream("$C/events").mapNotNull { data ->
        if (data == null) FriendEvent.Connected else FriendsProtocol.event(data)
    }

    private companion object {
        const val F = "/api/octop-bot/friends"
        const val C = "/api/octop-bot/friend-chats"
    }
}
