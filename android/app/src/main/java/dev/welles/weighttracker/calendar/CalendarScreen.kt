package dev.welles.weighttracker.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.CalendarDay
import dev.welles.weighttracker.data.CalendarMonth
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.CALORIE_TOLERANCE
import dev.welles.weighttracker.ui.CalorieLevel
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.Load
import dev.welles.weighttracker.ui.LoadContent
import dev.welles.weighttracker.ui.Messages
import dev.welles.weighttracker.ui.Smiley
import dev.welles.weighttracker.ui.TodayButton
import dev.welles.weighttracker.ui.calorieLevel
import dev.welles.weighttracker.ui.tint
import java.time.LocalDate
import java.time.YearMonth
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The earliest month the server accepts entries for. */
private val FIRST_MONTH = YearMonth.of(2000, 1)

class CalendarViewModel(private val api: WeightTrackerApi) : BaseViewModel() {
    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    private val _calendar = MutableStateFlow<Load<CalendarMonth>>(Load.Loading)
    val calendar: StateFlow<Load<CalendarMonth>> = _calendar.asStateFlow()

    private var job: Job? = null

    // The first load comes from the screen's resume.
    init {
        viewModelScope.launch { api.changes.collect { load(silent = true) } }
    }

    fun show(month: YearMonth) {
        _month.value = month.coerceIn(FIRST_MONTH, YearMonth.now())
        load()
    }

    fun load(silent: Boolean = false) {
        val month = _month.value
        job?.cancel()
        if (!silent || _calendar.value !is Load.Loaded) _calendar.value = Load.Loading
        job = viewModelScope.launch {
            try {
                _calendar.value = Load.Loaded(api.calendar(month.year, month.monthValue))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (silent && _calendar.value is Load.Loaded) backgroundMessage(e.message ?: "Fehler") else _calendar.value = Load.Failed(e.message ?: "Fehler")
            }
        }
    }
}

/** Month grid Monday to Sunday: per day the color of its calories, mean rating and weight; a tap opens the day. */
@Composable
fun CalendarScreen(vm: CalendarViewModel, onOpenDay: (LocalDate) -> Unit) {
    val month by vm.month.collectAsStateWithLifecycle()
    val load by vm.calendar.collectAsStateWithLifecycle()
    Messages(vm)
    LifecycleResumeEffect(vm) {
        vm.load(silent = true)
        onPauseOrDispose {}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.show(month.minusMonths(1)) }, enabled = month > FIRST_MONTH) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Vorheriger Monat")
            }
            Text(Format.month(month.year, month.monthValue), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (month != YearMonth.now()) TodayButton { vm.show(YearMonth.now()) }
            IconButton(onClick = { vm.show(month.plusMonths(1)) }, enabled = month < YearMonth.now()) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Nächster Monat")
            }
        }
        LoadContent(load, onRetry = { vm.load() }) { calendar ->
            // While another month loads silently, the last one's data must not appear under the new title.
            if (calendar.year == month.year && calendar.month == month.monthValue) {
                MonthGrid(month, calendar.days.associateBy { it.date }, calendar.goal, onOpenDay)
                Text(
                    "Grün: bis ${Format.number(calendar.goal)} kcal (Ziel) · Gelb: bis ${Format.number(calendar.goal + CALORIE_TOLERANCE)} kcal · " +
                        "Rot: darüber. Dazu mittlere Bewertung und Gewicht.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MonthGrid(month: YearMonth, days: Map<LocalDate, CalendarDay>, goal: Int, onOpenDay: (LocalDate) -> Unit) {
    val today = LocalDate.now()
    val first = month.atDay(1)
    val offset = first.dayOfWeek.value - 1
    val cells = offset + month.lengthOfMonth()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Format.weekdayHeads.forEach {
                Text(
                    it, Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (week in 0 until (cells + 6) / 7) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (column in 0 until 7) {
                    val index = week * 7 + column - offset
                    if (index < 0 || index >= month.lengthOfMonth()) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        val date = first.plusDays(index.toLong())
                        DayCell(date, days[date], goal, today, Modifier.weight(1f)) { onOpenDay(date) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(date: LocalDate, day: CalendarDay?, goal: Int, today: LocalDate, modifier: Modifier, onClick: () -> Unit) {
    val future = date.isAfter(today)
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    // No color without a dish.
    val level = day?.takeIf { it.mealCount > 0 }?.let { calorieLevel(it.totalCalories, goal) }
    Box(
        modifier
            .heightIn(min = 72.dp)
            // Before the background, so that a day entered ahead is dimmed with its color.
            .then(if (future) Modifier.alpha(0.4f) else Modifier)
            .background(level?.tint?.compositeOver(colors.surfaceContainerLow) ?: colors.surfaceContainerLow, shape)
            .then(if (date == today) Modifier.border(2.dp, colors.primary, shape) else Modifier.border(1.dp, colors.outlineVariant, shape))
            .then(if (future) Modifier else Modifier.clickable(onClick = onClick))
            .then(if (level != null) Modifier.semantics { stateDescription = level.inWords } else Modifier)
            .padding(3.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                date.dayOfMonth.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (date == today) FontWeight.Bold else FontWeight.Normal,
            )
            if (day != null && day.mealCount > 0) {
                // Not in the score's color: the only color of a day is that of its calories.
                Smiley(day.averageScore, size = 16.dp, tint = colors.onSurface.copy(alpha = 0.75f))
            }
            day?.weightKg?.let { Text("$it kg", fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, color = colors.onSurface) }
        }
    }
}

/** The color in words, for screen readers. */
private val CalorieLevel.inWords: String
    get() = when (this) {
        CalorieLevel.Green -> "Kalorien grün"
        CalorieLevel.Yellow -> "Kalorien gelb"
        CalorieLevel.Red -> "Kalorien rot"
    }
