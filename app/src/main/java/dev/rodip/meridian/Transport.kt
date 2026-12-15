package dev.rodip.meridian

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class HttpFailure(val status: Int) : Exception()
data class Reading(val mode: String? = null, val address: String? = null, val data: JSONObject? = null,
                   val error: String? = null)
data class Probe(val target: Target, val elapsedMs: Long?, val at: Long)

// One pinned trust store per source. Never forward a token to a redirect or another source.
class Gateway(private val source: Source, timeout: Int) {
    private val base = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS).readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(timeout + 4000L, TimeUnit.MILLISECONDS).apply {
            val cert = source.certificate ?: return@apply
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("meridian", cert)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(store) }.trustManagers.filterIsInstance<X509TrustManager>().single()
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            sslSocketFactory(ssl.socketFactory, trust)
            certificatePinner(CertificatePinner.Builder().add(source.url.host, CertificatePinner.pin(cert)).build())
        }.build()

    internal fun request(ip: String?, port: Int = source.url.port, topology: Boolean = false): JSONObject {
        val client = if (ip == null) base else base.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                require(hostname == source.url.host)
                return listOf(InetAddress.getByName(ip))
            }
        }).build()
        val url = source.url.newBuilder().port(port)
        if (topology) url.encodedPath("/v1/topology").query(null)
        val request = Request.Builder().url(url.build()).apply {
            source.token?.let { header("Authorization", "Bearer $it") }
        }.header("Accept-Encoding", "identity").header("Connection", "close").build()
        val started = System.nanoTime()
        return client.newCall(request).execute().use { response ->
            if (response.code != 200) throw HttpFailure(response.code)
            val body = requireNotNull(response.body)
            val limit = (if (topology) 256L else 512L) * 1024
            require(body.contentLength() <= limit && !body.source().request(limit + 1))
            val raw = body.string()
            val obj = readObject(raw)
            if (topology) return@use obj
            if (source.adapter == "meridian") Snapshot.parse(raw).expose(obj)
            obj.put("_online", true).put("_ms", (System.nanoTime() - started) / 1_000_000)
        }
    }

    suspend fun fetch(paths: List<Mode>, topology: Boolean = false): Reading = withContext(Dispatchers.IO) {
        var problem = "Источник не настроен для этого режима"
        for (path in paths) {
            val addresses = if (source.addresses.isEmpty()) listOf(null)
                else source.addresses[path.id] ?: continue
            for (ip in addresses) {
                ensureActive()
                try {
                    return@withContext Reading(path.id, ip ?: source.url.host, request(ip, topology = topology))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    problem = path.title + " · " + when (e) {
                        is SSLException -> "Проверка TLS не пройдена. Проверьте профиль и часы."
                        is HttpFailure -> when (e.status) {
                            401 -> "Сервер отклонил профиль."
                            403 -> "Проверьте разрешение для устройства."
                            503 -> "Сборщик не обновил метрики."
                            else -> "Ответ сервера ${e.status}"
                        }
                        is StaleSnapshotException -> "Снимок устарел. Проверьте время на телефоне."
                        is SocketTimeoutException -> "Истекло время ожидания."
                        is java.io.IOException -> "Нет соединения с сервером."
                        else -> "Не удалось прочитать данные службы."
                    }
                    if (e !is java.io.IOException || e is SSLException) return@withContext Reading(error = problem)
                }
            }
        }
        Reading(error = problem)
    }
}

class Network(private val profile: Profile) {
    private val gateways = profile.sources.associate { it.id to Gateway(it, profile.timeoutMs) }
    private val slots = Semaphore(8)

    suspend fun read(mode: String): Map<String, Reading> = coroutineScope {
        gateways.map { (id, gateway) -> async { id to gateway.fetch(profile.paths(mode)) } }.awaitAll().toMap()
    }

    suspend fun topology(mode: String): JSONObject {
        require(profile.canLink)
        val response = gateways.getValue("api").fetch(profile.paths(mode), topology = true)
        return requireNotNull(response.data) { "Схема недоступна. " + response.error }
    }

    suspend fun probe(mode: String): Map<String, Probe> = coroutineScope {
        profile.probes.mapNotNull { (id, routes) ->
            val target = routes[mode] ?: return@mapNotNull null
            async(Dispatchers.IO) {
                slots.withPermit {
                    val start = System.nanoTime()
                    val ms = try {
                        Socket(Proxy.NO_PROXY).use {
                            it.connect(InetSocketAddress(target.host, target.port), profile.timeoutMs)
                        }
                        ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1)
                    } catch (_: java.io.IOException) { null }
                    id to Probe(target, ms, System.currentTimeMillis() / 1000)
                }
            }
        }.awaitAll().toMap()
    }
}
