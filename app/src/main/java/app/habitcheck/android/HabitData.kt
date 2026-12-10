package app.habitcheck.android

import android.app.Application
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import java.util.UUID

@Entity(tableName = "records")
data class Record(
    @PrimaryKey val key: String,
    val value: String,
    val version: Long,
    val author: String
) {
    fun isNewerThan(other: Record) =
        version > other.version || (version == other.version && author > other.author)
}

@Dao
interface RecordDao {
    @Query("SELECT * FROM records")
    fun observe(): Flow<List<Record>>

    @Query("SELECT * FROM records")
    suspend fun all(): List<Record>

    @Query("SELECT * FROM records WHERE `key` = :key")
    suspend fun byKey(key: String): Record?

    @Query("SELECT COALESCE(MAX(version), 0) FROM records")
    suspend fun highestVersion(): Long

    @Upsert
    suspend fun write(record: Record)
}

@Database(entities = [Record::class], version = 1)
abstract class HabitDatabase : RoomDatabase() {
    abstract fun records(): RecordDao
}

data class Category(val id: String, val name: String)

data class Habit(
    val id: String,
    val name: String,
    val categoryId: String?,
    val created: LocalDate,
    val archived: LocalDate? = null
) {
    companion object {
        fun from(record: Record): Habit {
            val value = JSONObject(record.value)
            return Habit(
                record.key.removePrefix("habit/"),
                value.getString("name"),
                value.optString("category").ifBlank { null },
                LocalDate.parse(value.getString("created")),
                value.optString("archived").ifBlank { null }?.let(LocalDate::parse)
            )
        }
    }

    fun json() = JSONObject()
        .put("name", name)
        .put("category", categoryId.orEmpty())
        .put("created", created.toString())
        .put("archived", archived?.toString().orEmpty())
        .toString()
}

data class HabitState(
    val habits: List<Habit> = emptyList(),
    val categories: List<Category> = emptyList(),
    val checked: Map<String, Set<LocalDate>> = emptyMap()
) {
    val active get() = habits.filter { it.archived == null }

    fun isChecked(habitId: String, date: LocalDate) = checked[habitId]?.contains(date) == true

    companion object {
        fun from(records: List<Record>): HabitState {
            val habits = mutableListOf<Habit>()
            val categories = mutableListOf<Category>()
            val checks = mutableMapOf<String, MutableSet<LocalDate>>()
            for (record in records) {
                when {
                    record.key.startsWith("habit/") -> habits += Habit.from(record)
                    record.key.startsWith("category/") && record.value.isNotEmpty() ->
                        categories += Category(record.key.removePrefix("category/"), record.value)
                    record.key.startsWith("check/") && record.value == "true" -> {
                        val (_, habitId, day) = record.key.split('/')
                        checks.getOrPut(habitId, ::mutableSetOf).add(LocalDate.parse(day))
                    }
                }
            }
            return HabitState(
                habits.sortedWith(compareBy(Habit::created, Habit::name, Habit::id)),
                categories.sortedWith(compareBy(Category::name, Category::id)),
                checks
            )
        }
    }
}

enum class CheckChange { CHECKED, UNCHECKED, IGNORED }

