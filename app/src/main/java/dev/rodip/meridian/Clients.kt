package dev.rodip.meridian

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MembersPanel(group: Members, list: List<Member>?) {
    if (list == null) { Hint("Нет свежих данных о группе."); return }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var diagram by rememberSaveable { mutableStateOf(false) }
    var detail by rememberSaveable { mutableStateOf("") }
    val shown = list.filter { m ->
        m.name.contains(query.trim(), true) && when (filter) {
            1 -> m.health == Health.UP
            2 -> m.health == Health.DOWN
            else -> true
        }
    }
    PanelBox {
        OutlinedTextField(query, { query = it.take(100) }, label = { Text("Поиск по группе") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        if (group.status != null) Choices(listOf("Все", "Активные", "Неактивные"), filter) { filter = it }
        if (shown.isEmpty()) Hint("Нет подходящих узлов")
        else {
            TextButton({ diagram = !diagram }) { Text(if (diagram) "Скрыть схему" else "Схема группы") }
            if (diagram) {
                shown.chunked(6).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { member ->
                            val label = member.name.substringAfterLast('.').take(4)
                            Box(Modifier.weight(1f).aspectRatio(1f).background(member.health.tint.copy(.13f), CircleShape)
                                .clickable { detail = member.name }
                                .semantics { contentDescription = "Узел ${member.name}, ${member.health.text}" },
                                contentAlignment = Alignment.Center) {
                                Text(label, color = member.health.tint, fontSize = 11.sp)
                            }
                        }
                        repeat(6-row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else shown.forEach { member ->
                Row(Modifier.fillMaxWidth().clickable { detail = member.name }.heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(member.health.tint, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Text(member.name, Modifier.weight(1f), color = Ink)
                    if (group.status != null) Text(member.health.text, color = member.health.tint, fontSize = 12.sp)
                }
            }
        }
    }
    list.firstOrNull { it.name == detail }?.let { member ->
        AlertDialog(onDismissRequest = { detail = "" }, title = { Text(member.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (group.status != null) Hint(member.health.text, member.health.tint)
                    group.metrics.forEach { Fact(it.title, it.render(member.data)) }
                }
            }, confirmButton = { TextButton({ detail = "" }) { Text("Закрыть") } })
    }
}
