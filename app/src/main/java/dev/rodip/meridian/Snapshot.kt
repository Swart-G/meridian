package dev.rodip.meridian

import org.json.JSONArray
import org.json.JSONObject

class StaleSnapshotException : IllegalArgumentException("Проверьте время снимка и часы устройства")

data class Snapshot(
    val updated: Long,
    val bridge: Host?,
    val peers: List<Peer>?,
    val transit: Transit?,
) {
    companion object {
        fun parse(raw: String, now: Long = System.currentTimeMillis() / 1000): Snapshot {
            val root = JSONObject(raw)
            require(root.integer("version") == 1) { "Неизвестная версия данных" }
            val updated = requireNotNull(root.counter("updated")) { "Нет времени снимка" }
            if (updated !in (now - 45)..(now + 45)) throw StaleSnapshotException()
            return Snapshot(
                updated = updated,
                bridge = root.optJSONObject("hosts")?.optJSONObject("bridge")?.host(),
                peers = root.optJSONArray("peers")?.peers(),
                transit = root.optJSONObject("transit")?.transit(updated),
            )
        }
    }
}

data class Host(
    val uptime: Long,
    val load1: Double,
    val cores: Int,
    val memTotal: Long,
    val memUsed: Long,
    val diskTotal: Long,
    val diskUsed: Long,
)

data class Peer(val ip: String, val handshake: Long, val rx: Long, val tx: Long) {
    fun active(at: Long): Boolean = handshake > 0 && at - handshake in 0L..180L
}

data class Transit(val ipv4: Family?, val ipv6: Family?, val links: Map<String, Rates>)
data class Family(val active: String, val switches: Long?, val checks: Map<String, Check>)
data class Rates(val rx: Double?, val tx: Double?)

data class Check(
    val state: String?,
    val rtt: Double?,
    val p95: Double?,
    val loss: Double?,
    val jitter: Double?,
    val ttfb: Double?,
    val handshake: Long?,
    val https: Boolean?,
    val ready: Boolean?,
    val samples: Int?,
    val dns: Double?,
)

// JSONObject's optLong/optDouble coerce strings and silently replace missing counters.
private fun JSONObject.counter(key: String): Long? = when (val value = opt(key)) {
    is Long -> value.takeIf { it >= 0 }
    is Int -> value.toLong().takeIf { it >= 0 }
    else -> null
}

private fun JSONObject.integer(key: String): Int? =
    counter(key)?.takeIf { it <= Int.MAX_VALUE }?.toInt()

private fun JSONObject.measure(key: String): Double? =
    (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }

private fun JSONObject.host(): Host? {
    val mem = counter("memTotal")?.takeIf { it > 0 } ?: return null
    val disk = counter("diskTotal")?.takeIf { it > 0 } ?: return null
    return Host(
        uptime = counter("uptime") ?: return null,
        load1 = measure("load1") ?: return null,
        cores = integer("cores")?.takeIf { it > 0 } ?: return null,
        memTotal = mem,
        memUsed = counter("memUsed")?.takeIf { it <= mem } ?: return null,
        diskTotal = disk,
        diskUsed = counter("diskUsed")?.takeIf { it <= disk } ?: return null,
    )
}

// A missing or inconsistent peer report is unknown, while [] means zero peers.
private fun JSONArray.peers(): List<Peer>? {
    if (length() > 254) return null
    val seen = mutableSetOf<String>()
    return List(length()) { index ->
        val item = optJSONObject(index) ?: return null
        val ip = item.opt("ip") as? String ?: return null
        val last = ip.substringAfterLast('.').toIntOrNull() ?: return null
        if (last !in 1..254 || ip != "10.78.0.$last" || !seen.add(ip)) return null
        Peer(
            ip = ip,
            handshake = item.counter("handshake") ?: return null,
            rx = item.counter("rx") ?: return null,
            tx = item.counter("tx") ?: return null,
        )
    }
}

// These timestamps originate on the same host. Compare with its clock even
// when the phone has a small offset. Each address family can go stale alone.
private fun JSONObject.fresh(at: Long): Boolean {
    val time = counter("updated") ?: return false
    return time in (at - 60)..(at + 10)
}

