package dev.rodip.meridian

import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val monitor: Monitor by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            LifecycleStartEffect(Unit) {
                monitor.foreground(true)
                onStopOrDispose { monitor.foreground(false) }
            }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) monitor.importFile(uri)
            }
            MeridianScreen(monitor.state, { monitor.refresh() },
                { picker.launch(arrayOf("*/*")) }, monitor::save, monitor::forget,
                monitor::connect, monitor::toggleSync)
        }
    }
}

val Night = Color(0xFF090F1D)
val Panel = Color(0xFF101B2D)
val Line = Color(0xFF233650)
val Ink = Color(0xFFF0F6FF)
val Muted = Color(0xFF9CAFC6)
val Mint = Color(0xFF59E3BB)
val Blue = Color(0xFF76AEFF)
val Rose = Color(0xFFFF8590)
val Amber = Color(0xFFFFC670)

fun clockTime(seconds: Long): String = Instant.ofEpochSecond(seconds)
    .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))

@Composable
fun MeridianScreen(
    state: ScreenData, refresh: () -> Unit, pick: () -> Unit, save: (String) -> Unit, forget: () -> Unit,
    connect: (String, String) -> Unit = { _, _ -> }, toggleSync: () -> Unit = {},
) {
    val profile = state.profile
    var graphId by rememberSaveable(profile) { mutableStateOf("") }
    val graph = profile?.graphs?.let { list -> list.find { it.id == graphId } ?: list.first() }
    val menu = buildMap {
        put("map", "Сеть")
        if (!graph?.edges.isNullOrEmpty()) put("links", "Связи")
        if (!graph?.sla.isNullOrEmpty()) put("sla", "SLA")
        put("settings", "Доступ")
    }
    var pageId by rememberSaveable(profile) { mutableStateOf("map") }
    val page = pageId.takeIf { it in menu } ?: "map"
    var selected by rememberSaveable(profile, graphId) { mutableStateOf("") }
    val item = graph?.let { (it.nodes + it.edges).find { node -> node.id == selected } }
    val go: (String) -> Unit = { pageId = it; selected = "" }
    val back = { if (item != null) selected = "" else go("map") }
    BackHandler(enabled = item != null || page != "map", onBack = back)

    MaterialTheme(colorScheme = darkColorScheme(primary = Mint, onPrimary = Night,
        primaryContainer = Color(0xFF193C3D), onPrimaryContainer = Mint,
        surface = Panel, surfaceContainer = Panel, onSurface = Ink, background = Night,
        onBackground = Ink, onSurfaceVariant = Muted, outline = Line, error = Rose)) {
        Column(Modifier.fillMaxSize().background(Night).safeDrawingPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            val home = item == null && page == "map"
            Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(start = 12.dp, end = 10.dp)
                .heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically) {
                if (home) Brand() else IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад", tint = Ink)
                }
                Text(if (home) "Meridian" else item?.title ?: menu.getValue(page),
                    color = Ink, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (home && profile != null) {
                    val color = when {
                        state.readings.values.any { it.error != null } -> Rose
                        state.readings.isNotEmpty() -> Mint
                        else -> Muted
                    }
                    Row(Modifier.clip(CircleShape).clickable { go("settings") }
                        .padding(vertical = 14.dp, horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(color, CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text(profile.choices.firstOrNull { it.id == state.mode }?.title.orEmpty(),
                            Modifier.widthIn(max = 108.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Icon(Icons.Outlined.ArrowDropDown, "Настройки подключения", tint = color,
                            modifier = Modifier.size(19.dp))
                    }
                }
                if (state.busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(19.dp), strokeWidth = 2.dp)
                } else if (profile != null) IconButton(onClick = refresh) {
                    Icon(Icons.Outlined.Refresh, "Обновить", tint = Ink)
                }
            }
            key(profile, page, graphId, selected) {
                val scroll = rememberScrollState()
                Column(Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth()
                    .verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (page == "settings") SettingsPage(state, pick, save, forget, connect, toggleSync)
                    else if (graph == null) Welcome(state, pick, connect)
                    else if (item != null) Details(state, graph, item) { selected = it }
                    else {
                        if (profile.graphs.size > 1) {
                            Choices(profile.graphs.map { it.title }, profile.graphs.indexOf(graph)) {
                                graphId = profile.graphs[it].id
                            }
                        } else Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(graph.title, Modifier.weight(1f), color = Ink, fontSize = 17.sp,
                                fontWeight = FontWeight.Medium)
                            state.updated?.let { Text(clockTime(it), color = Muted, fontSize = 12.sp) }
                        }
                        state.profileWarning?.let { Hint(it, Rose) }
                        state.syncWarning?.let { Hint(it, Amber) }
                        state.readings.forEach { (id, reading) ->
                            reading.error?.let { Hint("$id · $it", Amber) }
                        }
                        when (page) {
                            "map" -> Dashboard(state, graph, { selected = it }, { go("sla") })
                            "links" -> Connections(state, graph, graph.edges) { selected = it }
                            "sla" -> HistoryPage(state, graph, scroll)
                        }
                    }
                }
            }
            HorizontalDivider(color = Line)
            Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().selectableGroup()) {
                menu.forEach { (id, name) ->
                    val active = id == page
                    val color = if (active) Mint else Muted
                    Column(Modifier.weight(1f).selectable(active, role = Role.Tab) { go(id) }
                        .padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(54.dp, 30.dp).background(
                            if (active) Mint.copy(.12f) else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center) { NavIcon(id, color) }
                        Text(name, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun Choices(options: List<String>, index: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        options.forEachIndexed { i, label ->
            FilterChip(selected = i == index, onClick = { choose(i) }, label = { Text(label) },
                shape = CircleShape, colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Mint.copy(.15f), selectedLabelColor = Mint, labelColor = Ink))
        }
    }
}

@Composable
private fun Brand() {
    Canvas(Modifier.padding(start = 5.dp, end = 9.dp).size(28.dp)) {
        scale(size.width / 28f, pivot = Offset.Zero) {
            val p = Path().apply {
                moveTo(2f, 22f); lineTo(6f, 5f); lineTo(14f, 16f); lineTo(22f, 5f); lineTo(26f, 22f)
            }
            drawPath(p, Mint, style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(Blue, 2.4f, Offset(14f, 23f))
        }
    }
}

@Composable
private fun NavIcon(id: String, tint: Color) {
    if (id == "settings") Icon(Icons.Outlined.Settings, null, tint = tint, modifier = Modifier.size(22.dp))
    else Canvas(Modifier.size(22.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x: Float, y: Float, a: Float, b: Float) =
                drawLine(tint, Offset(x, y), Offset(a, b), 1.9f, StrokeCap.Round)
            fun ring(x: Float, y: Float) = drawCircle(tint, 3f, Offset(x, y), style = Stroke(1.8f))
            when (id) {
                "map" -> {
                    line(10f, 8f, 6f, 15f); line(14f, 8f, 18f, 15f)
                    ring(12f, 5f); ring(5f, 18f); ring(19f, 18f)
                }
                "sla" -> {
                    line(2f, 13f, 6f, 13f); line(6f, 13f, 10f, 4f); line(10f, 4f, 14f, 20f)
                    line(14f, 20f, 18f, 11f); line(18f, 11f, 22f, 11f)
                }
                else -> {
                    ring(4f, 6f); ring(20f, 18f)
                    drawPath(Path().apply {
                        moveTo(7f, 6f); lineTo(18f, 6f); quadraticTo(24f, 6f, 18f, 11f)
                        lineTo(6f, 13f); quadraticTo(0f, 18f, 6f, 18f); lineTo(17f, 18f)
                    }, tint, style = Stroke(1.9f, cap = StrokeCap.Round))
                }
            }
        }
    }
}

@Composable
fun PanelBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.fillMaxWidth().background(Panel, shape).border(1.dp, Line, shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
fun Heading(text: String) {
    Text(text, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Hint(text: String, color: Color = Muted) {
    Text(text, color = color, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
fun Fact(label: String, value: String, color: Color = Ink) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, color = Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, Modifier.widthIn(max = 158.dp), color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
