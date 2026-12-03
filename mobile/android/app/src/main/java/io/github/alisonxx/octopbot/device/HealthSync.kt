package io.github.alisonxx.octopbot.device

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.OctopApplication
import io.github.alisonxx.octopbot.net.ServerBackend
import io.github.alisonxx.octopbot.notify.ReplyNotifier
import io.github.alisonxx.octopbot.store.AppStore
import io.github.alisonxx.octopbot.store.SavedBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Health check-ins (mobile/PROTOCOL.md §D), server mode only: copies the last 14 days of daily health
 * totals to the server for Chief, and posts a local notification for each new proactive message.
 */
class HealthSync(
    private val context: Context,
    private val store: AppStore,
    private val health: HealthConnector,
    private val notifier: ReplyNotifier,
) {
    private val prefs = context.getSharedPreferences("health-checkins", Context.MODE_PRIVATE)
    private val _accounts = MutableStateFlow(prefs.getStringSet(ON, null).orEmpty().toSet())
    /** Accounts ([ServerBackend.accountKey]) whose "Chief checks in on my health" switch is on. */
    val accounts: StateFlow<Set<String>> = _accounts
    private val lock = Mutex()

    /** The signed-in server while the app runs; the worker uses it so a renewed token reaches the app too. */
    @Volatile var current: ServerBackend? = null

    fun isOn(server: ServerBackend): Boolean = server.accountKey in _accounts.value

    /** The consent sheet was agreed to: remember the switch, start the worker and upload at once. */
    suspend fun enable(server: ServerBackend) {
        remember(server.accountKey, true)
        schedule(context)
        sync(server, force = true)
    }

    /** The switch, or Health, was turned off: forget it, stop syncing and delete the server's copy. */
    suspend fun disable(server: ServerBackend) {
        if (!isOn(server)) return
        remember(server.accountKey, false)
        stop(server)
    }

    /** Signing out: the switch stays remembered for this account; the server's copy is deleted. */
    suspend fun signedOut(server: ServerBackend) {
        if (current === server) current = null
        if (isOn(server)) stop(server)
    }

    /** The app is active or just signed in: keep the worker scheduled, and sync at most every 2 hours. */
    suspend fun appActive(server: ServerBackend) {
        current = server
        if (!eligible(server)) return
        schedule(context)
        sync(server, force = false)
    }

    private suspend fun eligible(server: ServerBackend): Boolean = isOn(server) && store.settings.first().deviceHealth

    /** Upload the last 14 days when Health Connect may be read now, then notify new check-ins. */
    suspend fun sync(server: ServerBackend, force: Boolean, background: Boolean = false) {
        if (!eligible(server)) return
        val key = server.accountKey
        lock.withLock {
            val now = System.currentTimeMillis()
            if (!force && !HealthCheckins.due(prefs.getLong(SYNCED + key, -1L).takeIf { it >= 0 }, now)) return
            if (health.permitted() && (!background || health.backgroundReadPermitted())) {
                bestEffort { upload(server) }?.let { prefs.edit { putLong(SYNCED + key, now) } }
            }
            bestEffort { notifyCheckins(server, key, now / 1000) }
        }
    }

    private suspend fun upload(server: ServerBackend) {
        val zone = ZoneId.systemDefault()
        val days = withContext(Dispatchers.IO) { health.recentDays(HealthCheckins.UPLOAD_DAYS, zone) }
        server.call("PUT", HealthCheckins.DAYS_PATH, HealthCheckins.uploadBody(days, zone.id))
    }

    private suspend fun notifyCheckins(server: ServerBackend, key: String, nowSeconds: Long) {
        val afterKey = AFTER + key
        // The first run starts from now, so older check-ins never notify.
        if (!prefs.contains(afterKey)) {
            prefs.edit { putLong(afterKey, nowSeconds) }
            return
        }
        val after = prefs.getLong(afterKey, nowSeconds)
        val messages = HealthCheckins.careMessages(server.call("GET", HealthCheckins.CARE_PATH + "?after=" + after))
        if (messages.isEmpty()) return
        val names = store.directory()?.bots.orEmpty().associate { it.id to it.name }
        val fallback = context.getString(R.string.app_name)
        messages.forEach { notifier.checkIn(it, names[it.agentId] ?: fallback) }
        prefs.edit { putLong(afterKey, HealthCheckins.lastSeen(after, messages)) }
    }

    private suspend fun stop(server: ServerBackend) {
        cancel(context)
        bestEffort { server.call("DELETE", HealthCheckins.DAYS_PATH) }
    }

    private fun remember(key: String, on: Boolean) {
        val next = if (on) _accounts.value + key else _accounts.value - key
        prefs.edit { putStringSet(ON, next) }
        _accounts.value = next
    }

    private suspend fun <T> bestEffort(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val ON = "on"
        private const val SYNCED = "synced."
        private const val AFTER = "careAfter."
        private const val WORK = "health-sync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<HealthSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
}

/** Every 6 hours with network: sync the signed-in server's check-ins (reads Health only with background access). */
class HealthSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as OctopApplication
        val server = app.healthSync.current ?: restoredServer(app.store) ?: return Result.success()
        app.healthSync.sync(server, force = true, background = !app.notifier.isInForeground)
        return Result.success()
    }
}

/** A background worker's server: the saved session, when server mode is the selected backend. */
internal suspend fun restoredServer(store: AppStore): ServerBackend? {
    val session = store.serverSession() ?: return null
    val server = ServerBackend(session, store)
    val selected = SavedBackend.restore(store.selectedBackend(), store.lynxceGrant() != null, true, server.isOfficialCloud)
    return server.takeIf { selected == SavedBackend.Server }
}
