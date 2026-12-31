package io.github.gernalix.sveglia

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private fun Ui.openSystem(action: String, packageUri: Boolean = false) {
    val context = repo.context
    val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (packageUri) intent.data = ("package:" + context.packageName).toUri()
    if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    runCatching { context.startActivity(intent) }.onFailure { tell("Impostazione non disponibile su questo dispositivo") }
}

fun LazyListScope.devices(ui: Ui, data: Snapshot, permission: (String) -> Unit) {
    item {
        Panel {
            data.devices.sortedBy { targets.indexOf(it.id) }.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(deviceIcon(d.id), null, tint = scheme.primary)
                    val description = when (d.id) {
                        PHONE -> "Programmazione locale · Android"
                        BAND -> data.installed?.let { "Gadgetbridge $it · stato non verificabile" } ?: "Gadgetbridge non rilevato"
                        else -> d.seen?.let { "Ultimo contatto · " + format(it, "dd/MM HH:mm") } ?: "Nessuna conferma dal relay"
                    }
                    TitleLine(d.name, description, Modifier.weight(1f))
                    if (d.id != PHONE) TextButton(onClick = { ui.editor = if (d.id == BAND) Editor.Band else Editor.Backend }) {
                        Text("Configura")
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31 && !ui.repo.context.permitted(Manifest.permission.BLUETOOTH_CONNECT))
                OutlinedButton(onClick = { permission(Manifest.permission.BLUETOOTH_CONNECT) }) {
                    Text("Rileva riconnessione Bluetooth")
                }
            TextButton(onClick = {
                ui.save("Riconciliazione richiesta", false) { syncJournal(force = true, reconnect = true); Work.refresh(context, true) }
            }) { Text("Riconcilia ora") }
        }
    }
    val conflicts = data.policies.filter { it.state == "conflict" }
    items(conflicts) { row ->
        Warning("Conflitto Calendar · " + row.key.take(10)) { ui.editor = Editor.Conflict(row.key, true) }
    }
    items(data.conflicts) { row ->
        Warning("Conflitto relay · " + row.key.takeLast(10)) { ui.editor = Editor.Conflict(row.key, false) }
    }
    if (data.problems.isNotEmpty()) item {
        Panel {
            TitleLine("Sincronizzazione", "${data.pending} operazioni in coda")
            data.problems.take(10).forEach {
                Text(it.subject + " · " + it.target + " · " + it.operation + " · " + it.attempts + " tentativi · " + it.error,
                    color = scheme.error, style = type.bodyMedium)
            }
        }
    }
    item { Text("App autorizzate", style = type.titleLarge) }
    if (data.grants.isEmpty()) item {
        Panel { Text("Nessuna app autorizzata. La richiesta di accesso parte dall’app che vuole creare una sveglia.") }
    }
    items(data.grants, key = { it.app }) { grant ->
        Panel(onClick = { ui.editor = Editor.Access(grant.app) }) {
            TitleLine(grant.app, listOfNotNull(if (grant.manage) "Gestione" else null,
                if (grant.immediate) "Avvio" else null, if (grant.stop) "Arresto" else null).joinToString(" · "))
        }
    }
}

