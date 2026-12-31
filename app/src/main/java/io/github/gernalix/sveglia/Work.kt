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
                    pending().any { it.kind == "calendar" && it.nextTry <= now() }
                }) sync.calendars(force = force)
            sync.relayOnly()
            sync.telegram()
            val next = repo.read {
                val deadlines = pending().map { it.nextTry } + alerts().map { maxOf(it.nextTry,
                    option("alertAfter")?.toLongOrNull() ?: 0) }
                deadlines.filter { it > now() && it < Long.MAX_VALUE }.minOrNull()
            }
            if (next != null) Work.send(applicationContext, (next - now()).coerceAtLeast(5000))
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}
