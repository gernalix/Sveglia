package io.github.gernalix.sveglia

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val NOTICE = 707
private val attributes: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

object RingBus {
    val items = MutableStateFlow<List<RingItem>>(emptyList())
    @Volatile var onSilence: ((String) -> Unit)? = null
    fun silence(run: String) {
        Handler(Looper.getMainLooper()).post { onSilence?.invoke(run) }
    }
}

private class Output(private val context: Context, private val item: RingItem) {
    private var media: MediaPlayer? = null
    private var track: AudioTrack? = null
    private val gain = item.volume / 100f
    fun start() {
        if (item.sound == "system") {
            val result = runCatching {
                val player = MediaPlayer().also { media = it }
                player.setAudioAttributes(attributes)
                player.setDataSource(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                player.isLooping = true
                player.setVolume(gain, gain)
                player.prepare()
                player.setOnErrorListener { _, _, _ ->
                    if (media === player) {
                        close()
                        runCatching { tone() }
                    }
                    true
                }
                player.start()
            }
            if (result.isSuccess) return
            close()
        }
        tone()
    }

    fun playing() = runCatching {
        media?.isPlaying == true || track?.playState == AudioTrack.PLAYSTATE_PLAYING
    }.getOrDefault(false)

    private fun tone() {
        val rate = 16000
        val steady = item.sound == "steady"
        val period = if (steady) 2.0 else 0.32
        val on = if (steady) 1.94 else 0.19
        val freq = if (steady) 640 else 930
        val samples = ShortArray(rate * 2) { index ->
            val t = index.toDouble() / rate
            val phase = t % period
            val envelope = max(0.0, min(1.0, min(phase, min(on - phase, 2.0 - t)) * 90))
            (14000 * envelope * sin(2 * PI * freq * t)).toInt().toShort()
        }
        val sound = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        track = sound
        check(sound.write(samples, 0, samples.size) == samples.size)
        check(sound.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS)
        check(sound.setVolume(gain) == AudioTrack.SUCCESS)
        sound.play()
        check(sound.playState == AudioTrack.PLAYSTATE_PLAYING)
    }
    fun close() {
        val current = media
        media = null
        runCatching { current?.release() }
        val sound = track
        track = null
        runCatching { sound?.release() }
    }
}

class AlarmService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val output = mutableMapOf<String, Output>()
    private val active = linkedMapOf<String, RingItem>()
    private val journal by lazy { DirectJournal(this) }
    private val lock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Alarms Everywhere:Allarme")
            .apply { setReferenceCounted(false) }
    }
    @Suppress("DEPRECATION")
    private val motor: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else getSystemService(Vibrator::class.java)
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, "Sveglie", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        RingBus.onSilence = { finishOne(it, false) }
        scope.launch {
            while (isActive) {
                if (unlocked() && RingBus.items.value.isNotEmpty()) {
                    runCatching { SyncEngine(Repository.get(this@AlarmService)).relayOnly() }
                }
                delay(2000)
            }
        }
        scope.launch {
            while (isActive) {
                delay(4 * 60_000L)
                if (isActive && RingBus.items.value.isNotEmpty()) lock.acquire(5 * 60_000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val run = intent?.data?.lastPathSegment
        // Dopo la ricreazione del processo, un solo intent può rappresentare più sveglie attive.
        val stopping = intent?.action == STOP
        if (active.isEmpty()) {
            for (record in journal.all().filter { it.started > 0L && it.stopped == 0L }) {
                if (stopping && run == record.run) {
                    journal.updateActive(record.copy(stopped = now()))
                    if (unlocked()) Work.refresh(this)
                } else begin(record)
            }
        }
        if (stopping && run != null) finishOne(run, true)
        else if (run != null && run !in active) {
            val item = journal.get(run)
            if (item != null && item.stopped == 0L && (item.started != 0L || now() in item.due - 1500..item.due + GRACE))
                begin(item)
        }
        if (active.isNotEmpty()) return START_REDELIVER_INTENT
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun begin(item: RingItem) {
        lock.acquire(5 * 60_000L)
        startForeground(NOTICE, notification(item, true))
        val player = Output(this, item)
        output[item.run] = player
        val success = runCatching { player.start() }.isSuccess
        if (!success) player.close()
        if (!record(item, success)) return
        scope.launch(Dispatchers.Main.immediate) {
            var wait = 2000L
            while (isActive && output[item.run] === player) {
                delay(wait)
                val latest = active[item.run] ?: break
                if (output[item.run] !== player || !isActive) break
                if (player.playing()) continue
                player.close()
                val recovered = runCatching { player.start() }.isSuccess
                if (!recovered) player.close()
                if (recovered != (latest.error == null) && !record(latest, recovered)) break
                wait = if (recovered) 2000L else minOf(30_000L, wait * 2)
            }
        }
    }

    private fun record(item: RingItem, success: Boolean): Boolean {
        val at = now()
        val observed = item.copy(started = item.started.takeIf { it > 0L } ?: at,
            error = if (success) null else "AUDIO",
            played = if (success && (item.played == 0L || item.error == "AUDIO")) at else item.played,
            failure = if (!success && item.error != "AUDIO") at else item.failure)
        active[item.run] = observed
        if (!journal.updateActive(observed)) {
            finishOne(item.run, false)
            return false
        }
        update()
        if (unlocked()) scope.launch {
            val repo = Repository.get(this@AlarmService)
            repo.syncJournal()
            Work.send(this@AlarmService)
            val title = repo.read { schedule(item.run)?.title }
            if (title != null) Handler(mainLooper).post {
                active[item.run]?.let { active[item.run] = it.copy(title = title); update() }
            }
        }
        return true
    }

    private fun finishOne(run: String, local: Boolean) {
        val item = active.remove(run) ?: return
        output.remove(run)?.close()
        if (local) {
            journal.updateActive(item.copy(stopped = now()))
            if (unlocked()) {
                Work.refresh(this)
                CoroutineScope(Dispatchers.IO).launch {
                    Repository.get(applicationContext).syncJournal()
                    Work.send(applicationContext)
                }
            }
        }
        update()
        if (active.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else startForeground(NOTICE, notification(active.values.first(), false))
    }

    @Suppress("DEPRECATION")
    private fun update() {
        RingBus.items.value = active.values.toList()
        runCatching {
            if (active.values.any { it.vibrate }) {
                motor.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 550, 420, 230, 900), 0), attributes)
            } else motor.cancel()
        }
    }

    private fun notification(item: RingItem, full: Boolean): Notification {
        val count = active.size + if (item.run in active) 0 else 1
        val summary = if (count > 1) "Sveglia delle " + format(item.due) + " · $count in corso" else "Allarme in corso"
        val open = PendingIntent.getActivity(this, 0, Intent(this, RingActivity::class.java)
            .setData(runUri(item.run)).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val halt = PendingIntent.getService(this, 0, Intent(this, AlarmService::class.java)
            .setAction(STOP).setData(runUri(item.run)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle("Alarms Everywhere").setContentText(summary).setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true).setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_alarm, "Arresta", halt)
            .apply { if (full && fullScreen()) setFullScreenIntent(open, true) }.build()
    }

    override fun onDestroy() {
        RingBus.onSilence = null
        scope.cancel()
        output.values.forEach(Output::close)
        runCatching { motor.cancel() }
        if (lock.isHeld) lock.release()
        RingBus.items.value = emptyList()
        super.onDestroy()
    }
}
