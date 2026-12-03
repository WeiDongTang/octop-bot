package io.github.alisonxx.octopbot.app

import io.github.alisonxx.octopbot.net.ApiException
import io.github.alisonxx.octopbot.net.FriendChat
import io.github.alisonxx.octopbot.net.FriendEvent
import io.github.alisonxx.octopbot.net.FriendsApi
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.net.ServerBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The signed-in account's Lynxce friends, friend chats and live events (server mode only).
 *
 * While the app is in the foreground it holds the server-relayed event stream, reconnecting after 2 s and
 * doubling to 30 s; while the stream is down the chat list is polled every 30 s, as the Lynxce app does.
 */
class FriendsStore(private val scope: CoroutineScope) {
    private val _api = MutableStateFlow<FriendsApi?>(null)
    /** Null outside server mode, or until the server says friends are available. */
    val api: StateFlow<FriendsApi?> = _api
    private val _friends = MutableStateFlow<List<Person>>(emptyList())
    val friends: StateFlow<List<Person>> = _friends
    private val _chats = MutableStateFlow<List<FriendChat>>(emptyList())
    val chats: StateFlow<List<FriendChat>> = _chats
    private val _pendingRequests = MutableStateFlow(0)
    val pendingRequests: StateFlow<Int> = _pendingRequests
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _live = MutableStateFlow(false)
    private val _events = MutableSharedFlow<FriendEvent>(extraBufferCapacity = 64)
    /** Every event from the stream, for the open chat. */
    val events: SharedFlow<FriendEvent> = _events

    /** Unread friend messages (muted chats excluded) plus pending requests: the drawer's red count. */
    val badge: StateFlow<Int> = combine(_chats, _pendingRequests) { chats, pending ->
        chats.sumOf { if (it.muted) 0 else it.unread } + pending
    }.stateIn(scope, SharingStarted.Eagerly, 0)

    private var server: ServerBackend? = null
    private var foreground = false
    private var attachJob: Job? = null
    private var streamJob: Job? = null
    private var pollJob: Job? = null
    private var chatsJob: Job? = null

    /** A new account (or none): forget everything, then ask whether this server offers friends. */
    fun attach(backend: ServerBackend?, inForeground: Boolean) {
        stop()
        attachJob?.cancel()
        server = backend
        foreground = inForeground
        _api.value = null
        _friends.value = emptyList()
        _chats.value = emptyList()
        _pendingRequests.value = 0
        _loaded.value = false
        backend ?: return
        val api = FriendsApi(backend)
        attachJob = scope.launch {
            val available = try {
                api.available()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            }
            if (!available || server !== backend) return@launch
            _api.value = api
            val friends = async { refreshFriends() }
            refreshChats()
            friends.await()
            _loaded.value = true
            if (foreground) start()
        }
    }

    /** The app came to (or left) the foreground. */
    fun setForeground(active: Boolean) {
        foreground = active
        if (!active) stop() else if (_api.value != null && streamJob == null) {
            start()
            scope.launch { refreshChats() }
        }
    }

    suspend fun refreshFriends() {
        val api = _api.value ?: return
        try {
            _friends.value = api.friends()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep what we have; the next event or poll retries.
        }
    }

    suspend fun refreshChats() {
        val api = _api.value ?: return
        try {
            _chats.value = api.chats()
            _pendingRequests.value = api.pendingRequests()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Same as above.
        }
    }

    /** Several events in a row reload the chat list once. */
    fun scheduleChats() {
        chatsJob?.cancel()
        chatsJob = scope.launch {
            delay(300)
            refreshChats()
        }
    }

    fun refreshAll() {
        scope.launch {
            refreshFriends()
            refreshChats()
        }
    }

    private fun start() {
        val api = _api.value ?: return
        streamJob = scope.launch {
            var backoff = 2_000L
            while (isActive) {
                try {
                    api.events().collect { event ->
                        when (event) {
                            FriendEvent.Connected -> {
                                _live.value = true
                                backoff = 2_000L
                                // Catch up on anything missed while disconnected.
                                scheduleChats()
                            }
                            FriendEvent.Heartbeat -> Unit
                            else -> {
                                if (event == FriendEvent.FriendsChanged) launch { refreshFriends() }
                                scheduleChats()
                                _events.emit(event)
                            }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: ApiException) {
                    if (error.status == 403) {
                        _live.value = false
                        _api.value = null
                        return@launch
                    }
                } catch (_: Exception) {
                    // Dropped; reconnect below.
                }
                _live.value = false
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
        pollJob = scope.launch {
            while (isActive) {
                delay(30_000)
                if (!_live.value) refreshChats()
            }
        }
    }

    private fun stop() {
        streamJob?.cancel()
        streamJob = null
        pollJob?.cancel()
        pollJob = null
        _live.value = false
    }
}
