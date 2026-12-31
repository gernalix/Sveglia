package io.github.gernalix.sveglia

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

val Pine = Color(0xFF123E39)
val Lime = Color(0xFFD8F6A5)
val Peach = Color(0xFFFFBF91)

@Composable
fun EverywhereTheme(content: @Composable () -> Unit) {
    val light = lightColorScheme(
        primary = Color(0xFF146858), onPrimary = Color.White, primaryContainer = Lime,
        onPrimaryContainer = Pine, secondary = Color(0xFF3A6058),
        secondaryContainer = Color(0xFFD8EBE1), onSecondaryContainer = Pine,
        background = Color(0xFFF6F8F3), surface = Color(0xFFF6F8F3),
        surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFEBF0E9),
        surfaceContainerLow = Color(0xFFF1F4ED), onSurface = Color(0xFF172E2C),
        onSurfaceVariant = Color(0xFF516561), outlineVariant = Color(0xFFDCE4DB),
        outline = Color(0xFF73837C), error = Color(0xFFA63823), errorContainer = Color(0xFFFFE6D9),
        onErrorContainer = Color(0xFF70230F),
    )
    val dark = darkColorScheme(
        primary = Lime, onPrimary = Pine, primaryContainer = Color(0xFF2C5345),
        onPrimaryContainer = Lime, secondaryContainer = Color(0xFF254C46),
        onSecondaryContainer = Color(0xFFE0F8EC), background = Color(0xFF0F1F1E), surface = Color(0xFF0F1F1E),
        surfaceContainer = Color(0xFF192F2C), surfaceContainerHigh = Color(0xFF25423D),
        surfaceContainerLow = Color(0xFF112523), onSurface = Color(0xFFEDF6F1),
        onSurfaceVariant = Color(0xFFB8CDC3), outlineVariant = Color(0xFF3E5750),
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

val scheme @Composable get() = MaterialTheme.colorScheme
val type @Composable get() = MaterialTheme.typography
val uiZone: ZoneId get() = ZoneId.systemDefault()
fun dateTime(ms: Long): LocalDateTime = Instant.ofEpochMilli(ms).atZone(uiZone).toLocalDateTime()
fun format(ms: Long, pattern: String = "HH:mm"): String = dateTime(ms).format(DateTimeFormatter.ofPattern(pattern, Locale.ITALY))
fun Occurrence.displayDay(): LocalDate = if (allDay) localTime(start, ZoneId.of(zone)).toLocalDate()
    else dateTime(start).toLocalDate()
fun Occurrence.displayTime(): String {
    if (allDay) {
        val last = localTime(end, ZoneId.of(zone)).toLocalDate().minusDays(1)
        return if (last > displayDay()) "Giornata intera · fino al " + last.format(DateTimeFormatter.ofPattern("d MMM", Locale.ITALY))
        else "Giornata intera"
    }
    val finish = if (dateTime(end).toLocalDate() != displayDay()) format(end, "dd/MM HH:mm") else format(end)
    return format(start) + " – " + finish
}
fun dayText(day: LocalDate): String {
    val prefix = when (day) {
        LocalDate.now() -> "Oggi"
        LocalDate.now().plusDays(1) -> "Domani"
        else -> day.format(DateTimeFormatter.ofPattern("EEEE", Locale.ITALY)).replaceFirstChar { it.titlecase(Locale.ITALY) }
    }
    return prefix + ", " + day.format(DateTimeFormatter.ofPattern(if (day.year == LocalDate.now().year) "d MMMM" else "d MMMM yyyy", Locale.ITALY))
}
fun originText(origin: String, catalog: Catalog, rule: String?) = when (origin) {
    "rule" -> catalog.rules.find { it.id == rule }?.name ?: "Regola"
    "manual" -> "Manuale"
    "calendar" -> "Google Calendar"
    else -> origin.removePrefix("app:")
}
fun deviceIcon(id: String) = when (id) {
    DESKTOP -> Icons.Outlined.Computer
    BAND -> Icons.Outlined.Watch
    else -> Icons.Outlined.PhoneAndroid
}
fun stateText(state: String?) = when (state) {
    "scheduled" -> "Programmata"
    "pending", "sent", "received" -> "In attesa"
    "failed" -> "Non riuscita"
    "offline" -> "Non raggiungibile"
    "fired" -> "Attivata"
    "missed" -> "Mancata"
    "stopped" -> "Arrestata"
    "cancelled" -> "Annullata"
    "active" -> "In corso"
    "applied", "synced" -> "Applicata"
    "conflict" -> "Conflitto"
    "local" -> "Solo locale"
    "invalid" -> "Non valida"
    else -> "Non verificabile"
}

@Composable
fun ClockFace(time: LocalTime, modifier: Modifier) {
    Canvas(modifier) {
        val r = size.minDimension / 2f
        fun point(mark: Float, fraction: Float): Offset {
            val a = 2 * PI * mark / 60 - PI / 2
            return center + Offset((cos(a) * r * fraction).toFloat(), (sin(a) * r * fraction).toFloat())
        }
        drawCircle(Lime.copy(alpha = 0.06f), r)
        for (i in 0 until 60) {
            val major = i % 5 == 0
            drawLine(if (major) Lime else Color(0xFF649184), point(i.toFloat(), if (major) 0.81f else 0.9f),
                point(i.toFloat(), 0.94f), r * if (major) 0.044f else 0.014f, StrokeCap.Round)
        }
        drawLine(Peach, center, point((time.hour % 12) * 5 + time.minute / 12f, .52f), r * .095f, StrokeCap.Round)
        drawLine(Lime, center, point(time.minute.toFloat(), .72f), r * .068f, StrokeCap.Round)
        drawCircle(Pine, .075f * r)
        drawCircle(Lime, .074f * r, style = Stroke(.04f * r))
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer) {
        val action = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
        Column(action.padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun TitleLine(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = type.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = type.bodyMedium, color = scheme.onSurfaceVariant)
    }
}

@Composable
fun Toggle(title: String, checked: Boolean, subtitle: String? = null, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TitleLine(title, subtitle, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = set)
    }
}

@Composable
fun Choice(label: String, chosen: Boolean, icon: ImageVector? = null, choose: () -> Unit) {
    FilterChip(selected = chosen, onClick = choose, label = { Text(label) },
        leadingIcon = if (icon == null) null else { { Icon(icon, null, Modifier.size(18.dp)) } })
}

@Composable
fun SimpleDialog(
    title: String, close: () -> Unit, confirm: String? = null, enabled: Boolean = true,
    onConfirm: () -> Unit = {}, secure: Boolean = false, content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)) {
        Box(Modifier.padding(14.dp).widthIn(max = 540.dp)) {
            Surface(shape = RoundedCornerShape(28.dp), color = scheme.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = type.titleLarge, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = close) { Icon(Icons.Outlined.Close, "Chiudi") }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                    if (confirm != null) Button(onClick = onConfirm, enabled = enabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), colors = ButtonDefaults.buttonColors()) {
                        Text(confirm, style = type.titleMedium)
                    }
                }
            }
        }
    }
}

@Composable
fun DateButton(date: LocalDate, modifier: Modifier = Modifier, select: (LocalDate) -> Unit) {
    val context = LocalContext.current
    OutlinedButton(modifier = modifier, onClick = {
        DatePickerDialog(context, { _, y, m, d -> select(LocalDate.of(y, m + 1, d)) },
            date.year, date.monthValue - 1, date.dayOfMonth).show()
    }) { Text(date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ITALY))) }
}

@Composable
fun TimeButton(time: LocalTime, modifier: Modifier = Modifier, select: (LocalTime) -> Unit) {
    val context = LocalContext.current
    OutlinedButton(modifier = modifier, onClick = {
        TimePickerDialog(context, { _, h, m -> select(LocalTime.of(h, m)) }, time.hour, time.minute, true).show()
    }) { Text(time.format(DateTimeFormatter.ofPattern("HH:mm")), style = type.headlineSmall) }
}
