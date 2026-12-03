package io.github.alisonxx.octopbot.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource

/** One Server-Sent Event: its `event` name and joined `data` lines. */
data class SseEvent(val event: String?, val data: String)

/** Line-oriented SSE parser, kept free of I/O so it can be unit tested. */
class SseParser {
    private var name: String? = null
    private val data = mutableListOf<String>()

    /** Feed one line without its trailing `\n`; returns an event when a blank line ends one. */
    fun feed(rawLine: String): SseEvent? {
        val line = rawLine.removeSuffix("\r")
        if (line.isEmpty()) return flush()
        if (line.startsWith(":")) return null
        val colon = line.indexOf(':')
        val field = if (colon >= 0) line.substring(0, colon) else line
        val value = if (colon >= 0) line.substring(colon + 1).removePrefix(" ") else ""
        when (field) {
            "event" -> name = value
            "data" -> data += value
        }
        return null
    }

    /** End of stream: emit any event that was not terminated by a blank line. */
    fun finish(): SseEvent? = flush()

    private fun flush(): SseEvent? {
        val event = if (data.isEmpty() && name == null) null else SseEvent(name, data.joinToString("\n"))
        name = null
        data.clear()
        return event
    }
}

/** Read events from a streaming body until it ends or [onEvent] returns false. Blocking; call on Dispatchers.IO. */
inline fun BufferedSource.forEachSseEvent(onEvent: (SseEvent) -> Boolean) {
    val parser = SseParser()
    while (true) {
        val line = readUtf8Line() ?: break
        val event = parser.feed(line) ?: continue
        if (!onEvent(event)) return
    }
    parser.finish()?.let(onEvent)
}

/**
 * [request] as Server-Sent Events: null once the stream is open, then each event's `data`, until the stream ends.
 * A refused stream throws [ApiException]; cancelling the collector closes the connection.
 */
fun OkHttpClient.sseData(request: Request): Flow<String?> = channelFlow {
    val call = newCall(request.newBuilder().header("Accept", "text/event-stream").build())
    val closing = coroutineContext.job.invokeOnCompletion { call.cancel() }
    try {
        withContext(Dispatchers.IO) {
            call.await().use { response ->
                if (!response.isSuccessful) throw ApiException.fromBody(response.code, response.body.string())
                send(null)
                response.body.source().forEachSseEvent { event -> trySendBlocking(event.data).isSuccess }
            }
        }
    } finally {
        closing.dispose()
    }
}
