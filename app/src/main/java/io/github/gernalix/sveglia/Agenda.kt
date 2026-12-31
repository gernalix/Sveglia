package io.github.gernalix.sveglia

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.AlarmOff
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.max

@Composable
fun Warning(text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = scheme.errorContainer, shape = RoundedCornerShape(18.dp),
        contentColor = scheme.onErrorContainer) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.ErrorOutline, null)
            Text(text, Modifier.weight(1f), style = type.bodyMedium, fontWeight = FontWeight.Medium)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Dettagli")
        }
    }
}

private fun eta(at: Long, tick: Long): String {
    val minutes = max(0, (at - tick + 59999) / 60000)
    return when {
        minutes == 0L -> "Ora"
        minutes < 60 -> "Tra $minutes min"
        minutes < 1440 -> "Tra " + minutes / 60 + " h " + minutes % 60 + " min"
        else -> "Tra " + minutes / 1440 + " g " + minutes % 1440 / 60 + " h"
    }
}

@Composable
fun NextPanel(ui: Ui, data: Snapshot, row: Scheduled?, tick: Long) {
    Surface(onClick = { ui.editor = if (row == null) Editor.Manual() else Editor.Detail(row.run) },
        shape = RoundedCornerShape(28.dp), color = Pine, contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(21.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fontScale = LocalDensity.current.fontScale
                val wide = maxWidth >= 108.dp + (175 * fontScale).dp
                val digits = if (wide) 54.sp else minOf(46f, maxWidth.value / (2.65f * fontScale)).sp
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (row == null) "PER INIZIARE" else "PROSSIMA SVEGLIA", color = Lime, style = type.labelMedium,
                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        if (row == null) {
                            Text("Nessuna sveglia in programma", style = type.headlineSmall, fontWeight = FontWeight.Medium)
                        } else {
                            Text(format(row.due), fontSize = digits,
                                lineHeight = 62.sp, maxLines = 1,
                                letterSpacing = (-2).sp, fontWeight = FontWeight.Medium)
                            Text(eta(row.due, tick), style = type.bodyMedium, color = Lime)
                        }
                    }
                    if (wide) ClockFace(row?.let { dateTime(it.due).toLocalTime() } ?: LocalTime.of(7, 0), Modifier.size(100.dp))
                }
            }
            if (row == null) {
                Button(onClick = { ui.editor = Editor.Manual() },
                    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Pine)) {
                    Icon(Icons.Outlined.Add, null)
                    Text("Crea sveglia", Modifier.padding(start = 4.dp))
                }
            } else {
                HorizontalDivider(color = Color.White.copy(alpha = .17f))
                Text(row.title, style = type.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(dayText(dateTime(row.due).toLocalDate()) + " · " + originText(row.origin, data.catalog, row.rule),
                    color = Color(0xFFD6E8DF), style = type.bodyMedium)
                Destinations(data, row, true)
            }
        }
    }
}

@Composable
private fun Destinations(data: Snapshot, row: Scheduled, dark: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        row.spec().devices.forEach { device ->
            val state = data.state(row.run, device)?.state
            val color = when (state) {
                "scheduled" -> if (dark) Lime else scheme.primary
                "offline", "failed" -> if (dark) Peach else scheme.error
                else -> if (dark) Color(0xFFD1E4DD) else scheme.onSurfaceVariant
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(deviceIcon(device), null, Modifier.size(16.dp), tint = color)
                Text(data.name(device) + " · " + stateText(state), style = type.labelMedium, color = color)
            }
        }
    }
}

