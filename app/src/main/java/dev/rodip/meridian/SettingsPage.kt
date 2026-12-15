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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
fun ImportButton(pick: () -> Unit, configured: Boolean = false) {
    Button(onClick = pick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (configured) "Заменить профиль" else "Импортировать профиль")
    }
}

@Composable
fun SettingsPage(state: ScreenData, pick: () -> Unit, save: (String) -> Unit, forget: () -> Unit,
                 connect: (String, String) -> Unit, toggleSync: () -> Unit) {
    val profile = state.profile
    var confirm by rememberSaveable { mutableStateOf(false) }
    PanelBox {
        Heading(profile?.title ?: "Профиль мониторинга")
        if (profile != null) Fact("Количество схем", profile.graphs.size.toString())
        state.profileWarning?.let { Hint(it, Rose) }
        if (profile?.canLink == true) {
            Fact("Источник схем", if (profile.linked) "Сервер" else "Локальный файл", Mint)
            if (profile.linked) {
                Fact("Версия схем", profile.revision.orEmpty().take(12))
                Hint("При обновлении метрик Meridian проверяет версию схем. Последняя рабочая копия доступна без сети.")
                state.syncWarning?.let { Hint(it, Amber) }
            } else Hint("При синхронизации сервер заменит локальные схемы. Адреса и ключи останутся на телефоне.")
            OutlinedButton(toggleSync, Modifier.fillMaxWidth()) {
                Text(if (profile.linked) "Оставить локальную копию" else "Получать схемы с сервера")
            }
            HorizontalDivider()
        }
        ImportButton(pick, profile != null)
        ConnectButton(connect)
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

@Composable
fun ConnectButton(connect: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    if (!open) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Подключить сервер")
        }
        return
    }
    var address by remember { mutableStateOf("https://") }
    var token by remember { mutableStateOf("") }
    HorizontalDivider()
    Heading("Сервер Meridian")
    Hint("Введите адрес агента с доверенным сертификатом. После проверки профиль будет заменён.")
    OutlinedTextField(address, { address = it.take(256) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), label = { Text("Адрес HTTPS") },
        placeholder = { Text("https://host:8844") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    OutlinedTextField(token, { token = it.take(4096) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), label = { Text("Токен доступа") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ open = false }) { Text("Отмена") }
        Button(enabled = address.trim().length > 8 && token.isNotBlank(), onClick = {
            open = false
            connect(address, token)
        }) { Text("Подключиться") }
    }
}
