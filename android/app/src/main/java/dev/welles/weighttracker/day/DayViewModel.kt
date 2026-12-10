package dev.welles.weighttracker.day

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Day
import dev.welles.weighttracker.data.Meal
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.ui.AmountInput
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.Load
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * The "Heute" tab: one day with its dishes and weight. Shared by the activity, so that the calendar can open a day
 * in it.
 */
class DayViewModel(private val container: AppContainer, private val state: SavedStateHandle) : BaseViewModel() {
    private val api = container.api

    // The day and whether it follows today survive the app being ended: a restored dish dialog belongs to that day.
    private val _date = MutableStateFlow(state.get<String>(DATE)?.let(LocalDate::parse) ?: LocalDate.now())
    val date: StateFlow<LocalDate> = _date.asStateFlow()

    private val _day = MutableStateFlow<Load<Day>>(Load.Loading)
    val day: StateFlow<Load<Day>> = _day.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val meta = container.meta

    // Events, not callbacks: after a rotation during a write, the screen that is there then must react.
    private val _weightDone = Channel<LocalDate>(Channel.BUFFERED)
    private val _mealDone = Channel<Unit>(Channel.BUFFERED)

    /** The weight of this day was saved or deleted: the entry closes. */
    val weightDone: Flow<LocalDate> = _weightDone.receiveAsFlow()

    /** A dish was saved or deleted: its dialog closes. */
    val mealDone: Flow<Unit> = _mealDone.receiveAsFlow()

    private val _addMeal = Channel<LocalDate>(Channel.CONFLATED)

    /** The dialog for a new dish by hand on this day is to open (from the meal reminder). */
    val addMeal: Flow<LocalDate> = _addMeal.receiveAsFlow()

    /** A dish dialog is open (set by the screen); a tapped meal reminder leaves it be. */
    var mealDialogOpen = false

    /** Shows today and opens the dialog for a new dish by hand. */
    fun addMealToday() {
        val today = LocalDate.now()
        show(today)
        _addMeal.trySend(today)
    }

    /** The shown day was not chosen: it moves on to the new today after midnight. */
    private var followsToday = state[FOLLOWS_TODAY] ?: true
        set(value) {
            field = value
            state[FOLLOWS_TODAY] = value
        }
    private var loadJob: Job? = null
    private var iconJob: Job? = null
    private var iconsFor: Set<Int> = emptySet()
    private var iconPolls = 0

    /** The day screen is in front: only then is the day read again for icons still being drawn. */
    private var onScreen = false

    // The first load comes from the screen's resume (refresh).
    init {
        viewModelScope.launch { api.changes.collect { load(silent = true) } }
        viewModelScope.launch { _date.collect { state[DATE] = it.toString() } }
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

    fun today() = show(LocalDate.now())

    fun previous() = show(_date.value.minusDays(1))

    fun next() = show(_date.value.plusDays(1))

    /** Back to the screen (or the app): today may have changed, and data may have changed in the web app. */
    fun refresh() {
        onScreen = true
        iconPolls = 0 // back on the screen: wait for icons still being drawn once more
        if (followsToday && _date.value != LocalDate.now()) {
            _date.value = LocalDate.now()
            load()
        } else load(silent = true)
        if (container.meta.value == null) viewModelScope.launch { container.refreshMeta() }
    }

    /** The day screen went to the background or away: no more reading the day for icons. */
    fun leave() {
        onScreen = false
        iconJob?.cancel()
    }

    /** [silent]: keep showing the day while it is read again (no spinner, an error only as a message while on screen). */
    fun load(silent: Boolean = false) {
        val date = _date.value
        loadJob?.cancel()
        iconJob?.cancel() // the day just asked for decides whether to wait for icons
        if (!silent || _day.value !is Load.Loaded) _day.value = Load.Loading
        loadJob = viewModelScope.launch {
            try {
                val day = api.day(date)
                _day.value = Load.Loaded(day)
                awaitIcons(day)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (silent && _day.value is Load.Loaded) backgroundMessage(e.message ?: "Fehler") else _day.value = Load.Failed(e.message ?: "Fehler")
            }
        }
    }

    /**
     * The server draws a dish's icon a few seconds to a minute after it was entered or renamed: while dishes of the day
     * wait for one ([Meal.iconPending]), the day is read again a few times (a stuck drawing does not poll forever).
     */
    private fun awaitIcons(day: Day) {
        val missing = day.meals.filter { it.iconPending }.map { it.id }.toSet()
        if (missing != iconsFor) {
            iconsFor = missing
            iconPolls = 0
        }
        iconJob?.cancel()
        if (missing.isEmpty() || !onScreen || iconPolls >= ICON_POLLS) return
        iconPolls++
        iconJob = viewModelScope.launch {
            delay(ICON_POLL_MS)
            load(silent = true)
        }
    }

    fun saveWeight(kg: Int) {
        val date = _date.value
        write({ _busy.value = it }, { api.setWeight(date, kg) }, { _weightDone.trySend(date) })
    }

    fun deleteWeight() {
        val date = _date.value
        write({ _busy.value = it }, {
            val deleted = api.deleteWeight(date)
            message(
                if (deleted) "Gewicht vom ${Format.day(date, LocalDate.now())} gelöscht"
                else "Für diesen Tag ist kein Gewicht mehr eingetragen.",
            )
        }, { _weightDone.trySend(date) })
    }

    /** A new dish by hand ([meal] null) on [date] or a changed one with its [amount]; the AI's rating stays with the dish. */
    fun saveMeal(meal: Meal?, date: LocalDate, title: String, amount: AmountInput) {
        val quantity = amount.amount ?: return
        val calories = amount.kcal ?: return
        val unit = amount.unitOrNull
        write({ _busy.value = it }, {
            if (meal == null) {
                api.addMeal(MealInput(date, title.trim(), calories, quantity = quantity, unit = unit))
                message("„${Format.label(quantity, unit, title.trim())}“ eingetragen")
            } else {
                api.updateMeal(meal.id, MealInput(meal.date, title.trim(), calories, meal.healthScore, meal.healthReason, quantity, unit))
            }
        }, { _mealDone.trySend(Unit) })
    }

    fun deleteMeal(meal: Meal) {
        write({ _busy.value = it }, {
            if (api.deleteMeal(meal.id)) message("„${Format.label(meal.quantity, meal.unit, meal.title)}“ gelöscht") else message("Das Gericht gibt es nicht mehr.")
        }, { _mealDone.trySend(Unit) })
    }

    fun title(date: LocalDate): String = Format.relativeDay(date, LocalDate.now())

    private companion object {
        const val DATE = "date"
        const val FOLLOWS_TODAY = "followsToday"
        const val ICON_POLLS = 8
        const val ICON_POLL_MS = 15_000L
    }
}