fun LazyListScope.agenda(ui: Ui, data: Snapshot, issues: List<String>, tick: Long) {
    val planned = data.agenda.filter { it.state == "planned" }
    val active = data.agenda.filter { it.state == "active" }
    if (issues.isNotEmpty()) item {
        Warning(issues.first() + if (issues.size > 1) "  (+" + (issues.size - 1) + ")" else "") { ui.go(Page.SETTINGS) }
    }
    if (data.problems.isNotEmpty() || data.conflicts.isNotEmpty() || data.policies.any { it.state == "conflict" }) item {
        Warning("Sincronizzazione da verificare") { ui.go(Page.DEVICES) }
    }
    items(active, key = { "active:" + it.run }) { item ->
        Warning("In corso · " + item.title) { ui.repo.context.startActivity(Intent(ui.repo.context, RingActivity::class.java)
            .setData(runUri(item.run)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }
    item { NextPanel(ui, data, planned.firstOrNull(), tick) }
    val disabled = data.catalog.manual.values.filterNot { it.first.enabled }.sortedBy { it.first.due }
    if (planned.isEmpty() && disabled.isEmpty()) item {
        Panel(onClick = { ui.go(Page.EVENTS) }) {
            TitleLine(if (data.settings["google"] == "1") "Scegli un evento" else "Collega Google Calendar",
                "Associa sveglie agli appuntamenti futuri.")
        }
    }
    planned.drop(1).groupBy { dateTime(it.due).toLocalDate() }.forEach { (day, rows) ->
        item { Text(dayText(day), Modifier.padding(top = 8.dp), style = type.titleMedium, fontWeight = FontWeight.Bold) }
        items(rows, key = { it.run }) { row ->
            Panel(onClick = { ui.editor = Editor.Detail(row.run) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(format(row.due), style = type.headlineSmall, fontWeight = FontWeight.SemiBold)
                    TitleLine(row.title, originText(row.origin, data.catalog, row.rule), Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Apri")
                }
                Destinations(data, row, false)
            }
        }
    }
    if (disabled.isNotEmpty()) item {
        Text("Disattivate", Modifier.padding(top = 8.dp), style = type.titleMedium, fontWeight = FontWeight.Bold)
    }
    items(disabled, key = { "off:" + it.first.id }) { (row, _) ->
        Panel(onClick = { ui.editor = Editor.Manual(row.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Icons.Outlined.AlarmOff, null, tint = scheme.onSurfaceVariant)
                TitleLine(row.title, format(row.due, "d MMM yyyy · HH:mm"), Modifier.weight(1f))
                TextButton(onClick = { ui.editor = Editor.Manual(row.id) }) { Text("Riattiva") }
            }
        }
    }
}

@Composable
fun DetailDialog(ui: Ui, data: Snapshot, run: String) {
    val row = data.agenda.find { it.run == run }
    if (row == null) { SimpleDialog("Sveglia aggiornata", ui::close) { Text("Controlla Agenda o Storico.") }; return }
    val spec = row.spec()
    val item = data.catalog.items.find { it.key == row.occurrence }
    var confirm by remember { mutableStateOf(false) }
    SimpleDialog(row.title, ui::close, if (item == null) "Modifica" else "Modifica evento", !ui.busy, onConfirm = {
        ui.editor = if (item == null) Editor.Manual(spec.id) else Editor.Event(item.key)
    }) {
        Text(format(row.due, "EEE d MMM yyyy · HH:mm"), style = type.headlineSmall)
        Text(originText(row.origin, data.catalog, row.rule), color = scheme.onSurfaceVariant)
        if (item != null) {
            Text(dayText(item.displayDay()) + " · " + item.displayTime())
            Text(offsetText(spec))
        }
        spec.devices.forEach { device ->
            val state = data.state(run, device)
            Panel { TitleLine(data.name(device) + " · " + stateText(state?.state), state?.detail) }
        }
        if (confirm) {
            Warning("Conferma disattivazione di questa sveglia") {
                ui.save("Sveglia disattivata") {
                    if (item == null) disableManual(spec.id)
                    else customize(item.key, data.catalog.plans(item).map { it.spec }.filter { it.id != spec.id })
                }
            }
        } else TextButton(onClick = { confirm = true }) { Text("Disattiva", color = scheme.error) }
    }
}

@Composable
fun HistoryPage(ui: Ui, data: Snapshot) {
    var search by remember { mutableStateOf("") }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var device by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<String?>(null) }
    var selectedRule by remember { mutableStateOf<String?>(null) }
    var filters by remember { mutableStateOf(false) }
    val savedRules = (data.history.mapNotNull { past ->
        past.rule?.let { it to (past.ruleName ?: originText(past.origin, data.catalog, it)) }
    } + data.catalog.rules.map { it.id to it.name }).distinctBy { it.first }
    val rows = data.history.filter {
        (day == null || dateTime(it.due).toLocalDate() == day) &&
            (device == null || device in it.targets.split(",")) && (outcome == null || it.outcome == outcome) &&
            (it.title.contains(search, true) || (it.ruleName ?: originText(it.origin, data.catalog, it.rule)).contains(search, true)) &&
            (selectedRule == null || it.rule == selectedRule)
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageTitle("Storico") }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(search, { search = it }, Modifier.weight(1f), singleLine = true,
                    label = { Text("Evento o origine") })
                OutlinedButton(onClick = { filters = !filters }) {
                    Icon(Icons.Outlined.FilterList, null); Text("Filtri")
                }
            }
        }
        if (filters) item {
            Panel {
                Text("Data")
                DateButton(day ?: LocalDate.now()) { day = it }
                Text("Dispositivo")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    targets.forEach { d -> Choice(data.name(d), device == d) { device = if (device == d) null else d } }
                }
                Text("Esito")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    data.history.map { it.outcome }.distinct().forEach { s ->
                        Choice(stateText(s), outcome == s) { outcome = if (outcome == s) null else s }
                    }
                }
                if (savedRules.isNotEmpty()) {
                    Text("Regola")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        savedRules.forEach { (id, name) ->
                            Choice(name, selectedRule == id) { selectedRule = if (selectedRule == id) null else id }
                        }
                    }
                }
                TextButton(onClick = { day = null; device = null; outcome = null; selectedRule = null; search = "" }) {
                    Text("Azzera filtri")
                }
            }
        }
        if (rows.isEmpty()) item { Panel { TitleLine("Nessun risultato", "Qui troverai le sveglie passate e gli orari osservati.") } }
        items(rows, key = { it.run }) { r ->
            Panel(onClick = { ui.editor = Editor.TraceView(r.run) }) {
                Text(format(r.due, "d MMM · HH:mm") + "   " + stateText(r.outcome), color = scheme.primary)
                TitleLine(r.title, r.ruleName ?: originText(r.origin, data.catalog, r.rule))
            }
        }
        item { Box(Modifier.height(20.dp)) }
    }
}

