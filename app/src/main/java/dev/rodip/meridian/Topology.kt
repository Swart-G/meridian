package dev.rodip.meridian

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

val Health.tint get() = when (this) {
    Health.UP -> Mint
    Health.WARN -> Amber
    Health.DOWN -> Rose
    Health.UNKNOWN -> Muted
}

private data class Track(val edge: MapNode, val start: Offset, val end: Offset, val center: Offset) {
    val dormant = edge.item.active.isNotEmpty() && edge.active.isEmpty()
    val color = when {
        dormant -> Muted
        edge.health != Health.UNKNOWN -> edge.health.tint
        else -> Blue
    }
}

@Composable
fun Topology(nodes: List<MapNode>, links: List<MapNode>, open: (String) -> Unit, hub: Boolean) {
    val shape = RoundedCornerShape(22.dp)
    val columns = nodes.maxOf { it.item.x } + 1
    val rows = if (hub) 1 + nodes.size/2 else nodes.maxOf { it.item.y } + 1
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).background(Panel).border(1.dp, Line, shape)) {
        val bundles = links.groupBy { setOf(it.item.from, it.item.to) }
        val spread = ((bundles.values.maxOfOrNull { it.size } ?: 0) - 3).coerceAtLeast(0) * 14f
        val width = maxOf(maxWidth.value, (columns - 1) * 168f + 112f + 2 * spread)
        val height = if (hub) rows * 120f + 10f else rows * 144f + 6f + 2 * spread
        val step = (width - 112f - 2 * spread) / (columns - 1).coerceAtLeast(1)
        val anchors = if (hub) buildMap {
            put(nodes.first().item.id, Offset(width/2, 45f))
            nodes.drop(1).sortedBy { it.item.members != null }.forEachIndexed { index, node ->
                put(node.item.id, Offset(if (index % 2 == 0) 56f else width - 56f, 165f + 120f * (index/2)))
            }
        } else nodes.associate { n ->
            n.item.id to Offset(if (columns == 1) width/2 else 56f + spread + step * n.item.x,
                51f + spread + 144f * n.item.y)
        }
        val tracks = bundles.flatMap { (_, peers) ->
            peers.mapIndexed { index, edge ->
                val b = anchors.getValue(edge.item.to!!)
                val a = if (hub) Offset(width/2, b.y) else anchors.getValue(edge.item.from!!)
                val delta = b - a
                val lane = (index - peers.lastIndex / 2f) * 27f
                val normal = if (abs(delta.x) >= abs(delta.y)) Offset(0f, lane) else Offset(lane, 0f)
                val center = if (a == b) a + Offset(0f, -34f)
                    else (a + b) * .5f + normal + if (delta.y != 0f) Offset(0f, 9f) else Offset.Zero
                val label = if (hub) center + Offset(if (b.x > a.x) -11f else 11f, 0f)
                    else center + Offset(edge.item.bendX.toFloat(), edge.item.bendY.toFloat())
                Track(edge, a, b, label)
            }
        }
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Box(Modifier.size(width.dp, height.dp)) {
                Canvas(Modifier.matchParentSize()) {
                    scale(density, pivot = Offset.Zero) {
                        for (x in 12..width.toInt() step 18) for (y in 12..height.toInt() step 18) {
                            drawCircle(Line.copy(.7f), .85f, Offset(x.toFloat(), y.toFloat()))
                        }
                        if (hub) {
                            drawLine(Blue.copy(.65f), Offset(width/2, 45f), Offset(width/2, anchors.values.maxOf { it.y }), 2f)
                            tracks.map { it.start }.distinct().forEach { drawCircle(Blue, 3f, it) }
                        }
                        tracks.forEach { track ->
                            val (edge, a, b, mid) = track
                            val control = mid * 2f - (a + b) * .5f
                            val path = Path().apply {
                                moveTo(a.x, a.y)
                                if (a == b) {
                                    val apex = a + (mid - a) * (4f/3f)
                                    cubicTo(apex.x-66, apex.y, apex.x+66, apex.y, a.x, a.y)
                                }
                                else quadraticTo(control.x, control.y, b.x, b.y)
                            }
                            val stroke = Stroke(width = if (edge.active.isNotEmpty()) 2.4f else 1.65f,
                                pathEffect = if (track.dormant) PathEffect.dashPathEffect(floatArrayOf(4f, 5f)) else null)
                            drawPath(path, track.color.copy(if (track.dormant) .42f else .78f), style = stroke)
                            if (edge.item.directed && a != b) {
                                val dir = (b - control) / (b - control).getDistance().coerceAtLeast(1f)
                                val tip = if (dir.y < -.65f && abs(a.x - b.x) < 30f)
                                    mid - dir * 22f else b - dir * (if (dir.y < -.65f) 66f else 29f)
                                val side = Offset(-dir.y, dir.x) * 4f
                                for (sign in listOf(-1f, 1f))
                                    drawLine(track.color, tip - dir * 7f + side * sign, tip, 2f, StrokeCap.Round)
                            }
                        }
                    }
                }
                tracks.forEach { t ->
                    val label = (listOf(t.edge.item.title) + t.edge.active).joinToString(" ")
                    val labelWidth = if (hub) minOf(88f, (width - 164f) / 2f) else 90f
                    Box(Modifier.offset((t.center.x-labelWidth/2).dp, (t.center.y-13f).dp).size(labelWidth.dp, 26.dp)
                        .clip(CircleShape).clickable { open(t.edge.item.id) }, contentAlignment = Alignment.Center) {
                        Text(label, color = t.color, fontSize = 10.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.background(Panel, CircleShape)
                                .border(1.dp, t.color.copy(.32f), CircleShape).padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                }
                nodes.forEach { node ->
                    val point = anchors.getValue(node.item.id)
                    MapDevice(node, Modifier.offset((point.x-55f).dp, (point.y-24).dp).width(110.dp)) {
                        open(node.item.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun MapDevice(node: MapNode, modifier: Modifier, open: () -> Unit) {
    val tint = when (node.item.icon) {
        "server", "globe" -> Mint
        "group" -> Color(0xFFC0B1FF)
        else -> Blue
    }
    Column(modifier.clickable(role = Role.Button, onClick = open)
        .semantics { stateDescription = node.health.text }, horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(15.dp)
        Box(Modifier.size(48.dp).background(Panel, shape).background(tint.copy(.12f), shape)
            .border(1.dp, tint.copy(.4f), shape), contentAlignment = Alignment.Center) {
            DeviceIcon(node.item.icon, tint)
            Box(Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp).size(15.dp).background(Panel, CircleShape)
                .padding(2.dp).border(1.5.dp, node.health.tint, CircleShape)
                .background(if (node.health == Health.UNKNOWN) Panel else node.health.tint, CircleShape))
        }
        Column(Modifier.background(Panel, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(node.item.title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                lineHeight = 19.sp, overflow = TextOverflow.Ellipsis, maxLines = 1)
            Text(node.subtitle, color = Muted, fontSize = 11.sp,
                lineHeight = 16.sp, overflow = TextOverflow.Ellipsis, maxLines = 1)
        }
    }
}

@Composable
private fun DeviceIcon(id: String, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 1.65f)
            fun line(x: Float, y: Float, x2: Float, y2: Float) =
                drawLine(color, Offset(x, y), Offset(x2, y2), stroke.width, StrokeCap.Round)
            fun box(x: Float, y: Float, w: Float, h: Float) =
                drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(1.8f), style = stroke)
            when (id) {
                "server" -> for (y in listOf(3f, 13f)) {
                    box(2.5f, y, 19f, 7.5f)
                    drawCircle(color, 1.1f, Offset(6.5f, y + 3.75f))
                    line(14f, y + 3.75f, 17.5f, y + 3.75f)
                }
                "globe" -> {
                    drawCircle(color, 9.5f, Offset(12f, 12f), style = stroke)
                    drawOval(color, Offset(8f, 2.5f), Size(8f, 19f), style = stroke)
                    line(2.5f, 12f, 21.5f, 12f)
                }
                "group" -> {
                    box(1.5f, 3f, 10.5f, 16f)
                    line(6f, 16f, 7.5f, 16f)
                    box(15f, 8f, 7.5f, 13f)
                    drawCircle(color, .8f, Offset(18.75f, 18f))
                }
                "router" -> {
                    line(5f, 4f, 5f, 13f)
                    line(19f, 4f, 19f, 13f)
                    box(2f, 13f, 20f, 7f)
                    line(6f, 16.5f, 9f, 16.5f)
                    drawCircle(color, 1f, Offset(17.5f, 16.5f))
                }
                "tower" -> {
                    box(5f, 2.5f, 14f, 19f)
                    line(9f, 7f, 15f, 7f)
                    line(9f, 10.5f, 15f, 10.5f)
                    drawCircle(color, 1.3f, Offset(12f, 17f))
                }
                "desktop" -> {
                    box(2f, 3.5f, 20f, 13f)
                    line(12f, 16.5f, 12f, 20.5f)
                    line(8f, 20.5f, 16f, 20.5f)
                }
                else -> drawCircle(color, 8f, style = stroke)
            }
        }
    }
}
