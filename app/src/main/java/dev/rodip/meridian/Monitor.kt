package dev.rodip.meridian

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.core.content.edit
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

data class ScreenData(
    val routes: Routes = Routes(),
    val configured: Boolean = false,
    val busy: Boolean = false,
    val reading: Reading = Reading(),
    val probes: List<Probe> = emptyList(),
    val history: List<Rates> = emptyList(),
    val profileWarning: String? = null,
) {
    val data get() = reading.data
    val clients get() = data?.peers?.filterNot { it.ip == "10.78.0.33" || it.ip == "10.78.0.150" }
    val path get() = reading.path ?: routes.paths().first()
    fun peer(id: String): Peer? {
        val ip = targets(Access.AWG).find { it.id == id }?.peer ?: return null
        return data?.peers?.find { it.ip == ip }
    }

    fun nodes(): List<MapNode> {
        val link = data?.transit
        val routes = listOfNotNull(link?.ipv4, link?.ipv6)
        val blocked = routes.count { it.active == "block" }
        val exit = when {
            routes.isEmpty() -> "Нет данных" to Health.UNKNOWN
            blocked == routes.size -> "Блокировка" to Health.DOWN
            blocked > 0 -> "Частично" to Health.WARN
            routes.any { it.checks[it.active]?.state == "degraded" } -> "Деградация" to Health.WARN
            routes.any { it.checks[it.active]?.ready != true } -> "Проверка" to Health.WARN
            routes.size == 1 -> (if (link?.ipv4 != null) "Только IPv4" else "Только IPv6") to Health.WARN
            else -> "IPv4 и IPv6" to Health.UP
        }
        val active = data?.let { sample -> clients?.count { it.active(sample.updated) } }
        return listOf(
            MapNode("bridge", "Bridge", reading.elapsedMs?.let { "$it мс · API" }
                ?: if (reading.error != null) "Нет связи" else "Входной VPS",
                when { data != null -> Health.UP; reading.error != null -> Health.DOWN; else -> Health.UNKNOWN }),
            MapNode("exit", "Exit", exit.first, exit.second),
            MapNode("clients", "Клиенты", clients?.let { "$active из ${it.size}" } ?: "AWG",
                if (active == null || active == 0) Health.UNKNOWN else Health.UP),
        ) + targets(Access.AWG).map { host ->
            val probe = probes.find { it.target.id == host.id }
            val peer = peer(host.id)
            val recent = peer?.active(data?.updated ?: 0) == true
            val result = when {
                probe?.elapsedMs != null -> "${probe.elapsedMs} мс · TCP" to Health.UP
                probe != null && recent -> "Только AWG" to Health.WARN
                probe != null -> "Нет TCP" to Health.DOWN
                recent -> "AWG активен" to Health.UP
                peer != null -> "Нет обмена" to Health.WARN
                else -> "Нет данных" to Health.UNKNOWN
            }
            MapNode(host.id, host.title, result.first, result.second)
        }
    }
}

class Monitor(app: Application) : AndroidViewModel(app) {
    private val vault = Vault(app)
    private val prefs = app.getSharedPreferences("access", 0)
    private var gateway: Gateway? = null
    private var poll: Job? = null
    private var visible = false
    private var ready = false
    var state by mutableStateOf(ScreenData(routes = runCatching {
        Routes(Access.valueOf(prefs.getString("mode", "AWG")!!), prefs.getString("tail", "")!!)
    }.getOrDefault(Routes())))
        private set

    init { changeProfile { vault.load() } }

    fun foreground(start: Boolean) {
        visible = start
        if (start) {
            if (state.data?.let { System.currentTimeMillis() / 1000 - it.updated > 45 } == true)
                state = state.copy(reading = Reading(), probes = emptyList(), history = emptyList())
            refresh(false)
        } else {
            poll?.cancel()
            state = state.copy(busy = false)
        }
    }

    private fun changeProfile(importing: Boolean = false, action: () -> Profile?) {
        if (!ready && state.busy) return
        ready = false
        poll?.cancel()
        state = state.copy(busy = true, profileWarning = null)
        viewModelScope.launch {
            try {
                val profile = withContext(Dispatchers.IO) { action() }
                gateway = withContext(Dispatchers.IO) { profile?.let(::Gateway) }
                if (importing && profile != null && profile.tail.isNotEmpty()) {
                    save(Routes(Access.TAIL, profile.tail))
                }
                state = ScreenData(routes = state.routes, configured = gateway != null)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                state = state.copy(busy = false, profileWarning =
                    "Не удалось открыть профиль. Выберите файл Meridian.json и проверьте дату на телефоне.")
            }
            ready = true
            refresh()
        }
    }

    fun importFile(uri: Uri) = changeProfile(importing = true) { vault.importFile(uri) }
    fun forget() = changeProfile { vault.remove(); null }

    fun save(routes: Routes) {
        prefs.edit { putString("mode", routes.mode.name); putString("tail", routes.tail) }
        state = state.copy(routes = routes, reading = Reading(), history = emptyList(), probes = emptyList())
        refresh()
    }

    fun refresh(force: Boolean = true) {
        if (!visible || !ready) return
        poll?.cancel()
        poll = viewModelScope.launch {
            var manual = force
            while (isActive) {
                state = state.copy(busy = true)
                val route = state.routes
                val result = gateway?.fetch(route) ?: Reading()
                ensureActive()
                val path = result.path ?: route.paths().first()
                val now = System.currentTimeMillis() / 1000
                val newProbes = if (manual || path != state.path || state.probes.isEmpty() ||
                    state.probes.any { now - it.at !in 0..59 }) checkHomes(path) else state.probes
                ensureActive()
                val sample = result.data?.transit?.links?.values?.takeIf { it.isNotEmpty() }?.let { rates ->
                    Rates(rates.mapNotNull { it.rx }.takeIf { it.isNotEmpty() }?.sum(),
                        rates.mapNotNull { it.tx }.takeIf { it.isNotEmpty() }?.sum())
                }
                val history = when {
                    sample == null -> emptyList()
                    path != state.path -> listOf(sample)
                    result.data?.updated == state.data?.updated -> state.history
                    else -> (state.history + sample).takeLast(36)
                }
                state = state.copy(busy = false, reading = result, probes = newProbes, history = history)
                manual = false
                delay(if (gateway == null) 60_000L else 10_000L)
            }
        }
    }
}