private fun elapsedText(ms: Long): String = when {
    ms < 1000 -> "$ms ms"
    ms < 60_000 -> "${ms / 1000},${ms % 1000 / 100} s"
    else -> "${ms / 60_000} min ${ms % 60_000 / 1000} s"
}

@Composable
fun TraceDialog(ui: Ui, data: Snapshot, run: String) {
    val r = data.history.find { it.run == run } ?: return
    val traces = data.traces.filter { it.run == run }
    SimpleDialog(r.title, ui::close) {
        TitleLine("Prevista · " + format(r.due, "dd/MM/yyyy HH:mm:ss"), r.ruleName ?: originText(r.origin, data.catalog, r.rule))
        val first = traces.filter { it.state == "fired" }.minOfOrNull { it.at }
        val last = traces.filter { it.state == "stopped" }.maxOfOrNull { it.at }
        if (r.requestedBy != null) Text("Arresto richiesto da " + data.name(r.requestedBy))
        val startedHere = traces.firstOrNull { it.state == "fired" && it.device == r.requestedBy }?.at
        if (startedHere != null && r.requested != null && r.requested >= startedHere)
            Text("Reazione · " + elapsedText(r.requested - startedHere))
        if (first != null && last != null && last >= first) {
            val multiple = traces.filter { it.state == "fired" }.map { it.device }.distinct().size > 1
            Text((if (multiple) "Durata stimata · " else "Durata osservata · ") + elapsedText(last - first))
            if (multiple) Text("Gli orologi dei dispositivi possono essere sfalsati.", style = type.bodySmall)
        }
        if (r.error != null) Text(r.error, color = scheme.error)
        if (!data.settings["endpoint"].isNullOrBlank() && traces.lastOrNull { it.device == DESKTOP }?.state == "fired") {
            Button(onClick = {
                ui.save("Richiesta di arresto in coda") { stopDesktop(run) }
            }) { Text("Arresta su Fedora") }
        }
        for (device in r.targets.split(",")) {
            Panel {
                TitleLine(data.name(device), null)
                val events = traces.filter { it.device == device }
                events.forEach { e -> Text(format(e.at, "dd/MM HH:mm:ss") + " · " + stateText(e.state) +
                    (e.error?.let { " · $it" } ?: ""), style = type.bodyMedium) }
                val start = events.firstOrNull { it.state == "fired" }?.at
                val end = events.lastOrNull { it.state == "stopped" }?.at
                if (start != null && end != null && end >= start)
                    Text("Durata · " + elapsedText(end - start), style = type.labelLarge)
                if (device == BAND || events.none { it.state in listOf("fired", "missed") })
                    Text("Attivazione non verificabile", color = scheme.onSurfaceVariant)
            }
        }
    }
}
