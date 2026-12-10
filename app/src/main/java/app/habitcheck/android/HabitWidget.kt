package app.habitcheck.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

class HabitWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = (context.applicationContext as HabitApplication).repository
        val initial = repository.snapshot()
        provideContent {
            val data by repository.state.collectAsState(initial)
            WidgetContent(data, LocalDate.now())
        }
    }

    suspend fun updateWidgets(context: Context) = updateAll(context)
}

class HabitWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = HabitWidget()
}

class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                HabitWidget().updateWidgets(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}

private val habitKey = ActionParameters.Key<String>("habit")
private val dateKey = ActionParameters.Key<Long>("date")

class ToggleWidgetCheck : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val habit = parameters[habitKey] ?: return
        val today = LocalDate.now()
        if (parameters[dateKey] == today.toEpochDay()) {
            val app = context.applicationContext as HabitApplication
            if (app.repository.toggle(habit, today, today) == CheckChange.CHECKED) app.checkFeedback.playSuccess()
        }
        HabitWidget().updateWidgets(context)
    }
}

private data class WidgetColors(
    val surface: Color,
    val ink: Color,
    val muted: Color,
    val accent: Color
)

private val lightWidget = WidgetColors(
    Color(0xFFEDF4FF), Color(0xFF152D4D), Color(0xFF516582), Color(0xFF1458BF)
)
private val darkWidget = WidgetColors(
    Color(0xFF172436), Color(0xFFE1ECFF), Color(0xFFB2C2D7), Color(0xFFB6D1FF)
)

