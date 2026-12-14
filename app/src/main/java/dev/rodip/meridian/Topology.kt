package dev.rodip.meridian

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val mapInk = Color(0xFFF0F6FF)
private val mapMuted = Color(0xFF9BACBF)
private val mapMint = Color(0xFF59E3BB)
private val mapBlue = Color(0xFF76AEFF)
private val mapRed = Color(0xFFFF8590)
private val mapBase = Color(0xFF101B2D)
private val mapTrack = Color(0xFF49617E)
private val iconRadius = 22.dp
private const val columnWidth = .43f

/** The two parallel tracks indicate route selection, not inferred traffic or reachability. */
@Composable
fun Topology(
    nodes: List<MapNode>,
    v4: String?,
    v6: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val index = nodes.associateBy { it.id }
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(mapBase)
            .drawBehind {
                drawRect(Brush.radialGradient(listOf(Color(0xFF142641), mapBase), radius = size.maxDimension * .65f))
                val step = 16.dp.toPx()
                val radius = size.maxDimension * .7f
                for (i in 0..(size.width / step).toInt()) {
                    for (j in 0..(size.height / step).toInt()) {
                        val point = Offset(i * step + step / 2, j * step + step / 2)
                        val fade = (1f - (point - center).getDistance() / radius).coerceIn(0f, 1f)
                        drawCircle(mapBlue.copy(alpha = .05f + fade * .17f), .85.dp.toPx(), point)
                    }
                }
            }.border(1.dp, Color(0xFF203450), shape),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 540.dp).fillMaxWidth()) {
            val density = LocalDensity.current
            val stack = maxWidth * (1f - columnWidth) - iconRadius * 2 < 84.dp * density.fontScale
            val trackLabel = with(density) { 16.sp.toDp() } * (if (stack) 2 else 1)
            val textHeight = with(density) { 19.sp.toDp() + 16.sp.toDp() }
            val top = 21.dp + trackLabel
            val nodeWidth = maxWidth * columnWidth
            val firstGap = maxOf(27.dp, 12.dp + trackLabel)
            val mid = top + firstGap + textHeight + 54.dp
            val bottom = mid + 27.dp + textHeight + 54.dp
            val height = bottom + 27.dp + textHeight + 15.dp

            val main = "amz31" == v4 || "amz31" == v6
            val backup = "wgwss" == v4 || "wgwss" == v6
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
            Canvas(Modifier.fillMaxWidth().height(height).scale(direction, 1f)) {
                val x = size.width * columnWidth / 2
                val right = size.width - x
                val cx = center.x
                val r = iconRadius.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                fun track(y: Float, active: Boolean, color: Color) {
                    drawLine(
                        color = if (active) color else mapTrack,
                        start = Offset(x + r, y), end = Offset(right - r, y),
                        strokeWidth = if (active) 2.dp.toPx() else 1.5.dp.toPx(),
                        cap = StrokeCap.Round, pathEffect = if (active) null else dash
                    )
                }
                track((top - 9.dp).toPx(), main, mapMint)
                track((top + 9.dp).toPx(), backup, mapBlue)

                // AWG fan-out uses a shared spine in the gap between columns.
                val hubY = mid.toPx()
                val lowY = bottom.toPx()
                val elbow = 8.dp.toPx()
                val upper = hubY - 38.dp.toPx()
                val lower = lowY - 38.dp.toPx()
                val spine = Path().apply {
                    moveTo(x, hubY - 52.dp.toPx())
                    lineTo(x, upper - elbow)
                    quadraticTo(x, upper, x + elbow, upper)
                    lineTo(cx - elbow, upper)
                    quadraticTo(cx, upper, cx, upper + elbow)
                    lineTo(cx, lower - elbow)
                    quadraticTo(cx, lower, cx - elbow, lower)
                    lineTo(x + elbow, lower)
                    quadraticTo(x, lower, x, lower + elbow)
                    lineTo(x, lowY - r)
                }
                val wire = Color(0xFF567BA6)
                drawPath(spine, wire, style = Stroke(1.6.dp.toPx()))
                drawLine(wire, Offset(x + r, hubY), Offset(right - r, hubY), 1.6.dp.toPx())
                drawLine(wire, Offset(x + r, lowY), Offset(right - r, lowY), 1.6.dp.toPx())
                drawCircle(mapBase, 7.dp.toPx(), Offset(cx, hubY))
                drawCircle(mapBlue, 4.dp.toPx(), Offset(cx, hubY))
            }

            RouteLabel("amz31", v4, v6, mapMint, stack, top - 12.dp - trackLabel)
            RouteLabel("wgwss", v4, v6, mapBlue, stack, top + 12.dp)
            val branchX = maxWidth * (columnWidth / 2 + .5f) / 2
            LinkLabel("AWG", branchX, mid - 38.dp)
            LinkLabel("LAN", maxWidth / 2, bottom)

            fun itemAt(id: String) = index[id] ?: MapNode(id, id, "—", Health.UNKNOWN)
            listOf(
                Triple("bridge", "exit", top),
                Triple("clients", "electra", mid),
                Triple("router", "pleada", bottom)
            ).forEach { (left, right, y) ->
                Row(
                    Modifier.fillMaxWidth().offset(y = y - iconRadius),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf(left, right).forEach { id ->
                        MapDevice(
                            node = itemAt(id),
                            gap = if (y == top) firstGap - iconRadius else 5.dp,
                            onSelect = onSelect,
                            modifier = Modifier.width(nodeWidth)
                        )
                    }
                }
            }
        }
        val wgts = listOfNotNull("IPv4".takeIf { v4 == "wgts" }, "IPv6".takeIf { v6 == "wgts" })
        if (wgts.isNotEmpty()) Text("Bridge → wgts → Exit  ·  " + wgts.joinToString(" и "),
            color = Amber, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
        val blocked = listOfNotNull(
            "IPv4".takeIf { v4 == "block" },
            "IPv6".takeIf { v6 == "block" }
        )
        if (blocked.isNotEmpty()) {
            Text(
                "Блокировка · " + blocked.joinToString(" и "),
                color = mapRed, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 14.dp)
            )
        }
    }
}

