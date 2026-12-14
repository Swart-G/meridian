package dev.rodip.meridian

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class Health(val text: String) {
    UP("В норме"), WARN("Частично"), DOWN("Недоступен"), UNKNOWN("Нет данных")
}
data class Member(val name: String, val health: Health, val data: JSONObject)
data class MapNode(val item: Item, val subtitle: String, val health: Health, val active: List<String>,
                   val members: List<Member>?)

fun JSONObject.resolve(path: String): Any? {
    var value: Any? = this
    for (segment in path.split('.')) {
        value = when (val current = value) {
            is JSONObject -> current.opt(segment)
            is JSONArray -> current.opt(segment.toIntOrNull() ?: return null)
            else -> null
        }
    }
    return value?.takeUnless { it === JSONObject.NULL }
}

private fun health(value: Any?): Health = when (value?.toString()?.lowercase(Locale.ROOT)) {
    "up", "true", "healthy", "ok", "online", "1" -> Health.UP
    "degraded", "warn", "warning" -> Health.WARN
    "down", "failed", "false", "block", "offline", "0" -> Health.DOWN
    else -> Health.UNKNOWN
}

fun number(value: Double, decimals: Int = 2): String =
    String.format(Locale.ROOT, "%.${decimals}f", value).trimEnd('0').trimEnd('.').replace('.', ',')

private fun scaled(value: Double, divisor: Double, units: List<String>): String {
    var n = value
    var i = 0
    while (n >= divisor && i < units.lastIndex) { n /= divisor; i++ }
    return number(n, 1) + " " + units[i]
}

fun Metric.raw(obj: JSONObject): Any? {
    if (paths.size == 1) return obj.resolve(paths.single())
    val numbers = paths.mapNotNull { (obj.resolve(it) as? Number)?.toDouble() }
    return if (numbers.size == paths.size) numbers.sum() else null
}

fun Metric.render(obj: JSONObject): String {
    val value = raw(obj) ?: return "—"
    val n = (value as? Number)?.toDouble()
    if (n != null && !n.isFinite()) return "—"
    val formatted = when {
        value is Boolean -> if (value) "Да" else "Нет"
        value is String -> value.take(128)
        n == null -> return "—"
        format == "bytes" -> scaled(n, 1024.0, listOf("Б", "КиБ", "МиБ", "ГиБ", "ТиБ"))
        format == "bps" -> scaled(n, 1000.0, listOf("бит/с", "Кбит/с", "Мбит/с", "Гбит/с"))
        format == "duration" -> "${n.toLong()/86400} дн. ${n.toLong()%86400/3600} ч ${n.toLong()%3600/60} мин"
        format == "percent" -> number(n) + " %"
        format == "time" -> if (n in 1.0..253402300799.0) clockTime(n.toLong()) else "—"
        else -> number(n)
    }
    return if (unit.isEmpty() || formatted == "—") formatted else "$formatted $unit"
}

fun ScreenData.node(item: Item): MapNode {
    val group = item.members
    val members = group?.let { g ->
        val array = values.resolve(g.path) as? JSONArray ?: return@let null
        (0 until minOf(array.length(), 512)).mapNotNull { i ->
            val record = array.optJSONObject(i) ?: return@mapNotNull null
            val name = record.resolve(g.name)?.toString()?.take(128) ?: return@mapNotNull null
            if (name in g.exclude) return@mapNotNull null
            Member(name, health(g.status?.let(record::resolve)), record)
        }
    }
    val active = item.active.filterValues { values.resolve(it)?.toString() == item.match }.keys.toList()
    val probe = probes[item.probe]
    val status = health(item.status?.let(values::resolve))
    val count = members?.count { it.health == Health.UP }
    val state = when {
        probe?.elapsedMs != null -> Health.UP
        probe != null && status == Health.UP -> Health.WARN
        probe != null -> Health.DOWN
        status != Health.UNKNOWN -> status
        count != null && count > 0 -> Health.UP
        active.isNotEmpty() -> Health.UP
        else -> Health.UNKNOWN
    }
    val subtitle = when {
        probe?.elapsedMs != null -> "${probe.elapsedMs} мс · TCP"
        probe != null && status == Health.UP -> "Без TCP"
        probe != null -> "Нет TCP"
        members != null && group.status != null -> "$count из ${members.size}"
        members != null -> "${members.size} узл."
        item.caption != null && item.caption.raw(values) != null -> item.caption.render(values)
        active.isNotEmpty() -> active.joinToString(" · ")
        state != Health.UNKNOWN -> state.text
        else -> item.description.ifBlank { state.text }
    }
    return MapNode(item, subtitle, state, active, members)
}

data class Counts(val sent: Int, val lost: Int, val checks: Int, val up: Int) {
    val loss get() = if (sent > 0) 100.0 * lost / sent else null
    val availability get() = if (checks > 0) 100.0 * up / checks else null
}
data class Window(val at: Long, val step: Int, val expected: Int, val bins: List<Counts>) {
    val total = Counts(bins.sumOf { it.sent }, bins.sumOf { it.lost },
        bins.sumOf { it.checks }, bins.sumOf { it.up })
}

fun Series.window(values: JSONObject, seconds: Int): Window? {
    val data = values.resolve(path) as? JSONObject ?: return null
    val updated = (data.opt("updated") as? Number)?.toLong() ?: return null
    if (updated !in 1..253402300799L) return null
    val step = data.opt("step") as? Int ?: return null
    if (step !in 1..seconds || seconds % step != 0) return null
    val expected = seconds / step
    val rows = data.optJSONObject("series")?.optJSONObject(key)?.optJSONArray(seconds.toString()) ?: return null
    if (rows.length() !in 1..256 || expected % rows.length() != 0) return null
    val bins = List(rows.length()) { i ->
        val row = rows.optJSONArray(i) ?: return null
        val v = List(4) { row.opt(it) as? Int ?: return null }
        if (row.length() != 4 || v.any { it !in 0..(expected / rows.length()) } ||
            v[1] > v[0] || v[3] > v[2]) return null
        Counts(v[0], v[1], v[2], v[3])
    }
    return Window(updated, step, expected, bins)
}