fun LazyListScope.settings(ui: Ui, data: Snapshot, issues: List<String>, authorize: () -> Unit, permission: (String) -> Unit) {
    val context = ui.repo.context
    item {
        Panel {
            TitleLine("Affidabilità", if (issues.isEmpty()) "Nessun impedimento rilevato" else null)
            issues.forEach { Text(it, color = scheme.error, style = type.bodyMedium) }
            if (Build.VERSION.SDK_INT >= 31 && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) {
                Button(onClick = { ui.openSystem(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, true) }) { Text("Autorizza sveglie esatte") }
            }
            if (Build.VERSION.SDK_INT >= 33 && !context.permitted(Manifest.permission.POST_NOTIFICATIONS))
                OutlinedButton(onClick = { permission(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Consenti notifiche") }
            if (Build.VERSION.SDK_INT >= 34 && !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent())
                OutlinedButton(onClick = { ui.openSystem(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, true) }) {
                    Text("Autorizza schermo intero")
                }
            TextButton(onClick = { ui.openSystem(Settings.ACTION_APP_NOTIFICATION_SETTINGS) }) { Text("Canali di notifica") }
            TextButton(onClick = { ui.openSystem(Settings.ACTION_SOUND_SETTINGS) }) { Text("Audio e Non disturbare") }
            if (Build.VERSION.SDK_INT >= 36) {
                val protection = runCatching {
                    context.getSystemService(android.security.advancedprotection.AdvancedProtectionManager::class.java)
                        .isAdvancedProtectionEnabled
                }.getOrNull()
                Text("Protezione avanzata · " + when (protection) {
                    true -> "attiva"
                    false -> "disattivata"
                    null -> "stato non disponibile"
                }, style = type.bodyMedium)
            }
            AlarmVolume(context, issues) { ui.volumeTick++ }
        }
    }
    item {
        Panel {
            TitleLine("Google Calendar", if (data.settings["google"] == "1") "Configurato con OAuth" else "Account non collegato")
            TextButton(onClick = if (data.settings["google"] == "1") ({ ui.go(Page.EVENTS) }) else authorize) {
                Text(if (data.settings["google"] == "1") "Seleziona calendari" else "Collega Google")
            }
            if (data.settings["google"] == "1") TextButton(onClick = {
                ui.save("Sincronizzazione Google sospesa", false) { change { save(Setting("google", "0")) } }
            }) { Text("Sospendi sincronizzazione") }
            HorizontalDivider()
            TextButton(onClick = { ui.editor = Editor.Backend }) { Text("Relay HTTPS e dispositivo Fedora") }
            TextButton(onClick = { ui.editor = Editor.Band }) { Text("Gadgetbridge e Mi Band") }
        }
    }
    item {
        Panel {
            TitleLine("Credenziali", "Valori protetti da Android Keystore")
            Secret.entries.forEach { secret ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(secret.label, Modifier.weight(1f))
                    TextButton(onClick = { ui.editor = Editor.Credential(secret) }) {
                        Text(if (secret in data.secrets) "Sostituisci" else "Imposta")
                    }
                }
            }
            HorizontalDivider()
            Toggle("Avvisi Telegram", data.settings["telegram"] == "1", "Solo per problemi persistenti") { active ->
                if (active && !data.secrets.containsAll(listOf(Secret.BOT, Secret.CHAT))) {
                    ui.tell("Configura il token e l’ID chat")
                } else ui.save(dismiss = false) { change { save(Setting("telegram", if (active) "1" else "0")) } }
            }
            Toggle("Avvisa al ripristino", data.settings["recovery"] == "1") { active ->
                ui.save(dismiss = false) { change { save(Setting("recovery", if (active) "1" else "0")) } }
            }
            TextButton(onClick = { ui.editor = Editor.Retry }) {
                Text("Tentativi e soglia · " + (data.settings["threshold"] ?: "3") + " errori")
            }
        }
    }
    item {
        Panel {
            TitleLine("Alarms Everywhere", "I dati personali restano sul dispositivo e sui servizi che configuri. Il backup Android dell’app è disattivato.")
            TextButton(onClick = { ui.go(Page.DEVICES) }) { Text("Dispositivi e app autorizzate") }
        }
    }
}

@Composable
private fun AlarmVolume(context: Context, issues: List<String>, onChange: () -> Unit) {
    val audio = context.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    var level by remember(issues) { mutableFloatStateOf(audio.getStreamVolume(AudioManager.STREAM_ALARM).toFloat()) }
    Text("Volume sveglie Android · ${level.roundToInt()}/$max", style = type.labelLarge)
    if (max > 0) Slider(value = level, onValueChange = { level = it }, valueRange = 0f..max.toFloat(),
        steps = (max - 1).coerceAtLeast(0), onValueChangeFinished = {
            runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, level.roundToInt(), AudioManager.FLAG_SHOW_UI) }
            level = audio.getStreamVolume(AudioManager.STREAM_ALARM).toFloat()
            onChange()
        }, enabled = !audio.isVolumeFixed)
}

