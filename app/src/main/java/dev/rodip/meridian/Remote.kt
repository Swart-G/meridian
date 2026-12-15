package dev.rodip.meridian

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** Only a locally provisioned URL and credentials may be used for network access. */
object Remote {
    fun connect(address: String, token: String): Profile {
        val url = address.trim().toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
            url.encodedPath in listOf("/", "/v1/snapshot") && url.query == null && url.fragment == null) {
            "Укажите адрес HTTPS без параметров и пароля"
        }
        require(token.trim().length in 1..4096 && token.trim().all { it.code in 33..126 }) {
            "Проверьте токен доступа"
        }
        val api = JSONObject().put("url", url.newBuilder().encodedPath("/v1/snapshot").build().toString())
            .put("token", token.trim())
        val doc = JSONObject().put("version", 3).put("title", url.host).put("sources", JSONObject().put("api", api))
        return Profile.read(doc.toString().toByteArray())
    }

    fun merge(local: Profile, remote: JSONObject, expected: String? = null): Profile {
        require(local.canLink)
        require(remote.opt("version") == 1 && remote.keys().asSequence().all {
            it in setOf("version", "title", "graphs", "data", "revision")
        }) { "Сервер прислал неизвестный формат схемы" }
        val revision = remote.get("revision") as String
        require(expected == null || revision == expected) { "Схема изменилась во время загрузки" }
        val updated = readObject(local.document).put("version", 3).put("revision", revision)
            .put("title", remote.get("title")).put("graphs", remote.getJSONArray("graphs"))
        if (remote.has("data")) updated.put("data", remote.getJSONObject("data")) else updated.remove("data")
        // All targets, tokens, TLS settings, address lists and polling intervals remain local.
        return Profile.read(updated.toString().toByteArray())
    }

    fun detach(profile: Profile): Profile {
        val offline = readObject(profile.document).put("version", 2)
        offline.remove("revision")
        return Profile.read(offline.toString().toByteArray())
    }

    suspend fun synchronize(current: Profile, reading: Reading, fetch: suspend () -> JSONObject): Profile {
        if (!current.linked || reading.data == null) return current
        val expected = reading.data.opt("topologyRevision") as? String
        require(expected != null && expected.matches(Regex("[a-f0-9]{64}"))) { "Сервер не передал версию схемы" }
        if (expected == current.revision) return current
        return merge(current, fetch(), expected)
    }
}
