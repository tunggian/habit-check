package app.habitcheck.android

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

private val light = lightColorScheme(
    primary = Color(0xFF175AC3),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE9FF),
    onPrimaryContainer = Color(0xFF12376A),
    secondaryContainer = Color(0xFFE2EDFF),
    background = Color(0xFFF5F7FC),
    surface = Color(0xFFFCFCFF),
    surfaceContainer = Color(0xFFEDF1F9),
    surfaceVariant = Color(0xFFE2E8F3),
    onSurfaceVariant = Color(0xFF46546A),
    outline = Color(0xFF65758D)
)

private val dark = darkColorScheme(
    primary = Color(0xFFA9C8FF),
    onPrimary = Color(0xFF003064),
    primaryContainer = Color(0xFF174682),
    onPrimaryContainer = Color(0xFFDAE8FF),
    secondaryContainer = Color(0xFF213D60),
    background = Color(0xFF101620),
    surface = Color(0xFF171F2B),
    surfaceContainer = Color(0xFF202B3A),
    surfaceVariant = Color(0xFF303D50),
    onSurfaceVariant = Color(0xFFC9D6E9),
    outline = Color(0xFF90A3BD)
)

internal fun habitColorScheme(darkTheme: Boolean) = if (darkTheme) dark else light

internal val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
private val shortDate = DateTimeFormatter.ofPattern("M月d日")
private val fullDate = DateTimeFormatter.ofPattern("yyyy年M月d日")
private val tabNames = listOf("打卡", "统计", "设置")
private data class Celebration(val habitId: String, val day: LocalDate, val token: Long)