@Composable
fun CredentialDialog(ui: Ui, secret: Secret) {
    var value by remember { mutableStateOf("") }
    SimpleDialog("Credenziale", ui::close, "Proteggi e salva", value.isNotBlank() && !ui.busy, {
        val input = value
        ui.save("Credenziale salvata") { credentials.put(secret, input); change(send = true) {} }
    }, secure = true) {
        SecureCredentialField(secret.label, { value = it })
        Text("Scegli una voce Accesso dedicata con il valore nel campo password. Se non ci sono corrispondenze, usa la chiave e scegli Apri 1Password sopra la tastiera per cercare la voce.", style = type.bodyMedium)
        Text("Per una prova scegli Consenti una volta. Controlla l’app destinataria · " + ui.repo.context.packageName,
            style = type.bodySmall, color = scheme.onSurfaceVariant)
        if (ui.repo.credentials.has(secret)) TextButton(onClick = {
            ui.save("Credenziale rimossa") { credentials.remove(secret); change {} }
        }) { Text("Rimuovi credenziale", color = scheme.error) }
    }
}

@Composable
fun GrantDialog(ui: Ui, data: Snapshot, app: String) {
    val grant = data.grants.find { it.app == app } ?: return
    var access by remember { mutableStateOf(grant) }
    SimpleDialog(app, ui::close, "Salva", !ui.busy && (access.manage || access.immediate || access.stop), {
        ui.save("Autorizzazioni aggiornate") { change { save(access) } }
    }, secure = true) {
        Toggle("Gestione", access.manage) { access = access.copy(manage = it) }
        Toggle("Attivazione immediata", access.immediate) { access = access.copy(immediate = it) }
        Toggle("Arresto", access.stop) { access = access.copy(stop = it) }
        TextButton(onClick = { ui.save("Accesso revocato") { change { revoke(app) } } }) { Text("Revoca tutto", color = scheme.error) }
        Text("Firma SHA-256 · " + grant.digest, style = type.bodySmall)
    }
}

@Composable
fun BandDialog(ui: Ui, data: Snapshot) {
    var enabled by remember { mutableStateOf(data.settings["bandEnabled"] == "1") }
    var address by remember { mutableStateOf(data.settings["bandAddress"].orEmpty()) }
    var slots by remember { mutableStateOf(data.settings["slots"].orEmpty()) }
    val valid = address.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")) && (slots.toIntOrNull() ?: 0) in 1..32
    SimpleDialog("Gadgetbridge", ui::close, "Salva", !ui.busy && (!enabled || valid), {
        ui.save("Configurazione Band salvata") {
            change(plan = true, reconnect = true) {
                save(Setting("bandEnabled", if (enabled) "1" else "0"))
                save(Setting("bandAddress", address))
                save(Setting("slots", slots))
            }
        }
    }, secure = true) {
        TitleLine(data.installed?.let { "Versione $it" } ?: "Gadgetbridge assente",
            "Attiva l’API delle sveglie nelle opzioni sviluppatore della Band in Gadgetbridge.")
        Toggle("Sveglie native", enabled) { enabled = it }
        BandPicker { address = it }
        Input("Indirizzo Bluetooth della Band", address) { address = it.trim().uppercase().take(17) }
        Input("Slot liberi riservati", slots, true) { slots = it.take(2) }
        Text("Gadgetbridge riusa la prima sveglia disattivata senza titolo. Dai un titolo a quelle da conservare. Se hai dubbi, lascia le sveglie native disattivate.", style = type.bodyMedium)
        Text("L’API non restituisce gli slot liberi né la conferma della vibrazione.", style = type.bodySmall)
    }
}

