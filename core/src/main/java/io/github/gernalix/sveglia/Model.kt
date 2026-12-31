package io.github.gernalix.sveglia

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.Locale

const val PRIVATE_KEY = "svegliaV1"
const val DAY = 86_400_000L
const val GRACE = 15 * 60_000L
const val PHONE = "android"
const val DESKTOP = "fedora"
const val BAND = "band"
val targets = listOf(PHONE, DESKTOP, BAND)
val soundNames = listOf("system", "pulse", "steady")
private val identifier = Regex("[a-zA-Z0-9._-]{1,80}")

fun JSONObject.keysOnly(vararg names: String) {
    require(keys().asSequence().all { it in names })
}
fun JSONObject.str(key: String) = (get(key) as? String) ?: error("Testo non valido")
fun JSONObject.flag(key: String) = (get(key) as? Boolean) ?: error("Booleano non valido")
fun JSONObject.number(key: String): Long = when (val v = get(key)) {
    is Long -> v
    is Int -> v.toLong()
    else -> error("Intero non valido")
}
fun JSONObject.integer(key: String): Int = Math.toIntExact(number(key))
fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
fun JSONArray.strings() = (0 until length()).map { get(it) as String }

data class Spec(
    val id: String = freshId(),
    val anchor: String = "start",
    val minutes: Int = 0,
    val devices: List<String> = listOf(PHONE),
    val sound: String = "system",
    val vibrate: Boolean = true,
    val volume: Int = 100,
    val syncStop: Boolean = true,
) {
    init {
        require(identifier.matches(id) && anchor in listOf("start", "end"))
        require(minutes in -10080..10080 && volume in 1..100 && sound in soundNames)
        require(devices.isNotEmpty() && devices.distinct() == devices && devices.all { it in targets })
    }
    fun json(): JSONObject = JSONObject().put("id", id).put("a", anchor).put("m", minutes)
        .put("d", JSONArray(devices)).put("s", sound).put("v", vibrate).put("p", volume).put("x", syncStop)
    companion object {
        fun parse(j: JSONObject): Spec {
            j.keysOnly("id", "a", "m", "d", "s", "v", "p", "x")
            return Spec(j.str("id"), j.str("a"), j.integer("m"), j.getJSONArray("d").strings(),
                j.str("s"), j.flag("v"), j.integer("p"), j.flag("x"))
        }
    }
}

fun List<Spec>.asArray() = JSONArray(map { it.json() })
fun List<Spec>.validated(): List<Spec> {
    require(size <= 32 && distinctBy { it.id }.size == size)
    return this
}
fun JSONArray.specs() = objects().map(Spec::parse).validated()

/** Una lista vuota rappresenta un'esclusione esplicita, null indica ereditarietà. */
data class Policy(val key: String, val revision: Long, val alarms: List<Spec>?) {
    init {
        require(Regex("[0-9a-f]{64}").matches(key) && revision > 0)
        alarms?.validated()
    }
    fun json(): JSONObject = JSONObject().put("v", 1).put("key", key).put("rev", revision)
        .put("alarms", alarms?.asArray() ?: JSONObject.NULL)
    fun forCalendar() = json().toString().also { require(it.toByteArray().size <= 1024) }
    companion object {
        fun parse(j: JSONObject): Policy {
            j.keysOnly("v", "key", "rev", "alarms")
            require(j.integer("v") == 1 && j.has("alarms"))
            return Policy(j.str("key"), j.number("rev"), if (j.isNull("alarms")) null else j.getJSONArray("alarms").specs())
        }
    }
}

data class Occurrence(
    val calendar: String,
    val event: String,
    val series: String?,
    val original: String?,
    val title: String,
    val description: String,
    val place: String,
    val organizer: String,
    val start: Long,
    val end: Long,
    val zone: String,
    val allDay: Boolean,
    val kind: String = "default",
    val etag: String = "",
) {
    val key = occurrenceId(calendar, event, series, original)
    val masterKey = series?.let { stableId("series", calendar, it) }
    init {
        require(calendar.isNotBlank() && event.isNotBlank() && end >= start)
        ZoneId.of(zone)
    }
}