class HabitRepository(
    private val database: HabitDatabase,
    val deviceId: String,
    private val onChange: () -> Unit
) {
    private val dao = database.records()
    val state = dao.observe().map(HabitState::from)

    suspend fun snapshot() = HabitState.from(dao.all())
    suspend fun outgoing() = dao.all().sortedBy(Record::key)

    suspend fun saveHabit(id: String?, name: String, category: String?, today: LocalDate) =
        change { version ->
            val existing = id?.let { dao.byKey("habit/$it") }?.let(Habit::from)
            val habit = existing?.copy(name = name.trim(), categoryId = category) ?:
                Habit(UUID.randomUUID().toString(), name.trim(), category, today)
            if (habit.name.isBlank() || habit.archived != null) return@change false
            dao.write(Record("habit/${habit.id}", habit.json(), version, deviceId))
            true
        }

    suspend fun saveCategory(id: String?, name: String) = change { version ->
        val trimmed = name.trim()
        if (trimmed.isBlank()) return@change false
        if (id != null && dao.byKey("category/$id")?.value.isNullOrEmpty()) return@change false
        dao.write(Record("category/${id ?: UUID.randomUUID()}", trimmed, version, deviceId))
        true
    }

    suspend fun deleteCategory(id: String) = change { version ->
        val key = "category/$id"
        if (dao.byKey(key)?.value.isNullOrEmpty()) return@change false
        dao.write(Record(key, "", version, deviceId))
        true
    }

    suspend fun archive(id: String, today: LocalDate) = change { version ->
        val previous = dao.byKey("habit/$id") ?: return@change false
        val habit = Habit.from(previous)
        if (habit.archived != null) return@change false
        dao.write(previous.copy(value = habit.copy(archived = today).json(), version = version, author = deviceId))
        true
    }

    suspend fun toggle(id: String, date: LocalDate, today: LocalDate = LocalDate.now()): CheckChange {
        val result = database.withTransaction {
            if (date > today) return@withTransaction CheckChange.IGNORED
            val habit = dao.byKey("habit/$id")?.let(Habit::from)
            if (habit == null || habit.archived != null) return@withTransaction CheckChange.IGNORED
            val key = "check/$id/$date"
            val checked = dao.byKey(key)?.value == "true"
            dao.write(Record(key, (!checked).toString(), dao.highestVersion() + 1, deviceId))
            if (checked) CheckChange.UNCHECKED else CheckChange.CHECKED
        }
        if (result != CheckChange.IGNORED) onChange()
        return result
    }

    suspend fun merge(incoming: List<Record>): Boolean = database.withTransaction {
        var changed = false
        for (record in incoming) {
            val existing = dao.byKey(record.key)
            if (existing == null || record.isNewerThan(existing)) {
                dao.write(record)
                changed = true
            }
        }
        changed
    }

    suspend fun importBackup(records: List<Record>): Boolean = merge(records).also {
        if (it) onChange()
    }

    private suspend fun change(write: suspend (Long) -> Boolean): Boolean {
        val changed = database.withTransaction { write(dao.highestVersion() + 1) }
        if (changed) onChange()
        return changed
    }
}

class HabitApplication : Application() {
    val settings by lazy { SyncSettings(this) }
    val checkFeedback by lazy { CheckFeedback(this) }
    val repository by lazy {
        val database = Room.databaseBuilder(this, HabitDatabase::class.java, "habit-check.db").build()
        HabitRepository(database, settings.deviceId) {
            settings.markPending()
            if (settings.enabled) {
                SyncWork.enqueue(this)
            }
        }
    }
}

fun weekStart(date: LocalDate): LocalDate =
    date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

data class MonthReport(val daily: List<Int>, val completed: Int, val scheduled: Int) {
    val percent get() = if (scheduled == 0) null else (completed * 100.0 / scheduled).toInt()
}

data class Streaks(val current: Int, val longest: Int)
data class LifetimeReport(val checkIns: Int, val activeDays: Int, val habits: Int, val longest: Int, val recordHolder: String?)

fun lifetimeReport(state: HabitState, today: LocalDate, habitId: String?): LifetimeReport {
    val habits = state.habits.filter { habitId == null || it.id == habitId }
    val dates = mutableSetOf<LocalDate>()
    var checkIns = 0
    var longest = 0
    var holder: String? = null
    for (habit in habits) {
        val checks = historicalChecks(state, habit, today)
        dates.addAll(checks)
        checkIns += checks.size
        val run = streaks(state, habit, today).longest
        if (run > longest) {
            longest = run
            holder = habit.name
        }
    }
    return LifetimeReport(checkIns, dates.size, habits.size, longest, holder)
}

fun monthReport(state: HabitState, month: YearMonth, today: LocalDate, habitId: String?): MonthReport {
    val daily = IntArray(month.lengthOfMonth())
    var scheduled = 0
    for (habit in state.habits.filter { habitId == null || it.id == habitId }) {
        val checks = state.checked[habit.id].orEmpty()
        val start = minOf(habit.created, checks.minOrNull() ?: habit.created)
        val end = minOf(today, habit.archived ?: today)
        for (index in daily.indices) {
            val date = month.atDay(index + 1)
            if (date >= start && date <= end) {
                scheduled++
                if (date in checks) daily[index]++
            }
        }
    }
    return MonthReport(daily.toList(), daily.sum(), scheduled)
}

private fun historicalChecks(state: HabitState, habit: Habit, today: LocalDate): List<LocalDate> {
    val end = minOf(today, habit.archived ?: today)
    return state.checked[habit.id].orEmpty().filter { it <= end }
}

fun streaks(state: HabitState, habit: Habit, today: LocalDate): Streaks {
    val checks = historicalChecks(state, habit, today).sorted()
    var previous: LocalDate? = null
    var run = 0
    var longest = 0
    for (day in checks) {
        run = if (previous?.plusDays(1) == day) run + 1 else 1
        longest = maxOf(longest, run)
        previous = day
    }
    val current = if (habit.archived == null && previous != null && previous >= today.minusDays(1)) run else 0
    return Streaks(current, longest)
}