@Composable
fun BackendDialog(ui: Ui, data: Snapshot) {
    var endpoint by remember { mutableStateOf(data.settings["endpoint"].orEmpty()) }
    var device by remember { mutableStateOf(data.settings["device"].orEmpty()) }
    var phone by remember { mutableStateOf(data.name(PHONE)) }
    var desktop by remember { mutableStateOf(data.name(DESKTOP)) }
    val valid = endpoint.isBlank() || (runCatching { validatedEndpoint(endpoint) }.isSuccess && device.matches(Regex("[a-zA-Z0-9._-]{1,80}")))
    var detaching by remember { mutableStateOf(false) }
    val previous = data.settings["paired"]
    val changed = previous != null && endpoint.isNotBlank() && previous != validatedOrBlank(endpoint)
    SimpleDialog("Relay HTTPS", ui::close, "Salva", valid && !changed && !ui.busy && phone.isNotBlank() && desktop.isNotBlank(), {
        ui.save("Impostazioni salvate") {
            val address = validatedOrBlank(endpoint)
            change(plan = true) {
                save(Setting("endpoint", address))
                if (address.isNotBlank()) save(Setting("paired", address))
                save(Setting("device", device))
                devices().filter { it.id != BAND }.forEach { save(it.copy(name = if (it.id == PHONE) phone else desktop)) }
            }
            if (address.isNotBlank()) publishSettings()
        }
    }, secure = true) {
        Input("Indirizzo HTTPS", endpoint) { endpoint = it.trim().take(500) }
        Input("ID assegnato al telefono", device) { device = it.trim().take(80) }
        Input("Nome del telefono", phone) { phone = it.take(30) }
        Input("Nome del computer", desktop) { desktop = it.take(30) }
        if (changed) Text("Sospendi il collegamento e dissocia il relay prima di sceglierne un altro.", color = scheme.error)
        if (!previous.isNullOrBlank()) {
            if (!data.settings["endpoint"].isNullOrBlank()) {
                TextButton(onClick = {
                    ui.save("Relay sospeso") { change(plan = true) { save(Setting("endpoint", "")) } }
                }) { Text("Sospendi collegamento") }
            } else {
                if (endpoint.isBlank()) TextButton(onClick = { endpoint = previous }) { Text("Riprendi con lo stesso relay") }
                if (!detaching) TextButton(onClick = { detaching = true }) { Text("Dissocia relay", color = scheme.error) }
                else {
                    Text("Dissociando elimini la credenziale locale del relay, i messaggi non inviati e i relativi conflitti. Le sveglie e lo storico restano sul dispositivo. Revoca anche l’accesso sul server.")
                    if (data.agenda.any { it.state == "active" }) Text("Arresta prima le sveglie in corso.", color = scheme.error)
                    else Warning("Conferma dissociazione") { ui.save("Relay dissociato") { detachPeer() } }
                }
            }
        }
        Text("Il relay riceve regole, associazioni locali, sveglie condivise, arresti e telemetria. Ogni dispositivo richiede una credenziale propria.")
        if (Secret.BACKEND !in data.secrets) Text("Imposta anche la credenziale dispositivo nelle Impostazioni.", color = scheme.error)
    }
}
private fun validatedOrBlank(value: String) = runCatching { validatedEndpoint(value) }.getOrDefault("")

@Composable
fun RetryDialog(ui: Ui, data: Snapshot) {
    var retry by remember { mutableStateOf(data.settings["retry"] ?: "5") }
    var threshold by remember { mutableStateOf(data.settings["threshold"] ?: "3") }
    SimpleDialog("Tentativi e avvisi", ui::close, "Salva",
        (retry.toIntOrNull() ?: 0) in 1..600 && (threshold.toIntOrNull() ?: 0) in 1..100, {
            ui.save { change { save(Setting("retry", retry)); save(Setting("threshold", threshold)) } }
        }) {
        Input("Attesa iniziale · secondi", retry, true) { retry = it.take(3) }
        Input("Errori consecutivi prima dell’avviso", threshold, true) { threshold = it.take(3) }
        Text("L’attesa raddoppia fino a un’ora. Android può posticipare i tentativi in background.")
    }
}

@Composable
fun ConflictDialog(ui: Ui, editor: Editor.Conflict) {
    SimpleDialog("Modifiche concorrenti", ui::close) {
        Text("Il dispositivo e il servizio hanno modificato la stessa configurazione. Scegli quale conservare.")
        listOf(true, false).forEach { keep ->
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                ui.save("Conflitto risolto") {
                    if (editor.google) resolveCalendar(editor.key, keep) else resolveRelay(editor.key, keep)
                }
            }) { Text(if (keep) "Mantieni modifiche locali" else "Usa versione remota") }
        }
    }
}
