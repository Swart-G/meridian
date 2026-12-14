package dev.rodip.meridian

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ImportButton(pick: () -> Unit, configured: Boolean = false) {
    Button(onClick = pick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (configured) "Заменить профиль" else "Импортировать профиль")
    }
}

@Composable
fun SettingsPage(state: ScreenData, pick: () -> Unit, save: (String) -> Unit, forget: () -> Unit) {
    val profile = state.profile
    var confirm by rememberSaveable { mutableStateOf(false) }
    PanelBox {
        Heading(profile?.title ?: "Профиль мониторинга")
        if (profile != null) Fact("Количество схем", profile.graphs.size.toString())
        state.profileWarning?.let { Hint(it, Rose) }
        Hint("Выбирайте JSON только из доверенного источника. Профиль задаёт адреса для подключений с телефона.")
        ImportButton(pick, profile != null)
        if (profile != null) TextButton({ confirm = true }, Modifier.align(Alignment.CenterHorizontally)) {
            Text("Удалить профиль с телефона", color = Rose)
        }
    }
    if (profile == null) return
    PanelBox {
        Heading("Способ подключения")
        Choices(profile.choices.map { it.title }, profile.choices.indexOfFirst { it.id == state.mode }) {
            save(profile.choices[it].id)
        }
        Hint("Используется текущая сеть Android. Переключение режима меняет адреса проверок в приложении.")
        if (state.mode == AUTO) Hint("При сетевой ошибке пробуем следующий режим в порядке из профиля.")
        profile.sources.forEach { source ->
            HorizontalDivider(color = Line)
            val reading = state.readings[source.id]
            Fact(source.id, source.url.host, Blue)
            profile.paths(state.mode).forEach { mode ->
                source.addresses[mode.id]?.forEach { ip ->
                    Fact(mode.title, ip, if (reading?.address == ip) Mint else Muted)
                }
            }
            reading?.error?.let { Hint(it, Amber) }
        }
        if (profile.sources.isNotEmpty()) Fact("Обновление данных", "каждые ${profile.interval} с")
    }
    if (profile.probes.isNotEmpty()) PanelBox {
        Heading("TCP с телефона")
        val targets = profile.probes.mapNotNull { (name, routes) -> routes[state.path]?.let { name to it } }
        if (targets.isEmpty()) Hint("В этом режиме нет проверок TCP.")
        targets.forEach { (name, target) -> Fact(name, "${target.host} · ${target.port}") }
        Fact("Интервал", "${profile.probeInterval} с")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Удалить профиль?") },
        text = { Text("Для повторного подключения потребуется исходный файл. История на сервере сохранится.") },
        confirmButton = { TextButton({ confirm = false; forget() }) { Text("Удалить", color = Rose) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } }
    )
}
