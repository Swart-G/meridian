package dev.rodip.meridian

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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
fun SettingsPage(state: ScreenData, pick: () -> Unit, save: (Routes) -> Unit, forget: () -> Unit) {
    var mode by rememberSaveable(state.routes) { mutableStateOf(state.routes.mode) }
    var tail by rememberSaveable(state.routes) { mutableStateOf(state.routes.tail) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(false) }
    val valid = (tail.isEmpty() && mode != Access.TAIL) || validTail(tail)
    PanelBox {
        Heading("Профиль мониторинга")
        if (state.configured) {
            Fact("Профиль", "Сохранён", Mint)
            Fact("Служба", if (state.data != null) "На связи" else "Нет данных")
        } else {
            Hint("Включите AWG с доступом к домашней сети в боте. Откройте выданный вам файл Meridian.json.")
        }
        state.profileWarning?.let { Hint(it, Rose) }
        state.reading.error?.let { Hint(it, Amber) }
        ImportButton(pick, state.configured)
        if (state.configured) {
            TextButton(onClick = { confirm = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Удалить профиль с телефона", color = Rose)
            }
        }
    }
    PanelBox {
        Heading("Путь к серверу")
        Hint("Meridian использует уже подключённый VPN. Переключите его в приложении AWG или Tailscale.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Access.entries.forEach { option ->
                FilterChip(mode == option, onClick = { mode = option; saved = false },
                    label = { Text(option.title) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint.copy(.15f),
                        selectedLabelColor = Mint, labelColor = Ink))
            }
        }
        Fact("AWG · Bridge", "$GATEWAY:$SERVICE_PORT")
        if (mode != Access.AWG || tail.isNotEmpty()) {
            OutlinedTextField(tail, { tail = it.trim().replace(',', '.').take(15); saved = false },
                label = { Text("IPv4 сервера в Tailscale") }, singleLine = true,
                isError = !valid, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            if (!valid) Hint("Нужен адрес из диапазона 100.64.0.0 – 100.127.255.255.", Amber)
            Hint("Включите Tailscale на телефоне. Для адреса из профиля сначала проверяется IPv6, если он указан, затем IPv4.")
        }
        if (mode == Access.AUTO) Hint("Сначала AWG, затем Tailscale при сетевой ошибке. Если адрес не указан, используется только AWG.")
        Button(onClick = { save(Routes(mode, tail)); saved = true }, modifier = Modifier.fillMaxWidth(),
            enabled = valid && (mode != state.routes.mode || tail != state.routes.tail)) {
            Text(if (saved) "Сохранено" else "Сохранить")
        }
    }
    PanelBox {
        Heading("Домашние устройства")
        targets(Access.AWG).forEach { Fact(it.title, "${it.ip}:${it.port}") }
        Fact("Pleada в Tailscale", "$TAIL_PC:22")
        Hint("Метрики обновляются каждые 10 секунд, доступность TCP — раз в минуту. При сворачивании приложения проверки останавливаются.")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Удалить профиль?") },
        text = { Text("Чтобы снова видеть метрики на телефоне, потребуется файл Meridian.json. Служба на VPS продолжит работать.") },
        confirmButton = { TextButton({ confirm = false; forget() }) { Text("Удалить", color = Rose) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } }
    )
}