private fun JSONObject.transit(at: Long): Transit? {
    if (!fresh(at)) return null
    val paths = optJSONArray("order") ?: return null
    if (paths.length() != 2) return null
    val order = List(2) { paths.opt(it) as? String ?: return null }
    if (order.toSet() != setOf("amz31", "wgwss")) return null
    return Transit(
        ipv4 = optJSONObject("ipv4")?.family(at, order),
        ipv6 = optJSONObject("ipv6")?.family(at, order),
        links = byPath("links", order) { Rates(it.measure("rx_bps"), it.measure("tx_bps")) },
    )
}

private fun JSONObject.family(at: Long, order: List<String>): Family? {
    if (!fresh(at)) return null
    val active = opt("active") as? String ?: return null
    val third = optJSONObject("tailscale")?.checkMetrics()
    if (active !in order && active != "block" && !(active == "wgts" && third != null)) return null
    val checks = byPath("checks", order) { it.checkMetrics() }.toMutableMap()
    if (third != null) checks["wgts"] = third
    return Family(active, counter("switches"), checks)
}

private fun <T> JSONObject.byPath(key: String, order: List<String>, read: (JSONObject) -> T): Map<String, T> {
    val values = optJSONArray(key) ?: return emptyMap()
    if (values.length() != order.size) return emptyMap()
    return buildMap {
        order.forEachIndexed { index, name ->
            values.optJSONObject(index)?.let { put(name, read(it)) }
        }
    }
}

private fun JSONObject.checkMetrics() = Check(
    state = (opt("state") as? String)?.takeIf { it in listOf("healthy", "degraded", "down", "failed", "unknown") },
    rtt = measure("rtt_ms"),
    p95 = measure("p95_ms"),
    loss = measure("loss_pct")?.takeIf { it <= 100 },
    jitter = measure("jitter_ms"),
    ttfb = measure("ttfb_ms"),
    handshake = counter("handshake_age_seconds"),
    https = opt("https_ok") as? Boolean,
    ready = opt("ready") as? Boolean,
    samples = integer("samples"),
    dns = measure("dns_ms"),
)

// Compatibility adapter. Convert positional controller arrays to stable names for bindings.
fun Snapshot.expose(out: JSONObject) {
    if (bridge == null) out.remove("hosts")
    val clients = JSONArray()
    val byIp = JSONObject()
    peers?.forEach { p ->
        val item = JSONObject().put("ip", p.ip).put("rx", p.rx).put("tx", p.tx)
            .put("active", p.active(updated))
        if (p.handshake > 0) item.put("handshake", p.handshake)
        clients.put(item)
        byIp.put(p.ip.replace('.', '_'), item)
    }
    if (peers != null) out.put("clients", clients).put("byIp", byIp)
    val live = transit ?: return
    val links = JSONObject()
    for ((name, rates) in live.links) {
        links.put(name, JSONObject().put("rx", rates.rx).put("tx", rates.tx))
    }
    out.put("links", links)
    val families = mapOf("ipv4" to live.ipv4, "ipv6" to live.ipv6)
    val states = families.mapNotNull { (name, family) ->
        if (family == null) return@mapNotNull null
        val row = JSONObject().put("active", family.active).put("switches", family.switches)
        for ((key, c) in family.checks) {
            row.put(key, JSONObject().put("state", c.state).put("ready", c.ready)
                .put("rtt", c.rtt).put("p95", c.p95).put("jitter", c.jitter)
                .put("ttfb", c.ttfb).put("loss", c.loss).put("samples", c.samples)
                .put("handshake", c.handshake).put("https", c.https).put("dns", c.dns))
        }
        out.put(name, row)
        val active = family.checks[family.active]
        when {
            family.active == "block" -> "down"
            active?.ready != true || active.state == "degraded" -> "warn"
            else -> "up"
        }
    }
    if (states.isNotEmpty()) out.put("exit", when {
        states.all { it == "down" } -> "down"
        states.size == 2 && states.all { it == "up" } -> "up"
        else -> "warn"
    })
}
