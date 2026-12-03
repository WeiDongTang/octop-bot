package io.github.alisonxx.octopbot.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.alisonxx.octopbot.model.ImageAttachment
import io.github.alisonxx.octopbot.net.ChatImage
import io.github.alisonxx.octopbot.net.FriendEvent
import io.github.alisonxx.octopbot.net.FriendMessage
import io.github.alisonxx.octopbot.net.FriendsApi
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.net.Person
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

data class FriendChatState(
    val chatId: String? = null,
    val peer: Person? = null,
    val rows: List<FriendMessage> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = true,
    /** Why the chat could not open. */
    val failed: String? = null,
    /** The text of a send that failed, to put back in the field. */
    val restoreDraft: String? = null,
)

/**
 * A one-to-one chat with a Lynxce friend (the same chat as in the Lynxce app): its pages, live messages and
 * unsends from the [FriendsStore] stream, and my sends shown at once while they go out.
 */
class FriendChatRoom(
    private val api: FriendsApi,
    private val store: FriendsStore,
    private val friendId: String,
    private val host: AppViewModel,
) : ViewModel() {
    private val _state = MutableStateFlow(FriendChatState())
    val state: StateFlow<FriendChatState> = _state
    private var lastRead: String? = null

    init {
        open()
        viewModelScope.launch {
            store.events.collect { event ->
                val chatId = _state.value.chatId ?: return@collect
                when (event) {
                    is FriendEvent.Created -> if (event.conversationId == chatId) {
                        _state.update { it.copy(rows = FriendsProtocol.merge(it.rows, listOf(event.message))) }
                    }
                    is FriendEvent.Recalled -> if (event.conversationId == chatId) recalled(event.messageId)
                    else -> Unit
                }
            }
        }
    }

    fun open() {
        _state.update { it.copy(loading = true, failed = null) }
        viewModelScope.launch {
            try {
                val chat = api.openChat(friendId)
                val page = api.messages(chat.id)
                _state.update {
                    it.copy(chatId = chat.id, peer = chat.peer, rows = FriendsProtocol.merge(emptyList(), page.items), hasMore = page.hasMore, loading = false)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(loading = false, failed = host.describeError(error)) }
            }
        }
    }

    fun older() {
        val chatId = _state.value.chatId ?: return
        val first = _state.value.rows.firstOrNull { !it.pending } ?: return
        viewModelScope.launch {
            try {
                val page = api.messages(chatId, first.id)
                _state.update { it.copy(rows = FriendsProtocol.merge(it.rows, page.items), hasMore = page.hasMore) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.failed(error)
            }
        }
    }

    /** Returns false when there was nothing to send. */
    fun send(text: String, images: List<ImageAttachment>): Boolean {
        val chatId = _state.value.chatId ?: return false
        val content = text.trim()
        if (content.isEmpty() && images.isEmpty()) return false
        val clientId = FriendsProtocol.clientId()
        val draft = FriendMessage(
            id = "pending-$clientId",
            conversationId = chatId,
            senderId = "",
            senderKind = "user",
            content = content,
            images = images.map { ChatImage(key = null, url = it.uri) },
            clientMessageId = clientId,
            recalled = false,
            createdAt = Instant.now().toString(),
            pending = true,
        )
        _state.update { it.copy(rows = FriendsProtocol.merge(it.rows, listOf(draft))) }
        viewModelScope.launch {
            try {
                val uploaded = images.map { api.uploadImage(chatId, it) }
                val sent = api.send(chatId, content, clientId, uploaded)
                _state.update { it.copy(rows = FriendsProtocol.merge(it.rows, listOf(sent))) }
                store.scheduleChats()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { state ->
                    state.copy(rows = state.rows.filterNot { it.id == draft.id }, restoreDraft = content.takeIf { it.isNotEmpty() })
                }
                host.failed(error)
            }
        }
        return true
    }

    fun draftRestored() = _state.update { it.copy(restoreDraft = null) }

    fun recall(message: FriendMessage) {
        val chatId = _state.value.chatId ?: return
        viewModelScope.launch {
            try {
                api.recall(chatId, message.id)
                recalled(message.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.failed(error)
            }
        }
    }

    private fun recalled(messageId: String) = _state.update { state ->
        state.copy(rows = state.rows.map { if (it.id == messageId) it.copy(recalled = true, content = "", images = emptyList()) else it })
    }

    /** Read up to the newest message while the chat is on screen. */
    fun markRead() {
        val chatId = _state.value.chatId ?: return
        val newest = _state.value.rows.lastOrNull { !it.pending }?.id ?: return
        if (newest == lastRead) return
        lastRead = newest
        viewModelScope.launch {
            runCatching { api.markRead(chatId, newest) }
            store.scheduleChats()
        }
    }
}
