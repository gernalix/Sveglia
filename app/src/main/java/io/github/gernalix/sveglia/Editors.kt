package io.github.gernalix.sveglia

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

fun offsetText(spec: Spec): String {
    val ref = if (spec.anchor == "end") "fine" else "inizio"
    return when {
        spec.minutes < 0 -> "${-spec.minutes} min prima · $ref"
        spec.minutes > 0 -> "${spec.minutes} min dopo · $ref"
        else -> if (spec.anchor == "end") "Alla fine" else "All’inizio"
    }
}

@Composable
fun Input(label: String, value: String, numeric: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, singleLine = true, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text))
}

@Composable
fun SpecEditor(data: Snapshot, spec: Spec, relative: Boolean, set: (Spec) -> Unit) {
    if (relative) {
        var before by remember { mutableStateOf(spec.minutes <= 0) }
        var minutes by remember { mutableStateOf(abs(spec.minutes).toString()) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Inizio", spec.anchor == "start") { set(spec.copy(anchor = "start")) }
            Choice("Fine", spec.anchor == "end") { set(spec.copy(anchor = "end")) }
        }
        Input("Minuti · massimo 10.080", minutes, true) { raw ->
            val n = raw.toIntOrNull() ?: 0
            if ((raw.isEmpty() || raw.toIntOrNull() != null) && n in 0..10080) {
                minutes = raw
                set(spec.copy(minutes = if (before) -n else n))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Prima", before) { before = true; set(spec.copy(minutes = -abs(spec.minutes))) }
            Choice("Dopo", !before) { before = false; set(spec.copy(minutes = abs(spec.minutes))) }
        }
    }
    Text("Dispositivi", style = type.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        targets.forEach { id ->
            Choice(data.name(id), id in spec.devices, deviceIcon(id)) {
                val list = if (id in spec.devices) spec.devices - id else spec.devices + id
                if (list.isNotEmpty()) set(spec.copy(devices = list))
            }
        }
    }
    if (DESKTOP in spec.devices && data.settings["endpoint"].isNullOrEmpty()) {
        val message = if (relative) "Senza relay Fedora legge solo gli allarmi salvati su Calendar."
            else "Configura il relay per inviare la sveglia manuale a Fedora."
        Text(message, color = scheme.error)
    }
    if (BAND in spec.devices && data.settings["bandEnabled"] != "1")
        Text("Attiva Gadgetbridge da Dispositivi.", color = scheme.error)
    if (spec.devices.any { it != BAND }) {
        Text("Suono", style = type.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Sistema", "Impulsi", "Continuo").forEachIndexed { index, label ->
                Choice(label, soundNames[index] == spec.sound) { set(spec.copy(sound = soundNames[index])) }
            }
        }
        Text("Intensità · ${spec.volume}% del volume sveglie", style = type.bodyMedium)
        Slider(spec.volume.toFloat(), { set(spec.copy(volume = it.roundToInt())) }, valueRange = 1f..100f)
    }
    if (PHONE in spec.devices) Toggle("Vibrazione", spec.vibrate) { set(spec.copy(vibrate = it)) }
    if (DESKTOP in spec.devices) Toggle("Arresto sincronizzato", spec.syncStop,
        "Telefono e Fedora, quando raggiungibili") { set(spec.copy(syncStop = it)) }
}

