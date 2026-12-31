package io.github.gernalix.sveglia

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import androidx.core.os.bundleOf
import java.security.MessageDigest

data class Caller(val app: String, val digest: String, val label: String) {
    fun key(request: String): String {
        require(request.matches(Regex("[a-zA-Z0-9._-]{1,80}")))
        return stableId("caller", app, digest, request)
    }
}

@Suppress("DEPRECATION")
fun Context.identify(app: String, uid: Int? = null): Caller {
    val info = packageManager.getPackageInfo(app, PackageManager.GET_SIGNING_CERTIFICATES)
    val application = checkNotNull(info.applicationInfo)
    val actual = application.uid
    if (uid != null && actual != uid) throw SecurityException()
    if (packageManager.getPackagesForUid(actual)?.singleOrNull() != app) throw SecurityException()
    val certificates = checkNotNull(info.signingInfo).apkContentsSigners
    require(certificates.isNotEmpty())
    val digest = certificates.map { cert ->
        MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }
    }.sorted().joinToString("+")
    return Caller(app, digest, application.loadLabel(packageManager).toString().take(80))
}

fun AppGrant?.permits(caller: Caller, method: String): Boolean {
    if (this == null || app != caller.app || digest != caller.digest) return false
    return when (method) {
        "v1.create", "v1.update", "v1.cancel" -> manage
        "v1.fire" -> immediate
        "v1.status" -> manage || immediate || stop
        "v1.stop" -> stop
        else -> false
    }
}

class ExternalApi(private val repo: Repository) {
    fun dispatch(caller: Caller, method: String, request: String, extras: Bundle): Bundle = repo.read {
        if (!grant(caller.app).permits(caller, method)) return@read response("denied")
        val id = caller.key(request)
        val alarm = stableId("manual", id)
        val row = manual(id)
        if (row != null && row.owner != caller.app) return@read response("denied")
        val active = schedule().firstOrNull { it.alarm == alarm }
        val past = pastAlarm(alarm)
        fun status(): Bundle {
            val state = when {
                row == null -> "not_found"
                !row.enabled -> "disabled"
                active?.state == "active" -> "ringing"
                past != null -> past.outcome
                active == null -> "pending"
                else -> programming(active.run, PHONE)?.state ?: "pending"
            }
            return response(state).apply {
                row?.let { putLong("at", it.due) }
                past?.started?.let { putLong("started", it) }
                past?.stopped?.let { putLong("stopped", it) }
            }
        }
        when (method) {
            "v1.status" -> status()
            "v1.cancel" -> {
                if (active?.state == "active") return@read response("ringing")
                if (row != null && past == null) repo.deleteManual(id)
                response(if (past != null) "finished" else "cancelled")
            }
            "v1.stop" -> {
                if (active?.state != "active") return@read status()
                repo.stop(active.run)
                response("stopped")
            }
            "v1.create", "v1.update", "v1.fire" -> {
                if (method == "v1.update" && row == null) return@read response("not_found")
                if (row != null && method != "v1.update") return@read status()
                if (row?.enabled == false || past != null || active?.state == "active") return@read status()
                if (!repo.clock.available()) return@read response("exact_alarm_required")
                val time = now()
                val due = if (method == "v1.fire") time + 900 else extras.getLong("at")
                if (method != "v1.fire") require(due >= time + 5000 && due < 253402300800000L)
                val title = extras.getString("title")?.trim() ?: row?.title ?: caller.label
                require(title.isNotEmpty() && title.length <= 180 && title.none { it.isISOControl() })
                val existing = if (row != null) catalog().manual.getValue(id).second else Spec(id)
                val spec = existing.copy(
                    vibrate = extras.getBoolean("vibrate", existing.vibrate),
                    volume = extras.getInt("volume", existing.volume),
                    sound = extras.getString("sound") ?: existing.sound,
                )
                repo.manual(ManualRow(id, title, due, "app:" + caller.app, caller.app), spec)
                val saved = schedule().firstOrNull { it.alarm == alarm }
                response(saved?.let { programming(it.run, PHONE)?.state } ?: "pending").apply { putLong("at", due) }
            }
            else -> response("unsupported")
        }
    }

    private fun response(state: String) = bundleOf("v" to 1, "state" to state)
}

/** L'unico punto di ingresso è call(). Nessuna query SQL, file o identità decisa dal chiamante. */
class AlarmProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = checkNotNull(context)
        return try {
            val caller = ctx.identify(checkNotNull(callingPackage), Binder.getCallingUid())
            val identity = Binder.clearCallingIdentity()
            try {
                ExternalApi(Repository.get(ctx)).dispatch(caller, method, requireNotNull(arg), extras ?: Bundle.EMPTY)
            } finally { Binder.restoreCallingIdentity(identity) }
        } catch (_: IllegalArgumentException) {
            bundleOf("state" to "invalid", "v" to 1)
        } catch (_: Exception) {
            bundleOf("state" to "denied", "v" to 1)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
