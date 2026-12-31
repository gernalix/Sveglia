package io.github.gernalix.sveglia

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

const val CHANNEL = "ringing.v1"
const val RING = "io.github.gernalix.sveglia.RING"
const val STOP = "io.github.gernalix.sveglia.STOP"
const val ACTION_SET = "nodomain.freeyourgadget.gadgetbridge.command.SET_ALARM"
const val ACTION_DISMISS = "nodomain.freeyourgadget.gadgetbridge.command.DISMISS_ALARM"
fun now() = System.currentTimeMillis()
fun Context.unlocked() = getSystemService(UserManager::class.java).isUserUnlocked
fun Context.fullScreen() = Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
fun Context.permitted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
fun runUri(run: String): Uri = Uri.Builder().scheme("sveglia").authority("alarm").appendPath(run).build()

data class RingItem(
    val run: String, val due: Long, val sound: String, val vibrate: Boolean, val volume: Int,
    val title: String = "Alarms Everywhere", val started: Long = 0, val stopped: Long = 0, val error: String? = null,
    val played: Long = 0L, val failure: Long = 0L,
) {
    companion object {
        fun from(row: Scheduled) = row.spec().let {
            RingItem(row.run, row.due, it.sound, it.vibrate, it.volume, row.title)
        }
    }
}

/** Prima dello sblocco: nessun titolo, credenziale, calendario o indirizzo. */
class DirectJournal(context: Context) {
    private val prefs = context.createDeviceProtectedStorageContext().getSharedPreferences("clock", Context.MODE_PRIVATE)
    private companion object { val writer = Any() }
    fun put(item: RingItem) = synchronized(writer) {
        val value = JSONObject().put("due", item.due).put("s", item.sound).put("v", item.vibrate)
            .put("p", item.volume).put("start", item.started).put("end", item.stopped).put("error", item.error)
            .put("played", item.played).put("failure", item.failure)
        check(prefs.edit().putString(item.run, value.toString()).commit())
    }
    fun updateActive(item: RingItem): Boolean = synchronized(writer) {
        val saved = get(item.run) ?: return@synchronized false
        if (saved.stopped != 0L || saved.due != item.due) return@synchronized false
        put(item)
        true
    }
    fun get(run: String): RingItem? = prefs.getString(run, null)?.let {
        val j = JSONObject(it)
        RingItem(run, j.number("due"), j.str("s"), j.flag("v"), j.integer("p"),
            started = j.number("start"), stopped = j.number("end"), error = j.optString("error").ifBlank { null },
            played = j.optLong("played", if (!j.has("error")) j.number("start") else 0L),
            failure = j.optLong("failure", if (j.optString("error") == "AUDIO") j.number("start") else 0L))
    }
    fun all() = prefs.all.keys.mapNotNull(::get)
    fun remove(run: String) = synchronized(writer) { check(prefs.edit().remove(run).commit()) }
}

class AndroidClock(private val context: Context) : ClockDriver {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val journal = DirectJournal(context)
    override fun available() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
    private fun trigger(run: String) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ClockReceiver::class.java).setAction(RING).setData(runUri(run)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    @SuppressLint("ScheduleExactAlarm")
    fun arm(item: RingItem) {
        check(available())
        val show = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val due = if (item.started != 0L) now() + 1500 else maxOf(item.due, now() + 500)
        alarms.setAlarmClock(AlarmManager.AlarmClockInfo(due, show), trigger(item.run))
    }
    override fun schedule(row: Scheduled) {
        val item = RingItem.from(row)
        journal.put(item)
        try { arm(item) } catch (e: Exception) { journal.remove(row.run); throw e }
    }
    override fun cancel(run: String) {
        val intent = trigger(run)
        alarms.cancel(intent)
        intent.cancel()
        journal.remove(run)
    }
    fun restoreLocked() {
        journal.all().filter { it.stopped == 0L && (it.started > 0L || it.due >= now() - GRACE) }
            .forEach { runCatching { arm(it) } }
    }
}

class Gadgetbridge(private val context: Context) : BandDriver {
    fun version(app: String = GADGETBRIDGE): String? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(app, 0).versionName
    }.getOrNull()
    override fun available(app: String) = app == GADGETBRIDGE && version(app) != null
    private fun intent(action: String, row: BandRow) = Intent(action).setPackage(row.app)
        .putExtra("device", row.address).putExtra("title", row.tag)

    override fun set(row: BandRow, time: BandTime) {
        require(available(row.app) && row.tag.matches(Regex("SV-[0-9a-f]{29}")))
        context.sendBroadcast(intent(ACTION_SET, row).putExtra("hour", time.hour).putExtra("minutes", time.minute))
    }
    override fun dismiss(row: BandRow) {
        require(available(row.app) && row.tag.matches(Regex("SV-[0-9a-f]{29}")))
        context.sendBroadcast(intent(ACTION_DISMISS, row).putExtra("mode", "title"))
    }
}

class ClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RING) return
        val run = intent.data?.lastPathSegment ?: return
        val journal = DirectJournal(context)
        val item = journal.get(run) ?: return
        if (item.stopped > 0L || (item.started == 0L && now() !in item.due - 1500..item.due + GRACE)) return
        try {
            ContextCompat.startForegroundService(context,
                Intent(context, AlarmService::class.java).setAction(RING).setData(runUri(run)))
        } catch (_: RuntimeException) {
            journal.put(item.copy(error = "FOREGROUND_DENIED"))
            if (context.unlocked()) Work.refresh(context)
        }
    }
}

class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)) return
        AndroidClock(context).restoreLocked()
        if (context.unlocked()) {
            Work.install(context)
            Work.refresh(context, force = true)
        }
    }
}

class ConnectionReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED || !context.unlocked()) return
        if (Build.VERSION.SDK_INT >= 31 && !context.permitted(Manifest.permission.BLUETOOTH_CONNECT)) return
        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        val address = runCatching { device.address }.getOrNull() ?: return
        Work.reconnected(context, stableId("address", address))
    }
}

fun reliability(context: Context): List<String> = buildList {
    val audio = context.getSystemService(AudioManager::class.java)
    val notifications = context.getSystemService(NotificationManager::class.java)
    if (!AndroidClock(context).available()) add("Sveglie esatte non autorizzate")
    if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0) add("Volume sveglie a zero")
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) add("Notifiche disattivate")
    if ((notifications.getNotificationChannel(CHANNEL)?.importance ?: 4) < NotificationManager.IMPORTANCE_HIGH)
        add("Canale Sveglie silenziato o a bassa priorità")
    if (!context.fullScreen()) add("Apertura a schermo intero non autorizzata")
    when (notifications.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> add("Stato di Non disturbare non disponibile")
        NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_ALARMS -> Unit
        NotificationManager.INTERRUPTION_FILTER_NONE -> add("Non disturbare blocca tutti i suoni")
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> add("Controlla le eccezioni per le sveglie in Non disturbare")
    }
    if (context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted)
        add("Attività in background limitata")
}
