package dev.rodip.meridian

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.Inet6Address
import java.net.InetAddress
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

const val PROFILE_LIMIT = 256 * 1024
const val AUTO = "@auto"
data class Mode(val id: String, val title: String)
data class Target(val host: String, val port: Int)
class Source(val id: String, val url: HttpUrl, val adapter: String, val token: String?,
             val certificate: X509Certificate?, val addresses: Map<String, List<String>>)
data class Metric(val title: String, val paths: List<String>, val format: String, val unit: String)
data class Members(val path: String, val name: String, val status: String?, val exclude: Set<String>,
                   val metrics: List<Metric>)
data class Item(val id: String, val title: String, val description: String, val icon: String,
                val x: Int, val y: Int, val status: String?, val probe: String?,
                val metrics: List<Metric>, val members: Members?, val caption: Metric?,
                val from: String?, val to: String?, val directed: Boolean,
                val active: Map<String, String>, val match: String, val bendX: Int, val bendY: Int)
data class Series(val title: String, val path: String, val key: String, val description: String)
data class Graph(val id: String, val title: String, val nodes: List<Item>, val edges: List<Item>,
                 val summary: List<Metric>, val charts: List<Metric>, val sla: List<Series>, val hub: Boolean)

class Profile(val title: String, val modes: List<Mode>, val defaultMode: String, val sources: List<Source>,
              val probes: Map<String, Map<String, Target>>, val graphs: List<Graph>,
              val interval: Int, val probeInterval: Int, val timeoutMs: Int, val data: JSONObject,
              internal val document: String, val linked: Boolean, val revision: String?) {
    val canLink = sources.singleOrNull()?.let { it.id == "api" && it.token != null &&
        it.url.encodedPath == "/v1/snapshot" && it.url.query == null } == true
    init {
        require(!linked || canLink) { "Для синхронизации нужен источник api с токеном и путём /v1/snapshot" }
        require(revision == null || revision.matches(Regex("[a-f0-9]{64}")))
    }
    val choices = if (modes.size > 1) modes + Mode(AUTO, "Авто") else modes
    fun paths(mode: String) = if (mode == AUTO) modes else modes.filter { it.id == mode }

    companion object {
        fun read(bytes: ByteArray, legacy: () -> String = { error("Нет шаблона v1") }): Profile {
            require(bytes.size in 2..PROFILE_LIMIT) { "Размер файла должен быть до 256 КБ" }
            val obj = readObject(bytes.toString(Charsets.UTF_8))
            val config = when (obj.opt("version")) {
                1 -> migrate(obj, JSONObject(legacy()))
                2, 3 -> obj
                else -> throw IllegalArgumentException("Нужен профиль версии 1, 2 или 3")
            }
            return Parser(config).parse()
        }
    }
}

// Bound nesting before passing untrusted input to Android's recursive JSON reader.
fun readObject(raw: String): JSONObject {
    var depth = 0
    var quote: Char? = null
    var escape = false
    for (c in raw) {
        if (escape) escape = false
        else if (quote != null) {
            if (c == '\\') escape = true else if (c == quote) quote = null
        } else when (c) {
            '"', '\'' -> quote = c
            '{', '[' -> require(++depth <= 32)
            '}', ']' -> require(--depth >= 0)
        }
    }
    require(depth == 0 && quote == null)
    val tokener = JSONTokener(raw)
    val root = tokener.nextValue()
    require(root is JSONObject && tokener.nextClean() == 0.toChar())
    return root
}

private fun validIp(value: String): Boolean {
    if (':' in value) return value.matches(Regex("[a-fA-F0-9:]{2,39}")) &&
        runCatching { InetAddress.getByName(value) is Inet6Address }.getOrDefault(false)
    val parts = value.split('.')
    return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
}

internal fun validTail(ip: String) = validIp(ip) && ip.startsWith("100.") &&
    ip.split('.')[1].toInt() in 64..127