@Composable
fun ManualEditor(ui: Ui, data: Snapshot, id: String?) {
    val current = data.catalog.manual[id]
    val initial = remember { current?.first?.due?.let(::dateTime) ?: LocalDateTime.now().plusMinutes(10).withSecond(0).withNano(0) }
    var day by remember { mutableStateOf(initial.toLocalDate()) }
    var time by remember { mutableStateOf(initial.toLocalTime().withSecond(0).withNano(0)) }
    var title by remember { mutableStateOf(current?.first?.title.orEmpty()) }
    var spec by remember { mutableStateOf(current?.second ?: Spec()) }
    val local = day.atTime(time)
    val offsets = uiZone.rules.getValidOffsets(local)
    var later by remember(day, time) {
        mutableStateOf(offsets.size == 2 && current?.first?.due == local.toInstant(offsets.last()).toEpochMilli())
    }
    val due = offsets.getOrNull(if (later) 1 else 0)?.let { local.toInstant(it).toEpochMilli() } ?: 0L
    val disabled = current?.first?.enabled == false
    var deleting by remember { mutableStateOf(false) }
    val heading = when { id == null -> "Nuova sveglia"; disabled -> "Riattiva sveglia"; else -> "Modifica sveglia" }
    SimpleDialog(heading, ui::close, if (disabled) "Salva e riattiva" else "Salva",
        !ui.busy && due > now() && (id == null || current != null), onConfirm = {
            ui.save("Sveglia salvata") {
                val old = current?.first
                manual(ManualRow(spec.id, title.trim().ifEmpty { "Sveglia" }, due, old?.origin ?: "manual", old?.owner), spec)
            }
        }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DateButton(day, Modifier.weight(1.3f)) { day = it }
            TimeButton(time, Modifier.weight(1f)) {
                time = it
                if (id == null && day == LocalDate.now() && it <= LocalTime.now()) day = day.plusDays(1)
            }
        }
        when {
            offsets.isEmpty() -> Text("Quest’ora non esiste nel fuso corrente.", color = scheme.error)
            offsets.size == 2 -> Toggle("Seconda occorrenza", later, "Cambio d’ora · UTC" + offsets[if (later) 1 else 0]) { later = it }
            due <= now() -> Text("Scegli un orario futuro.", color = scheme.error)
            else -> Text(dayText(day) + " · " + uiZone.id, style = type.bodySmall)
        }
        Input("Titolo", title) { title = it.take(180) }
        SpecEditor(data, spec, false) { spec = it }
        if (id != null && disabled) {
            if (deleting) Warning("Elimina definitivamente questa sveglia") {
                ui.save("Sveglia eliminata") { deleteManual(id) }
            } else TextButton(onClick = { deleting = true }) { Text("Elimina", color = scheme.error) }
        }
    }
}

@Composable
fun SpecList(data: Snapshot, specs: List<Spec>, update: (List<Spec>) -> Unit) {
    var expanded by remember { mutableStateOf(specs.singleOrNull()?.id) }
    specs.forEachIndexed { index, spec ->
        androidx.compose.runtime.key(spec.id) {
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(offsetText(spec), style = type.titleMedium)
                        Text(spec.devices.joinToString(" · ") { data.name(it) }, style = type.bodySmall)
                    }
                    TextButton(onClick = { expanded = if (expanded == spec.id) null else spec.id }) {
                        Text(if (expanded == spec.id) "Chiudi" else "Modifica")
                    }
                    IconButton(onClick = { update(specs - spec) }) { Icon(Icons.Outlined.Delete, "Rimuovi sveglia") }
                }
                if (expanded == spec.id) SpecEditor(data, spec, true) { next ->
                    update(specs.toMutableList().apply { set(index, next) })
                }
            }
        }
    }
    if (specs.size < 32) OutlinedButton(onClick = {
        val spec = Spec(minutes = -15)
        update(specs + spec)
        expanded = spec.id
    }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Outlined.Add, null)
        Text("Aggiungi sveglia")
    }
}

