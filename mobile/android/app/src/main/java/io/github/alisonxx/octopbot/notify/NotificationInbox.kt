package io.github.alisonxx.octopbot.notify

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.alisonxx.octopbot.app.OctopApplication
import io.github.alisonxx.octopbot.device.restoredServer
import io.github.alisonxx.octopbot.net.ServerBackend
import io.github.alisonxx.octopbot.net.arr
import io.github.alisonxx.octopbot.net.asObject
import io.github.alisonxx.octopbot.net.long
import io.github.alisonxx.octopbot.net.obj
import io.github.alisonxx.octopbot.net.objects
import io.github.alisonxx.octopbot.net.str
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.TimeUnit

/** A scheduled-task notification from `GET /api/me/notifications` (mobile/PROTOCOL.md §N). */
data class ServerNotification(val id: Long, val title: String, val body: String, val agentId: String, val threadId: String)

/** The parts of §N that need no Android. */
object ServerNotifications {
    const val PATH = "/api/me/notifications"
    const val DEVICES_PATH = "/api/me/push-devices"
    /** `notifications` returns at most this many per call. */
    const val PAGE_SIZE = 20

    /** The page oldest first (items without a body dropped), and the user's newest id. */
    fun parse(body: JsonElement): Pair<List<ServerNotification>, Long> {
        val root = body.asObject()
        val items = root?.arr("notifications")?.objects().orEmpty().mapNotNull { row ->
            val id = row.long("id") ?: return@mapNotNull null
            val text = row.str("body")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val data = row.obj("data")
            ServerNotification(id, row.str("title") ?: "Octop Bot", text, data?.str("agent_id").orEmpty(), data?.str("thread_id").orEmpty())
        }
        return items.sortedBy { it.id } to (root?.long("latest_id") ?: 0L)
    }
}

/**
 * Scheduled-task results from the signed-in server while the app is closed. The server pushes them
 * through Umeng when it holds Octop Bot's keys; otherwise (most self-hosted servers) a worker polls
 * every 15 minutes. Server mode only.
 */
class NotificationInbox(private val context: Context, private val notifier: ReplyNotifier) {
    private val prefs = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)

    /** The signed-in server while the app runs; the worker uses it so a renewed token reaches the app too. */
    @Volatile var current: ServerBackend? = null

    suspend fun appActive(server: ServerBackend) {
        current = server
        if (!prefs.contains(AFTER + server.accountKey)) bestEffort { poll(server) }
        schedule(server)
    }

    /** The server answered the push registration: false means it cannot reach this phone. */
    fun pushRegistered(server: ServerBackend, push: Boolean) {
        prefs.edit { putBoolean(PUSH + server.accountKey, push) }
        schedule(server)
    }

    fun signedOut(server: ServerBackend) {
        if (current === server) current = null
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    /** Post what arrived since the last poll. The first poll on an account only remembers where "now" is. */
    suspend fun poll(server: ServerBackend) {
        val key = AFTER + server.accountKey
        var after = if (prefs.contains(key)) prefs.getLong(key, 0) else null
        repeat(5) {
            val (items, latest) = ServerNotifications.parse(server.call("GET", ServerNotifications.PATH + "?after=" + (after ?: 0)))
            val cursor = after ?: run {
                prefs.edit { putLong(key, latest) }
                return
            }
            val fresh = items.filter { it.id > cursor }
            fresh.forEach(notifier::scheduled)
            after = fresh.lastOrNull()?.id ?: cursor
            prefs.edit { putLong(key, after ?: cursor) }
            if (items.size < ServerNotifications.PAGE_SIZE || fresh.isEmpty()) return
        }
    }

    private fun schedule(server: ServerBackend) {
        val work = WorkManager.getInstance(context)
        if (prefs.getBoolean(PUSH + server.accountKey, false)) {
            work.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<NotificationPollWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private suspend fun bestEffort(block: suspend () -> Unit) = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }

    companion object {
        private const val AFTER = "after."
        private const val PUSH = "push."
        const val WORK = "notification-poll"
    }
}

/** Every 15 minutes with network: post the signed-in server's new scheduled-task notifications. */
class NotificationPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as OctopApplication
        val server = app.inbox.current ?: restoredServer(app.store) ?: return Result.success()
        return try {
            app.inbox.poll(server)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.success()
        }
    }
}