val fields = linkedMapOf(
    "title" to "Titolo", "description" to "Descrizione", "place" to "Luogo",
    "calendar" to "Calendario", "organizer" to "Organizzatore", "weekday" to "Giorno",
    "time" to "Fascia oraria", "recurring" to "Ricorrente", "keywords" to "Parole chiave",
    "allDay" to "Giornata intera", "kind" to "Tipo di evento",
)
private fun timeRange(value: String) = value.split('-').map {
    require(it.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")))
    it.take(2).toInt() * 60 + it.takeLast(2).toInt()
}.also { require(it.size == 2) }

data class Condition(val field: String, val value: String, val negate: Boolean = false) {
    init {
        require(field in fields && value.isNotBlank() && value.length <= 256)
        when (field) {
            "weekday" -> require(value.split(',').all { it.trim() in (1..7).map(Int::toString) })
            "time" -> timeRange(value)
            "recurring", "allDay" -> require(value in listOf("true", "false"))
            "keywords" -> require(value.split(',').none { it.isBlank() })
        }
    }
    fun matches(item: Occurrence): Boolean {
        val t = localTime(item.start, ZoneId.of(item.zone))
        val wanted = value.trim().lowercase(Locale.ROOT)
        fun String.containsValue() = lowercase(Locale.ROOT).contains(wanted)
        val match = when (field) {
            "title" -> item.title.containsValue()
            "description" -> item.description.containsValue()
            "place" -> item.place.containsValue()
            "calendar" -> item.calendar.equals(value.trim(), true)
            "organizer" -> item.organizer.containsValue()
            "weekday" -> t.dayOfWeek.value.toString() in value.split(',').map(String::trim)
            "time" -> {
                val (first, last) = timeRange(value)
                val n = t.hour * 60 + t.minute
                if (first < last) n in first until last else n >= first || n < last
            }
            "recurring" -> (item.series != null).toString() == value
            "allDay" -> item.allDay.toString() == value
            "kind" -> item.kind == value.trim()
            "keywords" -> {
                val text = listOf(item.title, item.description, item.place).joinToString(" ").lowercase(Locale.ROOT)
                wanted.split(',').any { text.contains(it.trim()) }
            }
            else -> false
        }
        return match xor negate
    }
    fun json(): JSONObject = JSONObject().put("field", field).put("value", value).put("not", negate)
    companion object {
        fun parse(j: JSONObject): Condition {
            j.keysOnly("field", "value", "not")
            return Condition(j.str("field"), j.str("value"), j.flag("not"))
        }
    }
}

data class Rule(
    val id: String = freshId(), val name: String, val priority: Int = 0, val enabled: Boolean = true,
    val any: Boolean = false, val exclude: Boolean = false,
    val conditions: List<Condition>, val alarms: List<Spec>,
) {
    init {
        require(identifier.matches(id) && name.isNotBlank() && name.length <= 100 && priority in -9999..9999)
        require(conditions.size in 1..20 && (exclude || alarms.isNotEmpty()))
        alarms.validated()
    }
    fun matches(item: Occurrence): Boolean = if (any) conditions.any { it.matches(item) } else conditions.all { it.matches(item) }
    fun json(): JSONObject = JSONObject().put("v", 1).put("id", id).put("name", name)
        .put("priority", priority).put("enabled", enabled).put("any", any).put("exclude", exclude)
        .put("conditions", JSONArray(conditions.map { it.json() })).put("alarms", alarms.asArray())
    companion object {
        fun parse(j: JSONObject): Rule {
            j.keysOnly("v", "id", "name", "priority", "enabled", "any", "exclude", "conditions", "alarms")
            require(j.integer("v") == 1)
            return Rule(j.str("id"), j.str("name"), j.integer("priority"), j.flag("enabled"), j.flag("any"),
                j.flag("exclude"), j.getJSONArray("conditions").objects().map(Condition::parse), j.getJSONArray("alarms").specs())
        }
    }
}

data class Plan(
    val alarmId: String, val title: String, val at: Long, val spec: Spec, val origin: String,
    val occurrence: String? = null, val rule: String? = null,
) {
    val runId = executionId(alarmId, at)
}
fun planFor(item: Occurrence, single: Policy?, series: Policy?, rules: List<Rule>): List<Plan> {
    val explicit = single?.takeIf { it.key == item.key }?.alarms
        ?: series?.takeIf { it.key == item.masterKey }?.alarms
    val rule = if (explicit == null) rules.asSequence().filter { it.enabled && it.matches(item) }
        .sortedWith(compareByDescending<Rule> { it.priority }.thenBy { it.id }).firstOrNull() else null
    if (rule?.exclude == true) return emptyList()
    return (explicit ?: rule?.alarms.orEmpty()).distinctBy {
        listOf(it.anchor, it.minutes, it.devices.sorted(), it.sound, it.vibrate, it.volume, it.syncStop)
    }.map {
        val at = (if (it.anchor == "start") item.start else item.end) + it.minutes * 60_000L
        Plan(stableId("alarm", item.key, it.id), item.title, at, it, if (rule != null) "rule" else "calendar", item.key, rule?.id)
    }
}
