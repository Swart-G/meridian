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
                { picker.launch(arrayOf("*/*")) }, monitor::save, monitor::forget)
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

private val menu = linkedMapOf("map" to "Сеть", "exit" to "Каналы", "clients" to "Клиенты", "settings" to "Доступ")

@Composable
fun MeridianScreen(
    state: ScreenData, refresh: () -> Unit, pick: () -> Unit, save: (Routes) -> Unit, forget: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf("map") }
    val go: (String) -> Unit = { page = it }
    BackHandler(enabled = page != "map") { go("map") }
    MaterialTheme(colorScheme = darkColorScheme(primary = Mint, onPrimary = Night,
        primaryContainer = Color(0xFF193C3D), onPrimaryContainer = Mint,
        surface = Panel, surfaceContainer = Panel, onSurface = Ink, background = Night,
        onBackground = Ink, onSurfaceVariant = Muted, outline = Line, error = Rose)) {
        Column(Modifier.fillMaxSize().background(Night).safeDrawingPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(start = 12.dp, end = 10.dp)
                .heightIn(min = 70.dp), verticalAlignment = Alignment.CenterVertically) {
                if (page == "map") {
                    Brand()
                } else {
                    IconButton(onClick = { go("map") }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад", tint = Ink)
                    }
                }
                Text(if (page == "map") "Meridian" else menu[page] ?: state.nodes().first { it.id == page }.title,
                    color = Ink, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (page == "map") {
                    val color = when {
                        state.reading.error != null -> Rose
                        state.data != null -> Mint
                        else -> Muted
                    }
                    Row(Modifier.clip(CircleShape).clickable { go("settings") }
                        .padding(vertical = 14.dp, horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(color, CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text(state.path.title, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Icon(Icons.Outlined.ArrowDropDown, "Настройки подключения", tint = color,
                            modifier = Modifier.size(19.dp))
                    }
                }
                if (state.busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(19.dp), strokeWidth = 2.dp)
                } else IconButton(onClick = refresh) { Icon(Icons.Outlined.Refresh, "Обновить", tint = Ink) }
            }
            key(page) {
                Box(Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth()) {
                    if (page == "clients") Clients(state)
                    else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp).padding(top = 3.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (page) {
                            "map" -> Dashboard(state, go, pick)
                            "exit" -> ChannelDetails(state.data?.transit)
                            "settings" -> SettingsPage(state, pick, save, forget)
                            else -> NodeDetails(page, state, go)
                        }
                    }
                }
            }
            HorizontalDivider(color = Line)
            Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().selectableGroup()) {
                menu.forEach { (id, name) ->
                    val selected = id == page || (page !in menu && id == "map")
                    val color = if (selected) Mint else Muted
                    Column(Modifier.weight(1f).selectable(selected, role = Role.Tab) { go(id) }
                        .padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(54.dp, 30.dp).background(
                            if (selected) Mint.copy(.12f) else Color.Transparent, CircleShape),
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
                "exit" -> {
                    line(2f, 13f, 6f, 13f); line(6f, 13f, 10f, 4f); line(10f, 4f, 14f, 20f)
                    line(14f, 20f, 18f, 11f); line(18f, 11f, 22f, 11f)
                }
                else -> {
                    ring(9f, 8f); ring(17f, 9.5f)
                    drawPath(Path().apply {
                        moveTo(2f, 19f); cubicTo(2f, 12f, 16f, 12f, 16f, 19f)
                        moveTo(17f, 15f); quadraticTo(22f, 15f, 22f, 19f)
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
        Text(value, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
