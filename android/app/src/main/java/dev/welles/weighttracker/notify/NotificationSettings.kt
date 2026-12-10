package dev.welles.weighttracker.notify

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.notificationStore by preferencesDataStore(name = "notifications")

/** The notification settings of this device (not the server's: every phone decides for itself). */
data class NotificationPrefs(
    val reminder: Boolean = false,
    val reminderTime: LocalTime = DEFAULT_REMINDER_TIME,
    val calories: Boolean = false,
    val meals: Boolean = false,
    /** Sorted, each once; may be empty. */
    val mealTimes: List<LocalTime> = DEFAULT_MEAL_TIMES,
)

/** The last calories shown, kept for when the server cannot be reached (e.g. to show them again after a reboot). */
data class CaloriesSnapshot(val date: LocalDate, val total: Int, val goal: Int)

class NotificationSettings(private val context: Context) {
    private val reminder = booleanPreferencesKey("reminder")
    private val reminderMinute = intPreferencesKey("reminder_minute")
    private val calories = booleanPreferencesKey("calories")
    private val lastDate = stringPreferencesKey("calories_date")
    private val lastTotal = intPreferencesKey("calories_total")
    private val lastGoal = intPreferencesKey("calories_goal")
    private val handled = stringPreferencesKey("reminder_handled")
    private val meals = booleanPreferencesKey("meals")
    private val mealTimes = stringPreferencesKey("meal_times")

    val prefs: Flow<NotificationPrefs> = context.notificationStore.data.map { it.toPrefs() }

    suspend fun current(): NotificationPrefs = prefs.first()

    private fun Preferences.toPrefs() = NotificationPrefs(
        reminder = this[reminder] ?: false,
        reminderTime = this[reminderMinute]?.let { LocalTime.of(it / 60, it % 60) } ?: DEFAULT_REMINDER_TIME,
        calories = this[calories] ?: false,
        meals = this[meals] ?: false,
        // Not set yet: the defaults; set to "" the list was emptied on purpose.
        mealTimes = this[mealTimes]?.let(::parseMealTimes) ?: DEFAULT_MEAL_TIMES,
    )

    suspend fun setMeals(enabled: Boolean) {
        context.notificationStore.edit { it[meals] = enabled }
    }

    /**
     * Changes the meal times with [change] in one go, on the list as stored: quick edits one after the other each see
     * the one before.
     */
    suspend fun updateMealTimes(change: (List<LocalTime>) -> List<LocalTime>) {
        context.notificationStore.edit { it[mealTimes] = mealTimesText(change(it.toPrefs().mealTimes)) }
    }

    suspend fun setReminder(enabled: Boolean) {
        context.notificationStore.edit { it[reminder] = enabled }
    }

    suspend fun setReminderTime(time: LocalTime) {
        context.notificationStore.edit { it[reminderMinute] = time.hour * 60 + time.minute }
    }

    suspend fun setCalories(enabled: Boolean) {
        context.notificationStore.edit { it[calories] = enabled }
    }

    /** The last day whose reminder was due (shown or found unnecessary); a missed one is caught up on that day. */
    suspend fun reminderHandled(): LocalDate? =
        context.notificationStore.data.first()[handled]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    suspend fun setReminderHandled(date: LocalDate) {
        context.notificationStore.edit { it[handled] = date.toString() }
    }

    suspend fun lastCalories(): CaloriesSnapshot? {
        val p = context.notificationStore.data.first()
        val date = p[lastDate]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        return CaloriesSnapshot(date, p[lastTotal] ?: return null, p[lastGoal] ?: return null)
    }

    suspend fun saveCalories(snapshot: CaloriesSnapshot?) {
        context.notificationStore.edit {
            if (snapshot == null) {
                it.remove(lastDate)
                it.remove(lastTotal)
                it.remove(lastGoal)
            } else {
                it[lastDate] = snapshot.date.toString()
                it[lastTotal] = snapshot.total
                it[lastGoal] = snapshot.goal
            }
        }
    }
}
