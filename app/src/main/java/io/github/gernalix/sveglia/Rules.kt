package io.github.gernalix.sveglia

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

fun LazyListScope.rules(ui: Ui, data: Snapshot) {
    if (data.catalog.rules.isEmpty()) item {
        Panel(onClick = { ui.editor = Editor.RuleForm() }) {
            TitleLine("Crea una regola", "Imposta sveglie anche per eventi aggiunti da servizi esterni.")
        }
    }
    items(data.catalog.rules, key = { it.id }) { rule ->
        Panel(onClick = { ui.editor = Editor.RuleForm(rule.id) }) {
            Toggle(rule.name, rule.enabled, "Priorità ${rule.priority} · " +
                when { rule.exclude -> "Esclusione"; rule.alarms.size == 1 -> "1 sveglia"; else -> "${rule.alarms.size} sveglie" }) {
                ui.save(dismiss = false) { saveRule(rule.copy(enabled = it)) }
            }
            Text(rule.conditions.joinToString(if (rule.any) " oppure " else " e ") {
                fields[it.field] + (if (it.negate) " ≠ " else " · ") + it.value
            }, style = type.bodyMedium, color = scheme.onSurfaceVariant)
            TextButton(onClick = { ui.editor = Editor.RuleForm(rule.id) }) { Text("Modifica e anteprima") }
        }
    }
}

private data class Draft(val field: String = "title", val value: String = "", val negate: Boolean = false) {
    fun condition() = Condition(field, value.trim(), negate)
}

@Composable
private fun ConditionEdit(draft: Draft, data: Snapshot, remove: (() -> Unit)?, update: (Draft) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { menu = true }, modifier = Modifier.weight(1f)) { Text(fields.getValue(draft.field)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                fields.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        menu = false
                        update(draft.copy(field = key, value = when (key) {
                            "recurring", "allDay" -> "true"
                            "time" -> "08:00-18:00"
                            "weekday" -> "1,2,3,4,5"
                            else -> ""
                        }))
                    })
                }
            }
            if (remove != null) IconButton(onClick = remove) { Icon(Icons.Outlined.Delete, "Rimuovi condizione") }
        }
        when (draft.field) {
            "recurring", "allDay" -> Toggle("Sì", draft.value == "true") { update(draft.copy(value = it.toString())) }
            "calendar" -> {
                data.calendars.filter { it.selected }.forEach { cal ->
                    Choice(cal.name, cal.id == draft.value) { update(draft.copy(value = cal.id)) }
                }
                if (data.calendars.none { it.selected }) Text("Seleziona prima un calendario nella sezione Eventi.")
            }
            "weekday" -> {
                val days = draft.value.split(',').mapNotNull { it.toIntOrNull() }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Lun", "Mar", "Mer", "Gio", "Ven", "Sab", "Dom").forEachIndexed { index, label ->
                        val n = index + 1
                        Choice(label, n in days) {
                            val next = if (n in days) days - n else days + n
                            update(draft.copy(value = next.sorted().joinToString(",")))
                        }
                    }
                }
            }
            else -> Input(when (draft.field) {
                "time" -> "HH:mm-HH:mm"
                "keywords" -> "Parole separate da virgole"
                "kind" -> "Tipo Google, es. focusTime"
                else -> "Contiene"
            }, draft.value) { update(draft.copy(value = it.take(256))) }
        }
        Toggle("Nega condizione", draft.negate) { update(draft.copy(negate = it)) }
    }
}

@Composable
fun RuleEditor(ui: Ui, data: Snapshot, id: String?) {
    val old = data.catalog.rules.find { it.id == id }
    val key = remember { id ?: freshId() }
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var enabled by remember { mutableStateOf(old?.enabled ?: true) }
    var any by remember { mutableStateOf(old?.any ?: false) }
    var exclude by remember { mutableStateOf(old?.exclude ?: false) }
    var priority by remember { mutableStateOf(old?.priority?.toString() ?: "0") }
    var list by remember { mutableStateOf(old?.alarms ?: listOf(Spec(minutes = -15))) }
    var clauses by remember { mutableStateOf(old?.conditions?.map { Draft(it.field, it.value, it.negate) } ?: listOf(Draft())) }
    val rule = runCatching { Rule(key, name.trim(), priority.toInt(), enabled, any, exclude, clauses.map { it.condition() }, list) }.getOrNull()
    val preview = remember(rule, data.catalog.items) {
        if (rule == null) emptyList() else data.catalog.items.filter { rule.matches(it) && it.end >= now() }
    }
    SimpleDialog(if (old == null) "Nuova regola" else "Modifica regola", ui::close, "Salva regola",
        !ui.busy && rule != null, onConfirm = { ui.save("Regola salvata") { saveRule(checkNotNull(rule)) } }) {
        Input("Nome", name) { name = it.take(100) }
        Input("Priorità · prevale la più alta", priority) { priority = it.take(5) }
        Toggle("Attiva", enabled) { enabled = it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Tutte · AND", !any) { any = false }
            Choice("Almeno una · OR", any) { any = true }
        }
        clauses.forEachIndexed { index, clause ->
            ConditionEdit(clause, data, if (clauses.size == 1) null else ({
                clauses = clauses.filterIndexed { i, _ -> i != index }
            })) { next -> clauses = clauses.toMutableList().apply { set(index, next) } }
        }
        if (clauses.size < 20) OutlinedButton(onClick = { clauses = clauses + Draft() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Add, null)
            Text("Condizione")
        }
        Toggle("Escludi gli eventi", exclude, "Le scelte manuali hanno sempre precedenza") { exclude = it }
        if (!exclude) SpecList(data, list) { list = it }
        HorizontalDivider()
        if (rule != null) {
            Text("Anteprima · ${preview.size} eventi corrispondenti", style = type.titleMedium)
            preview.take(12).forEach { item -> Text(format(item.start, "dd/MM HH:mm") + " · " + item.title) }
            if (preview.size > 12) Text("Altri risultati · " + (preview.size - 12))
        } else Text("Completa il nome, le condizioni, la priorità e le sveglie.", color = scheme.onSurfaceVariant)
        if (old != null) TextButton(onClick = { ui.save("Regola rimossa") { deleteRule(old.id) } }) {
            Text("Elimina regola", color = scheme.error)
        }
    }
}
