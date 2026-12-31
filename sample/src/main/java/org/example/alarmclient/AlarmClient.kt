package org.example.alarmclient

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** Client v1 senza dipendenze da Alarms Everywhere. Chiamare call da un thread di lavoro. */
class AlarmClient(context: Context, isolatedQa: Boolean = false) {
    private val resolver = context.applicationContext.contentResolver
    private val namespace = "io.github.gernalix.sveglia"
    private val target = if (isolatedQa) "$namespace.qa" else namespace
    private val uri = Uri.parse("content://$target.api/v1")

    fun authorization() = Intent("$namespace.AUTHORIZE_V1").setClassName(target, "$namespace.GrantActivity")

    fun call(action: String, requestId: String, title: String? = null, at: Long? = null): Bundle {
        require(action in setOf("create", "fire", "update", "status", "cancel", "stop"))
        val options = Bundle().apply {
            if (title != null) putString("title", title)
            if (at != null) putLong("at", at)
        }
        return checkNotNull(resolver.call(uri, "v1.$action", requestId, options))
    }
}
