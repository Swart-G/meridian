package dev.rodip.meridian

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val ink = Color(0xFFF0F6FF)
private val muted = Color(0xFFA0B1C7)
private val panel = Color(0xFF101B2D)
private val edge = Color(0xFF263A54)
private val mint = Color(0xFF59E3BB)
private val blue = Color(0xFF76AEFF)
private val amber = Color(0xFFFFC670)
private val red = Color(0xFFFF8590)
private const val PRIMARY = "amz31"
private const val BACKUP = "wgwss"

@Composable
fun ChannelDetails(transit: Transit?) {
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val protocol = selection ?: if (transit?.ipv4 == null && transit?.ipv6 != null) "IPv6" else "IPv4"
    val family = if (protocol == "IPv4") transit?.ipv4 else transit?.ipv6

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("IPv4" to transit?.ipv4, "IPv6" to transit?.ipv6).forEach { (name, data) ->
                val selected = protocol == name
                val shape = RoundedCornerShape(18.dp)
                val route = when (data?.active) {
                    PRIMARY -> ChannelValue(PRIMARY, mint)
                    BACKUP -> ChannelValue(BACKUP, blue)
                    "wgts" -> ChannelValue("wgts", amber)
                    "block" -> ChannelValue("Блокировка", red)
                    else -> ChannelValue("Нет данных", muted)
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(shape)
                        .background(if (selected) Color(0xFF182C44) else panel)
                        .border(1.dp, if (selected) blue else edge, shape)
                        .selectable(selected, role = Role.Tab) { selection = name }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(name, color = if (selected) ink else muted, fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Text(route.text, color = route.color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (family?.active == "block") {
            Text("Контроллер заблокировал передачу по $protocol.", color = red, fontSize = 14.sp)
        }
        if (family == null || family.checks.isEmpty()) {
            val message = if (transit == null) "Нет свежих данных о связи между Bridge и Exit."
                else "Нет свежих проверок для $protocol."
            Text(message, color = muted, fontSize = 14.sp)
        }
        if (family != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Проверки $protocol", color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { heading() })
                Text("Переключений  ${family.switches ?: "—"}", color = muted, fontSize = 13.sp,
                    textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
            if (family.checks.isNotEmpty()) {
                ChannelTable(family.active, checks(family))
                family.checks["wgts"]?.let { ts ->
                    PanelBox {
                        Heading(if (family.active == "wgts") "● wgts · Tailscale" else "wgts · Tailscale")
                        Fact("Готовность", when (ts.ready) { true -> "Готов"; false -> "Недоступен"; null -> "—" })
                        Fact("HTTPS", when (ts.https) { true -> "Да"; false -> "Нет"; null -> "—" })
                        Fact("TTFB", ts.ttfb?.let { number(it) + " мс" } ?: "—")
                        Fact("Рукопожатие", ts.handshake?.let { "$it с назад" } ?: "—")
                    }
                }
            }
        }

        // Link rates come from interface counters shared by both IP families.
        if (transit != null) {
            Text("Трафик Bridge", color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() })
            if (transit.links.values.none { it.rx != null || it.tx != null }) {
                Text("Нет данных о скорости туннелей.", color = muted, fontSize = 14.sp)
            } else {
                val main = transit.links[PRIMARY]
                val spare = transit.links[BACKUP]
                ChannelTable(null, listOf(
                    ChannelMetric("Приём", speed(main?.rx), speed(spare?.rx)),
                    ChannelMetric("Отдача", speed(main?.tx), speed(spare?.tx))
                ))
                Text("Сумма IPv4 и IPv6 для двух каналов. Контроллер не передаёт скорость wgts.", color = muted,
                    fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

private data class ChannelValue(val text: String, val color: Color = ink)
private val missing = ChannelValue("—", muted)
private data class ChannelMetric(val label: String, val primary: ChannelValue, val backup: ChannelValue)

private fun checks(family: Family): List<ChannelMetric> {
    fun row(label: String, read: (Check) -> ChannelValue) = ChannelMetric(
        label, family.checks[PRIMARY]?.let(read) ?: missing,
        family.checks[BACKUP]?.let(read) ?: missing
    )
    fun flag(value: Boolean?) = when (value) {
        true -> ChannelValue("Да", mint)
        false -> ChannelValue("Нет", red)
        null -> missing
    }
    fun ms(value: Double?) = value?.let { ChannelValue("${number(it)} мс") } ?: missing
    return listOf(
        row("Состояние") {
            when (it.state) {
                "healthy" -> ChannelValue("В норме", mint)
                "degraded" -> ChannelValue("Сбои", amber)
                "down" -> ChannelValue("Нет связи", red)
                "failed" -> ChannelValue("Ошибка", red)
                else -> missing
            }
        },
        row("Готовность") { flag(it.ready) },
        row("Потери") {
            it.loss?.let { pct -> ChannelValue("${number(pct)} %", if (pct > 0) amber else ink) } ?: missing
        },
        row("RTT") { ms(it.rtt) },
        row("RTT p95") { ms(it.p95) },
        row("Джиттер") { ms(it.jitter) },
        row("Замеров") { it.samples?.let { count -> ChannelValue(count.toString()) } ?: missing },
        row("DNS") { ms(it.dns) },
        row("HTTPS") { flag(it.https) },
        row("TTFB") { ms(it.ttfb) },
        row("Handshake") { check ->
            check.handshake?.let { age ->
                val elapsed = when {
                    age < 60 -> "$age с"
                    age < 3600 -> "${age / 60} мин"
                    age < 86400 -> "${age / 3600} ч"
                    else -> "${age / 86400} дн."
                }
                ChannelValue("$elapsed назад")
            } ?: missing
        }
    )
}

@Composable
private fun ChannelTable(active: String?, rows: List<ChannelMetric>) {
    val shape = RoundedCornerShape(20.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).background(panel).border(1.dp, edge, shape)) {
        val stacked = maxWidth < 268.dp * LocalDensity.current.fontScale
        Column {
            Row(Modifier.fillMaxWidth().background(Color(0xFF172840)).padding(12.dp)) {
                if (!stacked) Text("Канал", color = muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                for (name in listOf(PRIMARY, BACKUP)) {
                    val chosen = active == name
                    Text(if (chosen) "● $name" else name,
                        color = if (!chosen) ink else if (name == PRIMARY) mint else blue,
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).clearAndSetSemantics {
                            contentDescription = if (chosen) "$name, активный канал" else name
                        })
                }
            }
            rows.forEach { metric ->
                HorizontalDivider(color = edge, thickness = .5.dp)
                Column(
                    Modifier.fillMaxWidth().clearAndSetSemantics {
                        fun ChannelValue.spoken() = if (this == missing) "нет данных" else text
                        contentDescription = "${metric.label}. $PRIMARY ${metric.primary.spoken()}. " +
                            "$BACKUP ${metric.backup.spoken()}."
                    }.padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    if (stacked) {
                        Text(metric.label, color = muted, fontSize = 12.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (!stacked) Text(metric.label, color = muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                        listOf(metric.primary, metric.backup).forEach { value ->
                            Text(value.text, color = value.color, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private fun number(value: Double): String {
    if (value > 0 && value < .01) return "<0,01"
    val places = if (value < 10) 2 else 1
    return String.format(Locale.ROOT, "%.${places}f", value)
        .trimEnd('0').trimEnd('.').replace('.', ',')
}

private fun speed(bps: Double?): ChannelValue {
    if (bps == null) return missing
    val (rate, unit) = when {
        bps >= 1e9 -> bps / 1e9 to "Гбит/с"
        bps >= 1e6 -> bps / 1e6 to "Мбит/с"
        bps >= 1e3 -> bps / 1e3 to "кбит/с"
        else -> bps to "бит/с"
    }
    return ChannelValue("${number(rate)} $unit")
}