@Composable
private fun BoxScope.RouteLabel(
    name: String, v4: String?, v6: String?, active: Color, stack: Boolean, y: Dp
) {
    val families = listOfNotNull("v4".takeIf { v4 == name }, "v6".takeIf { v6 == name })
    val label = listOf(name) + listOfNotNull(families.joinToString("/").ifEmpty { null })
    val description = (listOf(name) + families.map { "IP$it" }).joinToString(", ")
    Text(
        label.joinToString(if (stack) "\n" else "  "),
        modifier = Modifier.align(Alignment.TopCenter).offset(y = y)
            .semantics { contentDescription = description },
        textAlign = TextAlign.Center,
        fontSize = 11.sp, lineHeight = 16.sp,
        color = if (families.isEmpty()) mapMuted else active,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun LinkLabel(name: String, x: Dp, y: Dp) {
    val width = with(LocalDensity.current) { 30.sp.toDp() } + 12.dp
    val height = with(LocalDensity.current) { 16.sp.toDp() } + 2.dp
    Box(
        Modifier.offset(x = x - width / 2, y = y - height / 2).size(width, height)
            .background(mapBase, CircleShape)
            .border(1.dp, Color(0xFF375377), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(name, color = Color(0xFFADCBF5), fontSize = 10.sp, lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MapDevice(node: MapNode, gap: Dp, onSelect: (String) -> Unit, modifier: Modifier) {
    val (status, description) = when (node.health) {
        Health.UP -> mapMint to "В норме"
        Health.WARN -> Color(0xFFFFC670) to "Предупреждение"
        Health.DOWN -> mapRed to "Недоступен"
        Health.UNKNOWN -> mapMuted to "Нет данных"
    }
    val tint = when (node.id) {
        "bridge", "exit" -> mapMint
        "clients" -> Color(0xFFC0B1FF)
        else -> mapBlue
    }
    Column(
        modifier.clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClickLabel = "Открыть сведения") { onSelect(node.id) }
            .semantics { stateDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier.size(iconRadius * 2)
                .background(mapBase, shape).background(tint.copy(alpha = .11f), shape)
                .border(1.dp, tint.copy(alpha = .32f), shape),
            contentAlignment = Alignment.Center
        ) {
            DeviceIcon(node.id, tint)
            Canvas(
                Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp)
                    .size(15.dp).background(mapBase, CircleShape).padding(2.dp)
            ) {
                if (node.health == Health.UNKNOWN) {
                    drawCircle(status, 4.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                } else {
                    drawCircle(status)
                    val d = 2.3.dp.toPx()
                    if (node.health == Health.DOWN) {
                        drawLine(mapBase, center - Offset(d, 0f), center + Offset(d, 0f), 1.5.dp.toPx(), StrokeCap.Round)
                    } else if (node.health == Health.WARN) {
                        drawLine(mapBase, center - Offset(0f, d), center, 1.5.dp.toPx(), StrokeCap.Round)
                        drawCircle(mapBase, .8.dp.toPx(), center + Offset(0f, d))
                    }
                }
            }
        }
        Spacer(Modifier.height(gap))
        Text(node.title, color = mapInk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            lineHeight = 19.sp, overflow = TextOverflow.Ellipsis, maxLines = 1)
        Text(node.subtitle, color = mapMuted, fontSize = 11.sp, lineHeight = 16.sp,
            overflow = TextOverflow.Ellipsis, maxLines = 1)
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
                "bridge" -> for (y in listOf(3f, 13f)) {
                    box(2.5f, y, 19f, 7.5f)
                    drawCircle(color, 1.1f, Offset(6.5f, y + 3.75f))
                    line(14f, y + 3.75f, 17.5f, y + 3.75f)
                }
                "exit" -> {
                    drawCircle(color, 9.5f, Offset(12f, 12f), style = stroke)
                    drawOval(color, Offset(8f, 2.5f), Size(8f, 19f), style = stroke)
                    line(2.5f, 12f, 21.5f, 12f)
                }
                "clients" -> {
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
                "electra" -> {
                    box(5f, 2.5f, 14f, 19f)
                    line(9f, 7f, 15f, 7f)
                    line(9f, 10.5f, 15f, 10.5f)
                    drawCircle(color, 1.3f, Offset(12f, 17f))
                }
                "pleada" -> {
                    box(2f, 3.5f, 20f, 13f)
                    line(12f, 16.5f, 12f, 20.5f)
                    line(8f, 20.5f, 16f, 20.5f)
                }
            }
        }
    }
}
