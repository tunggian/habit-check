package app.habitcheck.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun ChoiceMenu(label: String, selected: String?, options: List<Pair<String?, String>>, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(
                "$label · ${options.firstOrNull { it.first == selected }?.second.orEmpty()}",
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
            )
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = {
                    expanded = false
                    onSelect(value)
                })
            }
        }
    }
}

@Composable
internal fun StatisticsPage(data: HabitState, today: LocalDate) {
    var monthOffset by rememberSaveable { mutableLongStateOf(0L) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val month = YearMonth.from(today).plusMonths(monthOffset)
    val habit = data.habits.firstOrNull { it.id == selected }
    val report = remember(data, month, today, habit) { monthReport(data, month, today, habit?.id) }
    val streak = remember(data, today, habit) { habit?.let { streaks(data, it, today) } }
    val total = remember(data, today, habit) { lifetimeReport(data, today, habit?.id) }
    val options = listOf(null to "全部习惯") + data.habits.map {
        it.id to (it.name + if (it.archived != null) "（已归档）" else "")
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ChoiceMenu("范围", habit?.id, options) { selected = it } }
        item {
            AppCard {
                Text("总计概览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Metric("累计打卡", "${total.checkIns} 次", Modifier.weight(1f))
                    Metric("打卡天数", "${total.activeDays} 天", Modifier.weight(1f))
                    if (habit == null) Metric("习惯数", total.habits.toString(), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val longestLabel = if (habit == null && total.recordHolder != null)
                        "最长连续记录 · ${total.recordHolder}" else "最长连续记录"
                    Metric(longestLabel, "${total.longest} 天", Modifier.weight(1f))
                    if (streak != null) Metric("当前连续", "${streak.current} 天", Modifier.weight(1f))
                }
            }
        }
        item {
            AppCard {
                PeriodHeader(
                    "${month.year}年${month.monthValue}月", null, monthOffset < 0,
                    onPrevious = { monthOffset-- }, onNext = { monthOffset++ }
                )
                Heatmap(month, report, today)
            }
        }
        item {
            AppCard {
                Text("本月概览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Metric("完成次数", report.completed.toString(), Modifier.weight(1f))
                    Metric("完成率", report.percent?.let { "$it%" } ?: "—", Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier) {
    Column(
        modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Heatmap(month: YearMonth, report: MonthReport, today: LocalDate) {
    val first = month.atDay(1).dayOfWeek.value - 1
    val rowCount = (first + report.daily.size + 6) / 7
    val peak = (report.daily.maxOrNull() ?: 0).coerceAtLeast(1)
    val palette = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        weekdays.forEach { name ->
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(name, style = MaterialTheme.typography.labelMedium, color = palette.onSurfaceVariant)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(rowCount) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(7) { column ->
                    val index = row * 7 + column - first
                    val valid = index in report.daily.indices
                    val count = report.daily.getOrElse(index) { 0 }
                    val future = valid && month.atDay(index + 1) > today
                    val shade = when {
                        !valid -> Color.Transparent
                        future -> palette.surfaceContainer.copy(alpha = 0.45f)
                        count == 0 -> palette.surfaceContainer
                        else -> lerp(palette.primaryContainer, palette.primary, 0.20f + 0.80f * count / peak)
                    }
                    val foreground = if (count > 0 && count * 2 >= peak) palette.onPrimary
                        else palette.onSurfaceVariant.copy(alpha = if (future) 0.5f else 1f)
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).background(shade, RoundedCornerShape(7.dp))
                            .then(if (valid) Modifier.semantics {
                                contentDescription = "${month.monthValue}月${index + 1}日，" +
                                    if (future) "尚未到达" else "完成 $count 次"
                            } else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        if (valid) Text((index + 1).toString(), color = foreground, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    Row(
        Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("少", style = MaterialTheme.typography.labelSmall)
        repeat(5) { level ->
            val shade = if (level == 0) palette.surfaceContainer else
                lerp(palette.primaryContainer, palette.primary, level / 4f)
            Spacer(Modifier.size(12.dp).background(shade, RoundedCornerShape(3.dp)))
        }
        Text("多", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun SettingsPage(app: HabitApplication, data: HabitState) {
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FeedbackSettings(app.checkFeedback)
        CategorySettings(data,
            onSave = { id, name -> scope.launch { app.repository.saveCategory(id, name) } },
            onDelete = { id -> scope.launch { app.repository.deleteCategory(id) } })
        WebDavSettings(app)
        LocalBackupSettings(app)
    }
}

@Composable
private fun FeedbackSettings(feedback: CheckFeedback) {
    var soundEnabled by remember { mutableStateOf(feedback.enabled) }
    var preview by remember { mutableIntStateOf(0) }
    LaunchedEffect(preview) {
        if (preview != 0) {
            delay(1600)
            preview = 0
        }
    }
    AppCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("打卡声效", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
            Switch(soundEnabled, onCheckedChange = {
                feedback.enabled = it
                soundEnabled = it
            }, modifier = Modifier.semantics { contentDescription = "打卡声效" })
        }
        Text("使用铃声音量。震动、静音或勿扰模式下不响。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { preview++; feedback.playSuccess() }) { Text("预览打卡反馈") }
            if (preview != 0) CheckSuccessBadge()
        }
    }
}

@Composable
private fun CategorySettings(data: HabitState, onSave: (String?, String) -> Unit, onDelete: (String) -> Unit) {
    val categories = data.categories
    var editKey by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteKey by rememberSaveable { mutableStateOf<String?>(null) }
    AppCard {
        Text("习惯分类", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        categories.forEach { category ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(category.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { editKey = category.id }) { Text("重命名") }
                TextButton(onClick = { deleteKey = category.id },
                    modifier = Modifier.semantics { contentDescription = "删除分类 ${category.name}" }) { Text("删除") }
            }
        }
        OutlinedButton(onClick = { editKey = "" }) { Text("新建分类") }
    }
    editKey?.let { id ->
        val category = categories.firstOrNull { it.id == id }
        var name by rememberSaveable(id) { mutableStateOf(category?.name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editKey = null },
            title = { Text(if (category == null) "新建分类" else "重命名分类") },
            text = {
                OutlinedTextField(name, { name = it.take(30) }, label = { Text("分类名称") }, singleLine = true)
            },
            dismissButton = { TextButton(onClick = { editKey = null }) { Text("取消") } },
            confirmButton = { Button(onClick = {
                onSave(category?.id, name)
                editKey = null
            }, enabled = name.isNotBlank()) { Text("保存") } }
        )
    }
    categories.firstOrNull { it.id == deleteKey }?.let { category ->
        val affected = data.habits.count { it.categoryId == category.id }
        AlertDialog(
            onDismissRequest = { deleteKey = null },
            title = { Text("删除「${category.name}」？") },
            text = { Text("此分类下的 $affected 项习惯将移到「未分类」。原有打卡和归档记录会保留。") },
            dismissButton = { TextButton(onClick = { deleteKey = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { onDelete(category.id); deleteKey = null }) {
                Text("删除分类", color = MaterialTheme.colorScheme.error)
            } }
        )
    }
}