fun LazyListScope.events(ui: Ui, data: Snapshot, authorize: () -> Unit) {
    item {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TitleLine("Google Calendar", if (data.settings["google"] == "1") "Scegli i calendari da monitorare" else null,
                    Modifier.weight(1f))
                if (data.settings["google"] == "1") IconButton(onClick = {
                    Work.refresh(ui.repo.context, true); ui.tell("Riconciliazione richiesta")
                }) { Icon(Icons.Outlined.Refresh, "Riconcilia ora") }
            }
            if (data.settings["google"] == "1") {
                data.calendars.forEach { cal ->
                    val label = when {
                        cal.error != null -> cal.error
                        !cal.writable -> "Sola lettura · associazioni locali"
                        cal.lastSync > 0 -> "Aggiornato " + format(cal.lastSync, "d MMM · HH:mm")
                        else -> null
                    }
                    Toggle(cal.name, cal.selected, label) { selected ->
                        ui.save(dismiss = false) { chooseCalendar(cal.id, selected); Work.refresh(context, true) }
                    }
                }
                TextButton(onClick = authorize) { Text("Aggiorna elenco calendari") }
            } else {
                Text("Associa le sveglie agli eventi singoli o alle serie. Le descrizioni degli eventi rimangono invariate.")
                Button(onClick = authorize) { Text("Collega account Google") }
            }
        }
    }
    val future = data.catalog.items.filter { it.end >= now() || data.catalog.plans(it).any { p -> p.at >= now() } }
    if (future.isEmpty() && data.calendars.any { it.selected }) item { Text("Nessun evento futuro sincronizzato.") }
    future.groupBy { it.displayDay() }.toSortedMap().forEach { (day, rows) ->
        item { Text(dayText(day), Modifier.padding(top = 8.dp), style = type.titleMedium) }
        items(rows, key = { it.key }) { event ->
            val plans = data.catalog.plans(event)
            Panel(onClick = { ui.editor = Editor.Event(event.key) }) {
                TitleLine(event.title, event.displayTime() +
                    if (event.series != null) " · Serie" else "")
                Text(if (plans.isEmpty()) "Aggiungi sveglia" else plans.joinToString(" · ") { format(it.at, "dd/MM HH:mm") },
                    color = scheme.primary)
                val issue = data.policies.find { it.key == event.key || it.key == event.masterKey }?.issue
                if (issue != null) Text(issue, color = scheme.error)
            }
        }
    }
}

@Composable
fun EventEditor(ui: Ui, data: Snapshot, editor: Editor.Event) {
    val event = data.catalog.items.find { it.key == editor.key }
    if (event == null) { SimpleDialog("Evento rimosso", ui::close) { Text("Aggiorna il calendario.") }; return }
    val key = if (editor.series) checkNotNull(event.masterKey) else event.key
    val policy = data.catalog.policies[key]
    val cal = data.calendars.find { it.id == event.calendar }
    var list by remember(key) { mutableStateOf(if (editor.series) {
        planFor(event, null, policy, data.catalog.rules).map { it.spec }
    } else data.catalog.plans(event).map { it.spec }) }
    val fits = cal?.writable != true || runCatching { Policy(key, (policy?.revision ?: 0) + 1, list).forCalendar() }.isSuccess
    SimpleDialog(event.title, ui::close, "Salva", !ui.busy && fits, onConfirm = {
        ui.save("Impostazioni dell’evento salvate") { customize(key, list) }
    }) {
        Text(dayText(event.displayDay()) + " · " + event.displayTime())
        if (!event.allDay && event.zone != uiZone.id) {
            val source = localTime(event.start, java.time.ZoneId.of(event.zone))
            Text("Ora dell’evento · " + source.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm VV")),
                style = type.bodySmall)
            Text("Ora visualizzata · " + uiZone.id, style = type.bodySmall)
        }
        if (event.series != null) {
            Column {
                Choice("Solo questa occorrenza", !editor.series) { ui.editor = editor.copy(series = false) }
                Choice("Tutte le occorrenze della serie", editor.series) { ui.editor = editor.copy(series = true) }
            }
        }
        if (cal?.writable != true) Text("Calendario in sola lettura. Le associazioni restano locali e possono usare il relay.")
        if (list.isEmpty()) Text("Salvando senza sveglie escludi anche le regole automatiche.")
        SpecList(data, list) { list = it }
        if (!fits) Text("Superato il limite della proprietà privata di Google Calendar.", color = scheme.error)
        if (policy?.alarms != null) TextButton(onClick = {
            ui.save("Ereditarietà ripristinata") { customize(key, null) }
        }) { Text(if (event.series != null && !editor.series) "Ripristina dalla serie" else "Ripristina regole automatiche") }
    }
}
