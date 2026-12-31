package io.github.gernalix.sveglia

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun List<RingItem>.selectedAlarm(run: String?): RingItem? =
    firstOrNull { it.run == run } ?: firstOrNull()

internal fun List<RingItem>.nextAlarm(run: String): RingItem? {
    if (isEmpty()) return null
    val current = indexOfFirst { it.run == run }
    return get((current + 1) % size)
}

class RingActivity : ComponentActivity() {
    private var selected by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        selected = intent.data?.lastPathSegment
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selected", selected)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = savedInstanceState?.getString("selected") ?: intent.data?.lastPathSegment
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        volumeControlStream = AudioManager.STREAM_ALARM
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            val items by RingBus.items.collectAsState()
            val item = items.selectedAlarm(selected)
            LaunchedEffect(item) {
                if (item == null) {
                    delay(600)
                    if (RingBus.items.value.isEmpty()) finishAndRemoveTask()
                }
            }
            BackHandler { moveTaskToBack(true) }
            EverywhereTheme {
                Surface(Modifier.fillMaxSize(), color = Pine, contentColor = Color.White) {
                    if (item != null) {
                        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                            .padding(28.dp).verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(Icons.Outlined.Alarm, null, Modifier.size(36.dp), tint = Lime)
                            Spacer(Modifier.height(20.dp))
                            Text(format(item.due), fontSize = 78.sp, lineHeight = 88.sp, fontWeight = FontWeight.Medium,
                                letterSpacing = (-4).sp, color = Lime)
                            val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
                            Text(if (locked) "Alarms Everywhere" else item.title, style = type.headlineSmall,
                                textAlign = TextAlign.Center)
                            if (items.size > 1) Text("Altre sveglie in corso · " + (items.size - 1), color = Peach)
                            if (item.error != null) Text("Audio non disponibile · nuovo tentativo in corso", color = Peach)
                            Spacer(Modifier.height(72.dp))
                            Button(onClick = {
                                startService(Intent(this@RingActivity, AlarmService::class.java)
                                    .setAction(STOP).setData(runUri(item.run)))
                            }, Modifier.fillMaxWidth().height(84.dp), colors = ButtonDefaults.buttonColors(
                                containerColor = Lime, contentColor = Pine)) {
                                Text("Arresta", style = type.headlineMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (items.size > 1) TextButton(
                                onClick = { selected = items.nextAlarm(item.run)?.run },
                                modifier = Modifier.fillMaxWidth().height(64.dp),
                            ) { Text("Mostra la sveglia successiva", color = Color.White, style = type.titleMedium) }
                        }
                    }
                }
            }
        }
    }
}

class GrantActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val caller = runCatching { identify(checkNotNull(callingPackage)) }.getOrNull()
        if (caller == null || intent.action != "io.github.gernalix.sveglia.AUTHORIZE_V1") {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        enableEdgeToEdge()
        setContent {
            EverywhereTheme {
                var manage by remember { mutableStateOf(false) }
                var fire by remember { mutableStateOf(false) }
                var stop by remember { mutableStateOf(false) }
                Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Alarms Everywhere", style = type.labelLarge, color = scheme.primary)
                        Text("Consenti accesso?", style = type.headlineLarge, fontWeight = FontWeight.SemiBold)
                        Panel {
                            TitleLine(caller.label, caller.app)
                            Text("Firma SHA-256 · " + caller.digest, style = type.bodySmall)
                        }
                        Text("L’app potrà consultare solo le proprie sveglie. Puoi revocare ogni permesso da Dispositivi.")
                        Toggle("Gestione", manage, "Crea, modifica e cancella sveglie future") { manage = it }
                        Toggle("Avvio immediato", fire, "Può far suonare subito il telefono") { fire = it }
                        Toggle("Arresto", stop, "Ferma le proprie sveglie in corso") { stop = it }
                        Button(onClick = {
                            lifecycleScope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching {
                                        check(identify(caller.app).digest == caller.digest)
                                        Repository.get(this@GrantActivity).change {
                                            save(AppGrant(caller.app, caller.digest, manage, fire, stop))
                                        }
                                    }.isSuccess
                                }
                                if (ok) setResult(Activity.RESULT_OK)
                                finish()
                            }
                        }, enabled = manage || fire || stop, modifier = Modifier.fillMaxWidth()) { Text("Autorizza") }
                        TextButton(onClick = { finish() }, Modifier.fillMaxWidth()) { Text("Annulla") }
                    }
                }
            }
        }
    }
}
