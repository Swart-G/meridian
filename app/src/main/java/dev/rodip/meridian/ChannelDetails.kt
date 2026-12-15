package dev.rodip.meridian

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun percent(n: Double?) = when {
    n == null -> "—"
    n > 0 && n < 0.001 -> "<0,001 %"
    n < 100 && n > 99.999 -> ">99,999 %"
    else -> number(n, 3) + " %"
}

private fun stamp(at: Long): String = Instant.ofEpochSecond(at)
    .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM · HH:mm"))

@Composable
fun HistoryPage(state: ScreenData, graph: Graph, scroll: ScrollState) {
    val scope = rememberCoroutineScope()
    var period by rememberSaveable { mutableIntStateOf(3600) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val periods = graph.sla.flatMap { s ->
        val data = state.values.resolve(s.path) as? JSONObject
        data?.optJSONObject("series")?.optJSONObject(s.key)?.keys()?.asSequence()
            ?.mapNotNull { it.toIntOrNull() }?.filter { it == 3600 || it in 86400..31536000 && it % 86400 == 0 }
            ?.take(16)?.toList().orEmpty()
    }.distinct().sorted().ifEmpty { listOf(3600, 86400, 604800) }
    val seconds = period.takeIf { it in periods } ?: periods.first()
    val series = graph.sla[selected]
    val windows = graph.sla.map { it.window(state.values, seconds) }
    val window = windows[selected]
    val labels = periods.map { when (it) {
        3600 -> "Час"
        86400 -> "Сутки"
        604800 -> "Неделя"
        else -> "${it/86400} дн."
    } }
    Choices(labels, periods.indexOf(seconds)) { period = periods[it] }
    PanelBox {
        Heading(series.title)
        if (window == null) Hint("Нет свежей истории за выбранный период.")
        else {
            val t = window.total
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Доступность", color = Muted, fontSize = 13.sp)
                    Text(percent(t.availability), color = if (t.up == t.checks) Mint else Amber,
                        fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Text("${t.up} из ${t.checks} успешны", color = Muted, fontSize = 11.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text("Потери пакетов", color = Muted, fontSize = 13.sp)
                    Text(percent(t.loss), color = if (t.lost == 0) Blue else Rose,
                        fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Text("${t.lost} из ${t.sent} потеряно", color = Muted, fontSize = 11.sp)
                }
            }
            key(period, selected) { Timeline(window, seconds) }
            HorizontalDivider(color = Line)
            val coverage = { n: Int -> percent(100.0 * n / window.expected) }
            Fact("Покрытие проверками", coverage(t.checks))
            Fact("Покрытие пакетами", coverage(t.sent))
            if (t.checks < window.expected || t.sent < window.expected)
                Text("Период заполнен частично. Пропуски исключены из расчёта.", color = Amber, fontSize = 12.sp)
        }
    }
    if (graph.sla.size > 1) PanelBox {
        Row {
            Text("Канал", Modifier.weight(1.35f), color = Muted, fontSize = 12.sp)
            Text("SLA", Modifier.weight(1f), color = Muted, fontSize = 12.sp)
            Text("Потери", Modifier.weight(1f), color = Muted, fontSize = 12.sp)
        }
        graph.sla.forEachIndexed { index, s ->
            val total = windows[index]?.total
            val color = if (index == selected) Mint else Ink
            Row(Modifier.fillMaxWidth().clickable {
                selected = index
                scope.launch { scroll.animateScrollTo(0) }
            }.heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(s.title, Modifier.weight(1.35f), color = color, fontSize = 13.sp)
                Text(percent(total?.availability), Modifier.weight(1f), color = color, fontSize = 13.sp)
                Text(percent(total?.loss), Modifier.weight(1f), fontSize = 13.sp,
                    color = if ((total?.lost ?: 0) > 0) Rose else color)
            }
        }
        Text("Выберите строку, чтобы посмотреть историю канала.", color = Muted, fontSize = 12.sp)
    }
    if (series.description.isNotBlank()) Hint(series.description)
    window?.let { Hint("Замер каждые ${it.step} с. SLA — доля успешных проверок среди выполненных. Потери — доля контрольных пакетов без ответа.") }
}

@Composable
private fun Timeline(window: Window, seconds: Int) {
    var selectedAt by remember { mutableStateOf<Long?>(null) }
    val start = window.at + window.step - seconds
    val width = seconds / window.bins.size
    val index = selectedAt?.let { Math.floorDiv(it - start, width.toLong()).toInt() } ?: -1
    val selected = window.bins.getOrNull(index)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Потери", color = Rose, fontSize = 11.sp)
        Text("Отказы", color = Amber, fontSize = 11.sp)
        Text("Нет данных", color = Muted, fontSize = 11.sp)
    }
    Canvas(Modifier.fillMaxWidth().height(64.dp)
        .semantics { contentDescription = "История потерь и отказов" }
        .pointerInput(window.at, index) {
            detectTapGestures { point ->
                val i = (point.x / size.width * window.bins.size).toInt().coerceIn(window.bins.indices)
                selectedAt = if (index == i) null else start + i * width
            }
        }) {
        val w = size.width / window.bins.size
        window.bins.forEachIndexed { i, bin ->
            val h = size.height / 2f
            if (i == index) drawRect(Blue.copy(.25f), Offset(i*w, 0f), Size(w, size.height))
            fun bar(n: Double?, color: Color, y: Float, good: Color) {
                val height = when {
                    n == null -> 3.dp.toPx()
                    n == 0.0 -> 5.dp.toPx()
                    else -> 5.dp.toPx() + (h-6.dp.toPx()) * (n/100.0).toFloat()
                }
                drawRoundRect(if (n == null) Line else if (n == 0.0) good else color,
                    Offset(i*w, y-height), Size(w*.75f, height), CornerRadius(2f))
            }
            bar(bin.loss, Rose, h-2.dp.toPx(), Blue)
            bar(bin.availability?.let { 100-it }, Amber, size.height-2.dp.toPx(), Mint)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stamp(start), color = Muted, fontSize = 11.sp)
        Text(stamp(window.at), color = Muted, fontSize = 11.sp)
    }
    val span = when {
        width % 3600 == 0 -> "${width / 3600} ч"
        width % 60 == 0 -> "${width / 60} мин"
        else -> "$width с"
    }
    if (selected == null) Text("Нажмите на интервал · $span", color = Muted, fontSize = 12.sp)
    else {
        Text(stamp(start + width * index) + "   SLA " + percent(selected.availability) +
            "   Потери " + percent(selected.loss), color = Ink, fontSize = 12.sp)
        Text("Успешно ${selected.up} из ${selected.checks} · Потеряно ${selected.lost} из ${selected.sent}",
            color = Muted, fontSize = 12.sp)
    }
}