class MainActivity : ComponentActivity() {
    private val today = mutableStateOf(LocalDate.now())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as HabitApplication
        app.checkFeedback.preload()
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = habitColorScheme(isSystemInDarkTheme())) {
                HabitApp(app, today.value)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                today.value = LocalDate.now()
                if (app.settings.enabled) SyncWork.start(app)
                HabitWidget().updateWidgets(app)
                while (true) {
                    delay(30_000)
                    val date = LocalDate.now()
                    if (today.value != date) {
                        today.value = date
                        HabitWidget().updateWidgets(app)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HabitApp(app: HabitApplication, today: LocalDate) {
    val data by app.repository.state.collectAsState(HabitState())
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var celebration by remember { mutableStateOf<Celebration?>(null) }
    val icons = listOf(Icons.Default.DateRange, Icons.AutoMirrored.Filled.List, Icons.Default.Settings)

    LaunchedEffect(celebration) {
        if (celebration != null) {
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            delay(maxOf(1600L, (640 * scale).toLong()))
            celebration = null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (tab == 0) "习惯打卡" else tabNames[tab],
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = { if (tab == 0) HomeCloudIcon(app.settings) { tab = 2 } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                tabNames.forEachIndexed { index, name ->
                    NavigationBarItem(
                        selected = index == tab,
                        onClick = { tab = index },
                        icon = { Icon(icons[index], contentDescription = null) },
                        label = { Text(name) }
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == 0 && data.active.isNotEmpty()) {
                FloatingActionButton(onClick = { editingId = "" }) {
                    Icon(Icons.Default.Add, contentDescription = "新建习惯")
                }
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> WeekPage(
                    state = data,
                    today = today,
                    celebration = celebration,
                    onEdit = { editingId = it },
                    onCheck = { id, date ->
                        scope.launch {
                            val result = app.repository.toggle(id, date, today)
                            if (result == CheckChange.CHECKED) {
                                celebration = Celebration(id, date, SystemClock.elapsedRealtimeNanos())
                                app.checkFeedback.playSuccess()
                            } else if (celebration?.habitId == id && celebration?.day == date) {
                                celebration = null
                            }
                            if (result != CheckChange.IGNORED) HabitWidget().updateWidgets(app)
                        }
                    }
                )
                1 -> StatisticsPage(data, today)
                2 -> SettingsPage(app, data)
            }
        }
    }

    editingId?.let { id ->
        val habit = data.active.firstOrNull { it.id == id }
        if (id.isEmpty() || habit != null) {
            HabitDialog(
                habit = habit,
                categories = data.categories,
                onClose = { editingId = null },
                onSave = { name, category ->
                    editingId = null
                    scope.launch {
                        app.repository.saveHabit(habit?.id, name, category, today)
                        HabitWidget().updateWidgets(app)
                    }
                },
                onArchive = {
                    editingId = null
                    if (habit != null) scope.launch {
                        app.repository.archive(habit.id, today)
                        HabitWidget().updateWidgets(app)
                    }
                }
            )
        }
    }
}

@Composable
private fun HomeCloudIcon(settings: SyncSettings, openSettings: () -> Unit) {
    val status by settings.status.collectAsState()
    val icon = when {
        status.address.isBlank() -> R.drawable.ic_cloud_unsynced
        !status.enabled -> R.drawable.ic_cloud_paused
        status.phase == SyncPhase.READY -> R.drawable.ic_cloud_done
        status.phase == SyncPhase.RUNNING -> R.drawable.ic_cloud_active
        status.phase == SyncPhase.FAILED -> R.drawable.ic_cloud_failed
        status.phase == SyncPhase.RETRYING -> R.drawable.ic_cloud_retry
        else -> R.drawable.ic_cloud_waiting
    }
    IconButton(onClick = openSettings) {
        Icon(
            painterResource(icon), contentDescription = "云同步，${status.label()}，打开 WebDAV 设置",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WeekPage(
    state: HabitState,
    today: LocalDate,
    celebration: Celebration?,
    onEdit: (String) -> Unit,
    onCheck: (String, LocalDate) -> Unit
) {
    val present = weekStart(today)
    var offset by rememberSaveable { mutableLongStateOf(0L) }
    val week = present.plusWeeks(offset)
    val days = remember(week) { (0L..6L).map(week::plusDays) }
    val dark = isSystemInDarkTheme()
    val weekBackground = if (dark) Color(0xFF192B43) else Color(0xFFEAF3FF)
    val todayBackground = if (dark) Color(0xFF294A76) else Color(0xFFD4E6FF)
    val categoryIds = state.categories.map(Category::id).toSet()
    val groups = state.active.groupBy { it.categoryId?.takeIf(categoryIds::contains) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().pointerInput(offset) {
            var drag = 0f
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = {
                    if (drag > 70.dp.toPx()) offset--
                    if (drag < -70.dp.toPx() && offset < 0) offset++
                }
            ) { change, amount ->
                change.consume()
                drag += amount
            }
        },
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                color = weekBackground,
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                    val end = days.last()
                    val range = if (week.year != end.year) {
                        "${week.format(fullDate)} – ${end.format(fullDate)}"
                    } else if (week.month == end.month) {
                        "${week.monthValue}月${week.dayOfMonth}–${end.dayOfMonth}日"
                    } else {
                        "${week.format(shortDate)} – ${end.format(shortDate)}"
                    }
                    PeriodHeader(
                        title = range,
                        subtitle = null,
                        canGoNext = offset < 0,
                        onPrevious = { offset-- },
                        onNext = { offset++ }
                    )
                    Row(Modifier.fillMaxWidth()) {
                        days.forEachIndexed { index, date ->
                            Column(
                                modifier = Modifier.weight(1f)
                                    .padding(horizontal = 2.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (date == today) todayBackground else Color.Transparent)
                                    .padding(vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(weekdays[index], color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium)
                                Text(date.dayOfMonth.toString(),
                                    color = if (date == today) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = if (date == today) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
        if (state.active.isEmpty()) {
            item {
                AppCard {
                    Text("还没有习惯", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("添加一个想坚持的习惯，就可以在周历上打卡。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { onEdit("") }) { Text("新建习惯") }
                }
            }
        }
        val ordered = state.categories.map { it.id to it.name } + (null to "未分类")
        ordered.forEach { (id, name) ->
            val habits = groups[id].orEmpty()
            if (habits.isNotEmpty()) {
                if (state.categories.isNotEmpty()) item(key = "group:$id") {
                    Text(
                        name, Modifier.padding(start = 8.dp, top = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                items(habits, key = Habit::id) { habit ->
                    HabitRow(habit, days, today, state, celebration?.takeIf { it.habitId == habit.id }, onEdit, onCheck)
                }
            }
        }
    }
}

@Composable
private fun HabitRow(
    habit: Habit,
    days: List<LocalDate>,
    today: LocalDate,
    state: HabitState,
    celebration: Celebration?,
    onEdit: (String) -> Unit,
    onCheck: (String, LocalDate) -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 7.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(habit.name, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (celebration != null && celebration.day in days) CheckSuccessBadge()
                IconButton(onClick = { onEdit(habit.id) }) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑${habit.name}")
                }
            }
            Row(Modifier.fillMaxWidth()) {
                for (day in days) {
                    CheckCell(
                        modifier = Modifier.weight(1f),
                        description = "${habit.name}，${day.format(fullDate)}",
                        checked = state.isChecked(habit.id, day),
                        isToday = day == today,
                        enabled = day <= today,
                        celebration = celebration?.takeIf { it.day == day }?.token
                    ) {
                        onCheck(habit.id, day)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PeriodHeader(
    title: String,
    subtitle: String?,
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一期")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelMedium)
        }
        IconButton(onClick = onNext, enabled = canGoNext) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一期")
        }
    }
}

@Composable
internal fun AppCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun HabitDialog(
    habit: Habit?,
    categories: List<Category>,
    onClose: () -> Unit,
    onSave: (String, String?) -> Unit,
    onArchive: () -> Unit
) {
    var name by rememberSaveable(habit?.id) { mutableStateOf(habit?.name.orEmpty()) }
    var category by rememberSaveable(habit?.id) { mutableStateOf(habit?.categoryId) }
    val selectedCategory = category?.takeIf { id -> categories.any { it.id == id } }
    var confirmingArchive by rememberSaveable { mutableStateOf(false) }
    if (confirmingArchive) {
        AlertDialog(
            onDismissRequest = { confirmingArchive = false },
            title = { Text("归档习惯？") },
            text = { Text("「${habit?.name}」将从打卡页和组件移除，历史记录会保留在统计中。") },
            confirmButton = { TextButton(onClick = onArchive) { Text("归档") } },
            dismissButton = { TextButton(onClick = { confirmingArchive = false }) { Text("取消") } }
        )
    } else {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(if (habit == null) "新建习惯" else "编辑习惯") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(60) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("习惯名称") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                    )
                    val options = listOf(null to "未分类") + categories.map { it.id to it.name }
                    ChoiceMenu("分类", selectedCategory, options) { category = it }
                    if (habit != null) {
                        TextButton(onClick = { confirmingArchive = true }) { Text("归档习惯") }
                    }
                }
            },
            confirmButton = { Button(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), selectedCategory) }) { Text("保存") } },
            dismissButton = { TextButton(onClick = onClose) { Text("取消") } }
        )
    }
}

