package dev.welles.weighttracker.day

import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Day
import dev.welles.weighttracker.data.Meal
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.Load
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The "Heute" tab: one day with its dishes and weight. Shared by the activity, so that the calendar can open a day
 * in it.
 */
class DayViewModel(private val container: AppContainer) : BaseViewModel() {
    private val api = container.api
    private val _date = MutableStateFlow(LocalDate.now())
    val date: StateFlow<LocalDate> = _date.asStateFlow()

    private val _day = MutableStateFlow<Load<Day>>(Load.Loading)
    val day: StateFlow<Load<Day>> = _day.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val meta = container.meta

    /** The shown day was not chosen: it moves on to the new today after midnight. */
    private var followsToday = true
    private var loadJob: Job? = null

    // The first load comes from the screen's resume (refresh).
    init {
        viewModelScope.launch { api.changes.collect { load(silent = true) } }
    }

    fun show(date: LocalDate) {
        val today = LocalDate.now()
        val target = if (date.isAfter(today)) today else date
        followsToday = target == today
        if (target != _date.value) {
            _date.value = target
            load()
        } else load(silent = true)
    }

    fun previous() = show(_date.value.minusDays(1))

    fun next() = show(_date.value.plusDays(1))

    /** Back to the screen (or the app): today may have changed, and data may have changed in the web app. */
    fun refresh() {
        if (followsToday && _date.value != LocalDate.now()) {
            _date.value = LocalDate.now()
            load()
        } else load(silent = true)
        if (container.meta.value == null) viewModelScope.launch { container.refreshMeta() }
    }

    /** [silent]: keep showing the day while it is read again (no spinner, an error only as a message). */
    fun load(silent: Boolean = false) {
        val date = _date.value
        loadJob?.cancel()
        if (!silent || _day.value !is Load.Loaded) _day.value = Load.Loading
        loadJob = viewModelScope.launch {
            try {
                _day.value = Load.Loaded(api.day(date))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (silent && _day.value is Load.Loaded) message(e.message ?: "Fehler") else _day.value = Load.Failed(e.message ?: "Fehler")
            }
        }
    }

    fun saveWeight(kg: Int, onDone: () -> Unit) {
        val date = _date.value
        write({ _busy.value = it }, { api.setWeight(date, kg) }, onDone)
    }

    /** A new dish by hand ([meal] null) or a changed one; the AI's rating stays with the dish. */
    fun saveMeal(meal: Meal?, title: String, calories: Int, onDone: () -> Unit) {
        val date = _date.value
        write({ _busy.value = it }, {
            if (meal == null) {
                api.addMeal(MealInput(date, title.trim(), calories))
                message("„${title.trim()}“ eingetragen")
            } else {
                api.updateMeal(meal.id, MealInput(meal.date, title.trim(), calories, meal.healthScore, meal.healthReason))
            }
        }, onDone)
    }

    fun deleteMeal(meal: Meal, onDone: () -> Unit) {
        write({ _busy.value = it }, {
            if (api.deleteMeal(meal.id)) message("„${meal.title}“ gelöscht") else message("Das Gericht gibt es nicht mehr.")
        }, onDone)
    }

    fun title(date: LocalDate): String = Format.relativeDay(date, LocalDate.now())
}
