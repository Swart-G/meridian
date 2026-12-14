package dev.rodip.meridian

import kotlinx.coroutines.*
import okhttp3.CertificatePinner
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

const val GATEWAY = "10.77.0.1"
const val TAIL_PC = "100.71.87.116"
const val SERVICE_PORT = 8844
private const val SERVICE_NAME = "meridian.internal"

enum class Access(val title: String) { AWG("AWG"), TAIL("Tailscale"), AUTO("Авто") }

fun validTail(ip: String): Boolean {
    val items = ip.split('.').map { s ->
        val n = s.toIntOrNull() ?: return false
        if (n !in 0..255 || s != n.toString()) return false
        n
    }
    return items.size == 4 && items[0] == 100 && items[1] in 64..127
}

data class Routes(val mode: Access = Access.AWG, val tail: String = "") {
    init { require((tail.isEmpty() && mode != Access.TAIL) || validTail(tail)) }
    fun paths() = when (mode) {
        Access.AWG -> listOf(Access.AWG)
        Access.TAIL -> listOf(Access.TAIL)
        Access.AUTO -> if (tail.isEmpty()) listOf(Access.AWG) else listOf(Access.AWG, Access.TAIL)
    }
    fun address(path: Access) = if (path == Access.TAIL) tail else GATEWAY
}

class Profile private constructor(val certificate: X509Certificate, val token: String, val tail: String, val tail6: String) {
    companion object {
        fun read(bytes: ByteArray): Profile {
            require(bytes.size in 128..16384)
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            require(obj.getInt("version") == 1 && obj.getString("awg") == GATEWAY)
            val token = obj.getString("token")
            require(token.matches(Regex("[0-9a-f]{64}")))
            val pem = obj.getString("certificate")
            require("PRIVATE KEY" !in pem)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(pem.byteInputStream()) as X509Certificate
            cert.checkValidity()
            require(cert.subjectAlternativeNames?.any { it[0] == 2 && it[1] == SERVICE_NAME } == true)
            val tail = obj.optString("tailscale", "")
            require(tail.isEmpty() || validTail(tail))
            val tail6 = obj.optString("tailscale6", "")
            if (tail6.isNotEmpty()) {
                require(tail.isNotEmpty() && tail6.startsWith("fd7a:115c:a1e0:"))
                require(tail6.matches(Regex("[a-f0-9:]{15,39}")) &&
                    InetAddress.getByName(tail6) is java.net.Inet6Address)
            }
            return Profile(cert, token, tail, tail6)
        }
    }
}

class HttpFailure(val status: Int) : Exception()

// The private DNS name is used strictly for TLS/SNI. No device DNS or HTTP proxy is involved.
class Gateway(private val profile: Profile) {
    private val base: OkHttpClient
    init {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("meridian", profile.certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(store) }.trustManagers.filterIsInstance<X509TrustManager>().single()
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val pins = CertificatePinner.Builder().add(SERVICE_NAME, CertificatePinner.pin(profile.certificate)).build()
        base = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .sslSocketFactory(ssl.socketFactory, trust).certificatePinner(pins)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(2200, TimeUnit.MILLISECONDS).readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS).build()
    }

    internal fun request(ip: String, port: Int = SERVICE_PORT): Snapshot {
        val address = if (':' in ip) {
            require(ip == profile.tail6)
            InetAddress.getByName(ip)
        } else InetAddress.getByAddress(ip.split('.').map { it.toInt().toByte() }.toByteArray())
        val client = base.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                require(hostname == SERVICE_NAME)
                return listOf(address)
            }
        }).build()
        val request = Request.Builder().url("https://$SERVICE_NAME:$port/v1/snapshot")
            .header("Authorization", "Bearer " + profile.token)
            .header("Accept-Encoding", "identity").header("Connection", "close").build()
        return client.newCall(request).execute().use { response ->
            if (response.code != 200) throw HttpFailure(response.code)
            val body = requireNotNull(response.body)
            require(body.contentLength() in 1L..131072L)
            Snapshot.parse(body.string())
        }
    }

    suspend fun fetch(routes: Routes): Reading = withContext(Dispatchers.IO) {
        var problem = ""
        val endpoints = routes.paths().flatMap { path ->
            val primary = routes.address(path)
            if (path == Access.TAIL && primary == profile.tail && profile.tail6.isNotEmpty())
                listOf(path to profile.tail6, path to primary)
            else listOf(path to primary)
        }
        for ((path, ip) in endpoints) {
            ensureActive()
            try {
                val started = System.nanoTime()
                val data = request(ip)
                return@withContext Reading(path, data, (System.nanoTime() - started) / 1_000_000, address = ip)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val why = when (e) {
                    is SSLException -> "Проверка TLS не пройдена. Проверьте профиль и часы."
                    is HttpFailure -> when (e.status) {
                        401 -> "Сервер отклонил профиль. Импортируйте актуальный файл."
                        403 -> "Доступ запрещён. Проверьте разрешение для устройства."
                        503 -> "Сборщик не обновил метрики."
                        else -> "Ответ сервера ${e.status}"
                    }
                    is StaleSnapshotException -> "Снимок устарел. Проверьте время на телефоне."
                    is SocketTimeoutException -> "Истекло время ожидания."
                    is java.io.IOException -> "Сервер недоступен. Проверьте подключение к VPN."
                    else -> "Не удалось прочитать данные службы."
                }
                problem += (if (problem.isEmpty()) "" else "\n") + path.title + (if (':' in ip) " IPv6" else " IPv4") + " · " + why
                // An explicit refusal must not be bypassed via a different transport.
                if (e !is java.io.IOException || e is SSLException) break
            }
        }
        Reading(error = problem)
    }
}

data class Reading(
    val path: Access? = null,
    val data: Snapshot? = null,
    val elapsedMs: Long? = null,
    val error: String? = null,
    val address: String? = null,
)

data class Target(val id: String, val title: String, val ip: String, val port: Int, val peer: String?)
data class Probe(val target: Target, val elapsedMs: Long?, val at: Long)

fun targets(path: Access) = if (path == Access.TAIL) {
    listOf(Target("pleada", "Pleada", TAIL_PC, 22, null))
} else listOf(
    Target("router", "OpenWrt", "192.168.192.1", 80, "10.78.0.33"),
    Target("electra", "Electra", "192.168.192.150", 8090, "10.78.0.150"),
    Target("pleada", "Pleada", "192.168.192.9", 22, null)
)

suspend fun checkHomes(path: Access): List<Probe> = coroutineScope {
    targets(path).map { host ->
        async(Dispatchers.IO) {
            val start = System.nanoTime()
            val ms = try {
                Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(host.ip, host.port), 1800) }
                ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1)
            } catch (_: java.io.IOException) { null }
            Probe(host, ms, System.currentTimeMillis() / 1000)
        }
    }.awaitAll()
}
