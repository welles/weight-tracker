package dev.welles.weighttracker.weight

import androidx.lifecycle.viewModelScope
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Week
import dev.welles.weighttracker.data.WeightPoint
import dev.welles.weighttracker.data.WeightStats
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.ui.BaseViewModel
import dev.welles.weighttracker.ui.Format
import dev.welles.weighttracker.ui.Load
import dev.welles.weighttracker.ui.needsConfirmation
import dev.welles.weighttracker.ui.parseWhole
import dev.welles.weighttracker.ui.plausibilityReference
import dev.welles.weighttracker.ui.weekCount
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The figures of a range: statistics, the weeks of "Kalorien vs. Gewicht" and the calorie goal for their chart. */
data class WeightData(val stats: WeightStats, val weeks: List<Week>, val goal: Int)

/** A weight far from the last one, waiting for "Trotzdem speichern". */
data class Implausible(val kg: Int, val reference: Int)

data class WeightUi(
    val days: Int = 30,
    val data: Load<WeightData> = Load.Loading,
    val entryDate: LocalDate = LocalDate.now(),
    /** The user chose the entry's day; otherwise it follows today, also past midnight. */
    val datePicked: Boolean = false,
    val entryKg: String = "",
    val existingKg: Int? = null,
    val busy: Boolean = false,
    val implausible: Implausible? = null,
)

class WeightViewModel(private val api: WeightTrackerApi) : BaseViewModel() {
    private val _ui = MutableStateFlow(WeightUi())
    val ui: StateFlow<WeightUi> = _ui.asStateFlow()
    private var job: Job? = null

    // The first load comes from the screen's resume (refresh).
    init {
        viewModelScope.launch {
            api.changes.collect {
                load(silent = true)
                refreshEntry()
            }
        }
    }

    fun setRange(days: Int) {
        _ui.update { it.copy(days = days) }
        load()
    }

    fun load(silent: Boolean = false) {
        val days = _ui.value.days
        val today = LocalDate.now()
        job?.cancel()
        if (!silent || _ui.value.data !is Load.Loaded) _ui.update { it.copy(data = Load.Loading) }
        job = viewModelScope.launch {
            try {
                val data = coroutineScope {
                    val stats = async { api.weightStats(days, today) }
                    val weeks = async { api.weeks(weekCount(days), today) }
                    val settings = async { api.settings() }
                    WeightData(stats.await(), weeks.await(), settings.await().dailyCalorieGoal)
                }
                _ui.update { it.copy(data = Load.Loaded(data)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (silent && _ui.value.data is Load.Loaded) backgroundMessage(e.message ?: "Fehler")
                else _ui.update { it.copy(data = Load.Failed(e.message ?: "Fehler")) }
            }
        }
    }

    /** Back to the screen: data may have changed elsewhere, and an entry not deliberately dated moves on to today. */
    fun refresh() {
        load(silent = true)
        if (!followToday()) refreshEntry()
    }

    fun setKg(text: String) = _ui.update { it.copy(entryKg = text) }

    fun pickDate(date: LocalDate) {
        val today = LocalDate.now()
        _ui.update { it.copy(entryDate = date, datePicked = date != today, entryKg = "", existingKg = null) }
        loadEntry()
    }

    /** A day of the list into the entry card. */
    fun edit(point: WeightPoint) {
        _ui.update { it.copy(entryDate = point.date, datePicked = point.date != LocalDate.now(), entryKg = point.kg.toString(), existingKg = point.kg) }
    }

    private fun loadEntry() {
        val date = _ui.value.entryDate
        viewModelScope.launch {
            val existing = runCatching { api.weights(date, date).firstOrNull()?.kg }.getOrNull()
            _ui.update { if (it.entryDate != date) it else it.copy(existingKg = existing, entryKg = existing?.toString() ?: it.entryKg) }
        }
    }

    /** Whether the entry's day has a weight now, without touching what is being typed. */
    private fun refreshEntry() {
        val date = _ui.value.entryDate
        viewModelScope.launch {
            val existing = try {
                api.weights(date, date).firstOrNull()?.kg
            } catch (_: ApiException) {
                return@launch
            }
            _ui.update {
                if (it.entryDate != date) it
                // The field still shows the stored value (nothing typed): follow the change.
                else it.copy(existingKg = existing, entryKg = if (it.entryKg == it.existingKg?.toString().orEmpty()) existing?.toString().orEmpty() else it.entryKg)
            }
        }
    }

    /**
     * After midnight an entry that was not deliberately dated moves on to the new today; a value typed but not saved
     * stays, with a hint that it now belongs to the new day.
     * @return true if it moved.
     */
    private fun followToday(): Boolean {
        val s = _ui.value
        val today = LocalDate.now()
        if (s.datePicked || s.entryDate == today) return false
        val typed = s.entryKg.isNotEmpty() && s.entryKg != s.existingKg?.toString()
        _ui.update { it.copy(entryDate = today, existingKg = null, entryKg = if (typed) it.entryKg else "") }
        if (typed) message("Ein neuer Tag hat begonnen: jetzt ${Format.day(today, today)}. Bitte prüfen und speichern.")
        loadEntry()
        return true
    }

    /** Saves the entry; a big jump from the last weight is asked about first ([force] after "Trotzdem speichern"). */
    fun save(force: Boolean = false) {
        val s = _ui.value
        val kg = parseWhole(s.entryKg) ?: return
        if (s.busy) return
        // The screen stayed open past midnight: show the new day first instead of saving to a day not on screen.
        if (followToday()) return
        if (!force) {
            val latest = (s.data as? Load.Loaded)?.value?.stats?.latest
            val reference = plausibilityReference(latest, s.entryDate, s.existingKg)
            if (needsConfirmation(kg, reference)) {
                _ui.update { it.copy(implausible = Implausible(kg, reference!!)) }
                return
            }
        }
        _ui.update { it.copy(implausible = null) }
        val date = s.entryDate
        write({ busy -> _ui.update { it.copy(busy = busy) } }, {
            api.setWeight(date, kg)
            _ui.update { if (it.entryDate == date) it.copy(existingKg = kg) else it }
            message("$kg kg für ${Format.day(date, LocalDate.now())} gespeichert")
        })
    }

    fun dismissImplausible() = _ui.update { it.copy(implausible = null) }

    fun delete() {
        val date = _ui.value.entryDate
        write({ busy -> _ui.update { it.copy(busy = busy) } }, {
            val deleted = api.deleteWeight(date)
            _ui.update { if (it.entryDate == date) it.copy(existingKg = null, entryKg = "") else it }
            message(
                if (deleted) "Gewicht vom ${Format.day(date, LocalDate.now())} gelöscht"
                else "Für diesen Tag ist kein Gewicht mehr eingetragen.",
            )
        })
    }
}
