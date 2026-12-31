package io.github.gernalix.sveglia

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object Work {
    fun install(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "reconcile", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build()
        )
    }

    fun refresh(context: Context, force: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().setInputData(workDataOf("force" to force)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("refresh", ExistingWorkPolicy.REPLACE, request)
    }

    fun reconnected(context: Context, address: String) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf("address" to address)).setInitialDelay(15, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("connected-" + address, ExistingWorkPolicy.REPLACE, request)
    }

    fun send(context: Context, delayMs: Long = 0) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().setInputData(workDataOf("send" to true))
        if (delayMs <= 0 && android.os.Build.VERSION.SDK_INT >= 31) request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        else request.setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
        val policy = if (delayMs == 0L) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
        WorkManager.getInstance(context).enqueueUniqueWork(if (delayMs == 0L) "send" else "retry", policy, request.build())
    }
}

/** Scadenze dei soli canali operativi. I conflitti attendono una scelta esplicita. */
internal fun Store.nextRetry(at: Long): Long? {
    val google = option("google") == "1"
    val relay = relayEnabled()
    val due = mutableListOf<Long>()
    val conflicts = conflicts().map { it.key }.toSet()
    val firstConfig = mutableSetOf<String>()
    for (op in pending()) {
        val enabled = when (op.kind) {
            "calendar" -> google && calendar(org.json.JSONObject(op.data).str("calendar"))?.selected == true
            "config" -> relay && op.key !in conflicts && firstConfig.add(op.key)
            else -> relay
        }
        if (enabled && op.nextTry > 0) due.add(op.nextTry)
    }
    val incidents = incidents()
    for (item in incidents) {
        val retry = when {
            item.id.startsWith("phone:") || item.id.startsWith("band-remove:") -> true
            item.id.startsWith("band-set:") -> option("bandEnabled") == "1"
            item.id == "oauth" || item.id.startsWith("calendar:") -> google
            item.id == "relay" -> relay
            else -> false
        }
        if (retry && item.nextTry > at) due.add(item.nextTry)
    }
    if (relay) for (r in awaiting()) {
        val retry = incidents.find { it.id == "receipt:" + r.id }?.nextTry ?: r.sent + 60_001
        if (retry > at) due.add(retry)
    }
    if (option("telegram") == "1") {
        val limit = option("alertAfter")?.toLongOrNull() ?: 0
        alerts().forEach { due.add(maxOf(it.nextTry, limit)) }
    }
    return due.filter { it > at && it < Long.MAX_VALUE }.minOrNull()
}

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!applicationContext.unlocked()) return@withContext Result.retry()
        val repo = Repository.get(applicationContext)
        val address = inputData.getString("address")
        if (address != null && !repo.read {
                (option("bandEnabled") == "1" && address == stableId("address", option("bandAddress").orEmpty())) ||
                    removals().any { address == stableId("address", it.address) } ||
                    band().any { address == stableId("address", it.address) }
            }) return@withContext Result.success()
        val force = inputData.getBoolean("force", false)
        val sync = SyncEngine(repo)
        try {
            repo.syncJournal(force, address != null)
            sync.relayOnly()
            if (!inputData.getBoolean("send", false) || repo.read {
                    pending().any { it.kind == "calendar" && it.nextTry <= now() } || incidents().any {
                        (it.id == "oauth" || it.id.startsWith("calendar:")) && it.nextTry <= now()
                    }
                }) sync.calendars(force = force)
            sync.relayOnly()
            sync.telegram()
            val next = repo.read { nextRetry(now()) }
            if (next != null) Work.send(applicationContext, (next - now()).coerceAtLeast(5000))
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}
