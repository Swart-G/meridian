package dev.rodip.meridian

import android.app.Application
import android.net.Uri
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

    init { changeProfile { vault.load() } }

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

    private fun changeProfile(importing: Boolean = false, action: () -> Profile?) {
        if (changing) return
        changing = true
        poll?.cancel()
        state = state.copy(busy = true, profileWarning = null)
        viewModelScope.launch {
            try {
                val (profile, client) = withContext(Dispatchers.IO) {
                    val parsed = action()
                    parsed to parsed?.let(::Network)
                }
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

    fun importFile(uri: Uri) = changeProfile(importing = true) { vault.importFile(uri) }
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
            var manual = force
            while (isActive) {
                state = state.copy(busy = true)
                val result = client.read(state.mode)
                ensureActive()
                val now = System.currentTimeMillis() / 1000
                val next = state.sample(result, now)
                val pathChanged = state.path != next.path
                state = if (pathChanged) next.copy(probes = emptyMap()) else next
                if (manual || pathChanged || state.probes.isEmpty() ||
                    state.probes.any { now - it.value.at !in 0L until profile.probeInterval.toLong() }) {
                    val probes = client.probe(requireNotNull(next.path))
                    ensureActive()
                    state = state.copy(probes = probes)
                }
                state = state.copy(busy = false)
                manual = false
                if (profile.sources.isEmpty() && profile.probes.isEmpty()) break
                delay(1000L * minOf(profile.interval, profile.probeInterval))
            }
        }
    }
}
