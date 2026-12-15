package dev.rodip.meridian

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.core.content.edit
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject

data class ScreenData(
    val profile: Profile? = null,
    val mode: String = profile?.defaultMode.orEmpty(),
    val busy: Boolean = false,
    val readings: Map<String, Reading> = emptyMap(),
    val probes: Map<String, Probe> = emptyMap(),
    val history: Map<Metric, List<Double?>> = emptyMap(),
    val profileWarning: String? = null,
    val updated: Long? = null,
    val syncWarning: String? = null,
) {
    val path = readings.values.firstNotNullOfOrNull { it.mode } ?: profile?.paths(mode)?.firstOrNull()?.id
    val values = JSONObject().apply {
        put("data", profile?.data)
        readings.forEach { (id, r) -> put(id, r.data ?: JSONObject().put("_online", false)) }
    }
    fun sample(newReadings: Map<String, Reading>, now: Long): ScreenData {
        val next = copy(readings = newReadings, updated = now)
        val charts = profile?.graphs.orEmpty().flatMap { it.charts }.distinct()
        val previous = if (next.path == path) history else emptyMap()
        return next.copy(history = charts.associateWith { metric ->
            val n = (metric.raw(next.values) as? Number)?.toDouble()?.takeIf { it.isFinite() }
            (previous[metric].orEmpty() + n).takeLast(36)
        })
    }
}

class Monitor(app: Application) : AndroidViewModel(app) {
    private val vault = Vault(app)
    private val prefs = app.getSharedPreferences("access", 0)
    private var network: Network? = null
    private var poll: Job? = null
    private var visible = false
    private var changing = false
    var state by mutableStateOf(ScreenData())
        private set

    init { changeProfile { vault.load()?.let { it to Network(it) } } }

    fun foreground(start: Boolean) {
        visible = start
        if (start) {
            if (state.updated?.let { System.currentTimeMillis() / 1000 - it !in 0..45 } == true)
                state = state.copy(readings = emptyMap(), probes = emptyMap(), history = emptyMap(), updated = null)
            refresh(false)
        } else {
            poll?.cancel()
            state = state.copy(busy = changing)
        }
    }

    private fun changeProfile(importing: Boolean = false, action: suspend () -> Pair<Profile, Network>?) {
        if (changing) return
        changing = true
        val previous = poll
        previous?.cancel()
        state = state.copy(busy = true, profileWarning = null)
        viewModelScope.launch {
            try {
                previous?.join()
                val (profile, client) = withContext(Dispatchers.IO) { action() } ?: (null to null)
                network = client
                val last = prefs.getString("mode", "")?.let { if (it == "AUTO") AUTO else it }
                val mode = if (!importing && profile?.choices?.any { it.id == last } == true) last!!
                    else profile?.defaultMode.orEmpty()
                prefs.edit { putString("mode", mode); remove("tail") }
                state = ScreenData(profile, mode)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val why = (e as? IllegalArgumentException)?.message?.takeIf { it.firstOrNull() in 'А'..'Я' }
                state = state.copy(busy = false, profileWarning = why
                    ?: "Не удалось открыть профиль. Проверьте JSON, сертификат и дату на телефоне.")
            } finally { changing = false }
            refresh()
        }
    }

    private suspend fun activate(candidate: Profile, mode: String = candidate.defaultMode,
                                 link: Boolean = candidate.linked): Pair<Profile, Network> {
        val client = Network(candidate)
        val profile = if (link) Remote.merge(candidate, client.topology(mode)) else candidate
        currentCoroutineContext().ensureActive()
        vault.store(profile)
        return profile to client
    }

    fun importFile(uri: Uri) = changeProfile(importing = true) { activate(vault.importFile(uri)) }

    fun connect(address: String, token: String) = changeProfile(importing = true) {
        activate(Remote.connect(address, token))
    }

    fun toggleSync() {
        val profile = state.profile ?: return
        val mode = state.mode
        changeProfile {
            if (profile.linked) activate(Remote.detach(profile))
            else activate(profile, mode, link = true)
        }
    }
    fun forget() = changeProfile { vault.remove(); null }

    fun save(mode: String) {
        if (changing || state.profile?.choices?.none { it.id == mode } != false) return
        prefs.edit { putString("mode", mode) }
        state = ScreenData(state.profile, mode)
        refresh()
    }

    fun refresh(force: Boolean = true) {
        if (!visible || changing) return
        val client = network ?: return
        val profile = state.profile ?: return
        poll?.cancel()
        poll = viewModelScope.launch {
            var nextRead = 0L
            val previousAge = (System.currentTimeMillis() / 1000) - (state.probes.values.minOfOrNull { it.at } ?: 0L)
            var nextProbe = if (force || previousAge !in 0L until profile.probeInterval.toLong()) 0L
                else SystemClock.elapsedRealtime() + (profile.probeInterval - previousAge) * 1000
            while (isActive) {
                val tick = SystemClock.elapsedRealtime()
                state = state.copy(busy = true)
                if (tick >= nextRead) {
                    val result = client.read(state.mode)
                    ensureActive()
                    val current = requireNotNull(state.profile)
                    var warning: String? = null
                    val synced = try {
                        withContext(Dispatchers.IO) {
                            val api = result["api"]
                            if (api == null) current else {
                                val candidate = Remote.synchronize(current, api) {
                                    client.topology(requireNotNull(api.mode))
                                }
                                ensureActive()
                                if (candidate !== current) vault.store(candidate)
                                candidate
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        warning = "Обновление схемы не удалось. Показана последняя сохранённая версия."
                        current
                    }
                    ensureActive()
                    val next = state.copy(profile = synced, syncWarning = warning)
                        .sample(result, System.currentTimeMillis() / 1000)
                    if (state.path != next.path) {
                        nextProbe = 0L
                        state = next.copy(probes = emptyMap())
                    } else state = next
                    nextRead = if (profile.sources.isEmpty()) Long.MAX_VALUE else tick + 1000L * profile.interval
                }
                if (SystemClock.elapsedRealtime() >= nextProbe) {
                    val probes = client.probe(requireNotNull(state.path))
                    ensureActive()
                    state = state.copy(probes = probes)
                    nextProbe = if (profile.probes.isEmpty()) Long.MAX_VALUE else tick + 1000L * profile.probeInterval
                }
                state = state.copy(busy = false)
                val wake = minOf(nextRead, nextProbe)
                if (wake == Long.MAX_VALUE) break
                delay((wake - SystemClock.elapsedRealtime()).coerceAtLeast(1000L))
            }
        }
    }
}