@Composable
private fun WidgetContent(data: HabitState, today: LocalDate) {
    val config = LocalContext.current.resources.configuration
    val dark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val colors = if (dark) darkWidget else lightWidget
    val dense = LocalSize.current.height < 135.dp
    val padding = if (dense) 7.dp else 11.dp
    val verticalPadding = if (dense) 5.dp else 11.dp
    val headingHeight = (if (dense) 17.dp else 21.dp) * config.fontScale + (if (dense) 2.dp else 6.dp)
    val nameHeight = (if (dense) 15.dp else 18.dp) * config.fontScale + (if (dense) 1.dp else 4.dp)
    val weekHeight = if (dense) 16.dp else 25.dp
    val rowGap = if (dense) 4.dp else 8.dp
    val rowHeight = nameHeight + cellHeight(dense) + rowGap
    val start = weekStart(today)
    val days = (0L..6L).map(start::plusDays)
    val end = days.last()
    val habits = data.active
    val openApp = actionStartActivity<MainActivity>()

    Column(GlanceModifier.fillMaxSize().background(colors.surface).cornerRadius(22.dp).clickable(openApp)
        .padding(horizontal = padding, vertical = verticalPadding)) {
        Row(
            GlanceModifier.fillMaxWidth().height(headingHeight).clickable(openApp)
                .padding(start = 2.dp, end = 2.dp, bottom = if (dense) 2.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("本周打卡", GlanceModifier.defaultWeight(), maxLines = 1,
                style = TextStyle(color = ColorProvider(colors.ink), fontSize = if (dense) 13.sp else 16.sp,
                    fontWeight = FontWeight.Bold))
            Text("${start.monthValue}/${start.dayOfMonth} – ${end.monthValue}/${end.dayOfMonth}", maxLines = 1,
                style = TextStyle(color = ColorProvider(colors.muted), fontSize = if (dense) 10.sp else 11.sp))
        }

        if (habits.isEmpty()) {
            Box(GlanceModifier.fillMaxWidth().defaultWeight().clickable(openApp),
                contentAlignment = Alignment.Center) {
                Text("添加习惯", style = TextStyle(color = ColorProvider(colors.accent), fontSize = 13.sp))
            }
        } else {
            WidgetWeekHeader(days, today, dense, colors, openApp)
            val available = LocalSize.current.height - verticalPadding * 2f - headingHeight - weekHeight
            // Keep the unused area outside the collection view so the panel can receive taps there.
            if (habits.size <= 8 && rowHeight * habits.size.toFloat() <= available) {
                Column(GlanceModifier.fillMaxWidth()) {
                    for (habit in habits) {
                        WidgetHabitRow(habit, days, today, data, dense, dark, colors, openApp, nameHeight, rowGap)
                    }
                }
            } else {
                LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    items(habits.size) { index ->
                        WidgetHabitRow(habits[index], days, today, data, dense, dark, colors, openApp, nameHeight, rowGap)
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetWeekHeader(days: List<LocalDate>, today: LocalDate, dense: Boolean, colors: WidgetColors, openApp: Action) {
    Row(GlanceModifier.fillMaxWidth().clickable(openApp).padding(bottom = if (dense) 1.dp else 5.dp)) {
        for ((index, date) in days.withIndex()) {
            val current = date == today
            Box(GlanceModifier.defaultWeight().height(if (dense) 15.dp else 20.dp)
                .semantics { contentDescription = "星期${weekdays[index]}，${date.monthValue}月${date.dayOfMonth}日" },
                contentAlignment = Alignment.Center) {
                Text(weekdays[index], style = TextStyle(
                    color = ColorProvider(if (current) colors.accent else colors.muted),
                    fontSize = if (dense) 10.sp else 11.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium
                ))
            }
        }
    }
}

private fun cellHeight(dense: Boolean): Dp = if (dense) 26.dp else 34.dp

@Composable
private fun WidgetHabitRow(
    habit: Habit, days: List<LocalDate>, today: LocalDate, data: HabitState, dense: Boolean, dark: Boolean,
    colors: WidgetColors, openApp: Action, nameHeight: Dp, rowGap: Dp
) {
    Column(GlanceModifier.fillMaxWidth().clickable(openApp).padding(bottom = rowGap)) {
        Box(GlanceModifier.fillMaxWidth().height(nameHeight).clickable(openApp)
            .padding(start = 2.dp, bottom = if (dense) 1.dp else 4.dp),
            contentAlignment = Alignment.CenterStart) {
            Text(habit.name, maxLines = 1, style = TextStyle(color = ColorProvider(colors.ink),
                fontSize = if (dense) 11.sp else 13.sp, fontWeight = FontWeight.Medium))
        }
        WidgetHabitDays(habit, days, today, data, dense, dark, openApp)
    }
}

@Composable
private fun WidgetHabitDays(
    habit: Habit,
    days: List<LocalDate>,
    today: LocalDate,
    data: HabitState,
    dense: Boolean,
    dark: Boolean,
    openApp: Action
) {
    val palette = habitColorScheme(dark)
    Row(GlanceModifier.fillMaxWidth()) {
        for (day in days) {
            val checked = data.isChecked(habit.id, day)
            val current = day == today
            val future = day > today
            val status = if (checked) "已打卡" else if (future) "尚未到达" else "未打卡"
            val action = if (current) actionRunCallback<ToggleWidgetCheck>(
                actionParametersOf(habitKey to habit.id, dateKey to day.toEpochDay())
            ) else openApp
            val background = palette.checkFill(checked, current, !future)
            val ink = palette.checkInk(checked, !future)
            Box(
                GlanceModifier.defaultWeight().height(cellHeight(dense))
                    .padding(horizontal = 2.dp)
                    .semantics { contentDescription = "${habit.name}，${day.monthValue}月${day.dayOfMonth}日，$status" }
                    .clickable(action, rippleOverride = if (current) R.drawable.widget_check_press_overlay else 0),
                contentAlignment = Alignment.Center
            ) {
                Box(GlanceModifier.size(if (dense) 24.dp else 28.dp),
                    contentAlignment = Alignment.Center) {
                    Image(ImageProvider(R.drawable.ic_check_circle), contentDescription = null,
                        modifier = GlanceModifier.fillMaxSize(),
                        colorFilter = ColorFilter.tint(ColorProvider(background)))
                    if (checked) {
                        Image(ImageProvider(R.drawable.ic_widget_check), contentDescription = null,
                            modifier = GlanceModifier.size(if (dense) 13.dp else 16.dp),
                            colorFilter = ColorFilter.tint(ColorProvider(ink)))
                    } else {
                        Text(if (future) "–" else "·", style = TextStyle(color = ColorProvider(ink), fontSize = 14.sp))
                    }
                }
            }
        }
    }
}