private fun migrate(old: JSONObject, template: JSONObject): JSONObject {
    val api = template.getJSONObject("sources").getJSONObject("api")
    val addresses = api.getJSONObject("addresses")
    require(old.opt("awg") == addresses.getJSONArray("AWG").getString(0))
    val token = old.getString("token")
    require(token.matches(Regex("[a-f0-9]{64}")))
    api.put("token", token).put("certificate", old.getString("certificate"))
    val tail = old.optString("tailscale", "")
    val tail6 = old.optString("tailscale6", "")
    require(tail.isEmpty() || validTail(tail))
    require(tail6.isEmpty() || (tail.isNotEmpty() && tail6.startsWith("fd7a:115c:a1e0:") && validIp(tail6)))
    if (tail.isNotEmpty()) {
        val ips = JSONArray()
        if (tail6.isNotEmpty()) ips.put(tail6)
        addresses.put("TAIL", ips.put(tail))
    } else {
        template.put("modes", JSONArray().put(template.getJSONArray("modes").get(0)))
        template.put("defaultMode", "AWG")
        addresses.remove("TAIL")
        val probes = template.getJSONObject("probes")
        probes.keys().forEach { probes.getJSONObject(it).remove("TAIL") }
    }
    return template
}

private fun JSONObject.str(key: String, default: String? = null): String {
    if (!has(key) && default != null) return default
    val value = opt(key)
    require(value is String && value.isNotBlank() && value.length <= 256 && value.none { it < ' ' }) {
        "Проверьте текстовое поле «$key»"
    }
    return value
}
private fun JSONObject.limit(key: String, default: Int, range: IntRange): Int {
    val n = if (has(key)) opt(key) else default
    require(n is Int && n in range) { "Проверьте $key (${range.first}–${range.last})" }
    return n
}
private fun JSONObject.obj(key: String) = if (has(key)) getJSONObject(key) else JSONObject()
private fun JSONObject.rows(key: String, max: Int, min: Int = 0): List<JSONObject> {
    val a = if (has(key)) getJSONArray(key) else JSONArray()
    require(a.length() in min..max) { "Поле $key должно содержать $min–$max элементов" }
    return List(a.length()) { a.getJSONObject(it) }
}
private fun JSONObject.strings(key: String, max: Int): List<String> {
    val a = getJSONArray(key)
    require(a.length() in 1..max)
    return List(a.length()) { (a.get(it) as String).also { s -> require(s.length in 1..256) } }
}
private fun String.id() = also { require(it.matches(Regex("[A-Za-z0-9_-]{1,48}"))) { "Проверьте идентификатор" } }
private fun <T> List<T>.unique(key: (T) -> Any) = also {
    require(distinctBy(key).size == size) { "Повторяются идентификаторы или позиции" }
}

private class Parser(val root: JSONObject) {
    private val modes = root.rows("modes", 8).map { Mode(it.str("id").id(), it.str("title")) }
        .ifEmpty { listOf(Mode("direct", "Прямой")) }.unique { it.id }
    private val modeIds = modes.map { it.id }
    private val sources = root.obj("sources")
    private val probes = root.obj("probes")

    fun parse(): Profile {
        require(sources.length() <= 8 && probes.length() <= 64)
        val mode = root.str("defaultMode", modes.first().id)
        require(mode in modeIds || mode == AUTO && modes.size > 1)
        val checks = probes.keys().asSequence().associate { key ->
            val map = probes.getJSONObject(key)
            require(map.length() > 0)
            key.id() to map.keys().asSequence().associate { route ->
                require(route in modeIds) { "Неизвестный режим TCP" }
                val addr = map.getJSONObject(route)
                val host = addr.str("host")
                require(validIp(host) || host.matches(Regex("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")))
                route to Target(host, addr.limit("port", 0, 1..65535))
            }
        }
        return Profile(root.str("title"), modes, mode,
            sources.keys().asSequence().map { source(it.id(), sources.getJSONObject(it)) }.toList(),
            checks, root.rows("graphs", 16, if (root.opt("version") == 3 && !root.has("graphs")) 0 else 1).map(::graph).unique { it.id },
            root.limit("interval", 10, 5..3600), root.limit("probeInterval", 60, 10..3600),
            root.limit("timeoutMs", 2200, 500..10000), root.obj("data"),
            root.toString(), root.opt("version") == 3, if (root.has("revision")) root.str("revision") else null)
    }

