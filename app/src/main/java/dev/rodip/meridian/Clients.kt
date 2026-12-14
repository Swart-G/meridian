package dev.rodip.meridian

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val panel = Color(0xFF101B2D)
private val edge = Color(0xFF263A54)
private val ink = Color(0xFFF0F6FF)
private val muted = Color(0xFF94A7BF)
private val mint = Color(0xFF59E3BB)
private val blue = Color(0xFF76AEFF)
private val card = RoundedCornerShape(18.dp)
private val handshakeDate = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm:ss")

@Composable
fun Clients(state: ScreenData) {
    var query by rememberSaveable { mutableStateOf("") }
    var activeOnly by rememberSaveable { mutableStateOf(false) }
    val clients = state.clients
    val at = state.data?.updated
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (clients == null || at == null) {
            item {
                Column(Modifier.fillMaxWidth().background(panel, card).padding(18.dp)) {
                    Text("Нет данных о клиентах AWG", color = ink, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    val detail = state.reading.error ?: when {
                        state.busy -> "Получаем данные с Bridge…"
                        !state.configured -> "Импортируйте профиль Meridian на вкладке «Доступ»."
                        else -> "Bridge не передал список клиентов."
                    }
                    Text(detail, color = muted, fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
            return@LazyColumn
        }

        val active = clients.count { it.active(at) }
        val visible = clients.filter { (!activeOnly || it.active(at)) && query in it.ip }
            .sortedWith(compareByDescending<Peer> { it.active(at) }
                .thenByDescending { it.handshake }.thenBy { it.ip.substringAfterLast('.').toIntOrNull() })
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Клиенты AWG", fontWeight = FontWeight.SemiBold, color = ink, fontSize = 18.sp,
                    modifier = Modifier.semantics { heading() })
                Text("Активны  $active из ${clients.size}", color = mint, fontSize = 16.sp,
                    fontWeight = FontWeight.Medium)
                Text("Клиент активен, если последнее рукопожатие было не более 180 с назад.",
                    color = muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        if (clients.isNotEmpty()) {
            item { AddressSearch(query) { query = it } }
            item { ClientFilter(activeOnly) { activeOnly = it } }
        }
        if (visible.isEmpty()) {
            item {
                Text(when {
                    clients.isEmpty() -> "На Bridge нет клиентов AWG"
                    activeOnly && active == 0 -> "Нет активных клиентов"
                    else -> "Адрес не найден"
                }, color = muted, fontSize = 15.sp, modifier = Modifier.padding(vertical = 12.dp))
            }
        } else {
            items(visible, key = { it.ip }) { peer -> PeerRow(peer, at) }
        }
    }
}

@Composable
private fun AddressSearch(query: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = { input ->
            onChange(input.replace(',', '.').filter { it in '0'..'9' || it == '.' }.take(15))
        },
        singleLine = true,
        placeholder = { Text("Поиск по IP", color = muted) },
        leadingIcon = { Icon(Icons.Default.Search, null, tint = muted) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }) {
                Icon(Icons.Default.Close, "Очистить поиск", tint = ink)
            } }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        shape = card,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = panel, unfocusedContainerColor = panel,
            focusedBorderColor = blue, unfocusedBorderColor = edge,
            focusedTextColor = ink, unfocusedTextColor = ink, cursorColor = mint,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ClientFilter(activeOnly: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (onlyActive in listOf(false, true)) {
            val selected = activeOnly == onlyActive
            Box(Modifier.weight(1f).clip(card).background(if (selected) Color(0xFF182C44) else panel)
                .border(1.dp, if (selected) blue else edge, card)
                .selectable(selected, role = Role.Tab) { change(onlyActive) }
                .heightIn(min = 48.dp).padding(6.dp), contentAlignment = Alignment.Center) {
                Text(if (onlyActive) "Активные" else "Все", color = if (selected) ink else muted,
                    fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun PeerRow(peer: Peer, at: Long) {
    val active = peer.active(at)
    val color = if (active) mint else muted
    val status = when {
        active -> "Активен"
        peer.handshake == 0L -> "Не подключался"
        peer.handshake > at -> "Время неизвестно"
        else -> "Неактивен"
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(panel, card).border(1.dp, edge, card).padding(15.dp)) {
        val narrow = maxWidth < 254.dp * LocalDensity.current.fontScale
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val address: @Composable () -> Unit = {
                Text(peer.ip, color = ink, fontFamily = FontFamily.Monospace, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
            }
            val badge: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).background(color, CircleShape))
                    Text(status, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (narrow) {
                address()
                badge()
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    address()
                    badge()
                }
            }
            if (peer.handshake in 1..at) {
                val ago = at - peer.handshake
                val time = if (ago < 3600) "${ago / 60} мин ${ago % 60} с назад".removePrefix("0 мин ")
                    else handshakeDate.format(Instant.ofEpochSecond(peer.handshake).atZone(ZoneId.systemDefault()))
                Text("Рукопожатие · $time", color = muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
            HorizontalDivider(color = edge, thickness = .5.dp)
            if (narrow) {
                Traffic("RX · Bridge получил", peer.rx, mint)
                Traffic("TX · Bridge отправил", peer.tx, blue)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Traffic("RX · Bridge получил", peer.rx, mint, Modifier.weight(1f))
                    Traffic("TX · Bridge отправил", peer.tx, blue, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Traffic(label: String, bytes: Long, color: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, color = muted, fontSize = 12.sp, lineHeight = 16.sp)
        Text(byteCount(bytes), color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

private fun byteCount(bytes: Long): String {
    if (bytes < 1024) return "$bytes Б"
    var value = bytes.toDouble()
    val units = listOf("Б", "КиБ", "МиБ", "ГиБ", "ТиБ", "ПиБ", "ЭиБ")
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    val number = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.').replace('.', ',')
    return "$number ${units[index]}"
}
