package dev.rodip.meridian

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private fun number(v: Double) = String.format(Locale.US, "%.1f", v).replace('.', ',')
private fun bytes(n: Long) = if (n >= 1L.shl(30)) number(n / 1073741824.0) + " ГиБ"
    else number(n / 1048576.0) + " МиБ"
private fun rate(n: Double?) = when {
    n == null -> "—"
    n >= 1e9 -> number(n / 1e9) + " Гбит/с"
    n >= 1e6 -> number(n / 1e6) + " Мбит/с"
    n >= 1e3 -> number(n / 1e3) + " кбит/с"
    else -> "${n.toLong()} бит/с"
}

@Composable
fun Dashboard(state: ScreenData, go: (String) -> Unit, pick: () -> Unit) {
    val data = state.data
    val transit = data?.transit
    Topology(state.nodes(), transit?.ipv4?.active, transit?.ipv6?.active, go)
    if (!state.configured) {
        PanelBox {
            Heading("Подключите мониторинг")
            Hint(state.profileWarning ?: "Включите AWG и выберите Meridian.json, чтобы увидеть каналы, нагрузку сервера и клиентов.",
                if (state.profileWarning == null) Muted else Rose)
            ImportButton(pick)
        }
    } else if (data == null) {
        PanelBox {
            Heading(if (state.busy && state.reading.error == null) "Подключение…" else "Нет свежих метрик")
            state.reading.error?.let { Hint(it, Amber) }
            TextButton({ go("settings") }) { Text("Настроить доступ") }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Heading("Каналы")
            Spacer(Modifier.weight(1f))
            Text("Обновлено ${clockTime(data.updated)}", color = Muted, fontSize = 12.sp)
        }
        PanelBox(Modifier.clip(RoundedCornerShape(20.dp)).clickable { go("exit") }) {
            listOf("IPv4" to transit?.ipv4, "IPv6" to transit?.ipv6).forEachIndexed { index, (ip, family) ->
                val path = family?.active
                val check = family?.checks?.get(path)
                val color = when (path) { "amz31" -> Mint; "wgwss" -> Blue; "wgts" -> Amber; "block" -> Rose; else -> Muted }
                val route = when(path) { "block" -> "Блокировка"; null -> "Нет данных"; else -> path }
                if (index != 0) HorizontalDivider(color = Line)
                Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ip, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(10.dp))
                    Text(route, color = color, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (check != null) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(check.rtt?.let { number(it) + " мс" } ?: "—", color = Ink,
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(check.loss?.let { "Потери ${number(it)} %" } ?: "Потери —",
                                color = if ((check.loss ?: 0.0) > 0) Amber else Muted, fontSize = 11.sp)
                        }
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
                }
            }
        }
        if (state.history.isNotEmpty()) {
            Heading("Трафик amz31 и wgwss")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Traffic("Приём", state.history.map { it.rx }, Mint, Modifier.weight(1f))
                Traffic("Отдача", state.history.map { it.tx }, Blue, Modifier.weight(1f))
            }
        }
    }
    Heading("Домашняя сеть")
    PanelBox {
        val targets = targets(state.path)
        targets.forEachIndexed { i, target ->
            if (i > 0) HorizontalDivider(color = Line)
            val probe = state.probes.find { it.target == target }
            Row(Modifier.fillMaxWidth().clickable { go(target.id) }.heightIn(min = 49.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(target.title, color = Ink, fontWeight = FontWeight.Medium)
                    Text("${target.ip}:${target.port}", fontSize = 12.sp, color = Muted)
                }
                Text(probe?.elapsedMs?.let { "$it мс" } ?: if (probe == null) "—" else "Нет TCP",
                    color = if (probe?.elapsedMs != null) Mint else Muted, fontSize = 14.sp)
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
            }
        }
    }
    Hint("Время подключения к TCP-порту измерено с этого устройства.")
}

@Composable
private fun Traffic(title: String, data: List<Double?>, tint: Color, modifier: Modifier) {
    PanelBox(modifier) {
        Text(title, color = Muted, fontSize = 13.sp)
        Text(rate(data.last()), color = tint, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        if (data.size >= 2) Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            val max = (data.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0)
            val path = Path()
            data.forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                val x = size.width * i / data.lastIndex
                val y = size.height * (1f - (v / max).toFloat() * .94f)
                if (i == 0 || data[i - 1] == null) path.moveTo(x, y) else path.lineTo(x, y)
                if (i == data.lastIndex) drawCircle(tint, 2.5.dp.toPx(), Offset(x, y))
            }
            drawPath(path, tint, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Resource(title: String, used: Long, total: Long, tint: Color) {
    val fraction = (used.toFloat() / total).coerceIn(0f, 1f)
    Fact(title, "${bytes(used)} / ${bytes(total)}")
    Box(Modifier.fillMaxWidth().height(7.dp).background(Line, CircleShape)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(tint, CircleShape))
    }
}

@Composable
fun NodeDetails(id: String, state: ScreenData, go: (String) -> Unit) {
    val data = state.data
    if (id == "bridge") {
        PanelBox {
            Heading("Входной VPS")
            Fact("Подключение", state.path.title)
            val ip = state.reading.address ?: state.routes.address(state.path)
            if (':' in ip) Hint("[$ip]:$SERVICE_PORT") else Fact("Адрес", "$ip:$SERVICE_PORT")
            Fact("Запрос к API", state.reading.elapsedMs?.let { "$it мс" } ?: "—")
            data?.let { Fact("Снимок", clockTime(it.updated)) }
            state.reading.error?.let { Hint(it, Rose) }
            TextButton({ go("settings") }) { Text("Настроить доступ") }
        }
        data?.bridge?.let { host ->
            PanelBox {
                Heading("Ресурсы сервера")
                Fact("Без перезагрузки", "${host.uptime/86400} дн. ${host.uptime%86400/3600} ч")
                Fact("Процессоры", "${host.cores} vCPU")
                Fact("Нагрузка за 1 мин", number(host.load1))
                HorizontalDivider(color = Line)
                Resource("ОЗУ", host.memUsed, host.memTotal, Mint)
                Resource("Диск", host.diskUsed, host.diskTotal, Blue)
            }
        } ?: Hint("Нет свежих данных о ресурсах Bridge.")
    } else {
        val probe = state.probes.find { it.target.id == id }
        val host = targets(state.path).find { it.id == id }
        val peer = state.peer(id)
        PanelBox {
            Heading("Доступность с телефона")
            if (host != null) {
                Fact("Сеть", state.path.title)
                Fact("Адрес", host.ip)
                Fact("Порт", "TCP ${host.port}")
                Fact("Подключение", probe?.elapsedMs?.let { "$it мс" }
                    ?: if (probe == null) "Нет проверки" else "Нет ответа")
                probe?.let { Fact("Проверено", clockTime(it.at)) }
                Hint("Проверяем только установку TCP-соединения. Закрытый порт не всегда означает, что устройство выключено.")
            } else Hint("Домашний адрес этого устройства проверяется через AWG.")
        }
        if (id != "pleada") PanelBox {
            Heading("Туннель AWG")
            if (peer != null && data != null) {
                Fact("Узел", peer.ip)
                Fact("Последний обмен", if (peer.handshake == 0L) "Никогда" else
                    "${(data.updated - peer.handshake).coerceAtLeast(0)} с назад", if (peer.active(data.updated)) Mint else Muted)
                Fact("Приём на Bridge", bytes(peer.rx))
                Fact("Отдача с Bridge", bytes(peer.tx))
            } else Hint("Нет свежих данных о туннеле.")
        }
    }
}