    private fun source(id: String, obj: JSONObject): Source {
        require(id != "data")
        val url = obj.str("url").toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) {
            "Для источника нужен URL с HTTPS"
        }
        val adapter = obj.str("adapter", "json")
        require(adapter == "json" || adapter == "meridian")
        val ips = obj.obj("addresses")
        val endpoints = ips.keys().asSequence().associate { mode ->
            require(mode in modeIds)
            mode to ips.strings(mode, 4).onEach { require(validIp(it)) { "Нужен IP-адрес источника" } }
        }
        val token = if (obj.has("token")) (obj.get("token") as String).also {
            require(it.length in 1..4096 && it.all { c -> c.code in 33..126 })
        } else null
        val certificate = if (obj.has("certificate")) {
            val pem = obj.get("certificate") as String
            require("PRIVATE KEY" !in pem)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(pem.byteInputStream()) as X509Certificate
            cert.checkValidity()
            if (adapter == "meridian") require(cert.subjectAlternativeNames?.any {
                it[0] == 2 && it[1] == url.host
            } == true)
            cert
        } else null
        if (adapter == "meridian") require(certificate != null && token != null)
        return Source(id, url, adapter, token, certificate, endpoints)
    }

    private fun path(value: String, relative: Boolean = false): String {
        val keys = value.split('.')
        require(keys.size <= 16 && keys.none { it.isBlank() })
        require(relative || keys.first() == "data" || sources.has(keys.first())) { "Неизвестный источник показателя" }
        return value
    }

    private fun metric(o: JSONObject, relative: Boolean = false): Metric {
        val paths = if (o.has("sum")) o.strings("sum", 16) else listOf(o.str("path"))
        val format = o.str("format", "value")
        require(format in listOf("value", "bytes", "bps", "duration", "time", "percent"))
        return Metric(o.str("title", ""), paths.map { path(it, relative) }, format, o.str("unit", ""))
    }

    private fun item(o: JSONObject, index: Int, edge: Boolean): Item {
        val id = o.str("id").id()
        val group = if (o.has("members")) o.getJSONObject("members").let { m ->
            Members(path(m.str("path")), m.str("name"), if (m.has("status")) path(m.str("status"), true) else null,
                if (m.has("exclude")) m.strings("exclude", 256).toSet() else emptySet(),
                m.rows("metrics", 24).map { metric(it, true) })
        } else null
        val active = o.obj("active")
        require(active.length() <= 8)
        return Item(id, o.str("title"), o.str("description", ""), o.str("icon", "server"),
            o.limit("x", index % 2, 0..15), o.limit("y", index / 2, 0..63),
            if (o.has("status")) path(o.str("status")) else null,
            if (o.has("probe")) o.str("probe").also { require(probes.has(it)) { "Неизвестная проверка TCP" } } else null,
            o.rows("metrics", 64).map { metric(it) }, group,
            if (o.has("caption")) metric(o.getJSONObject("caption")) else null,
            if (edge) o.str("from") else null, if (edge) o.str("to") else null,
            if (o.has("directed")) o.get("directed") as Boolean else false,
            active.keys().asSequence().associateWith { path(active.str(it)) }, o.str("match", id),
            o.limit("bendX", 0, -512..512), o.limit("bendY", 0, -512..512))
    }

    private fun graph(o: JSONObject): Graph {
        val rows = o.rows("nodes", 96, 1)
        val nodes = rows.mapIndexed { i, n -> item(n, i, false) }.unique { it.x to it.y }
        val ids = nodes.map { it.id }
        val edges = o.rows("edges", 192).map { item(it, 0, true) }
        (nodes + edges).unique { it.id }
        for (e in edges) require(e.from in ids && e.to in ids) { "Связь указывает на неизвестный узел" }
        // Preserve manual positions. Long fan-outs share a trunk when placed automatically.
        val hub = nodes.size >= 4 && rows.none { it.has("x") || it.has("y") } &&
            edges.size == nodes.size - 1 && edges.all { it.from == ids.first() && it.bendX == 0 && it.bendY == 0 } &&
            edges.map { it.to }.toSet() == ids.drop(1).toSet()
        return Graph(o.str("id").id(), o.str("title"), nodes, edges,
            o.rows("summary", 16).map { metric(it) }, o.rows("charts", 12).map { metric(it) },
            o.rows("sla", 64).map {
                Series(it.str("title"), path(it.str("path")), it.str("key"), it.str("description", ""))
            }, hub)
    }
}
