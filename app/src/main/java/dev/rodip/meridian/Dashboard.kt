package dev.rodip.meridian

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun Welcome(state: ScreenData, pick: () -> Unit, connect: (String, String) -> Unit) {
    PanelBox {
        Heading("Подключите мониторинг")
        Hint("Импортируйте профиль JSON или подключитесь к агенту Meridian по HTTPS. Схемы с сервера обновляются автоматически.")
        state.profileWarning?.let { Hint(it, Rose) }
        ImportButton(pick)
        ConnectButton(connect)
    }
    Hint("Для частного сертификата и нескольких сетей выберите файл подключения, выданный администратором.")
}

@Composable
fun Dashboard(state: ScreenData, graph: Graph, open: (String) -> Unit, sla: () -> Unit) {
    Topology(graph.nodes.map(state::node), graph.edges.map(state::node), open, graph.hub)
    if (graph.summary.isNotEmpty() || graph.sla.isNotEmpty()) PanelBox {
        graph.summary.chunked(2).forEach { metrics ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (m in metrics) {
                    Column(Modifier.weight(1f)) {
                        Text(m.title, color = Muted, fontSize = 12.sp)
                        Text(m.render(state.values), color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    }
                }
            }
        }
        graph.sla.firstOrNull()?.let { series ->
            if (graph.summary.isNotEmpty()) HorizontalDivider(color = Line)
            val h = series.window(state.values, 3600)
            val qualifier = if (h != null && (h.total.checks < h.expected || h.total.sent < h.expected))
                " · неполный час" else " · час"
            Row(Modifier.fillMaxWidth().clickable(onClick = sla).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(series.title + qualifier, fontSize = 12.sp, color = Muted)
                    Text("SLA ${percent(h?.total?.availability)}   Потери ${percent(h?.total?.loss)}",
                        fontSize = 14.sp, color = when {
                            h == null -> Muted
                            h.total.lost > 0 || h.total.up < h.total.checks -> Amber
                            else -> Mint
                        })
                }
                Arrow()
            }
        }
    }
    graph.charts.chunked(2).forEach { metrics ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            metrics.forEachIndexed { index, metric ->
                val color = if (index == 0) Mint else Blue
                PanelBox(Modifier.weight(1f)) {
                    Text(metric.title, color = Muted, fontSize = 13.sp)
                    Text(metric.render(state.values), color = color, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                    val data = state.history[metric].orEmpty()
                    if (data.size >= 2) Canvas(Modifier.fillMaxWidth().height(32.dp)) {
                        val max = (data.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0)
                        val min = (data.filterNotNull().minOrNull() ?: 0.0).coerceAtMost(0.0)
                        var last: Offset? = null
                        data.forEachIndexed { i, v ->
                            val p = v?.let { Offset(size.width * i/data.lastIndex,
                                size.height * (1f - ((it-min)/(max-min)).toFloat() * .94f)) }
                            if (p != null && last != null) drawLine(color, last!!, p, 2.dp.toPx(), StrokeCap.Round)
                            last = p
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Arrow() {
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
}

private fun Graph.ends(edge: Item) = listOf(edge.from, edge.to)
    .joinToString(if (edge.directed) " → " else " ↔ ") { key -> nodes.first { it.id == key }.title }

@Composable
fun Connections(state: ScreenData, graph: Graph, items: List<Item>, open: (String) -> Unit) {
    if (items.isEmpty()) return
    PanelBox {
        items.forEachIndexed { i, edge ->
            if (i > 0) HorizontalDivider(color = Line)
            val n = state.node(edge)
            Row(Modifier.fillMaxWidth().clickable { open(edge.id) }.heightIn(min = 54.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(n.health.tint, CircleShape))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(edge.title, color = Ink, fontWeight = FontWeight.Medium)
                    Text(graph.ends(edge), color = Muted, fontSize = 12.sp)
                }
                if (edge.active.isNotEmpty() || edge.probe != null || edge.status != null)
                    Text(if (edge.active.isNotEmpty() && n.active.isEmpty() &&
                        edge.active.values.all { state.values.resolve(it) != null }) "Резерв" else n.subtitle,
                    Modifier.widthIn(max = 108.dp), color = n.health.tint, fontSize = 13.sp)
                Arrow()
            }
        }
    }
}

@Composable
fun Details(state: ScreenData, graph: Graph, item: Item, open: (String) -> Unit) {
    val node = state.node(item)
    PanelBox {
        if (item.from != null) Heading(graph.ends(item))
        if (item.description.isNotBlank()) Hint(item.description)
        Fact("Состояние", node.subtitle, node.health.tint)
        state.probes[item.probe]?.let {
            Fact("Адрес TCP", "${it.target.host} · ${it.target.port}")
            Fact("Проверено", clockTime(it.at))
        }
        if (item.metrics.isNotEmpty()) HorizontalDivider(color = Line)
        item.metrics.forEach { Fact(it.title, it.render(state.values)) }
    }
    if (item.members != null) MembersPanel(item.members, node.members)
    if (item.from == null) Connections(state, graph, graph.edges.filter { it.from == item.id || it.to == item.id }, open)
}
